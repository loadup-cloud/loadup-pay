"""Statically check Pay inter-service HTTP timeouts and connection pools."""
import argparse
import re
import sys
from pathlib import Path

import yaml

APPS = ("acquire", "productcenter", "payment", "cashier")
PROFILES = (
    ("payment", "application-payment-alipay.yml"),
    ("payment", "application-payment-wechat.yml"),
)
EDGES = (
    ("cashier", "acquire"),
    ("cashier", "productcenter"),
    ("cashier", "merchantcenter"),
    ("cashier", "oauth2-server"),
    ("acquire", "productcenter"),
    ("acquire", "payment"),
    ("acquire", "realtime"),
    ("acquire", "limitcenter"),
    ("productcenter", "merchantcenter"),
    ("productcenter", "limitcenter"),
    ("payment", "limitcenter"),
    ("payment", "acquire"),
    ("payment", "realtime"),
)
EXTRA_CLIENTS = (
    ("cashier", "wechat-oauth"),
    ("acquire", "payment-callback"),
    ("payment", "alipay"),
    ("payment", "wechat"),
    ("payment", "wechat-v2"),
    ("payment", "wechat-bill-download"),
    ("payment", "wechat-bill-download-backup"),
)
CLIENTS = EDGES + EXTRA_CLIENTS
HTTP_METRICS = ("loadup.http.calls", "loadup.http.pool.acquire")
DURATION_FIELDS = ("acquire-timeout", "connect-timeout", "read-timeout")
DURATION = re.compile(r"([1-9][0-9]*)(ms|s)")
MAX_TIMEOUT_MS = 86_400_000
MAX_POOL = 2_147_483_647


class BudgetError(ValueError):
    pass


def config_path(root, app):
    return profile_path(root, app, "application.yml")


def profile_path(root, app, profile):
    module = f"loadup-pay-{app}"
    return root / module / f"{module}-bootstrap" / "src" / "main" / "resources" / profile


def read_clients(path, app):
    try:
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
    except (OSError, yaml.YAMLError):
        raise BudgetError(f"{app}.loadup.http.clients: cannot be read") from None
    return clients(document, app)


def clients(document, app):
    node = document
    for key in ("loadup", "http", "clients"):
        if not isinstance(node, dict) or key not in node:
            raise BudgetError(f"{app}.loadup.http.clients: not configured")
        node = node[key]
    if not isinstance(node, dict):
        raise BudgetError(f"{app}.loadup.http.clients: not configured")
    return node


def load(root):
    loaded = {app: read_clients(config_path(root, app), app) for app in APPS}
    for app, profile in PROFILES:
        for provider, settings in read_clients(profile_path(root, app, profile), app).items():
            if provider in loaded[app]:
                raise BudgetError(f"{app}.loadup.http.clients.{provider}: duplicate client configuration")
            loaded[app][provider] = settings
    return loaded


def read_metrics(path, app):
    try:
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
    except (OSError, yaml.YAMLError):
        raise BudgetError(f"{app}.management.metrics.distribution: cannot be read") from None
    return distribution(document, app)


def distribution(document, app):
    node = document
    for key in ("management", "metrics", "distribution"):
        if not isinstance(node, dict) or key not in node:
            raise BudgetError(f"{app}.management.metrics.distribution: not configured")
        node = node[key]
    if not isinstance(node, dict):
        raise BudgetError(f"{app}.management.metrics.distribution: not configured")
    return node


def load_metrics(root):
    return {app: read_metrics(config_path(root, app), app) for app in APPS}


def buckets(value, app, metric):
    where = f"{app}.management.metrics.distribution.slo.{metric}"
    tokens = [token.strip() for token in value.split(",")] if isinstance(value, str) else []
    if not tokens or any(not token for token in tokens):
        raise BudgetError(f"{where}: expected comma-separated positive durations")
    previous = 0
    for token in tokens:
        match = DURATION.fullmatch(token)
        if match is None:
            raise BudgetError(f"{where}: expected positive durations ending in ms or s")
        number, unit = match.groups()
        milliseconds = int(number) * (1000 if unit == "s" else 1)
        if milliseconds > MAX_TIMEOUT_MS:
            raise BudgetError(f"{where}: expected durations at most {MAX_TIMEOUT_MS}ms")
        if milliseconds <= previous:
            raise BudgetError(f"{where}: durations must be strictly increasing")
        previous = milliseconds


