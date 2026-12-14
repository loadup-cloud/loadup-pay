"""Offline checks for release grouping and replica readiness. No cluster required."""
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
