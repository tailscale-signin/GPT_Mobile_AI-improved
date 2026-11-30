"""Sopro candidate package integrity controls; no model downloads or inference."""
import hashlib
import importlib.util
import io
import json
from pathlib import Path
from urllib.error import HTTPError
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "sopro_assets", ROOT / "scripts/validation/prepare_sopro_litert_android.py")
ASSETS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(ASSETS)


class SoproLiteRtAssetsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.data = b"test candidate asset"
        self.entry = {"file": "graphs/example.tflite", "source": "graphs/example.tflite",
                      "bytes": len(self.data), "sha256": hashlib.sha256(self.data).hexdigest()}

    def test_pinned_inventory(self):
        rows = ASSETS.validate_manifest(json.loads(ASSETS.MANIFEST.read_text(encoding="utf-8")))
        self.assertEqual("a92f0dda86b17e3976756743af3a60fa81f7acc2", ASSETS.REVISION)
        self.assertEqual("b1d2073b8111950ebf35614f4fd70b01ddaac3fb", rows[0]["revision"])
        revisions = ASSETS.asset_revisions(rows)
        self.assertEqual("b1d2073b8111950ebf35614f4fd70b01ddaac3fb", revisions["contract.json"])
        self.assertEqual("a92f0dda86b17e3976756743af3a60fa81f7acc2", revisions["contract_r6.json"])
        self.assertEqual(21, len(rows))
        self.assertEqual(474013319, sum(row["bytes"] for row in rows))

    def test_no_download_without_opt_in(self):
        with self.assertRaisesRegex(ValueError, "Missing asset"):
            ASSETS.stage(self.root, self.entry, opener=lambda *a, **k: self.fail("network"))

    def test_correct_download_and_reuse(self):
        def response(url, timeout):
            self.assertIn(ASSETS.REVISION, url)
            return io.BytesIO(self.data)
        ASSETS.stage(self.root, self.entry, True, response)
        ASSETS.stage(self.root, self.entry, True, lambda *a, **k: self.fail("network"))
        self.assertEqual(self.data, (self.root / self.entry["file"]).read_bytes())

    def test_per_asset_revision_override_is_used(self):
        revision = "b1d2073b8111950ebf35614f4fd70b01ddaac3fb"
        entry = {**self.entry, "revision": revision}

        def response(url, timeout):
            self.assertIn("/resolve/" + revision + "/", url)
            self.assertNotIn("/resolve/" + ASSETS.REVISION + "/", url)
            return io.BytesIO(self.data)

        ASSETS.stage(self.root, entry, True, response)
        self.assertEqual(self.data, (self.root / entry["file"]).read_bytes())

    def test_http_error_identifies_pinned_asset_and_revision(self):
        def fail(url, timeout):
            raise HTTPError(url, 404, "Not Found", None, io.BytesIO(b""))

        with self.assertRaisesRegex(
            ValueError,
            "Asset download HTTP 404 for graphs/example.tflite at revision " + ASSETS.REVISION,
        ) as failure:
            ASSETS.stage(self.root, self.entry, True, fail)
        self.assertNotIn("signature=", str(failure.exception))
        self.assertFalse((self.root / self.entry["file"]).exists())
        self.assertFalse(list(self.root.rglob(".sopro-*")))

    def test_bad_download_is_not_installed(self):
        for data in (b"x", self.data + b"x", b"x" * len(self.data)):
            with self.subTest(data=data):
                with self.assertRaises(ValueError):
                    ASSETS.stage(self.root, self.entry, True, lambda *a, **k: io.BytesIO(data))
                self.assertFalse((self.root / self.entry["file"]).exists())
                self.assertFalse(list(self.root.rglob(".sopro-*")))

    def test_oversize_http_diagnostic_preserves_rejection_and_cleanup(self):
        response = io.BytesIO(self.data + b"x")
        response.headers = {"Content-Length": str(len(self.data) + 1), "Content-Type": "text/plain"}
        response.geturl = lambda: "https://example.invalid/asset?signature=not-for-logs"
        with self.assertRaisesRegex(ValueError, "Asset exceeds pinned length") as failure:
            ASSETS.stage(self.root, self.entry, True, lambda *a, **k: response)
        message = str(failure.exception)
        self.assertIn("content_length=" + str(len(self.data) + 1), message)
        self.assertIn("content_type=text/plain", message)
        self.assertIn("host=example.invalid", message)
        self.assertNotIn("not-for-logs", message)
        self.assertFalse((self.root / self.entry["file"]).exists())
        self.assertFalse(list(self.root.rglob(".sopro-*")))

    def test_corrupt_existing_asset_is_not_overwritten(self):
        path = self.root / self.entry["file"]
        path.parent.mkdir()
        path.write_bytes(b"wrong")
        with self.assertRaises(ValueError):
            ASSETS.stage(self.root, self.entry, True, lambda *a, **k: self.fail("network"))
        self.assertEqual(b"wrong", path.read_bytes())

    def test_path_escape_is_rejected(self):
        for name in ("../outside", "/outside", "C:/outside", "graphs\\outside"):
            with self.subTest(name=name):
                with self.assertRaises(ValueError):
                    ASSETS.destination(self.root, name)


if __name__ == "__main__":
    unittest.main()
