#!/usr/bin/env python3
"""Wait for selected deployments and their HTTP service endpoints."""

from __future__ import annotations

import json
import sys
import time

import common
from render_deploy import replica_count


def wait_for_endpoint(app: str) -> None:
    deadline = time.monotonic() + 30
    while True:
        data = json.loads(
            common.run(
                [
                    "kubectl",
                    "--context",
                    common.kube_context(),
                    "-n",
                    common.NAMESPACE,
                    "--request-timeout=10s",
                    "get",
                    "endpointslices",
                    "-l",
                    f"kubernetes.io/service-name={app}",
                    "-o",
                    "json",
                ],
                capture=True,
            ).stdout
        )
        pods = {
            endpoint["targetRef"]["uid"]
            for slice_ in data["items"]
            for endpoint in slice_.get("endpoints", [])
            if endpoint.get("conditions", {}).get("ready") and endpoint.get("addresses")
            and endpoint.get("targetRef", {}).get("uid")
            and not endpoint["conditions"].get("terminating")
        }
        if len(pods) >= replica_count(app):
            return
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            common.fail(f"Only {len(pods)} ready pods for {app}, need {replica_count(app)}.")
        time.sleep(min(2, remaining))


def main(argv=None):
    args = list(sys.argv[1:] if argv is None else argv)
    if args and args[0] in {"--help", "-h"}:
        print("Usage: scripts/verify.py [all|application]")
        print("Checks selected Deployment rollout status and ready HTTP EndpointSlice addresses.")
        return
    if len(args) > 1:
        common.fail("Expected one application name or all.")
    scope = args[0] if args else "all"
    apps = common.select_apps(scope)
    common.require_command("kubectl")
    for app in apps:
        common.run(
            [
                "kubectl",
                "--context",
                common.kube_context(),
                "-n",
                common.NAMESPACE,
                "rollout",
                "status",
                f"deployment/{app}",
                "--timeout=660s",
            ]
        )
        wait_for_endpoint(app)
    print(f"PASS: {' '.join(apps)} are ready and their Services have ready endpoints.")


if __name__ == "__main__":
    main()
