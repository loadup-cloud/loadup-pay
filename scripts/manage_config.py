#!/usr/bin/env python3
"""Manage local configuration and Kubernetes snapshots without logging their values."""

import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.parse import urlsplit


ROOT = Path(__file__).resolve().parent.parent
NAMESPACE = "loadup-pay"
KEY = re.compile(r"[A-Za-z_][A-Za-z0-9_]*\Z")
KEY_STORE_FILES = {
    "admin": "admin.p12",
    "oauth2-server": "oauth2-server.p12",
    "payment": "payment-input.p12",
}
SERVICE_CALLERS = {"cashier", "admin", "merchantcenter", "limitcenter", "payment", "acquire"}
STORAGE_KEY_PREFIXES = (
    "SPRING_DATASOURCE_",
    "SPRING_FLYWAY_",
    "SPRING_JDBC_",
    "SPRING_DATA_REDIS_",
    "SPRING_REDIS_",
    "LOADUP_DATABASE_",
    "LOADUP_REDIS_",
    "DEPLOYMENT_DATABASE_",
    "JDBC_",
    "DATASOURCE_",
    "HIKARI_",
    "REDIS_",
)
CASHIER_ORIGIN = re.compile(r"https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?\Z")
CASHIER_PRODUCT = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,63}\Z")
DEPLOYMENT_CODE = re.compile(r"[a-z][a-z0-9-]{0,63}\Z")
WECHAT_APP_ID = re.compile(r"[A-Za-z0-9_-]{1,128}\Z")


def storage_key(key):
    return key.startswith(STORAGE_KEY_PREFIXES)


def valid_cashier_origin(value):
    if not CASHIER_ORIGIN.fullmatch(value):
        return False
    try:
        parts = urlsplit(value)
        port = parts.port
    except ValueError:
        return False
    host = (parts.hostname or "").lower()
    return (
        parts.scheme == "https"
        and bool(host)
        and host != "example.com"
        and not host.endswith(".example.com")
        and parts.username is None
        and parts.password is None
        and not parts.path
        and not parts.query
        and not parts.fragment
        and (port is None or 1 <= port <= 65535)
    )


def fail(message):
    raise ValueError(message)


def kube(*args, body=None):
    # Mutations otherwise return human-readable messages, which are not JSON.
    if args[0] in {"create", "replace"}:
        args = (*args, "-o", "json")
    result = subprocess.run(
        ["kubectl", "--context", os.environ.get("KUBE_CONTEXT", "orbstack"),
         "--namespace", NAMESPACE, "--request-timeout=30s", *args],
        input=json.dumps(body) if body is not None else None,
        capture_output=True, text=True, check=False,
    )
    if result.returncode:
        # API validation errors may echo Secret data, so never forward stderr.
        fail(f"kubectl {args[0]} failed; check context, connectivity, permissions and resource state (details suppressed).")
    return json.loads(result.stdout) if result.stdout.strip() else None


def get(kind, name):
    return kube("get", kind, name, "--ignore-not-found", "-o", "json")


def env_file(path):
    data = {}
    for number, raw in enumerate(path.read_text(encoding="utf-8-sig").splitlines(), 1):
        line = raw.lstrip()
        if not line or line.startswith("#"):
            continue
        key, separator, value = line.partition("=")
        if not separator or not KEY.fullmatch(key) or key in data:
            fail(f"Invalid or duplicate environment key: {path}:{number} (use literal KEY=value).")
        data[key] = value
    return data


def key_store_password_env(app):
    return "ADMIN_KEYSTORE_PASSWORD" if app == "admin" else "KMS_KEYSTORE_PASSWORD"


def file_data(app, directory):
    filename = KEY_STORE_FILES.get(app)
    if filename is None:
        return None
    key_store = directory / filename
    if key_store.is_symlink() or not key_store.is_file() or not key_store.stat().st_size:
        fail(f"{app} requires a local {filename} KeyStore.")
    if key_store.stat().st_size > 1024 * 1024:
        fail(f"{app} KeyStore exceeds the Kubernetes Secret size limit.")
    return {filename: base64.b64encode(key_store.read_bytes()).decode("ascii")}


def resource(kind, name, data, immutable):
    obj = {"apiVersion": "v1", "kind": kind,
           "metadata": {"name": name, "namespace": NAMESPACE},
           "immutable": immutable, "data": data}
    if kind == "Secret":
        obj["type"] = "Opaque"
    return obj


def names(app):
    return [("ConfigMap", f"{app}-config-{os.environ['CONFIG_VERSION']}"),
            ("Secret", f"{app}-secret-{os.environ['SECRET_VERSION']}")] + (
                [("Secret", f"{app}-files-{os.environ['SECRET_VERSION']}")] if app in KEY_STORE_FILES else [])


