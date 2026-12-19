"""Offline browser renderers. The operator launcher owns OS isolation and cleanup."""
import asyncio
import contextlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import sys
import threading


async def crawl4ai_render(html):
    from crawl4ai import AsyncWebCrawler, BrowserConfig, CrawlerRunConfig, CacheMode
    async with AsyncWebCrawler(config=BrowserConfig(headless=True, verbose=False)) as crawler:
        result = await crawler.arun(url="raw:" + html, config=CrawlerRunConfig(cache_mode=CacheMode.BYPASS))
        if not result.success:
            raise ValueError("render failed")
        return str(result.markdown)[:60000]


async def crawlee_render(html):
    from crawlee.crawlers import PlaywrightCrawler
    body = html.encode("utf-8")
    class LocalPage(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path != "/":
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Security-Policy",
                             "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'none'")
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), LocalPage)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    text = []
    try:
        crawler = PlaywrightCrawler(headless=True, max_requests_per_crawl=1, max_request_retries=0)

        @crawler.router.default_handler
        async def handle(context):
            text.append((await context.page.locator("body").inner_text())[:60000])

        await crawler.run([f"http://127.0.0.1:{server.server_port}/"])
        if not text:
            raise ValueError("render failed")
        return text[0]
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=1)


def main():
    raw = sys.stdin.buffer.read(5 * 1024 * 1024 + 1)
    if len(raw) > 5 * 1024 * 1024:
        raise ValueError("input too large")
    value = json.loads(raw)
    if not isinstance(value.get("html"), str):
        raise ValueError("invalid input")
    backend = sys.argv[1] if len(sys.argv) > 1 else "crawl4ai_offline"
    render = {"crawl4ai_offline": crawl4ai_render, "crawlee_offline": crawlee_render}[backend]
    # SDK progress output must not corrupt the protocol.
    with contextlib.redirect_stdout(sys.stderr):
        text = asyncio.run(render(value["html"]))
    sys.stdout.write(json.dumps({"text": text}, ensure_ascii=False))


if __name__ == "__main__":
    main()
