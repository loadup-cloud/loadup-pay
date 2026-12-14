"""Offline checks for release grouping and replica readiness. No cluster required."""
import copy
import json
import os
import tempfile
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
        def endpoint(uid, terminating=False):
            return {"targetRef": {"uid": uid}, "addresses": ["127.0.0.1"],
                    "conditions": {"ready": True, "terminating": terminating}}

        with patch.object(common, "run") as run, patch.object(common, "kube_context", return_value="test"), \
                patch.object(verify.time, "monotonic", side_effect=[0, 31]):
            run.return_value.stdout = json.dumps({"items": [{"endpoints": [
                endpoint("one"), endpoint("one"), endpoint("two", True)]}]})
            with self.assertRaises(SystemExit):
                verify.wait_for_endpoint("payment")


if __name__ == "__main__":
    unittest.main()