def local_resources(app, directory):
    common_config = env_file(directory.parent / "common.env")
    app_config = env_file(directory / "config.env")
    secret = env_file(directory / "secret.env")
    if app == "cashier":
        common_config = {key: value for key, value in common_config.items() if not storage_key(key)}
        for key in [*app_config, *secret]:
            if storage_key(key):
                fail(f"Cashier must not configure database, Flyway or Redis settings: {key}")
    config = {**common_config, **app_config}
    if app == "admin":
        secret.pop("KMS_KEYSTORE_PASSWORD", None)
    prefix = "AUTHSERVER" if app == "oauth2-server" else app.upper().replace("-", "_")
    required_config = [f"{prefix}_{suffix}" for suffix in
                       ("JDBC_URL", "JDBC_USERNAME")]
    if app == "cashier":
        required_config = ["DEPLOYMENT_CODE", "CASHIER_PUBLIC_ORIGIN", "STATIC_QR_PRODUCT_ID"]
    if not config.get(f"{prefix}_JWT_ISSUER_URI", config.get("JWT_ISSUER_URI", "")).strip():
        fail(f"Missing JWT_ISSUER_URI in common.env or {prefix}_JWT_ISSUER_URI for {app}.")
    if app not in {"admin", "oauth2-server"}:
        public_key = config.get(f"{prefix}_JWT_PUBLIC_KEY_LOCATION", config.get("JWT_PUBLIC_KEY_LOCATION", ""))
        jwk_set = config.get(f"{prefix}_JWT_JWK_SET_URI", config.get("JWT_JWK_SET_URI", ""))
        if public_key or not jwk_set:
            fail(f"AuthServer migration requires JWKS verification, without legacy public-key files: {app}.")
    if app == "cashier":
        if not DEPLOYMENT_CODE.fullmatch(config.get("DEPLOYMENT_CODE", "").strip()):
            fail("Cashier requires a canonical lowercase DEPLOYMENT_CODE.")
        if not valid_cashier_origin(config.get("CASHIER_PUBLIC_ORIGIN", "").strip()):
            fail("Cashier requires an explicit HTTPS CASHIER_PUBLIC_ORIGIN without path or credentials.")
        if not CASHIER_PRODUCT.fullmatch(config.get("STATIC_QR_PRODUCT_ID", "").strip()):
            fail("Cashier requires a valid STATIC_QR_PRODUCT_ID.")
        if any(key in config for key in (
            "CASHIER_WECHAT_OAUTH_SECRET",
            "CASHIER_STATIC_CLIENT_SECRET",
            "SERVICE_AUTH_CLIENT_SECRET",
        )):
            fail("Cashier credentials belong in secret.env.")
        app_id = config.get("CASHIER_WECHAT_OAUTH_APP_ID", "").strip()
        wechat_secret = secret.get("CASHIER_WECHAT_OAUTH_SECRET", "").strip()
        if bool(app_id) != bool(wechat_secret):
            fail("Cashier requires CASHIER_WECHAT_OAUTH_APP_ID and CASHIER_WECHAT_OAUTH_SECRET together.")
        if app_id and not WECHAT_APP_ID.fullmatch(app_id):
            fail("Cashier requires a valid CASHIER_WECHAT_OAUTH_APP_ID.")
    if app != "cashier" and os.environ.get("APP_ENV", directory.parent.name) == "prod":
        login = config.get(f"{prefix}_JDBC_USERNAME", "").strip()
        if config.get("SPRING_FLYWAY_ENABLED") != "false" or any(
                key.startswith("SPRING_FLYWAY_") and key != "SPRING_FLYWAY_ENABLED"
                for key in config.keys() | secret.keys()):
            fail(f"Production {app} requires an independently migrated schema without Flyway credentials.")
        if login.lower() in {"admin", "postgres"} or login.lower().endswith(("_owner", "_migrator")):
            fail(f"Production {app} requires a dedicated runtime login.")
    required_secret = [f"{prefix}_JDBC_PASSWORD"]
    if app == "cashier":
        required_secret = ["CASHIER_STATIC_CLIENT_SECRET"]
    if app == "merchantcenter":
        required_config.append("STATIC_QR_PRODUCT_ID")
    if app == "acquire":
        required_config.append("STATIC_QR_PRODUCT_ID")
        page = config.get("ACQUIRE_CHECKOUT_PAGE_URL", "")
        if not re.fullmatch(r"https://[A-Za-z0-9.-]+/checkout", page) or re.match(
                r"https://example[.]com[.]?[:/]", page, re.I):
            fail("Acquire requires an explicit HTTPS ACQUIRE_CHECKOUT_PAGE_URL ending in /checkout.")
        if os.environ.get("APP_ENV", directory.parent.name) == "dev":
            import yaml

            gateway = yaml.safe_load((ROOT / "deploy/gateway/values-local.yaml").read_text())
            host = gateway["gateways"]["cashier"]["hostname"]
            if not host or page != f"https://{host}/checkout":
                fail("Checkout URL must match the local gateway hostname.")
        required_secret.append("ACQUIRE_CHECKOUT_SECRET")
        if len(secret.get("ACQUIRE_CHECKOUT_SECRET", "").strip().encode()) < 32:
            fail("Acquire requires an external checkout secret of at least 32 bytes.")
    if app == "limitcenter":
        required_secret.append("LIMITCENTER_PERMIT_SECRET")
    if app == "payment":
        required_secret.append("PAYMENT_INPUT_FINGERPRINT_KEY")
        if os.environ.get("APP_ENV", directory.parent.name) in {"test", "prod"}:
            if config.get("PAYMENT_RECOVERY_INVENTORY_ENABLED") != "true":
                fail("Payment recovery sampling must be enabled.")
            try:
                interval, review, urgent = (int(config["PAYMENT_RECOVERY_" + suffix]) for suffix in (
                    "INVENTORY_INTERVAL_SECONDS", "REVIEW_AFTER_SECONDS", "URGENT_AFTER_SECONDS"))
            except (KeyError, ValueError):
                fail("Missing or invalid payment recovery timing.")
            if not 0 < interval < review < urgent:
                fail("Expected 0 < sample interval < review threshold < urgent threshold.")
    if app in SERVICE_CALLERS:
        required_config.append("SERVICE_AUTH_TOKEN_URI")
        required_secret.append("SERVICE_AUTH_CLIENT_SECRET")
        if not re.fullmatch(r"[A-Za-z0-9_-]{32,72}", secret.get("SERVICE_AUTH_CLIENT_SECRET", "")):
            fail(f"Missing/invalid SERVICE_AUTH_CLIENT_SECRET for {app} (32-72 URL-safe ASCII characters).")
    if app in KEY_STORE_FILES:
        required_secret.append(key_store_password_env(app))
    for data, required in ((config, required_config), (secret, required_secret)):
        for key in required:
            if not data.get(key, "").strip():
                fail(f"Missing required value for {app}: {key}")
    for key in ("LIMITCENTER_PERMIT_SECRET", "PAYMENT_INPUT_FINGERPRINT_KEY"):
        if key in required_secret and len(secret[key].encode("utf-8")) < 32:
            fail(f"{key} requires at least 32 UTF-8 bytes.")
    if config.keys() & secret.keys():
        fail(f"Duplicate config/secret environment keys for {app}.")
    if config.get("LOADUP_SECURITY_RESOURCE_SERVER_ENABLED", "true").lower() != "true":
        fail(f"Resource-server authentication must remain enabled for {app}.")
    for key in config:
        if any(word in key for word in ("PASSWORD", "SECRET", "PRIVATE_KEY", "ACCESS_KEY", "FINGERPRINT_KEY")):
            fail(f"Sensitive environment key belongs in secret.env: {app}/{key}")
    encoded = {key: base64.b64encode(value.encode("utf-8")).decode("ascii") for key, value in secret.items()}
    files = file_data(app, directory)
    return (config, encoded, files) if files is not None else (config, encoded)


