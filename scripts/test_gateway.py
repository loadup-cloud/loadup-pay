"""Offline Helm checks for Pay gateway and workload ingress boundaries."""

import copy
import tempfile
from pathlib import Path
import unittest

import yaml

import gateway


class GatewayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.values = gateway.PAY_ROOT / "deploy/gateway/values-local.yaml"
        _, cls.resources = gateway.render_charts(cls.values)
        cls.applications = gateway.source_manifest()

    def test_local_edge_and_four_business_gateways(self):
        gateway.validate(self.resources, self.applications)
        for kind, count in (("Gateway", 5), ("EnvoyProxy", 5), ("ClientTrafficPolicy", 4),
                            ("NetworkPolicy", 4), ("TLSRoute", 4), ("TCPRoute", 1),
                            ("ReferenceGrant", 2), ("Deployment", 0), ("ConfigMap", 0), ("Service", 0)):
            self.assertEqual(sum(obj["kind"] == kind for obj in self.resources), count, kind)

    def test_independent_gateways_without_edge(self):
        values = yaml.safe_load(self.values.read_text())
        del values["orbStackEdge"]
        for entry in values["gateways"].values():
            del entry["serviceType"]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "values.yaml"
            path.write_text(yaml.safe_dump(values))
            releases, resources = gateway.render_charts(path)
        gateway.validate(resources, self.applications)
        self.assertEqual(len(releases), 1)
        self.assertEqual(sum(obj["kind"] == "Gateway" for obj in resources), 4)
        self.assertFalse(any(obj["kind"] in ("NetworkPolicy", "TLSRoute", "TCPRoute") for obj in resources))

    def test_reject_edge_drift(self):
        for kind, name, change in (
            ("Gateway", "loadup-edge", lambda s: s["listeners"][0]["tls"].update(mode="Terminate")),
            ("TLSRoute", "loadup-edge-api", lambda s: s.update(hostnames=["admin.k8s.orb.local"])),
            ("TCPRoute", "loadup-edge-redirect", lambda s: s["rules"][0]["backendRefs"][0].update(port=443)),
            ("NetworkPolicy", "loadup-pay-admin-from-edge", lambda s: s["ingress"][0].pop("from")),
            ("BackendTrafficPolicy", "loadup-edge-admin", lambda s: s["proxyProtocol"].update(version="V1")),
            ("ClientTrafficPolicy", "loadup-pay-admin-client", lambda s: s["proxyProtocol"].update(optional=True)),
            ("ReferenceGrant", "loadup-edge-tlsroute", lambda s: s["to"][0].pop("name")),
        ):
            with self.subTest(kind=kind, name=name):
                resources = copy.deepcopy(self.resources)
                obj = next(r for r in resources if r["kind"] == kind and r["metadata"]["name"] == name)
                change(obj["spec"])
                with self.assertRaises(SystemExit):
                    gateway.validate(resources, self.applications)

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
