#!/usr/bin/env python3
"""Wait for selected deployments and their HTTP service endpoints."""

from __future__ import annotations

import json
import sys
import time

import common
from render_deploy import replica_count

HTTP_PORT = 8080


def has_http_port(ports) -> bool:
    return any(
        port.get("name") == "http"
        and port.get("port") == HTTP_PORT
        and port.get("protocol", "TCP") == "TCP"
        for port in ports
    )


def _kubectl_get_json(*resource_args: str) -> dict:
    return json.loads(
        common.run(
            [
                "kubectl",
                "--context",
                common.kube_context(),
                "-n",
                common.NAMESPACE,
                "--request-timeout=10s",
                "get",
                *resource_args,
                "-o",
                "json",
            ],
            capture=True,
        ).stdout
    )


def deployment_replicas(app: str) -> int:
    data = _kubectl_get_json("deployment", app)
    replicas = data.get("spec", {}).get("replicas")
    if type(replicas) is not int:
        common.fail(f"Deployment {app} must declare an integer spec.replicas.")
    baseline = replica_count(app)
    if replicas < baseline:
        common.fail(
            f"Deployment {app} runs {replicas} replicas, below the {baseline} replica baseline."
        )
    return replicas


def ready_pod_uids(app: str) -> set[str]:
    data = _kubectl_get_json(
        "endpointslices",
        "-l",
        f"kubernetes.io/service-name={app}",
    )
    uids = set()
    for slice_ in data.get("items") or []:
        if not has_http_port(slice_.get("ports") or []):
            continue
        for endpoint in slice_.get("endpoints") or []:
            conditions = endpoint.get("conditions") or {}
            target = endpoint.get("targetRef") or {}
            uid = target.get("uid")
            addresses = endpoint.get("addresses") or []
            if (
                isinstance(uid, str)
                and uid.strip()
                and any(isinstance(address, str) and address.strip() for address in addresses)
                and conditions.get("ready") is True
                and not conditions.get("terminating")
                and target.get("kind") == "Pod"
                and target.get("namespace") == common.NAMESPACE
            ):
                uids.add(uid)
    return uids


def wait_for_endpoint(app: str, expected: int) -> None:
    deadline = time.monotonic() + 30
    while True:
        pods = ready_pod_uids(app)
        if len(pods) >= expected:
            return
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            common.fail(f"Only {len(pods)} ready pods for {app}, need {expected}.")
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
    common.select_environment()
    common.require_environment_context()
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
        wait_for_endpoint(app, deployment_replicas(app))
    print(f"PASS: {' '.join(apps)} are ready and their Services have ready endpoints.")


if __name__ == "__main__":
    main()