def validate_metrics(loaded):
    for app in APPS:
        settings = loaded.get(app)
        if not isinstance(settings, dict):
            raise BudgetError(f"{app}.management.metrics.distribution: not configured")
        histogram = settings.get("percentiles-histogram")
        if not isinstance(histogram, dict):
            raise BudgetError(f"{app}.management.metrics.distribution.percentiles-histogram: not configured")
        slo = settings.get("slo")
        if not isinstance(slo, dict):
            raise BudgetError(f"{app}.management.metrics.distribution.slo: not configured")
        for metric in HTTP_METRICS:
            if histogram.get(metric) is not True:
                raise BudgetError(
                    f"{app}.management.metrics.distribution.percentiles-histogram.{metric}: must be true"
                )
            buckets(slo.get(metric), app, metric)


def client(loaded, consumer, provider):
    app = loaded.get(consumer)
    settings = app.get(provider) if isinstance(app, dict) else None
    if not isinstance(settings, dict):
        raise BudgetError(f"{consumer}.loadup.http.clients.{provider}: client is not configured")
    return settings


def duration(settings, consumer, provider, field):
    where = f"{consumer}.loadup.http.clients.{provider}.{field}"
    value = settings.get(field)
    match = DURATION.fullmatch(value) if isinstance(value, str) else None
    if match is None:
        raise BudgetError(f"{where}: expected a positive integer followed by ms or s")
    number, unit = match.groups()
    milliseconds = int(number) * (1000 if unit == "s" else 1)
    if milliseconds > MAX_TIMEOUT_MS:
        raise BudgetError(f"{where}: expected at most {MAX_TIMEOUT_MS}ms")
    return milliseconds


def positive(settings, consumer, provider, field, maximum):
    where = f"{consumer}.loadup.http.clients.{provider}.{field}"
    value = settings.get(field)
    if type(value) is not int or value <= 0 or value > maximum:
        raise BudgetError(f"{where}: expected an integer between 1 and {maximum}")
    return value


def validate(loaded):
    budgets = {}
    for consumer, provider in CLIENTS:
        settings = client(loaded, consumer, provider)
        budgets[consumer, provider] = {
            field: duration(settings, consumer, provider, field) for field in DURATION_FIELDS
        }
        pool = positive(settings, consumer, provider, "max-connections", MAX_POOL)
        route = positive(settings, consumer, provider, "max-connections-per-route", MAX_POOL)
        if route > pool:
            raise BudgetError(
                f"{consumer}.loadup.http.clients.{provider}.max-connections-per-route: "
                "must not exceed max-connections"
            )
    inner = sum(budgets["productcenter", "merchantcenter"].values())
    outer = budgets["acquire", "productcenter"]["read-timeout"]
    if inner >= outer:
        raise BudgetError(
            "acquire.loadup.http.clients.productcenter.read-timeout: "
            "must exceed the productcenter -> merchantcenter acquire, connect and read timeouts"
        )
    cashier_preview = budgets["cashier", "productcenter"]["read-timeout"]
    if inner >= cashier_preview:
        raise BudgetError(
            "cashier.loadup.http.clients.productcenter.read-timeout: "
            "must exceed the productcenter -> merchantcenter acquire, connect and read timeouts"
        )
    acquire_total = sum(budgets["acquire", "productcenter"].values())
    cashier_acquire = budgets["cashier", "acquire"]["read-timeout"]
    if acquire_total >= cashier_acquire:
        raise BudgetError(
            "cashier.loadup.http.clients.acquire.read-timeout: "
            "must exceed the acquire -> productcenter acquire, connect and read timeouts"
        )
    return outer - inner


def main(root=None):
    root = Path(root or Path(__file__).resolve().parent.parent).resolve()
    try:
        margin = validate(load(root))
        validate_metrics(load_metrics(root))
    except BudgetError as error:
        print(f"HTTP budget check failed: {error}", file=sys.stderr)
        return 1
    print(
        "HTTP budget check passed: acquire -> productcenter read timeout leaves "
        f"{margin}ms margin over productcenter -> merchantcenter."
    )
    return 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    sys.exit(main(parser.parse_args().root))
