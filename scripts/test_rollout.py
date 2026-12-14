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
        apps = {name: {"pool": pool} for name in common.PAY_APPS}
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
    def endpoint_slice(*endpoints, ports=None):
        return {
            "ports": ports if ports is not None
            else [{"name": "http", "port": 8080, "protocol": "TCP"}],
            "endpoints": list(endpoints),
        }

    @staticmethod
    def kubectl(replicas=None, slices=None):
        def run(args, **kwargs):
            args = [str(arg) for arg in args]
            if "rollout" in args:
                stdout = ""
            elif "deployment" in args:
                stdout = json.dumps({"spec": {"replicas": replicas}})
            elif "endpointslices" in args:
                stdout = json.dumps({"items": slices or []})
            else:
                stdout = ""
            return types.SimpleNamespace(stdout=stdout)

        return run

    @patch.dict(os.environ, APP_ENV="prod")
    def test_capacity_includes_surge_and_rejects_incomplete_assignment(self):
        apps = {name: {"pool": 10} for name in common.PAY_APPS}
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
        apps = list(common.PAY_APPS)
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
                self.assertEqual(set(budgets), set() if env == "dev" else set(workloads))
                for app, spec in workloads.items():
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
    def test_duplicate_endpoints_and_terminating_pods_do_not_satisfy_readiness(self):
        duplicate = self.endpoint("one")
        terminating = self.endpoint("two", terminating=True)
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 31]):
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
                patch.object(verify.time, "monotonic", side_effect=[0, 31]):
            run.side_effect = self.kubectl(
                replicas=3,
                slices=[self.endpoint_slice(self.endpoint("a"), self.endpoint("b"))],
            )
            with self.assertRaises(SystemExit):
                verify.main(["payment"])

        with patch.object(common, "require_command"), patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 31]):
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
                    patch.object(verify.time, "monotonic", side_effect=[0, 31]):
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
                    patch.object(verify.time, "monotonic", side_effect=[0, 31]):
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
                patch.object(verify.time, "monotonic", side_effect=[0, 31]):
            run.side_effect = self.kubectl(slices=dual_stack)
            verify.wait_for_endpoint("payment", 2)

        duplicate_only = [
            self.endpoint_slice(self.endpoint("a", addresses=("10.0.0.1",))),
            self.endpoint_slice(self.endpoint("a", addresses=("fd00::1",))),
        ]
        with patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 31]):
            run.side_effect = self.kubectl(slices=duplicate_only)
            with self.assertRaises(SystemExit):
                verify.wait_for_endpoint("payment", 2)

    def test_verify_success_path_uses_dev_default_context(self):
        with patch.dict(os.environ, {"APP_ENV": "dev"}, clear=True), \
                patch.object(common, "require_command"), patch.object(common, "run") as run, \
                patch.object(verify.time, "monotonic", side_effect=[0, 31]):
            run.side_effect = self.kubectl(
                replicas=1,
                slices=[self.endpoint_slice(self.endpoint("only"))],
            )
            with patch("sys.stdout", new_callable=io.StringIO) as output:
                verify.main(["payment"])
            self.assertIn("PASS", output.getvalue())
            commands = [[str(arg) for arg in call.args[0]] for call in run.call_args_list]
            self.assertEqual(len(commands), 3)
            for command in commands:
                self.assertEqual(
                    command[:5], ["kubectl", "--context", "orbstack", "-n", common.NAMESPACE]
                )


if __name__ == "__main__":
    unittest.main()
