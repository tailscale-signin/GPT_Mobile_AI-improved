from pathlib import Path
import runpy
import unittest
import xml.etree.ElementTree as ET

probe = runpy.run_path(str(Path(__file__).resolve().parents[1] / "validation/check_photo_live.py"))


class PhotoLiveVerificationTest(unittest.TestCase):
    def report(self):
        root = ET.Element("testsuite")
        ET.SubElement(root, "testcase", name="everySourceReturnsADecodablePreview")
        ET.SubElement(root, "system-err").text = "\n".join(
            f"{source} PASS 3 candidates, preview 1536x864 "
            "PRO native=1920x1080 displayed=1536x864 score=9 marked=false "
            "ULTRA native=1920x1080 displayed=1920x1080 score=10 marked=false [HTTP 200, HTTP 200]"
            for source in sorted(probe["SOURCES"])
        )
        return root

    def test_gateway_requires_the_complete_provider_set(self):
        engines = ["google images", "bing images", "brave.images", "duckduckgo images", "google cse images", "qwant images"]
        verify = probe["verify_gateway_engines"]
        verify(reversed(engines))
        for invalid in ([], engines[:-1], engines + ["unknown"], engines[:-1] + [engines[0]], engines + [engines[0]]):
            with self.subTest(engines=invalid), self.assertRaises(ValueError):
                verify(invalid)

    def test_gateway_requires_provider_identity_and_real_preview_bytes(self):
        verify = probe["verify_gateway_previews"]
        engine = "bing images"
        row = {"preview": "YWJj"}
        valid = {"engine": engine, "results": [row]}

        def matches(mime, data):
            return mime == "image/png" and data == b"abc"

        self.assertEqual(verify(engine, valid, matches), 1)
        self.assertEqual(verify(engine, dict(valid, results=[row, row]), matches), 2)
        with self.assertRaises(ValueError):
            verify("brave.images", valid, matches)
        for rows in ([], None, [row] * 3, [{}], [row, None], [{"preview": "!"}],
                     [{"preview": "YQ=="}], [{"preview": "A" * 409601}]):
            with self.subTest(count=len(rows) if rows else 0), self.assertRaises(ValueError):
                verify(engine, dict(valid, results=rows), matches)

    def test_complete(self):
        probe["verify"](self.report())

    def test_rejects_missing_modes_blank_images_and_lost_resolution(self):
        for old, new in ((" ULTRA ", " PRO "), ("score=9", "score=0"),
                         ("displayed=1536x864", "displayed=960x540"),
                         ("displayed=1920x1080", "displayed=1080x1921"),
                         ("native=1920x1080", "native=4000x4000")):
            root = self.report()
            root[1].text = root[1].text.replace(old, new, 1)
            with self.subTest(new=new), self.assertRaises(ValueError):
                probe["verify"](root)

    def test_accepts_rotated_and_source_limited_images_without_enlarging(self):
        root = self.report()
        root[1].text = root[1].text.replace("native=1920x1080 displayed=1536x864", "native=1080x1920 displayed=1536x864")
        root[1].text = root[1].text.replace("native=1920x1080 displayed=1920x1080", "native=320x180 displayed=320x180")
        probe["verify"](root)

    def test_skipped_failed_missing_or_partial(self):
        for status in ("skipped", "error", "failure"):
            root = self.report()
            ET.SubElement(root[0], status)
            with self.assertRaises(ValueError):
                probe["verify"](root)
        for bad in ("", "BRAVE PASS 0 candidates, preview 1x1 ", "BRAVE PASS 1 candidates, preview 0x0 ",
                    "BRAVE FAIL search", "GOOGLE PASS 1 candidates, preview 2x2 "):
            root = self.report()
            root[1].text = "\n".join(bad if line.startswith("BRAVE ") else line for line in root[1].text.splitlines())
            with self.assertRaises(ValueError):
                probe["verify"](root)
