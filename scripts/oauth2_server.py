"""Prepare development-only OAuth signing material and caller credentials."""

from __future__ import annotations

import os
from pathlib import Path
import secrets
import subprocess

import manage_config


def load(path: Path) -> dict[str, str]:
    return manage_config.env_file(path) if path.is_file() else {}


def save(path: Path, values: dict[str, str]) -> None:
    existing = load(path)
    changed = {key: value for key, value in values.items() if key not in existing or not existing[key]}
    if not changed:
        return
    text = path.read_text() if path.exists() else "# Development secrets. Do not commit.\n"
    lines = text.splitlines()
    for key, value in changed.items():
        index = next((i for i, line in enumerate(lines) if line.startswith(key + "=")), None)
        if index is None:
            lines.append(key + "=" + value)
        else:
            lines[index] = key + "=" + value
    temporary = path.with_name(path.name + ".pending")
    with temporary.open("x") as output:
        output.write("\n".join(lines) + "\n")
    os.chmod(temporary, 0o600)
    temporary.replace(path)


def keytool(*args: str, password: str) -> None:
    tool = str(Path(os.environ["JAVA_HOME"]) / "bin/keytool") if os.environ.get("JAVA_HOME") else "keytool"
    env = os.environ.copy()
    env["LOADUP_LOCAL_STORE_PASSWORD"] = password
    result = subprocess.run(
        [tool, *args, "-storepass:env", "LOADUP_LOCAL_STORE_PASSWORD"],
        env=env,
        capture_output=True,
        timeout=30,
        check=False,
    )
    if result.returncode:
        raise ValueError("KeyStore operation failed; check the file, alias and password (details suppressed).")


def prepare_signing_store(directory: Path, app: str, signing_key: str, default_alias: str) -> None:
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    secret_file = directory / "secret.env"
    password_env = manage_config.key_store_password_env(app)
    password = load(secret_file).get(password_env)
    store = directory / manage_config.KEY_STORE_FILES[app]
    if store.exists() and not password:
        raise ValueError(f"Existing {app} KeyStore has no configured password.")
    if not password:
        password = secrets.token_urlsafe(32)
        save(secret_file, {password_env: password})
    alias = load(directory / "config.env").get(signing_key, default_alias)
    if store.exists():
        keytool("-list", "-keystore", str(store), "-alias", alias, password=password)
    else:
        keytool(
            "-genkeypair",
            "-alias",
            alias,
            "-keyalg",
            "RSA",
            "-keysize",
            "3072",
            "-sigalg",
            "SHA256withRSA",
            "-storetype",
            "PKCS12",
            "-keystore",
            str(store),
            "-dname",
            f"CN=LoadUp Local {app}",
            "-validity",
            "3650",
            "-noprompt",
            password=password,
        )
        os.chmod(store, 0o600)


def prepare_dev(scope: str) -> None:
    if os.environ.get("APP_ENV", "dev") != "dev":
        raise ValueError("This helper is restricted to APP_ENV=dev.")
    directory = Path(os.environ.get("CONFIG_DIR", manage_config.ROOT / "deploy/config/dev")).resolve()
    if scope in {"admin", "all"}:
        prepare_signing_store(directory / "admin", "admin", "ADMIN_SIGNING_KEY", "admin-jwt")
        if scope == "admin":
            print("Prepared the local Admin signing store; values hidden.")
            return

    auth = directory / "oauth2-server"
    auth.mkdir(mode=0o700, parents=True, exist_ok=True)
    server = load(auth / "secret.env")
    source = load(directory / "merchantcenter/secret.env")
    if not server.get("AUTHSERVER_JDBC_PASSWORD"):
        server["AUTHSERVER_JDBC_PASSWORD"] = source.get("MERCHANTCENTER_JDBC_PASSWORD", "")
    if not server["AUTHSERVER_JDBC_PASSWORD"]:
        raise ValueError(
            "Fill oauth2-server/secret.env AUTHSERVER_JDBC_PASSWORD; local PostgreSQL credentials were not found."
        )
    pending = []
    for app in sorted(manage_config.SERVICE_CALLERS):
        path = directory / app / "secret.env"
        client = load(path)
        pending.append((path, {"SERVICE_AUTH_CLIENT_SECRET": client.get("SERVICE_AUTH_CLIENT_SECRET") or secrets.token_urlsafe(32)}))
    # Persist passwords first so an interrupted key generation remains recoverable on retry.
    save(auth / "secret.env", server)
    for path, values in pending:
        save(path, values)
    prepare_signing_store(auth, "oauth2-server", "AUTHSERVER_SIGNING_KEY", "auth-jwt")
    print("Prepared the local OAuth signing store and caller credentials; values hidden.")
    print("No database or Kubernetes changes. Provision OAuth clients in the database before deployment.")
