"""Offline checks for the static HTTP budget validator."""
import contextlib
import io
import tempfile
import unittest
from pathlib import Path

import http_budget

ROOT = Path(__file__).resolve().parent.parent


class HttpBudgetTest(unittest.TestCase):
    def setUp(self):
        self.loaded = http_budget.load(ROOT)
        self.metrics = http_budget.load_metrics(ROOT)

    def reject(self, *fragments):
        with self.assertRaises(http_budget.BudgetError) as caught:
            http_budget.validate(self.loaded)
        message = str(caught.exception)
        for fragment in fragments:
            self.assertIn(fragment, message)
        return message

    def reject_metrics(self, *fragments):
        with self.assertRaises(http_budget.BudgetError) as caught:
            http_budget.validate_metrics(self.metrics)
        message = str(caught.exception)
        for fragment in fragments:
            self.assertIn(fragment, message)
        return message

    def chain(self, acquire="250ms", connect="750ms", read="3s", outer="6s"):
        inner = self.loaded["productcenter"]["merchantcenter"]
        inner["acquire-timeout"] = acquire
        inner["connect-timeout"] = connect
        inner["read-timeout"] = read
        self.loaded["acquire"]["productcenter"]["read-timeout"] = outer

    def test_repository_configuration_leaves_positive_margin(self):
        self.assertGreater(http_budget.validate(self.loaded), 0)
        http_budget.validate_metrics(self.metrics)

    def test_http_histograms_require_both_metrics(self):
        del self.metrics["payment"]["percentiles-histogram"]["loadup.http.pool.acquire"]
        self.reject_metrics(
            "payment.management.metrics.distribution.percentiles-histogram.loadup.http.pool.acquire"
        )

    def test_http_histogram_flag_must_be_boolean_true(self):
        self.metrics["acquire"]["percentiles-histogram"]["loadup.http.calls"] = "true"
        self.reject_metrics("acquire.management.metrics.distribution.percentiles-histogram.loadup.http.calls")

    def test_http_buckets_must_increase_and_not_leak_value(self):
        self.metrics["productcenter"]["slo"]["loadup.http.calls"] = "100ms,50ms"
        message = self.reject_metrics(
            "productcenter.management.metrics.distribution.slo.loadup.http.calls"
        )
        self.assertNotIn("100ms,50ms", message)

    def test_http_bucket_tokens_must_parse_without_leaking_value(self):
        self.metrics["acquire"]["slo"]["loadup.http.pool.acquire"] = "1ms,bad-secret"
        message = self.reject_metrics(
            "acquire.management.metrics.distribution.slo.loadup.http.pool.acquire"
        )
        self.assertNotIn("bad-secret", message)

    def test_missing_client_is_rejected(self):
        del self.loaded["acquire"]["realtime"]
        self.reject("acquire.loadup.http.clients.realtime")

    def test_missing_field_is_rejected(self):
        del self.loaded["payment"]["limitcenter"]["read-timeout"]
        self.reject("payment.loadup.http.clients.limitcenter.read-timeout")

    def test_payment_callback_timeout_is_validated(self):
        del self.loaded["acquire"]["payment-callback"]["read-timeout"]
        self.reject("acquire.loadup.http.clients.payment-callback.read-timeout")

    def test_payment_callback_pool_route_limit_is_validated(self):
        self.loaded["acquire"]["payment-callback"]["max-connections-per-route"] = 21
        self.reject("acquire.loadup.http.clients.payment-callback.max-connections-per-route")

    def test_channel_profile_timeout_is_validated(self):
        del self.loaded["payment"]["alipay"]["connect-timeout"]
        self.reject("payment.loadup.http.clients.alipay.connect-timeout")

    def test_channel_profile_pool_route_limit_is_validated(self):
        self.loaded["payment"]["wechat-bill-download"]["max-connections-per-route"] = 9
        self.reject("payment.loadup.http.clients.wechat-bill-download.max-connections-per-route")

    def test_invalid_unit_is_rejected_without_leaking_value(self):
        self.loaded["acquire"]["payment"]["read-timeout"] = "8 seconds"
        message = self.reject("acquire.loadup.http.clients.payment.read-timeout")
        self.assertNotIn("8 seconds", message)

    def test_zero_is_rejected(self):
        self.loaded["acquire"]["limitcenter"]["connect-timeout"] = "0ms"
        message = self.reject("acquire.loadup.http.clients.limitcenter.connect-timeout")
        self.assertNotIn("0ms", message)

    def test_timeout_upper_bound_in_milliseconds_is_accepted(self):
        self.loaded["payment"]["limitcenter"]["read-timeout"] = "86400000ms"
        self.assertGreater(http_budget.validate(self.loaded), 0)

    def test_timeout_upper_bound_in_seconds_is_accepted(self):
        self.loaded["payment"]["limitcenter"]["read-timeout"] = "86400s"
        self.assertGreater(http_budget.validate(self.loaded), 0)

    def test_timeout_above_bound_is_rejected_without_leaking_value(self):
        self.loaded["payment"]["limitcenter"]["read-timeout"] = "86400001ms"
        message = self.reject("payment.loadup.http.clients.limitcenter.read-timeout")
        self.assertNotIn("86400001", message)

    def test_timeout_above_bound_in_seconds_is_rejected(self):
        self.loaded["payment"]["limitcenter"]["read-timeout"] = "86401s"
        message = self.reject("payment.loadup.http.clients.limitcenter.read-timeout")
        self.assertNotIn("86401s", message)

    def test_boolean_pool_limit_is_rejected(self):
        self.loaded["productcenter"]["limitcenter"]["max-connections"] = True
        message = self.reject("productcenter.loadup.http.clients.limitcenter.max-connections")
        self.assertNotIn("True", message)

    def test_pool_upper_bound_is_accepted(self):
        settings = self.loaded["payment"]["realtime"]
        settings["max-connections"] = 2_147_483_647
        settings["max-connections-per-route"] = 2_147_483_647
        self.assertGreater(http_budget.validate(self.loaded), 0)

    def test_pool_above_integer_bound_is_rejected_without_leaking_value(self):
        self.loaded["payment"]["realtime"]["max-connections"] = 2_147_483_648
        message = self.reject("payment.loadup.http.clients.realtime.max-connections")
        self.assertNotIn("2147483648", message)

    def test_per_route_above_integer_bound_is_rejected(self):
        settings = self.loaded["payment"]["realtime"]
        settings["max-connections"] = 2_147_483_647
        settings["max-connections-per-route"] = 2_147_483_648
        message = self.reject("payment.loadup.http.clients.realtime.max-connections-per-route")
        self.assertNotIn("2147483648", message)

    def test_per_route_pool_equal_to_total_is_accepted(self):
        settings = self.loaded["payment"]["acquire"]
        settings["max-connections"] = 5
        settings["max-connections-per-route"] = 5
        self.assertGreater(http_budget.validate(self.loaded), 0)

    def test_per_route_pool_above_total_is_rejected(self):
        settings = self.loaded["payment"]["acquire"]
        settings["max-connections"] = 5
        settings["max-connections-per-route"] = 6
        message = self.reject("payment.loadup.http.clients.acquire.max-connections-per-route")
        self.assertNotIn("6", message)

    def test_inner_acquire_timeout_counts_toward_budget(self):
        self.chain(acquire="1s", connect="250ms", read="250ms", outer="1s")
        self.reject("acquire.loadup.http.clients.productcenter.read-timeout")

    def test_inner_connect_timeout_counts_toward_budget(self):
        self.chain(acquire="250ms", connect="1s", read="250ms", outer="1s")
        self.reject("acquire.loadup.http.clients.productcenter.read-timeout")

    def test_inner_read_timeout_counts_toward_budget(self):
        self.chain(acquire="250ms", connect="250ms", read="1s", outer="1s")
        self.reject("acquire.loadup.http.clients.productcenter.read-timeout")

    def test_outer_timeout_sets_margin_independently(self):
        self.chain(acquire="250ms", connect="250ms", read="500ms", outer="2s")
        self.assertEqual(http_budget.validate(self.loaded), 1000)

    def test_inner_budget_equal_to_outer_is_rejected(self):
        self.chain(acquire="1s", connect="1s", read="2s", outer="4s")
        self.reject("acquire.loadup.http.clients.productcenter.read-timeout")

    def test_inner_budget_above_outer_is_rejected(self):
        self.chain(acquire="1s", connect="1s", read="3s", outer="4s")
        self.reject("acquire.loadup.http.clients.productcenter.read-timeout")

    def test_mixed_units_compute_concrete_margin(self):
        self.chain(acquire="1500ms", connect="1s", read="1s", outer="6s")
        self.assertEqual(http_budget.validate(self.loaded), 2500)

    def test_unreadable_yaml_does_not_echo_configuration(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = http_budget.config_path(root, "acquire")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("loadup: [unclosed\n  secret: topsecret-value\n", encoding="utf-8")
            with self.assertRaises(http_budget.BudgetError) as caught:
                http_budget.load(root)
        message = str(caught.exception)
        self.assertIn("acquire.loadup.http.clients: cannot be read", message)
        self.assertNotIn("topsecret-value", message)
        self.assertNotIn("unclosed", message)

    def test_cli_failure_does_not_echo_configuration(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = http_budget.config_path(root, "acquire")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("loadup: [unclosed\n  secret: topsecret-value\n", encoding="utf-8")
            stderr = io.StringIO()
            with contextlib.redirect_stderr(stderr):
                status = http_budget.main(root)
        self.assertEqual(status, 1)
        self.assertIn("cannot be read", stderr.getvalue())
        self.assertNotIn("topsecret-value", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
