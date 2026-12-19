import threading
import unittest

from crawler_server.contracts import CrawlerError, digest
from crawler_server.extraction import Extractor, PINS, installed_version
from crawler_server.network import CapturedResponse


class CapturedExtractionTest(unittest.TestCase):
    def response(self, body, mime="text/html"):
        return CapturedResponse("https://example.org/article", "https://example.org/article", 200,
                                {"content-type": mime}, body, ("physical-attempt",), fetched_at=1234.5)

    @unittest.skipUnless(installed_version("trafilatura") == PINS["trafilatura"], "Pinned HTML extractor not installed")
    def test_actual_html_worker_preserves_acquisition_identity_and_untrusted_text(self):
        article = ("This public research article describes a controlled observation of coastal water quality. "
                   "Its sampling protocol compares repeated measurements and records uncertainty. ") * 8
        html = ("<html><head><title>Coastal observations</title></head><body><nav>Menu</nav><main><article><h1>Study</h1><p>"
                + article + '</p><a href="/methods">Methods</a></article></main></body></html>').encode()
        document, links = Extractor().extract(self.response(html), "scope", threading.Event())
        self.assertIn("controlled observation", document["text"])
        self.assertEqual("trafilatura", document["engine"])
        self.assertEqual(1234.5, document["fetchedAt"])
        self.assertEqual(["physical-attempt"], document["attemptIds"])
        self.assertEqual(digest(document["text"]), document["contentHash"])
        self.assertIsNone(document["coverage"]["fullText"])
        self.assertEqual(["https://example.org/methods"], links)
        changed, _ = Extractor().extract(self.response(html.replace(b"water quality", b"water temperature")), "scope", threading.Event())
        self.assertNotEqual(document["documentRevision"], changed["documentRevision"])

    def test_structured_json_preserves_captured_text_without_network(self):
        body = b'{"sample":42,"items":[true,null]}'
        document, links = Extractor().extract(self.response(body, "application/json"), "scope", threading.Event())
        self.assertEqual(body.decode(), document["text"])
        self.assertEqual("structured_json", document["method"])
        self.assertEqual("json", document["engine"])
        self.assertEqual(digest(body), document["artifactHash"])
        self.assertEqual([], links)

    def test_invalid_json_is_not_published(self):
        for body in (b'{"unfinished":', b'{"invalid":NaN}'):
            with self.assertRaises(CrawlerError) as caught:
                Extractor().extract(self.response(body, "application/problem+json"), "scope", threading.Event())
            self.assertEqual("PARSE_FAILED", caught.exception.code)

    def test_captured_tables_and_markdown_preserve_text(self):
        for body, mime, method in (
            (b'name,value\n"A, B",42', "text/csv", "structured_table"),
            (b'name\tvalue\nA\t42', "text/tab-separated-values", "structured_table"),
            (b'# Source\n\nRetained paragraph.', "text/markdown", "markdown"),
        ):
            document, links = Extractor().extract(self.response(body, mime), "scope", threading.Event())
            self.assertEqual(body.decode(), document["text"])
            self.assertEqual(method, document["method"])
            self.assertEqual([], links)
            self.assertFalse(document["coverage"]["discoveryOnly"])

    def test_delimited_table_invalid_suffix_is_rejected(self):
        with self.assertRaises(CrawlerError) as caught:
            Extractor().extract(self.response(b'name,value\nA,42\n"unclosed', "text/csv"), "scope", threading.Event())
        self.assertEqual("PARSE_FAILED", caught.exception.code)

    def test_feed_and_sitemap_links_are_bounded_discovery_not_article_evidence(self):
        for body, mime, method, links in (
            (b'<rss><channel><item><link>https://example.org/news</link></item></channel></rss>', "application/rss+xml", "rss_index", ["https://example.org/news"]),
            (b'<feed xmlns="http://www.w3.org/2005/Atom"><entry><link href="/story"/><link rel="self" href="/entry"/></entry></feed>', "application/atom+xml", "atom_index", ["https://example.org/story"]),
            (b'<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"><url><loc>https://example.org/guide</loc></url></urlset>', "application/xml", "sitemap_index", ["https://example.org/guide"]),
        ):
            document, actual = Extractor().extract(self.response(body, mime), "scope", threading.Event())
            self.assertEqual(method, document["method"])
            self.assertTrue(document["coverage"]["discoveryOnly"])
            self.assertEqual(links, actual)
            self.assertEqual(body.decode(), document["text"])
        xml = ("<urlset>" + "".join(f"<url><loc>https://example.org/{i}</loc></url>" for i in range(1005)) + "</urlset>").encode()
        _, actual = Extractor().extract(self.response(xml, "text/xml"), "scope", threading.Event())
        self.assertEqual(1000, len(actual))

    def test_xml_entity_declarations_are_rejected_without_external_access(self):
        body = b'<!DOCTYPE rss [<!ENTITY external SYSTEM "file:///etc/passwd">]><rss>&external;</rss>'
        with self.assertRaises(CrawlerError) as caught:
            Extractor().extract(self.response(body, "application/rss+xml"), "scope", threading.Event())
        self.assertEqual("PARSE_FAILED", caught.exception.code)

    def test_wayback_replay_keeps_capture_and_retrieval_dates_separate(self):
        requested = "https://web.archive.org/web/20200101id_/https://example.org/article?q=1"
        resolved = "https://web.archive.org/web/20200102030405id_/https://example.org/article?q=1"
        response = CapturedResponse(requested, resolved, 200, {"content-type": "text/plain"},
                                    b"Historical observation.", ("attempt",), fetched_at=1800000000)
        document, links = Extractor().extract(response, "scope", threading.Event())
        self.assertEqual("archive", document["sourceKind"])
        self.assertEqual(1800000000, document["fetchedAt"])
        provenance = document["archiveProvenance"]
        self.assertEqual("2020-01-02T03:04:05+00:00", provenance["captureTime"])
        self.assertEqual("20200101", provenance["requestedTimestamp"])
        self.assertEqual("20200102030405", provenance["resolvedTimestamp"])
        self.assertEqual("https://example.org/article?q=1", provenance["originalUrl"])
        self.assertFalse(provenance["liveContentVerified"])
        self.assertEqual([], links)

    def test_wayback_rejects_changed_source_and_ambiguous_or_invalid_timestamp(self):
        from crawler_server.extraction import archive_provenance
        prefix = "https://web.archive.org/web/"
        original = "/https://example.org/article"
        requested = prefix + "20200101id_" + original
        for resolved in (prefix + "20200102030405id_/https://other.example/article",
                         prefix + "20209999030405id_" + original,
                         requested, "https://example.org/article"):
            with self.assertRaises(CrawlerError) as caught:
                archive_provenance(requested, resolved)
            self.assertEqual("SOURCE_CHANGED", caught.exception.code)
        wildcard = prefix + "*" + original
        with self.assertRaises(CrawlerError):
            archive_provenance(wildcard, wildcard)
        self.assertIsNone(archive_provenance("https://example.org/article", "https://example.org/article"))

    def test_payment_required_is_a_typed_source_refusal(self):
        response = CapturedResponse("https://example.org/article", "https://example.org/article", 402,
                                    {"content-type": "text/plain"}, b"Payment required", ("attempt",))
        with self.assertRaises(CrawlerError) as caught:
            Extractor().extract(response, "scope", threading.Event())
        self.assertEqual("SOURCE_PAYMENT_REQUIRED", caught.exception.code)

    def test_html_parser_fallback_uses_same_artifact_and_never_retries_cancellation(self):
        from unittest.mock import patch
        artifact = b"<html><main>Captured article</main></html>"
        extractor = Extractor(enable_crawl4ai_markdown=True)
        with patch.object(extractor, "html_candidates", return_value=["trafilatura", "scrapling", "crawl4ai"]), patch.object(
                extractor, "_process", side_effect=[CrawlerError("PARSE_FAILED", "Parser failed"), "", "# Captured article"]) as process:
            document, _ = extractor.extract(self.response(artifact), "scope", threading.Event())
            self.assertEqual("crawl4ai", document["engine"])
            self.assertEqual("html_markdown", document["method"])
            self.assertEqual(digest(artifact), document["artifactHash"])
            self.assertEqual(3, process.call_count)
            self.assertTrue(all(call.args[0] == artifact for call in process.call_args_list))
        with patch.object(extractor, "html_candidates", return_value=["trafilatura", "crawl4ai"]), patch.object(
                extractor, "_process", side_effect=CrawlerError("CANCELLED", "Cancelled")) as process:
            with self.assertRaises(CrawlerError) as caught:
                extractor.extract(self.response(artifact), "scope", threading.Event())
            self.assertEqual("CANCELLED", caught.exception.code)
            self.assertEqual(1, process.call_count)

    def test_crawl4ai_markdown_requires_explicit_opt_in_and_pinned_version(self):
        from unittest.mock import patch
        with patch("crawler_server.extraction.installed_version", side_effect=lambda name: PINS[name]):
            self.assertNotIn("crawl4ai", Extractor().html_candidates())
            self.assertIn("crawl4ai", Extractor(enable_crawl4ai_markdown=True).html_candidates())
        with patch("crawler_server.extraction.installed_version", return_value="unqualified"):
            self.assertEqual([], Extractor(enable_crawl4ai_markdown=True).html_candidates())

    @unittest.skipUnless(installed_version("crawl4ai") == PINS["crawl4ai"], "Optional pinned Crawl4AI not installed")
    def test_real_crawl4ai_worker_converts_captured_html_without_browser(self):
        artifact = b"<html><main><h1>Captured research</h1><p>Verified source text.</p></main></html>"
        text = Extractor(enable_crawl4ai_markdown=True)._process(artifact, "crawl4ai", threading.Event())
        self.assertIn("Captured research", text)
        self.assertIn("Verified source text", text)

    def test_login_wall_is_not_published_as_evidence(self):
        with self.assertRaises(CrawlerError) as caught:
            Extractor().extract(self.response(b'<html><title>Sign in</title><input type="password"></html>'), "scope", threading.Event())
        self.assertEqual("LOGIN_REQUIRED", caught.exception.code)

    def test_cancelled_extraction_never_publishes_plain_text(self):
        cancelled = threading.Event()
        cancelled.set()
        with self.assertRaises(CrawlerError) as caught:
            Extractor().extract(self.response(b"Retained text", "text/plain"), "scope", cancelled)
        self.assertEqual("CANCELLED", caught.exception.code)

