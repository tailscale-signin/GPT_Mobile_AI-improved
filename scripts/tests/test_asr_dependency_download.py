import hashlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import urllib.error

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "local-kokoro-runtime/src/main/cpp/prepare_streaming_asr_dependencies.py"
SPEC = importlib.util.spec_from_file_location("asr_downloads_under_test", SOURCE)
ASR = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(ASR)


class AsrDependencyDownloadTest(unittest.TestCase):
    def record(self, payload):
        return {"url": "https://assets.example.test/model.bin", "bytes": len(payload),
                "sha256": hashlib.sha256(payload).hexdigest()}

    def rate_limited(self, retry_after="0"):
        return urllib.error.HTTPError(
            "https://assets.example.test/model.bin", 429, "Too Many Requests",
            {"Retry-After": retry_after}, None,
        )

    def test_retries_rate_limit_and_verifies_immutable_payload(self):
        payload = b"verified model payload"
        record = self.record(payload)
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / "model.bin"
            with mock.patch.object(ASR.urllib.request, "urlopen",
                                   side_effect=[self.rate_limited(), io.BytesIO(payload)]) as open_url, \
                    mock.patch.object(ASR.time, "sleep") as sleep:
                ASR.checked_download(record, target)
            self.assertEqual(open_url.call_count, 2)
            sleep.assert_called_once_with(0)
            self.assertEqual(target.read_bytes(), payload)

    def test_does_not_retry_nontransient_http_errors(self):
        payload = b"verified model payload"
        record = self.record(payload)
        denied = urllib.error.HTTPError(
            record["url"], 404, "Not Found", {}, None,
        )
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / "model.bin"
            with mock.patch.object(ASR.urllib.request, "urlopen", side_effect=denied) as open_url, \
                    mock.patch.object(ASR.time, "sleep") as sleep:
                with self.assertRaises(urllib.error.HTTPError):
                    ASR.checked_download(record, target)
            self.assertEqual(open_url.call_count, 1)
            sleep.assert_not_called()
            self.assertFalse(target.exists())


if __name__ == "__main__":
    unittest.main()
