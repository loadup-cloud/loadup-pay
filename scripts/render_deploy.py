#!/usr/bin/env python3
"""Bind image/configuration versions without rewriting source manifests or reading secret values."""

from __future__ import annotations

import json
import re
import os

from common import PAY_APPS
from manage_config import KEY_STORE_FILES

APPS = set(PAY_APPS)
EGRESS_APPS = {"cashier"}
CASHIER_EGRESS_PEERS = ["acquire", "merchantcenter", "oauth2-server"]
GATEWAY_CALLERS = {
    "cashier": ["loadup-pay-cashier"],
    "admin": ["loadup-pay-admin"],
    "acquire": ["loadup-pay-callback", "loadup-pay-api"],
}
PUBLIC_HTTPS_EXCEPT = [
    "0.0.0.0/8",
    "10.0.0.0/8",
    "100.64.0.0/10",
    "127.0.0.0/8",
    "169.254.0.0/16",
    "172.16.0.0/12",
    "192.0.0.0/24",
    "192.168.0.0/16",
    "198.18.0.0/15",
    "224.0.0.0/4",
    "240.0.0.0/4",
]
CALLERS = {
    "cashier": [],
    "merchantcenter": ["cashier", "acquire", "admin", "oauth2-server"],
    "productcenter": ["merchantcenter", "admin"],
    "admin": ["notificationcenter"],
    "limitcenter": ["merchantcenter", "payment", "acquire"],
    "payment": ["acquire", "limitcenter", "admin"],
    "acquire": ["payment", "cashier"],
    "realtime": ["acquire", "payment", "admin"],
    "oauth2-server": [
        "cashier",
        "merchantcenter",
        "productcenter",
        "limitcenter",
        "payment",
        "acquire",
        "realtime",
        "notificationcenter",
        "admin",
    ],
    "notificationcenter": ["admin"],
}


def open_peers(app):
    peers = []
    if CALLERS[app]:
        peers.append(
            {
                "namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": "loadup-pay"}},
                "podSelector": {
                    "matchExpressions": [{"key": "app", "operator": "In", "values": CALLERS[app]}]
                },
            }
        )
    for gateway in GATEWAY_CALLERS.get(app, []):
        peers.append(
            {
                "namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": "envoy-gateway-system"}},
                "podSelector": {
                    "matchLabels": {
                        "app.kubernetes.io/name": "envoy",
                        "gateway.envoyproxy.io/owning-gateway-namespace": "loadup-pay",
                        "gateway.envoyproxy.io/owning-gateway-name": gateway,
                    }
                },
            }
        )
    peers.append(
        {
            "namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": "observability"}},
            "podSelector": {"matchLabels": {"loadup.io/metrics-scraper": "true"}},
        }
    )
    return peers


def http_ingress_spec(app):
    return {
        "podSelector": {"matchLabels": {"app": app}},
        "policyTypes": ["Ingress"],
        "ingress": [{"from": open_peers(app), "ports": [{"protocol": "TCP", "port": 8080}]}],
    }


def egress_spec(app):
    if app != "cashier":
        raise SystemExit(f"{app}: unexpected egress policy")
    return {
        "podSelector": {"matchLabels": {"app": "cashier"}},
        "policyTypes": ["Egress"],
        "egress": [
            {
                "to": [
                    {
                        "namespaceSelector": {
                            "matchLabels": {"kubernetes.io/metadata.name": "kube-system"}
                        }
                    }
                ],
                "ports": [
                    {"protocol": "UDP", "port": 53},
                    {"protocol": "TCP", "port": 53},
                ],
            },
            {
                "to": [
                    {
                        "namespaceSelector": {
                            "matchLabels": {"kubernetes.io/metadata.name": "loadup-pay"}
                        },
                        "podSelector": {
                            "matchExpressions": [
                                {
                                    "key": "app",
                                    "operator": "In",
                                    "values": list(CASHIER_EGRESS_PEERS),
                                }
                            ]
                        },
                    }
                ],
                "ports": [{"protocol": "TCP", "port": 8080}],
            },
            {
                "to": [
                    {
                        "namespaceSelector": {
                            "matchLabels": {"kubernetes.io/metadata.name": "observability"}
                        },
                        "podSelector": {"matchLabels": {"loadup.io/metrics-scraper": "true"}},
                    }
                ],
                "ports": [{"protocol": "TCP", "port": 4318}],
            },
            {
                "to": [
                    {
                        "ipBlock": {
                            "cidr": "0.0.0.0/0",
                            "except": list(PUBLIC_HTTPS_EXCEPT),
                        }
                    }
                ],
                "ports": [{"protocol": "TCP", "port": 443}],
            },
        ],
    }