class OfflineOcrTest(unittest.TestCase):
    def test_ocr_is_opt_in_and_capability_reports_its_bounds(self):
        health = Extractor().health()
        self.assertFalse(health["ocrReady"])
        self.assertEqual(3, health["ocrPageLimit"])
        self.assertFalse(health["browserReady"])

    @unittest.skipUnless(Extractor(enable_ocr=True).ocr_ready(), "Local OCR tools/data not installed")
    def test_real_scanned_pdf_retains_partial_and_ocr_provenance(self):
        import io
        try:
            from PIL import Image, ImageDraw, ImageFont
        except ImportError:
            self.skipTest("Pillow fixture generator unavailable")
        image = Image.new("RGB", (1400, 800), "white")
        draw = ImageDraw.Draw(image)
        font = ImageFont.truetype("DejaVuSans.ttf", 48)
        draw.text((70, 140), "Coastal research evidence", fill="black", font=font)
        draw.text((70, 230), "Observation sample count 42", fill="black", font=font)
        buffer = io.BytesIO()
        image.save(buffer, format="PDF", resolution=120)
        response = CapturedResponse("https://example.org/scan.pdf", "https://example.org/scan.pdf", 200,
                                    {"content-type": "application/pdf"}, buffer.getvalue(), ("attempt",), fetched_at=1234.5)
        document, _ = Extractor(enable_ocr=True).extract(response, "scope", threading.Event())
        self.assertIn("Coastal", document["text"])
        self.assertTrue(document["coverage"]["ocrUsed"])
        self.assertEqual("partial", document["retrievalStatus"])
        self.assertEqual("tesseract", document["engine"])
        self.assertIsNone(document["coverage"]["fullText"])
