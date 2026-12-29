"""Offline checks for environment validation and Cashier storage isolation."""
import base64
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import manage_config


COMMON = """\
TZ=Asia/Shanghai
LOADUP_SECURITY_RESOURCE_SERVER_ENABLED=true
JWT_ISSUER_URI=http://oauth2-server.loadup-pay.svc.cluster.local:8080
JWT_JWK_SET_URI=http://oauth2-server.loadup-pay.svc.cluster.local:8080/oauth2/jwks
SERVICE_AUTH_TOKEN_URI=http://oauth2-server:8080/oauth2/token
SERVICE_AUTH_ALLOW_INSECURE_HTTP=true
SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=5
SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=1
SPRING_FLYWAY_ENABLED=false
SPRING_DATA_REDIS_HOST=redis
"""

CASHIER_CONFIG = """\
DEPLOYMENT_CODE=local
CASHIER_PUBLIC_ORIGIN=https://cashier.k8s.orb.local
STATIC_QR_PRODUCT_ID=alipay-sandbox
"""

CASHIER_SECRET = """\
SERVICE_AUTH_CLIENT_SECRET=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
CASHIER_STATIC_CLIENT_SECRET=static-secret
"""


class ManageConfigTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.environment = Path(self.temporary.name) / "dev"
        self.environment.mkdir()
        self.write("common.env", COMMON)
        self.write("cashier/config.env", CASHIER_CONFIG)
        self.write("cashier/secret.env", CASHIER_SECRET)

    def tearDown(self):
        self.temporary.cleanup()

    def write(self, relative, content):
        path = self.environment / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def cashier(self):
        with patch.dict(os.environ, APP_ENV="dev", clear=True):
            return manage_config.local_resources("cashier", self.environment / "cashier")

    def secret_values(self, encoded):
        return {key: base64.b64decode(value).decode("utf-8") for key, value in encoded.items()}

    def test_cashier_strips_inherited_storage_keys(self):
        config, secret = self.cashier()
        for key in (
            "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE",
            "SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE",
            "SPRING_FLYWAY_ENABLED",
            "SPRING_DATA_REDIS_HOST",
        ):
            self.assertNotIn(key, config)
        self.assertEqual("local", config["DEPLOYMENT_CODE"])
        self.assertEqual(
            "http://oauth2-server.loadup-pay.svc.cluster.local:8080",
            config["JWT_ISSUER_URI"],
        )
        self.assertEqual("static-secret", self.secret_values(secret)["CASHIER_STATIC_CLIENT_SECRET"])

    def test_cashier_rejects_own_storage_keys_config_and_secret(self):
        self.write(
            "cashier/config.env",
            CASHIER_CONFIG + "DEPLOYMENT_DATABASE_SCHEMA=loadup_cashier\n",
        )
        with self.assertRaisesRegex(ValueError, "database, Flyway or Redis"):
            self.cashier()
        self.write("cashier/config.env", CASHIER_CONFIG)
        self.write(
            "cashier/secret.env",
            CASHIER_SECRET + "SPRING_DATASOURCE_PASSWORD=hidden\n",
        )
        with self.assertRaisesRegex(ValueError, "database, Flyway or Redis"):
            self.cashier()

    def test_cashier_requires_deployment_origin_and_product(self):
        for key, value, message in (
            ("DEPLOYMENT_CODE", "", "DEPLOYMENT_CODE"),
            ("DEPLOYMENT_CODE", "Local", "DEPLOYMENT_CODE"),
            ("CASHIER_PUBLIC_ORIGIN", "", "CASHIER_PUBLIC_ORIGIN"),
            ("CASHIER_PUBLIC_ORIGIN", "http://cashier.k8s.orb.local", "CASHIER_PUBLIC_ORIGIN"),
            ("CASHIER_PUBLIC_ORIGIN", "https://cashier.k8s.orb.local/collect", "CASHIER_PUBLIC_ORIGIN"),
            ("CASHIER_PUBLIC_ORIGIN", "https://user:pass@cashier.k8s.orb.local", "CASHIER_PUBLIC_ORIGIN"),
            ("CASHIER_PUBLIC_ORIGIN", "https://cashier.k8s.orb.local:70000", "CASHIER_PUBLIC_ORIGIN"),
            ("CASHIER_PUBLIC_ORIGIN", "https://example.com", "CASHIER_PUBLIC_ORIGIN"),
            ("STATIC_QR_PRODUCT_ID", "", "STATIC_QR_PRODUCT_ID"),
            ("STATIC_QR_PRODUCT_ID", "-bad", "STATIC_QR_PRODUCT_ID"),
            ("STATIC_QR_PRODUCT_ID", "a" * 65, "STATIC_QR_PRODUCT_ID"),
            ("STATIC_QR_PRODUCT_ID", "bad/id", "STATIC_QR_PRODUCT_ID"),
        ):
            lines = [
                line
                for line in CASHIER_CONFIG.splitlines()
                if not line.startswith(key + "=")
            ]
            lines.append(key + "=" + value)
            self.write("cashier/config.env", "\n".join(lines) + "\n")
            with self.subTest(key=key, value=value), self.assertRaisesRegex(ValueError, message):
                self.cashier()

    def test_cashier_accepts_origin_with_explicit_port(self):
        self.write(
            "cashier/config.env",
            CASHIER_CONFIG.replace(
                "https://cashier.k8s.orb.local",
                "https://cashier.k8s.orb.local:8443",
            ),
        )
        config, _ = self.cashier()
        self.assertEqual("https://cashier.k8s.orb.local:8443", config["CASHIER_PUBLIC_ORIGIN"])

    def test_cashier_requires_jwt_issuer_and_jwks(self):
        self.write("common.env", COMMON.replace("JWT_ISSUER_URI=", "BLANK_JWT_ISSUER_URI="))
        with self.assertRaisesRegex(ValueError, "JWT_ISSUER_URI"):
            self.cashier()
        self.write("common.env", COMMON.replace("JWT_JWK_SET_URI=", "BLANK_JWT_JWK_SET_URI="))
        with self.assertRaisesRegex(ValueError, "JWKS"):
            self.cashier()
        self.write("common.env", COMMON + "JWT_PUBLIC_KEY_LOCATION=file:/legacy\n")
        with self.assertRaisesRegex(ValueError, "JWKS"):
            self.cashier()

    def test_cashier_requires_service_and_static_secrets(self):
        for key in ("SERVICE_AUTH_CLIENT_SECRET", "CASHIER_STATIC_CLIENT_SECRET"):
            lines = [
                line
                for line in CASHIER_SECRET.splitlines()
                if not line.startswith(key + "=")
            ]
            self.write("cashier/secret.env", "\n".join(lines) + "\n")
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, key):
                self.cashier()
            self.write("cashier/secret.env", CASHIER_SECRET)
        self.write(
            "cashier/secret.env",
            CASHIER_SECRET.replace("a" * 43, "short"),
        )
        with self.assertRaisesRegex(ValueError, "SERVICE_AUTH_CLIENT_SECRET"):
            self.cashier()

    def test_cashier_wechat_pair_is_optional_but_atomic(self):
        config_without, _ = self.cashier()
        self.assertNotIn("CASHIER_WECHAT_OAUTH_APP_ID", config_without)

        self.write("cashier/config.env", CASHIER_CONFIG + "CASHIER_WECHAT_OAUTH_APP_ID=wx-app\n")
        with self.assertRaisesRegex(ValueError, "together"):
            self.cashier()

        self.write("cashier/secret.env", CASHIER_SECRET + "CASHIER_WECHAT_OAUTH_SECRET=wx-secret\n")
        config, secret = self.cashier()
        self.assertEqual("wx-app", config["CASHIER_WECHAT_OAUTH_APP_ID"])
        self.assertEqual("wx-secret", self.secret_values(secret)["CASHIER_WECHAT_OAUTH_SECRET"])

        self.write(
            "cashier/config.env",
            CASHIER_CONFIG + "CASHIER_WECHAT_OAUTH_APP_ID=bad/id\n",
        )
        with self.assertRaisesRegex(ValueError, "CASHIER_WECHAT_OAUTH_APP_ID"):
            self.cashier()

        self.write("cashier/config.env", CASHIER_CONFIG + "CASHIER_WECHAT_OAUTH_SECRET=leak\n")
        with self.assertRaisesRegex(ValueError, "belong in secret.env"):
            self.cashier()

    def test_other_applications_keep_database_configuration(self):
        self.write(
            "merchantcenter/config.env",
            "MERCHANTCENTER_JDBC_URL=jdbc:postgresql://db/loadup_merchantcenter\n"
            "MERCHANTCENTER_JDBC_USERNAME=runtime\n"
            "DEPLOYMENT_CODE=local\n"
            "DEPLOYMENT_DATABASE_SCHEMA=loadup_merchantcenter\n",
        )
        self.write("merchantcenter/secret.env", "MERCHANTCENTER_JDBC_PASSWORD=hidden\n")
        with patch.dict(os.environ, APP_ENV="dev", clear=True):
            config, secret = manage_config.local_resources(
                "merchantcenter", self.environment / "merchantcenter"
            )
        self.assertEqual("5", config["SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE"])
        self.assertEqual("false", config["SPRING_FLYWAY_ENABLED"])
        self.assertEqual("loadup_merchantcenter", config["DEPLOYMENT_DATABASE_SCHEMA"])
        self.assertEqual("hidden", self.secret_values(secret)["MERCHANTCENTER_JDBC_PASSWORD"])

    def test_cashier_product_must_match_static_product_apps(self):
        self.write(
            "acquire/config.env",
            "ACQUIRE_JDBC_URL=jdbc:postgresql://db/loadup_acquire\n"
            "ACQUIRE_JDBC_USERNAME=runtime\n"
            "DEPLOYMENT_CODE=local\n"
            "DEPLOYMENT_DATABASE_SCHEMA=loadup_acquire\n"
            "ACQUIRE_CHECKOUT_PAGE_URL=https://cashier.k8s.orb.local/checkout\n"
            "STATIC_QR_PRODUCT_ID=other-product\n",
        )
        self.write(
            "acquire/secret.env",
            "ACQUIRE_JDBC_PASSWORD=hidden\n"
            "SERVICE_AUTH_CLIENT_SECRET=" + "b" * 43 + "\n"
            "ACQUIRE_CHECKOUT_SECRET=" + "c" * 32 + "\n",
        )
        self.write(
            "productcenter/config.env",
            "PRODUCTCENTER_JDBC_URL=jdbc:postgresql://db/loadup_productcenter\n"
            "PRODUCTCENTER_JDBC_USERNAME=runtime\n"
            "DEPLOYMENT_CODE=local\n"
            "DEPLOYMENT_DATABASE_SCHEMA=loadup_productcenter\n"
            "STATIC_QR_PRODUCT_ID=alipay-sandbox\n",
        )
        self.write(
            "productcenter/secret.env",
            "PRODUCTCENTER_JDBC_PASSWORD=hidden\n"
            "SERVICE_AUTH_CLIENT_SECRET=" + "d" * 43 + "\n",
        )
        with patch.dict(os.environ, APP_ENV="dev", clear=True), self.assertRaisesRegex(
            ValueError, "same STATIC_QR_PRODUCT_ID"
        ):
            manage_config.resolve_versions(
                ["cashier", "acquire", "productcenter"], self.environment
            )


if __name__ == "__main__":
    unittest.main()