def policy_names(app):
    return [f"{app}-http-ingress"] + ([f"{app}-egress"] if app in EGRESS_APPS else [])


def rolling_surge(deployment):
    name = deployment["metadata"]["name"]
    spec = deployment.get("spec", {})
    strategy = spec.get("strategy")
    if not isinstance(strategy, dict) or strategy.get("type") != "RollingUpdate":
        raise SystemExit(f"{name}: strategy.type must be RollingUpdate")
    rolling = strategy.get("rollingUpdate")
    if not isinstance(rolling, dict):
        raise SystemExit(f"{name}: strategy.rollingUpdate is required")
    unavailable = rolling.get("maxUnavailable")
    if type(unavailable) is not int or unavailable != 0:
        raise SystemExit(f"{name}: strategy.rollingUpdate.maxUnavailable must be integer 0")
    surge = rolling.get("maxSurge")
    if type(surge) is not int or surge != 1:
        raise SystemExit(f"{name}: strategy.rollingUpdate.maxSurge must be integer 1")
    return surge


def replica_count(app: str) -> int:
    env = os.environ.get("APP_ENV", "dev")
    if env not in {"dev", "test", "prod"}:
        raise SystemExit("Unknown APP_ENV")
    if env == "dev":
        return 1
    return 3 if env == "prod" and app in {"payment", "acquire", "limitcenter"} else 2


def validate_service_spec(app: str, spec) -> None:
    """Require a non-headless ClusterIP routing only to the application's HTTP port."""
    if not isinstance(spec, dict):
        raise SystemExit(f"{app}: Service spec must be a mapping")
    published = spec.get("publishNotReadyAddresses")
    if published is not None and published is not False:
        raise SystemExit(f"{app}: Service must not publish not-ready addresses")
    if spec.get("clusterIP") == "None":
        raise SystemExit(f"{app}: Service must not be headless")
    if spec.get("selector") != {"app": app}:
        raise SystemExit(f"{app}: Service selector must select only app={app}")
    if spec.get("type", "ClusterIP") != "ClusterIP":
        raise SystemExit(f"{app}: Service type must be ClusterIP")
    ports = spec.get("ports")
    if not isinstance(ports, list) or len(ports) != 1:
        raise SystemExit(f"{app}: Service must expose exactly one HTTP port")
    port = ports[0]
    if not isinstance(port, dict):
        raise SystemExit(f"{app}: Service port must be a mapping")
    if (
        port.get("name") != "http"
        or port.get("port") != 8080
        or port.get("targetPort") != "http"
        or port.get("protocol", "TCP") != "TCP"
    ):
        raise SystemExit(f"{app}: Service must expose http 8080 targeting http over TCP")


