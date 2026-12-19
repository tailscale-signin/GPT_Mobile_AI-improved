"""Parse captured artifacts in cancellable child processes; parsers never fetch URLs."""
from __future__ import annotations

import importlib.metadata
import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin, urlsplit

from .contracts import CrawlerError, canonical_json, digest, require, url_identity
from .intelligence import http_freshness

PINS = {"trafilatura": "2.3.1", "crawl4ai": "0.9.5", "scrapling": "0.5", "docling": "2.129.0"}


def archive_provenance(requested_url, resolved_url):
    """Classify explicit Wayback replay URLs without rewriting or fetching another URL."""
    import re
    from datetime import datetime, timezone

    def replay(url):
        parsed = urlsplit(url)
        if parsed.hostname != "web.archive.org":
            return None
        match = re.fullmatch(r"/web/([0-9]{1,14})(id_)?/(https?://.+)", parsed.path)
        if not match:
            return None
        original = match.group(3) + ("?" + parsed.query if parsed.query else "")
        try:
            original = url_identity(original)
        except CrawlerError:
            return None
        return match.group(1), match.group(2), original

    requested, resolved = replay(requested_url), replay(resolved_url)
    if not requested and not resolved:
        require(not any(urlsplit(url).hostname == "web.archive.org" and urlsplit(url).path.startswith("/web/") for url in (requested_url, resolved_url)),
                "Archive index or unsupported replay URL is not dated source evidence.", "SOURCE_CHANGED")
        return None
    require(requested is not None and resolved is not None, "Archive replay identity could not be retained.", "SOURCE_CHANGED")
    timestamp, modifier, original = resolved
    require(len(timestamp) == 14, "Archive did not identify a dated capture.", "SOURCE_CHANGED")
    try:
        capture = datetime.strptime(timestamp, "%Y%m%d%H%M%S").replace(tzinfo=timezone.utc)
    except ValueError:
        raise CrawlerError("SOURCE_CHANGED", "Archive returned an invalid capture timestamp.") from None
    require(original == requested[2], "Archive redirected to a different original source.", "SOURCE_CHANGED")
    return {"kind": "archive", "provider": "internet_archive_wayback",
            "originalUrl": original, "requestedReplayUrl": requested_url,
            "resolvedReplayUrl": resolved_url, "requestedTimestamp": requested[0],
            "resolvedTimestamp": timestamp, "captureTime": capture.isoformat(),
            "captureTimeBasis": "resolved_replay_url", "rawReplayRequested": modifier == "id_",
            "liveContentVerified": False}


def installed_version(name):
    try:
        return importlib.metadata.version(name)
    except importlib.metadata.PackageNotFoundError:
        return None


