"""Check per-instance PostgreSQL budgets before rolling out Pay. Reads no credentials."""
import argparse
import json
from pathlib import Path

from common import PAY_APPS
from render_deploy import replica_count


def positive(value, label, minimum=1):
    if type(value) is not int or value < minimum:
        raise ValueError(f"{label} must be an integer >= {minimum}")
    return value


def calculate(config):
    assigned = set()
    result = {}
    for instance, db in config.items():
        limit = positive(db["maxConnections"], "maxConnections")
        reserve = positive(db["reserved"], "reserved")
        demand = 0
        for app, settings in db["applications"].items():
            if app not in PAY_APPS or app in assigned:
                raise ValueError(f"Unknown or duplicate application: {app}")
            assigned.add(app)
            pool = positive(settings["pool"], f"{app}.pool")
            replicas = positive(settings.get("maxReplicas", replica_count(app)), f"{app}.maxReplicas")
            if replicas < replica_count(app):
                raise ValueError(f"Replica limit below rendered count for {app}")
            # pay.yml uses an absolute maxSurge of 1. Budget for overlapping rollouts as well.
            demand += (replicas + 1) * pool
        result[instance] = {"peak": demand, "reserved": reserve, "remaining": limit - reserve - demand}
    if assigned != set(PAY_APPS):
        raise ValueError(f"Unassigned applications: {sorted(set(PAY_APPS) - assigned)}")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path)
    args = parser.parse_args()
    summary = calculate(json.loads(args.config.read_text()))
    print(json.dumps(summary, indent=2))
    if any(row["remaining"] < 0 for row in summary.values()):
        raise SystemExit("PostgreSQL connection budget exceeded")
