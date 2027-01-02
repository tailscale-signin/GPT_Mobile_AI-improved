"""Regression coverage for canonical Gateway retention during job resolution."""
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import gateway_v13 as gateway


class CanonicalRetentionTests(unittest.TestCase):
    def test_explicit_job_uses_admitted_policy(self):
        job = {"conversation_retention": "full"}
        with patch.object(gateway, "ensure_gateway_job_loaded", return_value=job), \
                patch.object(gateway.device_store, "owns", return_value=True):
            result = gateway.resolve_root_job_id(
                {"gateway_job_id": "job-test"}, {}, conversation_retention="full"
            )
        self.assertEqual("job-test", result)

    def test_changed_policy_is_still_rejected(self):
        job = {"conversation_retention": "full"}
        with patch.object(gateway, "ensure_gateway_job_loaded", return_value=job), \
                patch.object(gateway.device_store, "owns", return_value=True):
            with self.assertRaises(gateway.GatewayContractError) as error:
                gateway.resolve_root_job_id(
                    {"gateway_job_id": "job-test"}, {}, conversation_retention="none"
                )
        self.assertEqual("job_retention_changed", error.exception.code)


if __name__ == "__main__":
    unittest.main()
