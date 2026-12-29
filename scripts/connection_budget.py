"""Check per-instance PostgreSQL budgets before rolling out Pay. Reads no credentials."""
import argparse
import json
import os
from pathlib import Path

import render
from common import DATABASE_APPS as PAY_APPS
from render_deploy import replica_count, rolling_surge


def positive(value, label, minimum=1):
    if type(value) is not int or value < minimum:
        raise ValueError(f"{label} must be an integer >= {minimum}")
    return value


def require_environment():
    environment = os.environ.get("APP_ENV")
    if environment not in {"dev", "test", "prod"}:
        raise ValueError("APP_ENV must be explicitly dev, test or prod")
    return environment


def deployment_surges():
    surges = {}
    for resource in render.source_manifest():
        if resource.get("kind") != "Deployment":
            continue
        name = resource["metadata"]["name"]
        if name == "cashier":
            continue
        if name in surges:
            raise SystemExit(f"Duplicate Deployment for application: {name}")
        surges[name] = rolling_surge(resource)
    missing = sorted(set(PAY_APPS) - set(surges))
    if missing:
        raise SystemExit(f"Missing Deployment for applications: {missing}")
    unexpected = sorted(set(surges) - set(PAY_APPS))
    if unexpected:
        raise SystemExit(f"Unexpected Deployment for applications: {unexpected}")
    return surges


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON key")
        result[key] = value
    return result


def load_config(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_object)
    except OSError as error:
        raise SystemExit(f"Cannot read connection budget configuration: {error}") from None
    except ValueError as error:
        raise SystemExit(f"Invalid connection budget configuration: {error}") from None


def calculate(config):
    require_environment()
    surges = deployment_surges()
    if not isinstance(config, dict):
        raise ValueError("Configuration must be a JSON object")
    assigned = set()
    result = {}
    for instance, db in config.items():
        if not isinstance(db, dict):
            raise ValueError("Each instance must be a JSON object")
        limit = positive(db.get("maxConnections"), "maxConnections")
        reserve = positive(db.get("reserved"), "reserved")
        applications = db.get("applications")
        if not isinstance(applications, dict):
            raise ValueError("applications must be a JSON object")
        demand = 0
        for app, settings in applications.items():
            if app not in PAY_APPS or app in assigned:
                raise ValueError("Unknown or duplicate application")
            if not isinstance(settings, dict):
                raise ValueError(f"{app}.settings must be a JSON object")
            assigned.add(app)
            pool = positive(settings.get("pool"), f"{app}.pool")
            replicas = positive(settings.get("maxReplicas", replica_count(app)), f"{app}.maxReplicas")
            if replicas < replica_count(app):
                raise ValueError(f"Replica limit below rendered count for {app}")
            # The manifest declares an absolute surge; budget the overlap it actually renders.
            demand += (replicas + surges[app]) * pool
        result[instance] = {"peak": demand, "reserved": reserve, "remaining": limit - reserve - demand}
    if assigned != set(PAY_APPS):
        raise ValueError(f"Unassigned applications: {sorted(set(PAY_APPS) - assigned)}")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path)
    args = parser.parse_args()
    try:
        summary = calculate(load_config(args.config))
    except ValueError as error:
        raise SystemExit(str(error)) from None
    print(json.dumps(summary, indent=2))
    if any(row["remaining"] < 0 for row in summary.values()):
        raise SystemExit("PostgreSQL connection budget exceeded")
