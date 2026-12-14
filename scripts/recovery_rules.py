"""Emit a Helm overlay for the isolated recovery drill. Supply an internal test webhook."""
import argparse
from urllib.parse import urlsplit
from pathlib import Path
import yaml

parser = argparse.ArgumentParser()
parser.add_argument("receiver")
args = parser.parse_args()
target = urlsplit(args.receiver)
if (target.scheme not in {"http", "https"} or not (target.hostname or "").endswith(".svc.cluster.local")
        or target.username or target.password or target.query or target.fragment):
    parser.error("Use a cluster-local test receiver without credentials")
rules = yaml.safe_load((Path(__file__).resolve().parents[1] / "deploy/payment-recovery-alerts.yml").read_text())
print(yaml.safe_dump({
    "serverFiles": {"alerting_rules.yml": rules},
    "alertmanager": {"enabled": True, "config": {
        "route": {"receiver": "drill", "group_by": ["alertname", "cluster", "namespace", "job", "application", "kind"]},
        "receivers": [{"name": "drill", "webhook_configs": [{"url": args.receiver, "send_resolved": True}]}]
    }}
}))