def resolve_versions(apps, directory):
    values = {app: local_resources(app, directory / app) for app in apps}
    products = {config["STATIC_QR_PRODUCT_ID"] for app, (config, *_) in values.items()
                if app in {"cashier", "acquire", "merchantcenter"}}
    if len(products) > 1:
        fail("Cashier, Acquire and ProductCenter must use the same STATIC_QR_PRODUCT_ID.")
    if os.environ.get("APP_ENV", directory.name) == "prod":
        logins = [data[0][("AUTHSERVER" if app == "oauth2-server" else app.upper()) + "_JDBC_USERNAME"].strip()
                  for app, data in values.items() if app != "cashier"]
        if len(logins) != len(set(logins)):
            fail("Production applications must use distinct runtime logins.")
    versions = []
    for index, variable, prefix in ((0, "CONFIG_VERSION", "cfg"), (1, "SECRET_VERSION", "sec")):
        content = json.dumps({app: (value[0] if index == 0 else value[1:])
                              for app, value in values.items()}, sort_keys=True).encode("utf-8")
        version = os.environ.get(variable) or f"{prefix}-{os.environ.get('APP_ENV', 'dev')}-{hashlib.sha256(content).hexdigest()[:12]}"
        if not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?", version):
            fail(f"Invalid {variable}; expected a DNS label of at most 32 characters.")
        os.environ[variable] = version
        versions.append(version)
    return versions


