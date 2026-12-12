from datetime import datetime, timezone
from email.utils import format_datetime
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

    def test_honors_numeric_retry_after_within_wait_cap(self):
        payload = b"verified model payload"
        for header, expected_delay in (("1", 1), ("60", 60), ("00030", 30)):
            with self.subTest(header=header), tempfile.TemporaryDirectory() as temporary:
                target = Path(temporary) / "model.bin"
                with mock.patch.object(ASR.urllib.request, "urlopen", side_effect=[
                    self.rate_limited(header), io.BytesIO(payload),
                ]) as open_url, mock.patch.object(ASR.time, "sleep") as sleep:
                    ASR.checked_download(self.record(payload), target)
                self.assertEqual(open_url.call_count, 2)
                sleep.assert_called_once_with(expected_delay)
                self.assertEqual(target.read_bytes(), payload)

    def test_rounds_http_date_delay_up_without_retrying_early(self):
        payload = b"verified model payload"
        retry_at = datetime.fromtimestamp(1_800_000_020, timezone.utc)
        headers = (
            format_datetime(retry_at, usegmt=True),
            retry_at.strftime("%A, %d-%b-%y %H:%M:%S GMT"),
            f"{retry_at:%a %b} {retry_at.day:2d} {retry_at:%H:%M:%S %Y}",
        )
        for header in headers:
            with self.subTest(header=header), tempfile.TemporaryDirectory() as temporary:
                target = Path(temporary) / "model.bin"
                with mock.patch.object(ASR.urllib.request, "urlopen", side_effect=[
                    self.rate_limited(header), io.BytesIO(payload),
                ]) as open_url, mock.patch.object(ASR.time, "sleep") as sleep, \
                        mock.patch.object(ASR.time, "time", return_value=1_800_000_000.25):
                    ASR.checked_download(self.record(payload), target)
                self.assertEqual(open_url.call_count, 2)
                sleep.assert_called_once_with(20)
                self.assertEqual(target.read_bytes(), payload)

    def test_refuses_server_minimum_beyond_cap_without_followup(self):
        payload = b"verified model payload"
        cases = (
            ("just_over_cap", "61"),
            ("two_minutes", "120"),
            ("future_date", format_datetime(datetime.fromtimestamp(1_800_000_061, timezone.utc), usegmt=True)),
            ("large_integer", "9" * 5000),
        )
        for label, header in cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as temporary:
                target = Path(temporary) / "model.bin"
                refused = self.rate_limited(header)
                with mock.patch.object(ASR.urllib.request, "urlopen", side_effect=[
                    refused, io.BytesIO(payload),
                ]) as open_url, mock.patch.object(ASR.time, "sleep") as sleep, \
                        mock.patch.object(ASR.time, "time", return_value=1_800_000_000.25):
                    with self.assertRaises(urllib.error.HTTPError) as caught:
                        ASR.checked_download(self.record(payload), target)
                self.assertIs(caught.exception, refused)
                self.assertEqual(open_url.call_count, 1)
                sleep.assert_not_called()
                self.assertFalse(target.exists())

    def test_retry_exhaustion_preserves_the_last_error(self):
        payload = b"verified model payload"
        errors = [self.rate_limited() for _ in range(4)]
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / "model.bin"
            with mock.patch.object(ASR.urllib.request, "urlopen", side_effect=errors) as open_url, \
                    mock.patch.object(ASR.time, "sleep") as sleep:
                with self.assertRaises(urllib.error.HTTPError) as caught:
                    ASR.checked_download(self.record(payload), target)
            self.assertIs(caught.exception, errors[-1])
            self.assertEqual(open_url.call_count, 4)
            self.assertEqual(sleep.call_args_list, [mock.call(0)] * 3)
            self.assertFalse(target.exists())

    def test_missing_or_invalid_header_keeps_bounded_backoff(self):
        payload = b"verified model payload"
        for header in (None, "unparseable", "-1"):
            with self.subTest(header=header), tempfile.TemporaryDirectory() as temporary:
                target = Path(temporary) / "model.bin"
                errors = [self.rate_limited(header) for _ in range(4)]
                with mock.patch.object(ASR.urllib.request, "urlopen", side_effect=errors) as open_url, \
                        mock.patch.object(ASR.time, "sleep") as sleep:
                    with self.assertRaises(urllib.error.HTTPError) as caught:
                        ASR.checked_download(self.record(payload), target)
                self.assertIs(caught.exception, errors[-1])
                self.assertEqual(open_url.call_count, 4)
                self.assertEqual(sleep.call_args_list, [mock.call(2), mock.call(4), mock.call(8)])
                self.assertFalse(target.exists())

    def test_retry_does_not_publish_or_retry_invalid_payload(self):
        payload = b"verified model payload"
        cases = (("sha256", b"x" * len(payload)), ("truncated", payload[:-1]), ("too_large", payload + b"x"))
        for label, received in cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as temporary:
                target = Path(temporary) / "model.bin"
                previous = b"previous invalid cached bytes"
                target.write_bytes(previous)
                with mock.patch.object(ASR.urllib.request, "urlopen", side_effect=[
                    self.rate_limited(), io.BytesIO(received),
                ]) as open_url, mock.patch.object(ASR.time, "sleep") as sleep:
                    with self.assertRaisesRegex(ValueError, "Native ASR dependency"):
                        ASR.checked_download(self.record(payload), target)
                self.assertEqual(open_url.call_count, 2)
                sleep.assert_called_once_with(0)
                self.assertEqual(target.read_bytes(), previous)


if __name__ == "__main__":
    unittest.main()
