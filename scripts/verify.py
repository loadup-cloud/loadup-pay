#!/usr/bin/env python3
"""Wait for selected deployments and their HTTP service endpoints."""

from __future__ import annotations

import json
import sys
import time

import common
from render_deploy import replica_count, validate_service_spec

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


def service_uid(app: str) -> str:
    """Read the live Service and return the allocated UID that owns its EndpointSlices."""
    data = _kubectl_get_json("service", app)
    metadata = data.get("metadata")
    if not isinstance(metadata, dict):
        common.fail(f"Service {app} is missing metadata.")
    if metadata.get("name") != app:
        common.fail(f"Service metadata.name must be {app}.")
    if metadata.get("namespace") != common.NAMESPACE:
        common.fail(f"Service {app} must live in namespace {common.NAMESPACE}.")
    if metadata.get("deletionTimestamp"):
        common.fail(f"Service {app} is being deleted.")
    uid = metadata.get("uid")
    if not isinstance(uid, str) or not uid.strip():
        common.fail(f"Service {app} has no allocated UID.")
    spec = data.get("spec")
    validate_service_spec(app, spec)
    cluster_ip = spec.get("clusterIP")
    if not isinstance(cluster_ip, str) or not cluster_ip.strip() or cluster_ip.strip() == "None":
        common.fail(f"Service {app} has no allocated ClusterIP.")
    return uid.strip()


def owned_by_service(slice_, app: str, uid: str) -> bool:
    metadata = slice_.get("metadata") or {}
    if metadata.get("deletionTimestamp"):
        return False
    owners = metadata.get("ownerReferences")
    if not isinstance(owners, list):
        return False
    return any(
        isinstance(owner, dict)
        and owner.get("apiVersion") == "v1"
        and owner.get("kind") == "Service"
        and owner.get("name") == app
        and owner.get("uid") == uid
        and owner.get("controller") is True
        for owner in owners
    )


def ready_pod_uids(app: str, uid: str) -> set[str]:
    data = _kubectl_get_json(
        "endpointslices",
        "-l",
        f"kubernetes.io/service-name={app}",
    )
    uids = set()
    for slice_ in data.get("items") or []:
        if not owned_by_service(slice_, app, uid):
            continue
        if not has_http_port(slice_.get("ports") or []):
            continue
        for endpoint in slice_.get("endpoints") or []:
            conditions = endpoint.get("conditions") or {}
            target = endpoint.get("targetRef") or {}
            pod_uid = target.get("uid")
            addresses = endpoint.get("addresses") or []
            if (
                isinstance(pod_uid, str)
                and pod_uid.strip()
                and any(isinstance(address, str) and address.strip() for address in addresses)
                and conditions.get("ready") is True
                and not conditions.get("terminating")
                and target.get("kind") == "Pod"
                and target.get("namespace") == common.NAMESPACE
            ):
                uids.add(pod_uid)
    return uids


def fail_unready(app: str, expected: int, pods: set[str], stable: bool) -> None:
    if len(pods) < expected:
        common.fail(f"Only {len(pods)} ready pods for {app}, need {expected} after 30s.")
    if not stable:
        common.fail(f"Service {app} was recreated while waiting for ready endpoints after 30s.")
    common.fail(f"Service {app} endpoints were not confirmed within the 30s window.")


def wait_for_endpoint(app: str, expected: int) -> None:
    deadline = time.monotonic() + 30
    pods: set[str] = set()
    stable = False
    while True:
        if time.monotonic() >= deadline:
            fail_unready(app, expected, pods, stable)
        uid = service_uid(app)
        pods = ready_pod_uids(app, uid)
        stable = service_uid(app) == uid
        now = time.monotonic()
        if now >= deadline:
            fail_unready(app, expected, pods, stable)
        if len(pods) >= expected and stable:
            return
        time.sleep(min(2, deadline - now))


def main(argv=None):
    args = list(sys.argv[1:] if argv is None else argv)
    if args and args[0] in {"--help", "-h"}:
        print("Usage: scripts/verify.py [all|application]")
        print("Checks rollout status, live Service routing and ready HTTP EndpointSlice addresses.")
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