def configure_logging(name, pod, container):
    # Keep Boot's console appender. Alloy reads stdout, never the file copy.
    container.setdefault("env", []).extend([
        {"name": "SERVER_TOMCAT_ACCESSLOG_ENABLED", "value": "false"},
        {"name": "POD_NAME", "valueFrom": {"fieldRef": {"fieldPath": "metadata.name"}}},
        {"name": "LOGGING_FILE_NAME", "value": "/var/log/loadup/$(POD_NAME)/application.log"},
        {"name": "LOGGING_LOGBACK_ROLLINGPOLICY_MAXFILESIZE", "value": "20MB"},
        {"name": "LOGGING_LOGBACK_ROLLINGPOLICY_MAXHISTORY", "value": "7"},
        {"name": "LOGGING_LOGBACK_ROLLINGPOLICY_TOTALSIZECAP", "value": "200MB"},
    ])
    volume = {"name": "application-logs"}
    pod.setdefault("volumes", []).append(volume)
    container.setdefault("volumeMounts", []).append({"name": volume["name"], "mountPath": "/var/log/loadup"})
    pod.setdefault("securityContext", {})["fsGroup"] = 10001
    if os.environ.get("APP_ENV", "dev") != "dev":
        # Multi-node replicas must not share a ReadWriteOnce claim.
        volume["emptyDir"] = {"sizeLimit": "512Mi"}
        return None
    volume["persistentVolumeClaim"] = {"claimName": name}
    return {
        "apiVersion": "v1", "kind": "PersistentVolumeClaim",
        "metadata": {"name": name, "namespace": "loadup-pay"},
        "spec": {"accessModes": ["ReadWriteOnce"], "resources": {"requests": {"storage": "1Gi"}}},
    }