class MetadataParser(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.links, self.title, self.in_title, self.password = [], [], False, False
        self.script_count = 0

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        if tag == "a" and attributes.get("href"):
            self.links.append(attributes["href"])
        if tag == "title":
            self.in_title = True
        if tag == "script":
            self.script_count += 1
        if tag == "input" and attributes.get("type", "").lower() == "password":
            self.password = True

    def handle_endtag(self, tag):
        if tag == "title":
            self.in_title = False

    def handle_data(self, data):
        if self.in_title:
            self.title.append(data)


class Extractor:
    def __init__(self, max_output_bytes=8 * 1024 * 1024, timeout=25, enable_ocr=False, enable_crawl4ai_markdown=False):
        self.max_output_bytes, self.timeout, self.enable_ocr = max_output_bytes, timeout, enable_ocr
        self.enable_crawl4ai_markdown = enable_crawl4ai_markdown

    def html_candidates(self):
        # These are parsers of the same retained artifact, not network readers.
        candidates = ["trafilatura", "scrapling"]
        if self.enable_crawl4ai_markdown:
            candidates.append("crawl4ai")
        return [engine for engine in candidates if installed_version(engine) == PINS[engine]]

    def _html_text(self, artifact, cancelled):
        for engine in self.html_candidates():
            require(not cancelled.is_set(), "Extraction cancelled.", "CANCELLED")
            try:
                text = self._process(artifact, engine, cancelled)
            except CrawlerError as error:
                if error.code not in {"PARSE_FAILED", "ENGINE_UNAVAILABLE"}:
                    raise
                continue
            if text.strip():
                return text, engine, PINS[engine]
        return "", None, None

    def ocr_ready(self):
        if not self.enable_ocr or not shutil.which("pdftoppm") or not shutil.which("tesseract"):
            return False
        try:
            languages = subprocess.run(["tesseract", "--list-langs"], capture_output=True, timeout=3, check=True).stdout.decode()
            return "eng" in languages.splitlines()
        except (OSError, subprocess.SubprocessError):
            return False

    def health(self):
        versions = {name: installed_version(name) for name in PINS}
        return {"versions": versions, "requiredVersions": PINS, "htmlReady": bool(self.html_candidates()),
                "htmlCandidateEngines": self.html_candidates(),
                "crawl4aiMarkdownConfigured": self.enable_crawl4ai_markdown,
                "crawl4aiMarkdownInstalled": versions["crawl4ai"] == PINS["crawl4ai"],
                "crawl4aiMarkdownMode": "captured_bytes_only",
                "pdfTextReady": shutil.which("pdftotext") is not None,
                "jsonReady": True, "jsonMode": "captured_bytes_only",
                "csvReady": True, "xmlDiscoveryReady": True, "xmlDiscoveryMode": "captured_bytes_only",
                "archiveReplayMode": "explicit_wayback_url_only", "archiveAutomaticFallback": False,
                "browserReady": False, "browserReason": "Metered browser egress qualification pending",
                "ocrReady": self.ocr_ready(), "ocrReason": "Opt-in English OCR; requires local pdftoppm, Tesseract and eng traineddata; at most three pages",
                "ocrPageLimit": 3, "ocrLanguage": "eng"}

    def extract(self, response, scope, cancelled):
        if response.status == 402:
            raise CrawlerError("SOURCE_PAYMENT_REQUIRED", "The source requires payment; no alternate access will be attempted.")
        if response.status in (401, 403, 407, 451):
            raise CrawlerError("LOGIN_REQUIRED", "The source requires access that this reader does not have.")
        if response.status == 429:
            raise CrawlerError("RATE_LIMITED", "The source rate limit was reached.")
        require(200 <= response.status < 300, "The source returned an unsuccessful HTTP status.", "HTTP_ERROR")
        mime = response.headers.get("content-type", "").split(";", 1)[0].strip().lower()
        provenance = archive_provenance(response.requested_url, response.resolved_url)
        metadata = MetadataParser()
        ocr_used = False
        discovery_only = False
        discovered_links = []
        if response.body.startswith(b"%PDF-"):
            method, engine, version = "pdf_text", "pdftotext", "system"
            text = self._process(response.body, "pdf", cancelled)
            if not text.strip() and self.enable_ocr:
                require(self.ocr_ready(), "Install pdftoppm, Tesseract and its local English language data.", "ENGINE_UNAVAILABLE")
                text = self._process(response.body, "ocr", cancelled)
                method, engine, version, ocr_used = "pdf_ocr", "tesseract", "system", True
            limitations = ["OCR covers at most the first three pages and may misread characters, numbers and tables."] if ocr_used else ["PDF text is limited to the first 200 pages; total page count, layout, tables, figures and supplements have not been verified."]
        elif mime in ("text/html", "application/xhtml+xml") or response.body.lstrip().lower().startswith((b"<!doctype html", b"<html")):
            html = response.body.decode("utf-8", errors="replace")
            metadata.feed(html)
            title = " ".join(metadata.title).strip().lower()
            require(not (metadata.password and any(word in title for word in ("log in", "login", "sign in", "access"))), "The returned page is a login wall.", "LOGIN_REQUIRED")
            require(not any(word in title for word in ("verify you are human", "just a moment", "access denied")), "The source returned an access challenge.", "BLOCKED")
            require(bool(self.html_candidates()), "Install a pinned local HTML extraction component.", "ENGINE_UNAVAILABLE")
            method = "html"
            text, engine, version = self._html_text(response.body, cancelled)
            if engine == "crawl4ai":
                method = "html_markdown"
            if not text.strip() and metadata.script_count:
                raise CrawlerError("ENGINE_UNAVAILABLE", "This page needs rendering; the metered browser component is not ready.")
            limitations = ["Extraction completeness and scientific quality have not been appraised."]
        elif mime == "application/json" or mime.endswith("+json"):
            require(not response.truncated, "A truncated JSON artifact cannot be validated as a complete document.", "PARSE_FAILED")
            method, engine, version = "structured_json", "json", "1"
            text = self._process(response.body, engine, cancelled)
            limitations = ["JSON syntax was validated; schema, field semantics and factual quality were not independently verified."]
        elif mime in ("text/csv", "application/csv", "text/tab-separated-values"):
            require(not response.truncated, "A truncated table cannot be validated as a complete document.", "PARSE_FAILED")
            method, engine, version = "structured_table", "tsv" if mime == "text/tab-separated-values" else "csv", "1"
            text = self._process(response.body, engine, cancelled)
            limitations = ["Delimited text syntax was checked; column meanings, units and factual quality were not verified."]
        elif mime in ("application/rss+xml", "application/atom+xml", "application/xml", "text/xml") or mime.endswith("+xml"):
            require(not response.truncated, "A truncated XML artifact cannot be validated.", "PARSE_FAILED")
            extracted = json.loads(self._process(response.body, "xml", cancelled))
            text, discovered_links = extracted["text"], extracted["links"]
            discovery_only = extracted["discoveryOnly"]
            method, engine, version = extracted["method"], "xml", "1"
            limitations = (["This feed or sitemap is a discovery index, not a complete article or verification of its linked sources."]
                           if discovery_only else ["XML syntax was checked; schema and factual quality were not verified."])
        elif mime in ("text/plain", "text/markdown", "text/x-markdown"):
            method, engine, version = ("markdown" if mime != "text/plain" else "plain_text"), "utf8", "1"
            text = response.body.decode("utf-8", errors="replace")
            limitations = ["Source completeness has not been independently verified."]
        else:
            raise CrawlerError("UNSUPPORTED_FORMAT", "The captured artifact has no supported extraction route.")
        text = text.strip()
        require(bool(text), "No readable text was recovered; OCR or another permitted format may be needed.", "PARSE_FAILED")
        require(not cancelled.is_set(), "Extraction cancelled.", "CANCELLED")
        links = []
        # A replay is historical evidence, not authorization to visit live links or other snapshots.
        for value in ([] if provenance else metadata.links + discovered_links):
            try:
                links.append(url_identity(urljoin(response.resolved_url, value)))
            except CrawlerError:
                continue
        if provenance:
            limitations.append("Historical archive replay; the recorded capture timestamp is taken from the resolved replay URL, not an independent attestation of live or archived content.")
        source = digest(canonical_json({"url": response.resolved_url, "scope": scope}))
        content_hash = digest(text)
        revision = digest(canonical_json({"source": source, "hash": content_hash, "engine": engine, "version": version, "method": method}))
        return {"schemaVersion": 1, "sourceId": source, "documentRevision": revision, "requestedUrl": response.requested_url,
                "resolvedUrl": response.resolved_url, "canonicalUrl": response.resolved_url,
                "fetchedAt": response.fetched_at, "httpStatus": response.status, "mimeType": mime, "language": None,
                "sourceKind": "archive" if provenance else "live", "archiveProvenance": provenance,
                "engine": engine, "engineVersion": version, "extractor": engine, "extractorVersion": version,
                "attemptIds": list(response.attempts), "acquisitionPolicy": response.acquisition_policy, "method": method, "retrievalStatus": "partial" if response.truncated or ocr_used else "readable",
                "coverage": {"fullText": None, "abstractOnly": None, "sections": [], "pages": [], "missingSections": [], "ocrUsed": ocr_used, "discoveryOnly": discovery_only, "limitations": limitations},
                "contentRef": f"crawler:revision:{revision}", "contentHash": content_hash, "title": " ".join(metadata.title).strip(),
                'httpCache': http_freshness(response.headers, response.fetched_at),
                "text": text, "storedCharacters": len(text), "characterUnit": "UNICODE_CODE_POINT_V1",
                "storedUtf16Length": len(text.encode("utf-16-le")) // 2, "storedUtf8Bytes": len(text.encode("utf-8")), "artifactHash": digest(response.body), "artifactBytes": len(response.body)}, list(dict.fromkeys(links))

    def _process(self, artifact, engine, cancelled):
        if engine == "ocr":
            require(self.ocr_ready(), "Optional offline OCR is unavailable.", "ENGINE_UNAVAILABLE")
        elif engine == "pdf":
            require(shutil.which("pdftotext") is not None, "Install the optional PDF text component.", "ENGINE_UNAVAILABLE")
        elif engine not in ("json", "csv", "tsv", "xml"):
            require(installed_version(engine) == PINS[engine], f"Install the pinned {engine} component.", "ENGINE_UNAVAILABLE")
        with tempfile.TemporaryDirectory(prefix="gptmobile-crawler-") as directory:
            source, target = Path(directory) / "artifact", Path(directory) / "text"
            source.write_bytes(artifact)
            source.chmod(0o600)
            command = [sys.executable, "-m", "crawler_server.extraction", engine, str(source), str(target)]
            # A dedicated process permits cancellation during CPU-bound extraction.
            process = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=(os.name == "posix"))
            deadline = time.monotonic() + self.timeout
            try:
                while process.poll() is None:
                    require(not cancelled.wait(0.05), "Extraction cancelled.", "CANCELLED")
                    require(time.monotonic() < deadline, "Extraction deadline reached.", "PARSE_TIMEOUT")
                    require(not target.exists() or target.stat().st_size <= self.max_output_bytes, "Extracted text exceeds the configured worker output bound.", "OUTPUT_LIMIT_EXCEEDED")
                require(process.returncode == 0 and target.is_file(), "The local extractor failed.", "PARSE_FAILED")
                require(target.stat().st_size <= self.max_output_bytes, "Extracted text exceeds the configured worker output bound.", "OUTPUT_LIMIT_EXCEEDED")
                return target.read_text(encoding="utf-8")
            finally:
                if process.poll() is None:
                    if os.name == "posix":
                        try:
                            os.killpg(process.pid, signal.SIGKILL)
                        except ProcessLookupError:
                            pass
                    else:
                        process.kill()
                process.wait()


def _worker(engine, source, target):
    if os.name == "posix":
        import resource
        resource.setrlimit(resource.RLIMIT_AS, (1024**3, 1024**3))
        resource.setrlimit(resource.RLIMIT_CPU, (25, 25))
        resource.setrlimit(resource.RLIMIT_FSIZE, (8 * 1024 * 1024, 8 * 1024 * 1024))
    if engine == "pdf":
        reader = shutil.which("pdftotext")
        if not reader:
            raise ValueError("PDF text worker unavailable")
        os.execv(reader, [reader, "-f", "1", "-l", "200", "-enc", "UTF-8", source, target])
    if engine == "ocr":
        # Local-only pipeline; no model downloads and no network-enabled document runtime.
        prefix = str(Path(target).parent / "page")
        subprocess.run(["pdftoppm", "-f", "1", "-l", "3", "-r", "120", "-scale-to", "1800", "-gray", "-png", source, prefix], check=True, timeout=12, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        with open(target, "w", encoding="utf-8") as output:
            for page in sorted(Path(target).parent.glob("page-*.png"))[:3]:
                result = subprocess.run(["tesseract", str(page), "stdout", "-l", "eng", "--psm", "3"], check=True, timeout=8, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
                if len(result.stdout) > 2 * 1024 * 1024:
                    raise ValueError("OCR output limit reached")
                output.write(result.stdout.decode("utf-8", errors="replace"))
                output.write("\n")
        return
    artifact = Path(source).read_bytes()
    if engine == "crawl4ai":
        # Never start AsyncWebCrawler, Playwright, a seeder, a remote service, or an LLM.
        # Defense in depth for Python-level network/process APIs, not an OS sandbox.
        def deny_external_io(event, args):
            if event.startswith("socket.") or event in {"subprocess.Popen", "os.system", "os.exec", "os.spawn", "os.posix_spawn", "os.fork", "os.forkpty"}:
                raise PermissionError("Captured Markdown extraction cannot dispatch external work")
        sys.addaudithook(deny_external_io)
        from crawl4ai.markdown_generation_strategy import DefaultMarkdownGenerator
        result = DefaultMarkdownGenerator().generate_markdown(
            artifact.decode("utf-8", errors="replace"),
            options={"ignore_links": True, "ignore_images": True},
            citations=False,
        )
        text = result.raw_markdown or ""
        if text.startswith(("Error converting HTML to markdown:", "Error in markdown generation:")):
            raise ValueError("Crawl4AI Markdown conversion failed")
    elif engine == "json":
        text = artifact.decode("utf-8-sig", errors="strict")
        def reject_nonfinite(value):
            raise ValueError("Non-standard JSON number")
        json.loads(text, parse_constant=reject_nonfinite)
    elif engine in ("csv", "tsv"):
        import csv
        import io
        text = artifact.decode("utf-8-sig", errors="strict")
        rows = csv.reader(io.StringIO(text, newline=""), delimiter="\t" if engine == "tsv" else ",", strict=True)
        if not any(any(field.strip() for field in row) for row in rows):
            raise ValueError("Empty delimited table")
        # Consume the remaining rows too: an early valid row cannot hide a malformed suffix.
        for _ in rows:
            pass
    elif engine == "xml":
        import re
        from xml.etree import ElementTree
        text = artifact.decode("utf-8-sig", errors="strict")
        if re.search(r"<!\s*(?:DOCTYPE|ENTITY)\b", text, re.IGNORECASE):
            raise ValueError("DTD and entity declarations are prohibited")
        root = ElementTree.fromstring(text)
        local = lambda tag: tag.rsplit("}", 1)[-1].lower()
        name = local(root.tag)
        links = []
        method = {"rss": "rss_index", "feed": "atom_index", "urlset": "sitemap_index", "sitemapindex": "sitemap_index"}.get(name, "structured_xml")
        if method == "sitemap_index":
            for child in root:
                if local(child.tag) not in ("url", "sitemap"):
                    continue
                for node in child:
                    if local(node.tag) == "loc" and node.text:
                        links.append(node.text.strip())
                        break
                if len(links) >= 1000:
                    break
        elif method == "rss_index":
            for channel in root:
                if local(channel.tag) != "channel":
                    continue
                for item in channel:
                    if local(item.tag) != "item":
                        continue
                    for node in item:
                        if local(node.tag) == "link" and node.text:
                            links.append(node.text.strip())
                            break
                    if len(links) >= 1000:
                        break
                if len(links) >= 1000:
                    break
        elif method == "atom_index":
            for entry in root:
                if local(entry.tag) != "entry":
                    continue
                for node in entry:
                    if local(node.tag) == "link" and node.get("rel", "alternate") == "alternate" and node.get("href"):
                        links.append(node.get("href"))
                        break
                if len(links) >= 1000:
                    break
        text = json.dumps({"text": text, "links": links, "discoveryOnly": method != "structured_xml", "method": method}, ensure_ascii=False)
    elif engine == "trafilatura":
        from trafilatura import extract
        text = extract(artifact, include_comments=False, include_tables=True, output_format="txt") or ""
    elif engine == "scrapling":
        from scrapling.parser import Selector
        text = Selector(artifact.decode("utf-8", errors="replace")).get_all_text(separator="\n", strip=True)
    else:
        raise ValueError("Unsupported local parser")
    Path(target).write_text(text, encoding="utf-8")


if __name__ == "__main__":
    _worker(*sys.argv[1:])
