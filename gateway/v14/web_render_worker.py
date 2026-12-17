"""Offline Crawl4AI worker. Launch only inside the operator's network-isolated sandbox."""
import asyncio
import contextlib
import json
import sys


async def render(html):
    from crawl4ai import AsyncWebCrawler, BrowserConfig, CrawlerRunConfig, CacheMode
    async with AsyncWebCrawler(config=BrowserConfig(headless=True, verbose=False)) as crawler:
        result = await crawler.arun(url="raw:" + html, config=CrawlerRunConfig(cache_mode=CacheMode.BYPASS))
        if not result.success:
            raise ValueError("render failed")
        return str(result.markdown)[:60000]


def main():
    raw = sys.stdin.buffer.read(5 * 1024 * 1024 + 1)
    if len(raw) > 5 * 1024 * 1024:
        raise ValueError("input too large")
    value = json.loads(raw)
    if not isinstance(value.get("html"), str):
        raise ValueError("invalid input")
    # SDK progress output must not corrupt the protocol.
    with contextlib.redirect_stdout(sys.stderr):
        text = asyncio.run(render(value["html"]))
    sys.stdout.write(json.dumps({"text": text}, ensure_ascii=False))


if __name__ == "__main__":
    main()
