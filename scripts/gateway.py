#!/usr/bin/env python3
"""Render and validate Pay ingress before an optional, explicitly targeted Helm upgrade."""

import argparse
import ipaddress
import json
import subprocess
import sys
import time
from pathlib import Path

import yaml

from common import PAY_ROOT
from render import source_manifest
from render_deploy import APPS, GATEWAY_CALLERS, http_ingress_spec


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def validate_edge(objects, names):
    edge = objects["Gateway"]["loadup-edge"]
    require([(l["name"], l["protocol"], l["port"]) for l in edge["listeners"]] ==
            [("tls", "TLS", 443), ("redirect", "TCP", 80)] and
            edge["listeners"][0]["tls"] == {"mode": "Passthrough"}, "Invalid Edge listeners")
    service = objects["EnvoyProxy"]["loadup-edge-proxy"]["provider"]["kubernetes"]["envoyService"]
    require(all(listener["allowedRoutes"] == {"namespaces": {"from": "Same"},
                "kinds": [{"kind": listener["protocol"] + "Route"}]} for listener in edge["listeners"]),
            "Unexpected Edge route attachment")
    require(service["type"] == "LoadBalancer" and service["externalTrafficPolicy"] == "Local",
            "Edge must preserve source IP")
    require(objects["ClientTrafficPolicy"]["loadup-pay-admin-client"].get("proxyProtocol") ==
            {"optional": False}, "Admin must require PROXY protocol")
    require(objects["BackendTrafficPolicy"]["loadup-edge-admin"] == {
        "targetRefs": [{"group": "gateway.networking.k8s.io", "kind": "TLSRoute", "name": "loadup-edge-admin"}],
        "proxyProtocol": {"version": "V2"}}, "Admin requires PROXY v2 on its TLSRoute")

    def selector(name):
        return {"matchLabels": {"app.kubernetes.io/name": "envoy",
                                "gateway.envoyproxy.io/owning-gateway-namespace": "loadup-pay",
                                "gateway.envoyproxy.io/owning-gateway-name": name}}

    require(set(objects["NetworkPolicy"]) == {f"{name}-from-edge" for name in names},
            "Expected one Edge ingress policy per gateway")
    for name in names:
        service = objects["EnvoyProxy"][name + "-proxy"]["provider"]["kubernetes"]["envoyService"]
        require(service["name"] == name + "-local" and service["type"] == "ClusterIP", "Invalid Edge backend")
        ports = [10443, 10080] if name == "loadup-pay-cashier" else [10443]
        require(objects["NetworkPolicy"][name + "-from-edge"] == {
            "podSelector": selector(name), "policyTypes": ["Ingress"],
            "ingress": [{"from": [{"podSelector": selector("loadup-edge")}],
                         "ports": [{"protocol": "TCP", "port": port} for port in ports]}]},
            f"{name}: unexpected Edge ingress")

    for kind, section, port in (("TLSRoute", "tls", 443), ("TCPRoute", "redirect", 80)):
        targets = names if port == 443 else {"loadup-pay-cashier"}
        grant = objects["ReferenceGrant"]["loadup-edge-" + kind.lower()]
        require(grant["from"] == [{"group": "gateway.networking.k8s.io", "kind": kind, "namespace": "loadup-pay"}]
                and grant["to"] == [{"group": "", "kind": "Service", "name": n + "-local"} for n in sorted(targets)],
                f"{kind}: invalid ReferenceGrant")
        require(len(objects[kind]) == len(targets), f"{kind}: unexpected route count")
        for name in targets:
            suffix = name.removeprefix("loadup-pay-") if port == 443 else "redirect"
            expected = {"parentRefs": [{"name": "loadup-edge", "sectionName": section}],
                        "rules": [{"backendRefs": [{"name": name + "-local", "port": port,
                                                    "namespace": "envoy-gateway-system"}]}]}
            if port == 443:
                expected["hostnames"] = [l["hostname"] for l in objects["Gateway"][name]["listeners"]
                                         if l["name"] == "https"]
            require(objects[kind].get("loadup-edge-" + suffix) == expected, f"{name}: invalid {kind}")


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
        if kind == "NetworkPolicy" or (kind == "ReferenceGrant" and name.startswith("loadup-edge-")):
            require(meta["namespace"] == "envoy-gateway-system", f"{name}: wrong proxy namespace")
        elif kind != "ReferenceGrant":
            require(meta.get("namespace") == "loadup-pay", f"{name}: unexpected namespace")
        group = objects.setdefault(kind, {})
        require(name not in group, f"{kind}/{name}: duplicate")
        group[name] = resource.get("spec", {})

    gateways = objects["Gateway"]
    require(not {"ConfigMap", "Deployment", "Service"} & objects.keys(), "Only controller-managed proxies allowed")
    names = set(expected)
    if "loadup-edge" in gateways:
        validate_edge(objects, names)
        names.add("loadup-edge")
    else:
        require(not objects.get("NetworkPolicy") and not objects.get("TLSRoute") and
                "proxyProtocol" not in objects["ClientTrafficPolicy"]["loadup-pay-admin-client"],
                "Incomplete Edge configuration")
    require(set(gateways) == names, "Gateway names differ from NetworkPolicy")
    require(set(objects["EnvoyProxy"]) == {f"{g}-proxy" for g in names}, "Unexpected proxy set")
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
    kinds.update(r["kind"] for r in resources if r["kind"] in ("TLSRoute", "TCPRoute"))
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
                route = kind in ("HTTPRoute", "TLSRoute", "TCPRoute")
                groups = status.get("parents" if route else "ancestors", [])
                required = {"Accepted", "ResolvedRefs"} if route else {"Accepted"}
                ok = groups and all(ready(group, required) for group in groups)
            if ok and key == ("Gateway", "loadup-edge"):
                ok = {l["name"]: l.get("attachedRoutes") for l in listeners} == {"tls": 4, "redirect": 1}
            if ok:
                pending.remove(key)
        if not pending:
            print(f"Ready: {len(expected)} gateway resources")
            return
        require(time.monotonic() < deadline, f"Gateway resources not ready: {sorted(pending)}")
        time.sleep(2)


