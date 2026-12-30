"""Seed the local Pay PostgreSQL databases after Flyway has initialized them."""

import argparse
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys

import yaml

DIRECTORY = Path(__file__).resolve().parent
PAY_ROOT = DIRECTORY.parents[2]
SANDBOX_CLIENT = "alipay-sandbox"
SANDBOX_MERCHANT = "20261209010000000000000000000001"
sys.path.insert(0, str(PAY_ROOT / "scripts"))
import common
import manage_config


def secret_file(path, generate=False):
    if not path.exists() and generate:
        with open(path, "x", opener=lambda name, flags: os.open(name, flags, 0o600)) as output:
            output.write(secrets.token_urlsafe(32) + ("!Aa7" if "password" in path.name else "") + "\n")
    return path.read_text().strip()


def bcrypt(password):
    entry = subprocess.check_output(
        ["htpasswd", "-niBC", "10", "seed"], input=password + "\n", text=True
    ).strip()
    return "{bcrypt}" + entry.split(":", 1)[1]


def sql(container, database, filename, **variables):
    assignments = "".join(
        f"\\set {name} '{value.replace(chr(39), chr(39) * 2)}'\n" for name, value in variables.items()
    )
    subprocess.run(
        ["docker", "exec", "-i", container, "sh", "-c",
         'exec psql -X -q -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$1"', "psql", database],
        input=assignments + (DIRECTORY / filename).read_text(), text=True, check=True,
    )
    print(f"{database}: {filename}")


def registration(client_id, digest, scopes, audience, identity, merchant_id=None):
    return dict(
        client_id=client_id, secret_hash=digest, scopes=",".join(scopes), audience=audience,
        identity=identity, principal_type="MERCHANT_APP" if merchant_id else "SERVICE", merchant_id=merchant_id,
    )


def bootstrap(container, config):
    rows = []
    for caller in sorted(manage_config.SERVICE_CALLERS):
        source = PAY_ROOT / common.bootstrap_project(caller) / "src/main/resources/application.yml"
        service_auth = yaml.safe_load(source.read_text())["loadup"]["security"]["service-auth"]
        digest = bcrypt(manage_config.env_file(config / caller / "secret.env")["SERVICE_AUTH_CLIENT_SECRET"])
        for audience, options in service_auth["registrations"].items():
            identity = options.get("service-id", caller)
            rows.append(registration(f"{identity}.default.{audience}", digest, options["scopes"], audience, identity))
    sql(container, "loadup_authserver", "oauth-clients.sql", client_seeds=json.dumps(rows))
    password = secret_file(config / "admin/sandbox-admin-password", generate=True)
    sql(container, "loadup_admin", "admin.sql", admin_password_hash=bcrypt(password))


def seed_merchant_clients(container, config, client_id, merchant_id):
    merchant_password = secret_file(config / "oauth2-server/sandbox-merchant-secret", generate=True)
    rows = [
        registration("cashier-static", bcrypt(manage_config.env_file(config / "cashier/secret.env")["CASHIER_STATIC_CLIENT_SECRET"]),
                     ["pay:acquire:static", "pay:product:admit"], "acquire", "cashier-static", merchant_id),
        registration(client_id, bcrypt(merchant_password),
                     ["pay:acquire:checkout", "pay:product:admit", "pay:acquire:refund:create",
                      "pay:acquire:create", "pay:acquire:read", "pay:acquire:payment:start",
                      "pay:acquire:payment:recover"], "acquire", client_id, merchant_id),
    ]
    sql(container, "loadup_authserver", "oauth-clients.sql", client_seeds=json.dumps(rows))


def apply_business_seeds(container, config):
    for app in ("merchantcenter", "productcenter", "limitcenter", "payment"):
        sql(container, f"loadup_{app}", f"{app}.sql")
    seed_merchant_clients(container, config, SANDBOX_CLIENT, SANDBOX_MERCHANT)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config-dir", type=Path, default=PAY_ROOT / "deploy/local-config/dev-orbstack")
    parser.add_argument("--postgres-container", default="postgres")
    parser.add_argument("--bootstrap-only", action="store_true")
    args = parser.parse_args()
    bootstrap(args.postgres_container, args.config_dir)
    if not args.bootstrap_only:
        apply_business_seeds(args.postgres_container, args.config_dir)


if __name__ == "__main__":
    main()