def same(existing, desired):
    return (existing.get("data", {}) == desired["data"]
            and existing.get("binaryData", {}) == {}
            and existing.get("immutable", False) == desired["immutable"]
            and existing.get("type", "Opaque") == desired.get("type", "Opaque"))


def references(node):
    """Walk pod specs, projected volumes, env/envFrom and imagePullSecrets."""
    found = set()
    if isinstance(node, list):
        for item in node:
            found.update(references(item))
    elif isinstance(node, dict):
        for key, value in node.items():
            kind = {"configMap": "ConfigMap", "configMapRef": "ConfigMap", "configMapKeyRef": "ConfigMap",
                    "secret": "Secret", "secretRef": "Secret", "secretKeyRef": "Secret"}.get(key)
            if kind and isinstance(value, dict):
                name = value.get("name") or value.get("secretName")
                if name:
                    found.add((kind, name))
            if key == "imagePullSecrets":
                found.update(("Secret", item["name"]) for item in value)
            found.update(references(value))
    return found


def delete_resources(apps, selection):
    indexes = {"config": (0,), "secret": (1, 2), "all": (0, 1, 2)}
    if selection not in indexes:
        fail("Delete resource must be config, secret or all.")
    targets = [name for app in apps for index, name in enumerate(names(app)) if index in indexes[selection]]
    objects = [(kind, name, get(kind, name)) for kind, name in targets]
    # Fail closed if any workload type cannot be listed. Zero-replica history still matters.
    workloads = kube("get", "pods,deployments,replicasets,statefulsets,daemonsets,jobs,cronjobs", "-o", "json")
    protected = set()
    for item in workloads["items"]:
        protected.update(references(item.get("spec", {})))
    archive = Path(os.environ.get("RELEASE_DIR", str(ROOT / "deploy/releases")))
    for manifest in archive.glob("*.json"):
        protected.update(references(json.loads(manifest.read_text())))
    used = set(targets) & protected
    if used:
        fail("Deletion refused; workload/history/release archive references: " +
             ", ".join(f"{kind}/{name}" for kind, name in sorted(used)))
    for kind, name, obj in objects:
        if obj is None:
            print(f"Absent {kind}/{name}")
            continue
        plural = "configmaps" if kind == "ConfigMap" else "secrets"
        options = {"apiVersion": "v1", "kind": "DeleteOptions", "preconditions": {
            "uid": obj["metadata"]["uid"], "resourceVersion": obj["metadata"]["resourceVersion"]}}
        kube("delete", "--raw", f"/api/v1/namespaces/{NAMESPACE}/{plural}/{name}", "-f", "-", body=options)
        print(f"Deleted {kind}/{name}")


def apply_action(action, selection, apps):
    directory = Path(os.environ["CONFIG_DIR"]).resolve()
    if action == "versions":
        print(*resolve_versions(apps, directory))
        return
    if action == "delete":
        delete_resources(apps, selection)
        return
    if action == "status":
        for app in apps:
            for kind, name in names(app):
                obj = get(kind, name)
                print(f"{kind}/{name}: " + (f"immutable={obj.get('immutable', False)}" if obj else "absent"))
        return
    desired = []
    if action == "create":
        resolve_versions(apps, directory)
    # Validate every selected app before the first cluster mutation.
    for app in apps:
        values = local_resources(app, directory / app)
        if action != "check":
            desired.extend(resource(kind, name, data, True)
                           for (kind, name), data in zip(names(app), values))
        print(f"Validated {app} (values hidden; runtime authorization must be verified separately).")
    if action == "check":
        return
    namespace = kube("get", "namespace", NAMESPACE, "--ignore-not-found", "-o", "json")
    pending = []
    for obj in desired:
        name, kind = obj["metadata"]["name"], obj["kind"]
        existing = get(kind, name) if namespace else None
        if existing and existing["metadata"].get("deletionTimestamp"):
            fail(f"Resource is being deleted: {kind}/{name}; wait and investigate before retrying.")
        if existing and not same(existing, obj):
            fail(f"Changed existing {kind}/{name}; use a new snapshot version.")
        elif existing:
            print(f"Reused {kind}/{name}")
        else:
            pending.append(("create", obj))
    if namespace is None:
        kube("create", "-f", "-", body={"apiVersion": "v1", "kind": "Namespace", "metadata": {"name": NAMESPACE}})
    for operation, obj in pending:
        kube(operation, "-f", "-", body=obj)
        print(f"{operation.title()}d {obj['kind']}/{obj['metadata']['name']}")


def execute(action, selection, apps):
    previous_umask = os.umask(0o077)
    try:
        apply_action(action, selection, apps)
    except UnicodeError:
        fail("Configuration operation failed: environment files must be valid UTF-8.")
    except (ValueError, OSError, KeyError) as error:
        fail(f"Configuration operation failed: {error}")
    finally:
        os.umask(previous_umask)
