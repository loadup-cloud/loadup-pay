#!/usr/bin/env python3
"""Render and validate Pay ingress before an optional, explicitly targeted Helm upgrade."""

import argparse
import ipaddress
import json
import time
import subprocess
import sys

import yaml

from common import PAY_ROOT
from render import source_manifest
from render_deploy import APPS, GATEWAY_CALLERS, http_ingress_spec


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def validate(resources, applications):
    policies = {r["metadata"]["name"]: r["spec"] for r in applications if r["kind"] == "NetworkPolicy"}
    for app in APPS:
        require(policies.get(f"{app}-http-ingress") == http_ingress_spec(app), f"{app}: ingress drift")
    expected = {gateway: app for app, gateways in GATEWAY_CALLERS.items() for gateway in gateways}
    objects = {}
    for resource in resources:
        meta = resource["metadata"]
        name = meta["name"]
        kind = resource["kind"]
        if kind == "NetworkPolicy" and name == "pay-local-admin-proxy":
            require(meta["namespace"] == "envoy-gateway-system", "Invalid local Admin policy namespace")
        elif kind != "ReferenceGrant":
            require(meta.get("namespace") == "loadup-pay", f"{name}: unexpected namespace")
        group = objects.setdefault(kind, {})
        require(name not in group, f"{kind}/{name}: duplicate")
        group[name] = resource["data"] if kind == "ConfigMap" else resource["spec"]

    gateways = objects["Gateway"]
    require(set(gateways) == set(expected), "Gateway names differ from NetworkPolicy")
    require(set(objects["EnvoyProxy"]) == {f"{g}-proxy" for g in expected}, "Unexpected proxy set")
    for name, gateway in gateways.items():
        require(gateway["gatewayClassName"] == "loadup-envoy" and
                gateway["infrastructure"]["parametersRef"]["name"] == f"{name}-proxy", f"{name}: wrong proxy")
    admin = objects["SecurityPolicy"]["loadup-pay-admin"]
    require(admin["targetRefs"] == [{"group": "gateway.networking.k8s.io", "kind": "Gateway",
                                     "name": "loadup-pay-admin"}], "Invalid Admin policy target")
    auth = admin["authorization"]
    cidrs = auth["rules"][0]["principal"]["clientCIDRs"]
    require(auth["defaultAction"] == "Deny" and len(auth["rules"]) == 1 and cidrs and
            all(ipaddress.ip_network(c).prefixlen > 0 for c in cidrs), "Invalid Admin allowlist")

    seen = set()
    checkout = False
    for name, route in objects["HTTPRoute"].items():
        redirect = name == "loadup-pay-https-redirect"
        gateway = route["parentRefs"][0]["name"]
        section = "http" if redirect else "https"
        require(route["parentRefs"] == [{"name": gateway, "sectionName": section}], f"{name}: invalid binding")
        listeners = gateways[gateway]["listeners"]
        require(route["hostnames"] == [l["hostname"] for l in listeners if l["name"] == section],
                f"{name}: listener mismatch")
        if redirect:
            require(gateway == "loadup-pay-cashier" and route["rules"] == [{"filters": [
                {"type": "RequestRedirect", "requestRedirect": {"scheme": "https", "statusCode": 308}}
            ]}], "Invalid redirect")
            continue
        policy = objects["BackendTrafficPolicy"][name]
        require("retry" not in policy and policy["targetRefs"] == [
            {"group": "gateway.networking.k8s.io", "kind": "HTTPRoute", "name": name}
        ], f"{name}: invalid backend policy")
        for rule in route["rules"]:
            require(rule["backendRefs"] == [{"name": expected[gateway], "port": 8080}]
                    and "retry" not in rule and "filters" not in rule, f"{name}: invalid backend")
            for match in rule["matches"]:
                path = match["path"]
                value = path["value"]
                require(match.get("method") and not value.lstrip("^").startswith(("/api/internal", "/actuator")),
                        f"{name}: unsafe match")
                if path["type"] == "PathPrefix":
                    require(match["method"] == "GET" and value in ("/assets", "/auth", "/account", "/forms"),
                            f"{name}: unexpected path prefix")
                if value.startswith("/api/"):
                    require(path["type"] == "Exact", f"{name}: API prefix forbidden")
                if gateway in ("loadup-pay-cashier", "loadup-pay-admin"):
                    require(not value.lstrip("^").startswith("/api/acquire"), f"{name}: unexpected Acquire route")
                if gateway == "loadup-pay-callback":
                    require(match["method"] == "POST" and path["type"] == "RegularExpression" and
                            value in ("^/api/acquire/channel-callbacks/[^/]+$",
                                      "^/api/acquire/channel-callbacks/[^/]+/refund$"), "Invalid callback")
                if gateway == "loadup-pay-api":
                    require(match["method"] == "POST" and path["type"] == "Exact" and
                            value.startswith("/api/acquire/") and not value.startswith(
                                ("/api/acquire/channel-callbacks/", "/api/acquire/operations/")), "Invalid API")
                if name == "loadup-pay-cashier-pages" and gateway == "loadup-pay-cashier":
                    checkout |= match["method"] == "GET" and path == {"type": "Exact", "value": "/checkout"}
            seen.add(gateway)
    require(seen == set(expected) and checkout, "Missing gateway traffic or checkout route")