def render(resources, scope, prefix, tag, config_version, secret_version):
    for version in (config_version, secret_version):
        if not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?", version):
            raise SystemExit("Configuration versions must be DNS labels of at most 32 characters")
    if scope != "all" and scope not in APPS:
        raise SystemExit("Unknown application")
    if not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}", tag):
        raise SystemExit("Invalid image tag")
    selected = APPS if scope == "all" else {scope}

    output = []
    deployments, services = set(), set()
    seen_policies = set()
    expected_policies = {name for app in selected for name in policy_names(app)}
    for resource in resources:
        kind = resource["kind"]
        name = resource["metadata"]["name"]
        if kind == "Namespace" and name == "loadup-pay":
            output.append(resource)
        elif kind == "Service" and name in {f"{app}-headless" for app in selected}:
            raise SystemExit("HTTP applications must not expose a legacy headless service")
        elif kind == "NetworkPolicy":
            if name.endswith("-http-ingress"):
                app = name.removesuffix("-http-ingress")
                if app not in APPS:
                    raise SystemExit("Unexpected application NetworkPolicy")
                if app not in selected:
                    continue
                expected_spec = http_ingress_spec(app)
                failure = (
                    "HTTP ingress policy must match the declared caller, gateway and monitoring boundaries"
                )
            elif name.endswith("-egress"):
                app = name.removesuffix("-egress")
                if app not in EGRESS_APPS:
                    raise SystemExit("Unexpected application NetworkPolicy")
                if app not in selected:
                    continue
                expected_spec = egress_spec(app)
                failure = "Cashier egress policy must match the declared internal, DNS, monitoring and HTTPS boundaries"
            else:
                raise SystemExit("Unexpected application NetworkPolicy")
            if (
                name in seen_policies
                or resource["metadata"].get("namespace") != "loadup-pay"
                or resource["spec"] != expected_spec
            ):
                raise SystemExit(failure)
            seen_policies.add(name)
            output.append(resource)
        elif name in selected and kind in {"Deployment", "Service"}:
            if resource["metadata"].get("namespace") != "loadup-pay":
                raise SystemExit("Unexpected resource namespace")
            if kind == "Deployment":
                rolling_surge(resource)
                template = resource["spec"]["template"]
                pod = template["spec"]
                replicas = replica_count(name)
                resource["spec"]["replicas"] = replicas
                if replicas > 1:
                    selector = {"matchLabels": {"app": name}}
                    pod["topologySpreadConstraints"] = [{
                        "maxSkew": 1, "topologyKey": "kubernetes.io/hostname",
                        "whenUnsatisfiable": "DoNotSchedule", "labelSelector": selector,
                    }]
                    output.append({
                        "apiVersion": "policy/v1", "kind": "PodDisruptionBudget",
                        "metadata": {"name": name, "namespace": "loadup-pay"},
                        "spec": {"maxUnavailable": 1, "selector": selector},
                    })
                containers = pod["containers"]
                matches = [container for container in containers if container["name"] == name]
                if len(matches) != 1 or name in deployments:
                    raise SystemExit("Unexpected deployment container or duplicate")
                ports = matches[0].get("ports", [])
                if (
                    len(ports) != 1
                    or ports[0].get("name") != "http"
                    or ports[0].get("containerPort") != 8080
                    or ports[0].get("protocol", "TCP") != "TCP"
                ):
                    raise SystemExit("Application deployment must expose only HTTP 8080")
                container = matches[0]
                environment = container.get("envFrom", [])
                if (
                    len(environment) != 2
                    or any(entry.get("prefix") for entry in environment)
                    or environment[0].get("configMapRef", {}).get("name") != f"{name}-config"
                    or environment[1].get("secretRef", {}).get("name") != f"{name}-secret"
                    or environment[0]["configMapRef"].get("optional", False)
                    or environment[1]["secretRef"].get("optional", False)
                ):
                    raise SystemExit("Application must declare exactly the expected configuration references")
                if name in KEY_STORE_FILES:
                    volume_name = "payment-input-key" if name == "payment" else "signing-keys"
                    file_secret = f"{name}-files"
                    volumes = pod.get("volumes", [])
                    mounts = container.get("volumeMounts", [])
                    if (
                        len(volumes) != 1
                        or volumes[0].get("name") != volume_name
                        or volumes[0].get("secret", {}).get("secretName") != file_secret
                        or len(mounts) != 1
                        or mounts[0].get("name") != volume_name
                        or mounts[0].get("mountPath") != "/var/run/loadup/secrets"
                        or mounts[0].get("readOnly") is not True
                        or mounts[0].get("subPath")
                        or mounts[0].get("subPathExpr")
                        or volumes[0]["secret"].get("optional", False)
                    ):
                        raise SystemExit("Application requires its dedicated read-only KeyStore Secret")
                    volumes[0]["secret"]["secretName"] = f"{file_secret}-{secret_version}"
                elif pod.get("volumes") or container.get("volumeMounts"):
                    raise SystemExit(
                        "Business applications must not mount private signing keys or legacy service JWT files"
                    )
                claim = configure_logging(name, pod, container)
                if claim:
                    output.append(claim)
                container["envFrom"][0]["configMapRef"]["name"] = f"{name}-config-{config_version}"
                container["envFrom"][1]["secretRef"]["name"] = f"{name}-secret-{secret_version}"
                annotations = template.setdefault("metadata", {}).setdefault("annotations", {})
                annotations.update(
                    {
                        "loadup.io/image-tag": tag,
                        "loadup.io/config-version": config_version,
                        "loadup.io/secret-version": secret_version,
                    }
                )
                matches[0]["image"] = f"{prefix}/{name}:{tag}"
                deployments.add(name)
            else:
                if name in services:
                    raise SystemExit("Duplicate service")
                validate_service_spec(name, resource.get("spec"))
                services.add(name)
            output.append(resource)
    if (
        deployments != selected
        or services != selected
        or seen_policies != expected_policies
        or sum(resource["kind"] == "Namespace" for resource in output) != 1
    ):
        raise SystemExit("Incomplete application manifest")
    # Install ingress boundaries before starting or replacing application pods.
    output.sort(
        key=lambda resource: {"Namespace": 0, "NetworkPolicy": 1, "PodDisruptionBudget": 2, "PersistentVolumeClaim": 2, "Deployment": 3, "Service": 4}[resource["kind"]]
    )
    return json.dumps({"apiVersion": "v1", "kind": "List", "items": output}) + "\n"