def render_charts(values):
    charts = [("loadup-pay-gateway", "gateway")]
    if yaml.safe_load(Path(values).read_text()).get("orbStackEdge"):
        charts.append(("loadup-edge", "platform/edge"))
    resources = []
    releases = []
    for name, directory in charts:
        args = [name, str(PAY_ROOT / "deploy" / directory), "-n", "loadup-pay", "-f", str(values)]
        output = subprocess.check_output(["helm", "template", *args])
        resources.extend(r for r in yaml.safe_load_all(output) if r)
        releases.append((args, output))
    return releases, resources


def check_local_routes():
    # ServiceLB may still be converging when Gateway reports Programmed.
    for host, path, status in (("admin", "/trades", "200"), ("cashier", "/checkout", "200"),
                               ("api", "/api/acquire/orders/detail", "400"),
                               ("callback", "/api/acquire/channel-callbacks/invalid-check", "400")):
        method = "GET" if status == "200" else "POST"
        for attempt in range(12):
            response = subprocess.run(["curl", "--noproxy", "*", "-sS", "--max-time", "4", "-o", "/dev/null",
                                       "-w", "%{http_code}", "-X", method, f"https://{host}.k8s.orb.local{path}"],
                                      capture_output=True, text=True)
            if response.returncode == 0 and response.stdout == status:
                print(f"{host}: HTTP {status}")
                break
            if attempt < 11:
                time.sleep(2)
        else:
            raise SystemExit(f"{host}: expected HTTP {status}, got {response.stdout} {response.stderr}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("values")
    parser.add_argument("--apply-context", help="Upgrade Pay gateways and the optional OrbStack Edge release")
    args = parser.parse_args()
    releases, resources = render_charts(args.values)
    validate(resources, source_manifest())
    if not args.apply_context:
        for _, output in releases:
            sys.stdout.buffer.write(output)
        return
    context = args.apply_context
    local = any(r["kind"] == "TLSRoute" for r in resources)
    require(not local or context == "orbstack", "OrbStack Edge requires orbstack")
    kubectl = ["kubectl", "--context", context]
    subprocess.run([*kubectl, "wait", "--for=condition=Accepted", "gatewayclass/loadup-envoy",
                    "--timeout=60s"], check=True)
    for _, output in releases:
        subprocess.run([*kubectl, "apply", "--server-side", "--dry-run=server", "--field-manager=helm", "-f", "-"],
                       input=output, check=True)
    for chart, _ in releases:
        subprocess.run(["helm", "--kube-context", context, "upgrade", "--install", *chart,
                        "--reset-values", "--wait", "--timeout", "5m"], check=True)
    wait_for_gateway(context, resources)
    if local:
        check_local_routes()


if __name__ == "__main__":
    main()