def wait_for_gateway(context, resources):
    """Helm readiness does not cover Gateway API attachment or Envoy policy acceptance."""
    kinds = {"Gateway", "HTTPRoute", "EnvoyProxy", "BackendTrafficPolicy", "ClientTrafficPolicy", "SecurityPolicy"}
    expected = {(r["kind"], r["metadata"]["name"]) for r in resources if r["kind"] in kinds}
    command = ["kubectl", "--context", context, "-n", "loadup-pay", "get",
               ",".join(sorted(kinds)).lower(), "-o", "json", "--request-timeout=10s"]
    deadline = time.monotonic() + 120
    while True:
        pending = expected.copy()
        for obj in json.loads(subprocess.check_output(command))["items"]:
            kind, meta = obj["kind"], obj["metadata"]
            key = kind, meta["name"]
            if key not in pending:
                continue
            status = obj.get("status", {})

            def ready(group, required):
                return required <= {c["type"] for c in group.get("conditions", [])
                                    if c["status"] == "True" and c.get("observedGeneration") == meta["generation"]}

            if kind == "Gateway":
                listeners = status.get("listeners", [])
                ok = (ready(status, {"Programmed", "Accepted"}) and
                      len(listeners) == len(obj["spec"]["listeners"]) and
                      all(ready(l, {"Programmed", "Accepted", "ResolvedRefs"}) for l in listeners))
            else:
                route = kind == "HTTPRoute"
                groups = status.get("parents" if route else "ancestors", [])
                required = {"Accepted", "ResolvedRefs"} if route else {"Accepted"}
                ok = groups and all(ready(group, required) for group in groups)
            if ok:
                pending.remove(key)
        if not pending:
            print(f"Ready: {len(expected)} gateway resources")
            return
        require(time.monotonic() < deadline, f"Gateway resources not ready: {sorted(pending)}")
        time.sleep(2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("values")
    parser.add_argument("--apply-context", help="Upgrade only the gateway release in this Kubernetes context")
    args = parser.parse_args()
    chart = ["loadup-pay-gateway", str(PAY_ROOT / "deploy/gateway"), "-n", "loadup-pay", "-f", args.values]
    output = subprocess.check_output(["helm", "template", *chart])
    resources = [r for r in yaml.safe_load_all(output) if r]
    validate(resources, source_manifest())
    if not args.apply_context:
        sys.stdout.buffer.write(output)
        return
    context = args.apply_context
    if any(r["metadata"]["name"] == "pay-local-sni" for r in resources):
        require(context == "orbstack", "Local SNI requires orbstack")
    subprocess.run(["kubectl", "--context", context, "wait", "--for=condition=Accepted",
                    "gatewayclass/loadup-envoy", "--timeout=60s"], check=True)
    subprocess.run(["kubectl", "--context", context, "apply", "--server-side", "--dry-run=server", "--field-manager=helm", "-f", "-"],
                   input=output, check=True)
    subprocess.run(["helm", "--kube-context", context, "upgrade", "--install", *chart,
                    "--reset-values", "--wait", "--timeout", "5m"], check=True)
    wait_for_gateway(context, resources)


if __name__ == "__main__":
    main()
