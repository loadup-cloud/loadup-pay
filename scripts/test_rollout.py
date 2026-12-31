"""Offline checks for release grouping and replica readiness. No cluster required."""
import copy
import io
import json
import os
import tempfile
import types
import unittest
from pathlib import Path
from unittest.mock import patch

import common
import connection_budget
import deploy
import render
import render_deploy
import verify


class RolloutTest(unittest.TestCase):
    def budget(self, pool=10, max_connections=1000, reserved=20, replicas=None):
        apps = {name: {"pool": pool} for name in common.DATABASE_APPS}
        for name, value in (replicas or {}).items():
            apps[name]["maxReplicas"] = value
        return {"primary": {"maxConnections": max_connections, "reserved": reserved, "applications": apps}}

    @staticmethod
    def endpoint(uid, *, ready=True, terminating=False, addresses=("10.0.0.1",), kind="Pod",
                 namespace=common.NAMESPACE):
        return {
            "addresses": list(addresses),
            "conditions": {"ready": ready, "terminating": terminating},
            "targetRef": {"kind": kind, "namespace": namespace, "uid": uid},
        }

    @staticmethod
    def owner(uid="service-uid", *, name="payment", kind="Service", api_version="v1", controller=True):
        return {
            "apiVersion": api_version,
            "kind": kind,
            "name": name,
            "uid": uid,
            "controller": controller,
        }

    @classmethod
    def endpoint_slice(cls, *endpoints, ports=None, owners=None, omit_owner=False, deleted=False):
        metadata = {}
        if not omit_owner:
            metadata["ownerReferences"] = [cls.owner()] if owners is None else list(owners)
        if deleted:
            metadata["deletionTimestamp"] = "2026-01-01T00:00:00Z"
        return {
            "metadata": metadata,
            "ports": ports if ports is not None
            else [{"name": "http", "port": 8080, "protocol": "TCP"}],
            "endpoints": list(endpoints),
        }

    @staticmethod
    def service(app="payment", uid="service-uid", spec=None, metadata=None):
        base_metadata = {"name": app, "namespace": common.NAMESPACE, "uid": uid}
        base_metadata.update(metadata or {})
        base_spec = {
            "type": "ClusterIP",
            "clusterIP": "10.43.0.10",
            "selector": {"app": app},
            "ports": [{"name": "http", "port": 8080, "targetPort": "http", "protocol": "TCP"}],
        }
        base_spec.update(spec or {})
        return {"metadata": base_metadata, "spec": base_spec}

    @staticmethod
    def kubectl(replicas=None, slices=None, service=None, services=None):
        sequence = list(services) if services is not None else None
        state = {"index": 0}

        def run(args, **kwargs):
            args = [str(arg) for arg in args]
            if "rollout" in args:
                stdout = ""
            elif "deployment" in args:
                stdout = json.dumps({"spec": {"replicas": replicas}})
            elif "endpointslices" in args:
                stdout = json.dumps({"items": slices or []})
            elif "service" in args:
                if sequence is not None:
                    data = sequence[min(state["index"], len(sequence) - 1)]
                    state["index"] += 1
                else:
                    data = service if service is not None else RolloutTest.service()
                stdout = json.dumps(data)
            else:
                stdout = ""
            return types.SimpleNamespace(stdout=stdout)

        return run

    @patch.dict(os.environ, APP_ENV="prod")
    def test_capacity_includes_surge_and_rejects_incomplete_assignment(self):
        apps = {name: {"pool": 10} for name in common.DATABASE_APPS}
        config = {"primary": {"maxConnections": 320, "reserved": 20, "applications": apps}}
        self.assertEqual(connection_budget.calculate(config)["primary"]["remaining"], 0)
        apps["payment"]["maxReplicas"] = 4
        self.assertEqual(connection_budget.calculate(config)["primary"]["remaining"], -10)
        del apps["acquire"]
        with self.assertRaisesRegex(ValueError, "Unassigned"):
            connection_budget.calculate(config)

    def test_budget_requires_explicit_environment(self):
        config = self.budget()
        with patch.dict(os.environ, {}, clear=True):
            with self.assertRaisesRegex(ValueError, "APP_ENV"):
                connection_budget.calculate(config)
        with patch.dict(os.environ, APP_ENV="staging"):
            with self.assertRaisesRegex(ValueError, "APP_ENV"):
                connection_budget.calculate(config)

    def test_budget_peak_tracks_environment_and_manifest_surge(self):
        config = self.budget()
        peaks = {}
        for environment in ("dev", "test", "prod"):
            with patch.dict(os.environ, APP_ENV=environment):
                peaks[environment] = connection_budget.calculate(config)["primary"]["peak"]
        self.assertEqual(peaks, {"dev": 180, "test": 270, "prod": 300})

    @patch.dict(os.environ, APP_ENV="test")
    def test_budget_applies_limits_per_physical_instance(self):
        apps = list(common.DATABASE_APPS)
        config = {
            "primary": {"maxConnections": 130, "reserved": 20,
                        "applications": {name: {"pool": 10} for name in apps[:4]}},
            "replica": {"maxConnections": 200, "reserved": 20,
                        "applications": {name: {"pool": 10} for name in apps[4:]}},
        }
        result = connection_budget.calculate(config)
        self.assertEqual(result["primary"], {"peak": 120, "reserved": 20, "remaining": -10})
        self.assertEqual(result["replica"], {"peak": 150, "reserved": 20, "remaining": 30})

    @patch.dict(os.environ, APP_ENV="test")
    def test_budget_rejects_missing_or_duplicate_deployments(self):
        config = self.budget()
        resources = render.source_manifest()
        payment = next(resource for resource in resources
                       if resource.get("kind") == "Deployment" and resource["metadata"]["name"] == "payment")
        missing = [resource for resource in copy.deepcopy(resources)
                   if not (resource.get("kind") == "Deployment" and resource["metadata"]["name"] == "payment")]
        with patch.object(render, "source_manifest", return_value=missing):
            with self.assertRaisesRegex(SystemExit, "Missing Deployment.*payment"):
                connection_budget.calculate(config)
        with patch.object(render, "source_manifest", return_value=resources + [copy.deepcopy(payment)]):
            with self.assertRaisesRegex(SystemExit, "Duplicate Deployment.*payment"):
                connection_budget.calculate(config)

    def test_rolling_surge_enforces_exact_absolute_strategy(self):
        base = {
            "metadata": {"name": "payment"},
            "spec": {"strategy": {"type": "RollingUpdate",
                                  "rollingUpdate": {"maxUnavailable": 0, "maxSurge": 1}}},
        }
        self.assertEqual(render_deploy.rolling_surge(base), 1)
        for field, value in (("maxUnavailable", 1), ("maxUnavailable", "0%"), ("maxSurge", "25%"),
                             ("maxSurge", True), ("maxSurge", 0), ("maxSurge", 1.0)):
            with self.subTest(field=field, value=value):
                drifted = copy.deepcopy(base)
                drifted["spec"]["strategy"]["rollingUpdate"][field] = value
                with self.assertRaisesRegex(SystemExit, f"payment.*{field}"):
                    render_deploy.rolling_surge(drifted)
        for mutation in (
            lambda document: document["spec"]["strategy"].pop("rollingUpdate"),
            lambda document: document["spec"].pop("strategy"),
            lambda document: document["spec"]["strategy"].update(type="Recreate"),
        ):
            with self.subTest(mutation=mutation):
                drifted = copy.deepcopy(base)
                mutation(drifted)
                with self.assertRaises(SystemExit):
                    render_deploy.rolling_surge(drifted)

    @patch.dict(os.environ, APP_ENV="test")
    def test_manifest_strategy_drift_fails_render_and_budget(self):
        drifted = copy.deepcopy(render.source_manifest())
        payment = next(resource for resource in drifted
                       if resource.get("kind") == "Deployment" and resource["metadata"]["name"] == "payment")
        payment["spec"]["strategy"]["rollingUpdate"]["maxSurge"] = "25%"
        with self.assertRaisesRegex(SystemExit, "payment.*maxSurge"):
            render_deploy.render(copy.deepcopy(drifted), "all", "loadup-pay", "test-01", "v1", "v1")
        with patch.object(render, "source_manifest", return_value=drifted):
            with self.assertRaisesRegex(SystemExit, "payment.*maxSurge"):
                connection_budget.calculate(self.budget())

    def test_duplicate_json_keys_are_rejected_without_echoing_content(self):
        documents = {
            "top-level": '{"primary": {"maxConnections": 100, "reserved": 1, "applications": {}}, "primary": {}}',
            "nested": '{"primary": {"maxConnections": 100, "reserved": 1, '
                      '"applications": {"payment": {"pool": 10, "pool": 20}}}}',
        }
        for label, document in documents.items():
            with self.subTest(document=label), tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / "plan.json"
                path.write_text(document, encoding="utf-8")
                with self.assertRaisesRegex(SystemExit, "Duplicate JSON key") as caught:
                    connection_budget.load_config(path)
                message = str(caught.exception)
                for leaked in ("primary", "payment", "pool", "maxConnections"):
                    self.assertNotIn(leaked, message)

    @patch.dict(os.environ, APP_ENV="test")
    def test_invalid_budget_structure_raises_friendly_errors(self):
        with self.assertRaisesRegex(ValueError, "instance must be a JSON object"):
            connection_budget.calculate({"primary": []})
        with self.assertRaisesRegex(ValueError, "applications must be a JSON object"):
            connection_budget.calculate(
                {"primary": {"maxConnections": 100, "reserved": 1, "applications": []}}
            )
        wrong_settings = self.budget()
        wrong_settings["primary"]["applications"]["payment"] = 10
        with self.assertRaisesRegex(ValueError, "JSON object"):
            connection_budget.calculate(wrong_settings)
        missing_pool = self.budget()
        del missing_pool["primary"]["applications"]["payment"]["pool"]
        with self.assertRaisesRegex(ValueError, "payment.pool"):
            connection_budget.calculate(missing_pool)
        unknown_app = self.budget()
        unknown_app["primary"]["applications"]["external-name"] = {"pool": 1}
        with self.assertRaisesRegex(ValueError, "Unknown") as caught:
            connection_budget.calculate(unknown_app)
        self.assertNotIn("external-name", str(caught.exception))

    @patch.dict(os.environ, APP_ENV="prod")
    def test_replica_limit_below_rendered_baseline_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "payment"):
            connection_budget.calculate(self.budget(replicas={"payment": 2}))

    def test_environment_resources_and_deployment_batches(self):
        for env in ("dev", "test", "prod"):
            with self.subTest(env=env), patch.dict(os.environ, APP_ENV=env):
                manifest = render_deploy.render(render.source_manifest(), "all", "loadup-pay", "test-01", "v1", "v1")
                resources = json.loads(manifest)["items"]
                workloads = {r["metadata"]["name"]: r["spec"] for r in resources if r["kind"] == "Deployment"}
                budgets = {r["metadata"]["name"]: r["spec"] for r in resources if r["kind"] == "PodDisruptionBudget"}
                self.assertEqual(set(workloads), set(common.PAY_APPS))
                claims = {r["metadata"]["name"] for r in resources if r["kind"] == "PersistentVolumeClaim"}
                self.assertEqual(claims, set(workloads) if env == "dev" else set())
                self.assertEqual(set(budgets), set() if env == "dev" else set(workloads))
                for app, spec in workloads.items():
                    pod = spec["template"]["spec"]
                    container = pod["containers"][0]
                    variables = {entry["name"]: entry for entry in container["env"]}
                    self.assertEqual(variables["SERVER_TOMCAT_ACCESSLOG_ENABLED"]["value"], "false")
                    self.assertEqual(variables["POD_NAME"]["valueFrom"]["fieldRef"]["fieldPath"], "metadata.name")
                    self.assertEqual(variables["LOGGING_FILE_NAME"]["value"], "/var/log/loadup/$(POD_NAME)/application.log")
                    self.assertEqual(variables["LOGGING_LOGBACK_ROLLINGPOLICY_MAXHISTORY"]["value"], "7")
                    logs = next(v for v in pod["volumes"] if v["name"] == "application-logs")
                    if env == "dev":
                        self.assertEqual(logs["persistentVolumeClaim"]["claimName"], app)
                    else:
                        self.assertIn("emptyDir", logs)
                    core = app in {"payment", "acquire", "limitcenter"}
                    self.assertEqual(spec["replicas"], 1 if env == "dev" else 3 if env == "prod" and core else 2)
                    if env != "dev":
                        self.assertEqual(budgets[app]["selector"], spec["selector"])
                        spread = spec["template"]["spec"]["topologySpreadConstraints"][0]
                        self.assertEqual(spread["labelSelector"], spec["selector"])
                with tempfile.TemporaryDirectory() as release, patch.object(common, "run") as run, \
                        patch.object(deploy, "verify") as check, patch.object(common, "kube_context", return_value="test"):
                    deploy.apply_all(manifest, Path(release), common.PAY_APPS)
                    self.assertEqual(run.call_count, len(common.PAY_APPS))
                    self.assertEqual(check.call_count, len(common.PAY_APPS))

    @patch.dict(os.environ, APP_ENV="test")
    def test_gateway_ingress_is_pinned_to_four_gateway_boundaries(self):
        resources = render.source_manifest()
        rendered = json.loads(render_deploy.render(
            resources, "all", "loadup-pay", "test-01", "v1", "v1"
        ))["items"]
        policies = {
            resource["metadata"]["name"]: resource["spec"]
            for resource in rendered if resource["kind"] == "NetworkPolicy"
        }
        expected_gateways = {
            "cashier": {"loadup-pay-cashier"},
            "admin": {"loadup-pay-admin"},
            "acquire": {"loadup-pay-callback", "loadup-pay-api"},
        }
        for app in common.PAY_APPS:
            with self.subTest(app=app):
                peers = policies[f"{app}-http-ingress"]["ingress"][0]["from"]
                gateway_names = {
                    peer["podSelector"]["matchLabels"]["gateway.envoyproxy.io/owning-gateway-name"]
                    for peer in peers
                    if peer.get("namespaceSelector") == {
                        "matchLabels": {"kubernetes.io/metadata.name": "envoy-gateway-system"}
                    } and peer.get("podSelector", {}).get("matchLabels", {}).get(
                        "app.kubernetes.io/name"
                    ) == "envoy"
                }
                self.assertEqual(gateway_names, expected_gateways.get(app, set()))

        notification_peers = policies["notificationcenter-http-ingress"]["ingress"][0]["from"]
        self.assertEqual(notification_peers[0]["podSelector"]["matchExpressions"], [
            {"key": "app", "operator": "In", "values": ["admin"]},
        ])

        admin_peers = policies["admin-http-ingress"]["ingress"][0]["from"]
        self.assertIn({
            "namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": "loadup-pay"}},
            "podSelector": {"matchExpressions": [
                {"key": "app", "operator": "In", "values": ["notificationcenter"]},
            ]},
        }, admin_peers)

        for name, gateway in (("cashier-http-ingress", "loadup-pay-cashier"),
                              ("admin-http-ingress", "loadup-pay-admin"),
                              ("acquire-http-ingress", "loadup-pay-api"),
                              ("acquire-http-ingress", "loadup-pay-callback")):
            for mutation in ("remove", "broaden"):
                with self.subTest(policy=name, mutation=mutation):
                    drifted = copy.deepcopy(render.source_manifest())
                    policy = next(resource for resource in drifted if resource.get("kind") == "NetworkPolicy"
                                  and resource["metadata"]["name"] == name)
                    peers = policy["spec"]["ingress"][0]["from"]
                    peer_index = next(index for index, peer in enumerate(peers) if
                                      peer.get("podSelector", {}).get("matchLabels", {}).get(
                                          "gateway.envoyproxy.io/owning-gateway-name") == gateway)
                    if mutation == "remove":
                        del peers[peer_index]
                    else:
                        del peers[peer_index]["podSelector"]
                    with self.assertRaisesRegex(SystemExit, "HTTP ingress policy must match"):
                        render_deploy.render(drifted, "all", "loadup-pay", "test-01", "v1", "v1")

    def test_cashier_egress_policy_is_scoped_and_rendered(self):
        for env in ("dev", "test", "prod"):
            with self.subTest(env=env), patch.dict(os.environ, APP_ENV=env):
                resources = json.loads(render_deploy.render(
                    render.source_manifest(), "all", "loadup-pay", "test-01", "v1", "v1"
                ))["items"]
                policies = {
                    resource["metadata"]["name"]: resource
                    for resource in resources
                    if resource["kind"] == "NetworkPolicy"
                }
                expected = {f"{app}-http-ingress" for app in common.PAY_APPS} | {"cashier-egress"}
                self.assertEqual(set(policies), expected)
                egress = policies["cashier-egress"]["spec"]
                self.assertEqual(egress["podSelector"], {"matchLabels": {"app": "cashier"}})
                self.assertEqual(egress["policyTypes"], ["Egress"])
                self.assertEqual(len(egress["egress"]), 4)
                dns, internal, observability, public = egress["egress"]
                self.assertEqual(
                    dns["to"],
                    [{"namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": "kube-system"}}}],
                )
                self.assertEqual(
                    {(port["protocol"], port["port"]) for port in dns["ports"]},
                    {("UDP", 53), ("TCP", 53)},
                )
                peer = internal["to"][0]
                self.assertEqual(
                    peer["namespaceSelector"],
                    {"matchLabels": {"kubernetes.io/metadata.name": "loadup-pay"}},
                )
                self.assertEqual(
                    set(peer["podSelector"]["matchExpressions"][0]["values"]),
                    {"acquire", "merchantcenter", "oauth2-server"},
                )
                self.assertEqual(internal["ports"], [{"protocol": "TCP", "port": 8080}])
                self.assertEqual(
                    observability["to"][0]["podSelector"],
                    {"matchLabels": {"loadup.io/metrics-scraper": "true"}},
                )
                self.assertEqual(observability["ports"], [{"protocol": "TCP", "port": 4318}])
                self.assertEqual(public["ports"], [{"protocol": "TCP", "port": 443}])
                self.assertEqual(public["to"][0]["ipBlock"]["cidr"], "0.0.0.0/0")
                self.assertIn("10.0.0.0/8", public["to"][0]["ipBlock"]["except"])
                rendered = json.dumps(egress)
                for forbidden in ("payment", "limitcenter", "realtime", "notificationcenter", "5432", "6379"):
                    self.assertNotIn(forbidden, rendered)

        with patch.dict(os.environ, APP_ENV="test"):
            cashier = json.loads(render_deploy.render(
                render.source_manifest(), "cashier", "loadup-pay", "test-01", "v1", "v1"
            ))["items"]
            self.assertEqual(
                {(resource["kind"], resource["metadata"]["name"]) for resource in cashier},
                {
                    ("Namespace", "loadup-pay"),
                    ("NetworkPolicy", "cashier-http-ingress"),
                    ("NetworkPolicy", "cashier-egress"),
                    ("PodDisruptionBudget", "cashier"),
                    ("Deployment", "cashier"),
                    ("Service", "cashier"),
                },
            )
            payment = json.loads(render_deploy.render(
                render.source_manifest(), "payment", "loadup-pay", "test-01", "v1", "v1"
            ))["items"]
            self.assertEqual(
                {resource["metadata"]["name"] for resource in payment if resource["kind"] == "NetworkPolicy"},
                {"payment-http-ingress"},
            )

    @patch.dict(os.environ, APP_ENV="test")
    def test_render_rejects_cashier_egress_policy_drift(self):
        def mutate(change):
            resources = copy.deepcopy(render.source_manifest())
            policy = next(resource for resource in resources
                          if resource.get("kind") == "NetworkPolicy"
                          and resource["metadata"]["name"] == "cashier-egress")
            change(resources, policy)
            return resources

        def allow_payment(resources, policy):
            policy["spec"]["egress"][1]["to"][0]["podSelector"]["matchExpressions"][0]["values"].append("payment")

        cases = {
            "missing": lambda resources, policy: resources.remove(policy),
            "duplicate": lambda resources, policy: resources.append(copy.deepcopy(policy)),
            "namespace": lambda resources, policy: policy["metadata"].update(namespace="other"),
            "policy_types": lambda resources, policy: policy["spec"].update(policyTypes=["Ingress"]),
            "allow_payment": allow_payment,
            "database_port": lambda resources, policy: policy["spec"]["egress"][1]["ports"].append(
                {"protocol": "TCP", "port": 5432}
            ),
            "http_public": lambda resources, policy: policy["spec"]["egress"][3]["ports"].__setitem__(
                0, {"protocol": "TCP", "port": 80}
            ),
            "private_public": lambda resources, policy: policy["spec"]["egress"][3]["to"][0]["ipBlock"][
                "except"
            ].remove("10.0.0.0/8"),
            "observability_port": lambda resources, policy: policy["spec"]["egress"][2].update(ports=[]),
        }
        for label, change in cases.items():
            with self.subTest(case=label), self.assertRaises(SystemExit):
                render_deploy.render(mutate(change), "all", "loadup-pay", "test-01", "v1", "v1")

        renamed = copy.deepcopy(render.source_manifest())
        policy = next(resource for resource in renamed
                      if resource.get("kind") == "NetworkPolicy"
                      and resource["metadata"]["name"] == "cashier-egress")
        policy["metadata"]["name"] = "payment-egress"
        policy["spec"]["podSelector"] = {"matchLabels": {"app": "payment"}}
        with self.assertRaisesRegex(SystemExit, "Unexpected application NetworkPolicy"):
            render_deploy.render(renamed, "all", "loadup-pay", "test-01", "v1", "v1")

    @patch.dict(os.environ, APP_ENV="test")
    def test_apply_all_batches_cashier_egress_with_cashier(self):
        manifest = render_deploy.render(render.source_manifest(), "all", "loadup-pay", "test-01", "v1", "v1")
        with tempfile.TemporaryDirectory() as release, patch.object(common, "run") as run, \
                patch.object(deploy, "verify") as check, patch.object(common, "kube_context", return_value="test"):
            deploy.apply_all(manifest, Path(release), ["cashier"])
            self.assertEqual(run.call_count, 2)
            self.assertEqual(check.call_count, 2)
            first = json.loads((Path(release) / "oauth2-server.json").read_text())
            self.assertEqual(
                {(resource["kind"], resource["metadata"]["name"]) for resource in first["items"]},
                {
                    ("Namespace", "loadup-pay"),
                    ("NetworkPolicy", "oauth2-server-http-ingress"),
                    ("PodDisruptionBudget", "oauth2-server"),
                    ("Deployment", "oauth2-server"),
                    ("Service", "oauth2-server"),
                },
            )
            application = json.loads((Path(release) / "application.json").read_text())
            names = {(resource["kind"], resource["metadata"]["name"]) for resource in application["items"]}
            self.assertEqual(
                names,
                {
                    ("NetworkPolicy", "cashier-http-ingress"),
                    ("NetworkPolicy", "cashier-egress"),
                    ("PodDisruptionBudget", "cashier"),
                    ("Deployment", "cashier"),
                    ("Service", "cashier"),
                },
            )

    @patch.dict(os.environ, APP_ENV="test")
    def test_duplicate_endpoints_and_terminating_pods_do_not_satisfy_readiness(self):
        duplicate = self.endpoint("one")
        terminating = self.endpoint("two", terminating=True)
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(
                slices=[self.endpoint_slice(duplicate, duplicate, terminating)]
            )
            with self.assertRaises(SystemExit):
                verify.wait_for_endpoint("payment", 2)

    def test_standalone_verify_requires_explicit_context_outside_dev(self):
        with patch.dict(os.environ, {"APP_ENV": "prod"}, clear=True), \
                patch.object(common, "require_command"), patch.object(common, "run") as run:
            with self.assertRaises(SystemExit):
                verify.main(["payment"])
            run.assert_not_called()

    @patch.dict(os.environ, {"APP_ENV": "test", "KUBE_CONTEXT": "test-cluster"})
    def test_verify_rejects_deployment_below_replica_baseline(self):
        with patch.object(common, "require_command"), patch.object(common, "run") as run:
            run.side_effect = self.kubectl(replicas=1)
            with self.assertRaises(SystemExit):
                verify.main(["payment"])
            commands = [" ".join(call.args[0]) for call in run.call_args_list]
            self.assertTrue(any("rollout status" in command for command in commands))
            self.assertFalse(any("endpointslices" in command for command in commands))

    @patch.dict(os.environ, {"APP_ENV": "test", "KUBE_CONTEXT": "test-cluster"})
    def test_verify_waits_for_actual_scaled_replicas(self):
        with patch.object(common, "require_command"), patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(
                replicas=3,
                slices=[self.endpoint_slice(self.endpoint("a"), self.endpoint("b"))],
            )
            with self.assertRaises(SystemExit):
                verify.main(["payment"])

        with patch.object(common, "require_command"), patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(
                replicas=3,
                slices=[self.endpoint_slice(
                    self.endpoint("a"), self.endpoint("b"), self.endpoint("c"))],
            )
            verify.main(["payment"])

    def test_verify_ignores_slices_without_http_port_or_valid_target(self):
        invalid_ports = {
            "name": [{"name": "grpc", "port": 8080, "protocol": "TCP"}],
            "number": [{"name": "http", "port": 9090, "protocol": "TCP"}],
            "protocol": [{"name": "http", "port": 8080, "protocol": "UDP"}],
        }
        for label, ports in invalid_ports.items():
            with self.subTest(port=label), patch.object(common, "run") as run, \
                    patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                    patch.object(verify.time, "sleep"):
                run.side_effect = self.kubectl(
                    slices=[self.endpoint_slice(
                        self.endpoint("a"), self.endpoint("b"), ports=ports)]
                )
                with self.assertRaises(SystemExit):
                    verify.wait_for_endpoint("payment", 2)

        invalid_targets = {
            "kind": self.endpoint("a", kind="Node"),
            "namespace": self.endpoint("a", namespace="other"),
            "addresses": self.endpoint("a", addresses=()),
            "blank_addresses": self.endpoint("a", addresses=("", "  ")),
            "ready": self.endpoint("a", ready=False),
            "null_target": {"addresses": ["10.0.0.1"],
                            "conditions": {"ready": True, "terminating": False},
                            "targetRef": None},
            "uid": {"addresses": ["10.0.0.1"],
                    "conditions": {"ready": True, "terminating": False},
                    "targetRef": {"kind": "Pod", "namespace": common.NAMESPACE, "uid": ""}},
        }
        for label, endpoint in invalid_targets.items():
            with self.subTest(target=label), patch.object(common, "run") as run, \
                    patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                    patch.object(verify.time, "sleep"):
                run.side_effect = self.kubectl(
                    slices=[self.endpoint_slice(endpoint, self.endpoint("b"))]
                )
                with self.assertRaises(SystemExit):
                    verify.wait_for_endpoint("payment", 2)

    def test_verify_deduplicates_dual_stack_endpoints_by_pod_uid(self):
        dual_stack = [
            self.endpoint_slice(
                self.endpoint("a", addresses=("10.0.0.1",)),
                self.endpoint("b", addresses=("10.0.0.2",)),
            ),
            self.endpoint_slice(
                self.endpoint("a", addresses=("fd00::1",)),
                self.endpoint("b", addresses=("fd00::2",)),
            ),
        ]
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(slices=dual_stack)
            verify.wait_for_endpoint("payment", 2)

        duplicate_only = [
            self.endpoint_slice(self.endpoint("a", addresses=("10.0.0.1",))),
            self.endpoint_slice(self.endpoint("a", addresses=("fd00::1",))),
        ]
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(slices=duplicate_only)
            with self.assertRaises(SystemExit):
                verify.wait_for_endpoint("payment", 2)

    def test_verify_success_path_uses_dev_default_context(self):
        with patch.dict(os.environ, {"APP_ENV": "dev"}, clear=True), \
                patch.object(common, "require_command"), patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(
                replicas=1,
                slices=[self.endpoint_slice(self.endpoint("only"))],
            )
            with patch("sys.stdout", new_callable=io.StringIO) as output:
                verify.main(["payment"])
            self.assertIn("PASS", output.getvalue())
            commands = [[str(arg) for arg in call.args[0]] for call in run.call_args_list]
            self.assertEqual(len(commands), 5)
            for command in commands:
                self.assertEqual(
                    command[:5], ["kubectl", "--context", "orbstack", "-n", common.NAMESPACE]
                )
            service_reads = [c for c in commands if len(c) > 7 and c[7] == "service"]
            self.assertEqual(len(service_reads), 2)

    def test_service_spec_validation_accepts_defaults_and_rejects_abnormal(self):
        valid = {
            "selector": {"app": "payment"},
            "ports": [{"name": "http", "port": 8080, "targetPort": "http"}],
        }
        render_deploy.validate_service_spec("payment", dict(valid))
        render_deploy.validate_service_spec("payment", dict(valid, type="ClusterIP"))
        render_deploy.validate_service_spec("payment", dict(valid, publishNotReadyAddresses=False))
        invalid = {
            "not_mapping": None,
            "publish_true": dict(valid, publishNotReadyAddresses=True),
            "publish_string": dict(valid, publishNotReadyAddresses="true"),
            "headless": dict(valid, clusterIP="None"),
            "selector": dict(valid, selector={"app": "other"}),
            "extra_selector": dict(valid, selector={"app": "payment", "tier": "web"}),
            "type": dict(valid, type="NodePort"),
            "no_ports": dict(valid, ports=[]),
            "ports_mapping": dict(valid, ports={"name": "http", "port": 8080, "targetPort": "http"}),
            "port_text": dict(valid, ports=["http"]),
            "port_number": dict(valid, ports=[{"name": "http", "port": 8080, "targetPort": 8080}]),
            "port_name": dict(valid, ports=[{"name": "grpc", "port": 8080, "targetPort": "http"}]),
            "port_value": dict(valid, ports=[{"name": "http", "port": 9090, "targetPort": "http"}]),
            "port_protocol": dict(valid, ports=[
                {"name": "http", "port": 8080, "targetPort": "http", "protocol": "UDP"}]),
            "two_ports": dict(valid, ports=[
                {"name": "http", "port": 8080, "targetPort": "http"},
                {"name": "admin", "port": 8081, "targetPort": "http"},
            ]),
        }
        for label, spec in invalid.items():
            with self.subTest(case=label):
                with self.assertRaises(SystemExit):
                    render_deploy.validate_service_spec("payment", spec)

    @patch.dict(os.environ, APP_ENV="test")
    def test_render_rejects_publish_not_ready_addresses(self):
        for value in (True, "true", 1):
            with self.subTest(value=value):
                drifted = copy.deepcopy(render.source_manifest())
                service = next(resource for resource in drifted
                               if resource.get("kind") == "Service"
                               and resource["metadata"]["name"] == "payment")
                service["spec"]["publishNotReadyAddresses"] = value
                with self.assertRaisesRegex(SystemExit, "payment.*not-ready"):
                    render_deploy.render(copy.deepcopy(drifted), "all", "loadup-pay", "test-01", "v1", "v1")

    def test_verify_rejects_invalid_live_service(self):
        spec_cases = {
            "selector": {"selector": {"app": "other"}},
            "extra_selector": {"selector": {"app": "payment", "tier": "web"}},
            "type": {"type": "NodePort"},
            "headless": {"clusterIP": "None"},
            "target": {"ports": [{"name": "http", "port": 8080, "targetPort": 8080}]},
            "publish": {"publishNotReadyAddresses": True},
            "cluster_none": {"clusterIP": None},
            "cluster_blank": {"clusterIP": "  "},
        }
        metadata_cases = {
            "name": {"name": "other"},
            "namespace": {"namespace": "other"},
            "uid": {"uid": ""},
            "deleted": {"deletionTimestamp": "2026-01-01T00:00:00Z"},
        }
        for label, spec in spec_cases.items():
            with self.subTest(spec=label), patch.object(common, "run") as run, \
                    patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                    patch.object(verify.time, "sleep"):
                run.side_effect = self.kubectl(
                    service=self.service(spec=spec),
                    slices=[self.endpoint_slice(self.endpoint("a"), self.endpoint("b"))],
                )
                with self.assertRaises(SystemExit):
                    verify.wait_for_endpoint("payment", 2)
        for label, metadata in metadata_cases.items():
            with self.subTest(metadata=label), patch.object(common, "run") as run, \
                    patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                    patch.object(verify.time, "sleep"):
                run.side_effect = self.kubectl(
                    service=self.service(metadata=metadata),
                    slices=[self.endpoint_slice(self.endpoint("a"), self.endpoint("b"))],
                )
                with self.assertRaises(SystemExit):
                    verify.wait_for_endpoint("payment", 2)

    def test_verify_ignores_slices_owned_by_previous_service_uid(self):
        stale = self.endpoint_slice(
            self.endpoint("a"), self.endpoint("b"), owners=[self.owner(uid="old-uid")]
        )
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(
                service=self.service(uid="new-uid"),
                slices=[stale],
            )
            with self.assertRaises(SystemExit):
                verify.wait_for_endpoint("payment", 2)

    def test_verify_ignores_slices_without_valid_service_owner(self):
        valid = self.endpoint_slice(self.endpoint("ok"))
        invalid = {
            "no_owner": self.endpoint_slice(self.endpoint("x"), omit_owner=True),
            "kind": self.endpoint_slice(self.endpoint("x"), owners=[self.owner(kind="Pod")]),
            "name": self.endpoint_slice(self.endpoint("x"), owners=[self.owner(name="other")]),
            "uid": self.endpoint_slice(self.endpoint("x"), owners=[self.owner(uid="other-uid")]),
            "api_version": self.endpoint_slice(
                self.endpoint("x"), owners=[self.owner(api_version="apps/v1")]),
            "not_controller": self.endpoint_slice(
                self.endpoint("x"), owners=[self.owner(controller=False)]),
            "missing_controller": self.endpoint_slice(
                self.endpoint("x"), owners=[self.owner(controller=None)]),
            "deleting": self.endpoint_slice(self.endpoint("x"), deleted=True),
        }
        for label, bad in invalid.items():
            with self.subTest(slice=label), patch.object(common, "run") as run, \
                    patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                    patch.object(verify.time, "sleep"):
                run.side_effect = self.kubectl(
                    service=self.service(),
                    slices=[valid, bad],
                )
                with self.assertRaises(SystemExit):
                    verify.wait_for_endpoint("payment", 2)

    def test_verify_recovers_after_service_uid_changes_between_rounds(self):
        old = self.service(uid="old-uid")
        new = self.service(uid="new-uid")
        slices = [
            self.endpoint_slice(self.endpoint("a"), self.endpoint("b"),
                                owners=[self.owner(uid="old-uid")]),
            self.endpoint_slice(self.endpoint("c"), self.endpoint("d"),
                                owners=[self.owner(uid="new-uid")]),
        ]
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 3, 4]), \
                patch.object(verify.time, "sleep") as sleep:
            run.side_effect = self.kubectl(services=[old, new], slices=slices)
            verify.wait_for_endpoint("payment", 2)
        self.assertEqual(sleep.call_count, 1)
        slice_reads = [
            c for c in run.call_args_list
            if "endpointslices" in [str(arg) for arg in c.args[0]]
        ]
        self.assertEqual(len(slice_reads), 2)

    def test_verify_rejects_success_when_final_service_read_expires(self):
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 31]), \
                patch.object(verify.time, "sleep"):
            run.side_effect = self.kubectl(
                service=self.service(),
                slices=[self.endpoint_slice(self.endpoint("a"), self.endpoint("b"))],
            )
            with patch("sys.stderr", new_callable=io.StringIO) as stderr:
                with self.assertRaises(SystemExit):
                    verify.wait_for_endpoint("payment", 2)
        self.assertIn("30s", stderr.getvalue())

    def test_verify_does_not_query_again_after_sleep_exceeds_window(self):
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 1, 2, 31]), \
                patch.object(verify.time, "sleep") as sleep:
            run.side_effect = self.kubectl(
                slices=[self.endpoint_slice(self.endpoint("a"))],
            )
            with self.assertRaises(SystemExit):
                verify.wait_for_endpoint("payment", 2)
        self.assertEqual(sleep.call_count, 1)
        slice_reads = [
            c for c in run.call_args_list
            if "endpointslices" in [str(arg) for arg in c.args[0]]
        ]
        self.assertEqual(len(slice_reads), 1)


if __name__ == "__main__":
    unittest.main()
