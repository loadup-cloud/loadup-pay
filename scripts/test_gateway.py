"""Offline Helm checks for Pay gateway and workload ingress boundaries."""

import copy
import subprocess
import unittest

import yaml

import gateway


class GatewayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        chart = gateway.PAY_ROOT / "deploy/gateway"
        rendered = subprocess.check_output(["helm", "template", "loadup-pay-gateway", str(chart),
                                            "-n", "loadup-pay", "-f", str(chart / "values-local.yaml")])
        cls.resources = [obj for obj in yaml.safe_load_all(rendered) if obj]
        cls.applications = gateway.source_manifest()

    def test_four_data_planes(self):
        gateway.validate(self.resources, self.applications)
        for kind in ("Gateway", "EnvoyProxy", "ClientTrafficPolicy"):
            self.assertEqual(sum(obj["kind"] == kind for obj in self.resources), 4)

    def test_route_drift_is_rejected(self):
        for name, change in (
            ("admin-access", lambda rule: rule.update(backendRefs=[{"name": "cashier", "port": 8080}])),
            ("api-orders", lambda rule: rule["matches"][0]["path"].update(type="PathPrefix")),
            ("callback-channel", lambda rule: rule["matches"][0].update(method="GET")),
            ("cashier-payments", lambda rule: rule.update(retry={"attempts": 2})),
        ):
            with self.subTest(name=name):
                resources = copy.deepcopy(self.resources)
                route = next(obj for obj in resources if obj["kind"] == "HTTPRoute" and
                             obj["metadata"]["name"] == "loadup-pay-" + name)
                change(route["spec"]["rules"][0])
                with self.assertRaises(SystemExit):
                    gateway.validate(resources, self.applications)
