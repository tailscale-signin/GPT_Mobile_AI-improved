"""Single-use, captured bytes only. The Gateway controls retrieval and accounting."""
import asyncio
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


MAX_BYTES = 2 * 1024 * 1024
MAX_TEXT = 60000
BROWSER_URL = 'https://snapshot.invalid/'


def _receipt(engine, text, engines, *, title='', links=(), partial=False):
    value = text.strip()
    if not value:
        return {}
    return {'text': value[:MAX_TEXT], 'title': title[:512], 'links': list(links)[:100],
            'backend': engine, 'engines': list(engines), 'partial': partial or len(value) > MAX_TEXT}


def _article(engine, body):
    if engine == 'trafilatura':
        from trafilatura import extract
        return extract(body, include_comments=False, include_tables=True, output_format='txt') or ''
    if engine == 'scrapling':
        from scrapling.parser import Selector
        return Selector(body.decode('utf-8', 'replace')).get_all_text(separator='\n', strip=True)
    if engine == 'readability':
        script = Path(__file__).with_name('article.cjs')
        result = subprocess.run(['node', '--max-old-space-size=192', str(script)], input=body,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=5, check=True)
        return result.stdout.decode('utf-8', 'replace')
    if engine == 'crawl4ai':
        from crawl4ai.markdown_generation_strategy import DefaultMarkdownGenerator
        doc = DefaultMarkdownGenerator().generate_markdown(
            body.decode('utf-8', 'replace'), citations=False, options={'ignore_links': True, 'ignore_images': True})
        text = doc.raw_markdown or ''
        return '' if text.startswith(('Error converting HTML', 'Error in markdown generation')) else text
    raise ValueError('Unsupported engine')


def _metadata(body):
    from scrapy.http import HtmlResponse
    page = HtmlResponse(url=BROWSER_URL, body=body)
    title = ' '.join(page.css('title::text').getall()).strip()
    links = list(dict.fromkeys(value.strip() for value in page.css('a::attr(href)').getall()
                               if value.strip() and len(value) <= 2048))[:100]
    return title, links


def html(body):
    # Resolve relative candidates only on the host, which knows the original URL.
    title, links = _metadata(body)
    engines = ['scrapy']
    if re.search(rb'<(?:table|pre|code)\b', body, re.I):
        order = ['crawl4ai', 'trafilatura', 'readability', 'scrapling']
    elif re.search(rb'(?:itemprop|data-product|class=["\'][^"\']*card)\b', body, re.I):
        order = ['scrapling', 'trafilatura', 'readability', 'crawl4ai']
    else:
        order = ['trafilatura', 'readability', 'scrapling', 'crawl4ai']
    best = {}
    for engine in order:
        try:
            text = _article(engine, body).strip()
        except Exception:
            # Parser failure never grants another acquisition.
            continue
        if not text:
            continue
        engines.append(engine)
        if len(text) > len(best.get('text', '')):
            best = _receipt(engine, text, engines, title=title, links=links)
        if len(text) >= 180:
            break
    if best:
        best['engines'] = engines
    return best


async def browser(body):
    from crawlee.crawlers import PlaywrightCrawler
    crawler = PlaywrightCrawler(
        headless=True, use_incognito_pages=True, fingerprint_generator=None,
        browser_launch_options={'chromium_sandbox': True},
        browser_new_context_options={'service_workers': 'block', 'accept_downloads': False},
        max_requests_per_crawl=1, max_request_retries=0)
    result = {}
    first = True

    async def route(request_route):
        nonlocal first
        request = request_route.request
        if first and request.url == BROWSER_URL and request.resource_type == 'document':
            first = False
            await request_route.fulfill(status=200, body=body, headers={
                'Content-Type': 'text/html; charset=utf-8',
                'Content-Security-Policy': "default-src 'none'; script-src 'unsafe-inline'; "
                                           "style-src 'unsafe-inline'; connect-src 'none'; "
                                           "base-uri 'none'; form-action 'none'; frame-src 'none'"})
        else:
            await request_route.abort()

    @crawler.pre_navigation_hook
    async def prepare(context):
        await context.page.context.route('**/*', route)

    @crawler.router.default_handler
    async def read(context):
        page = context.page
        await page.wait_for_timeout(180)
        if page.url != BROWSER_URL:
            return
        text = await page.locator('body').inner_text(timeout=3000)
        title = await page.title()
        result.update(_receipt('playwright', text, ['crawlee', 'playwright'], title=title, partial=True))

    await crawler.run([BROWSER_URL])
    return result


def _lines(source):
    from docling_parse.pdf_parser import DoclingPdfParser
    parser = DoclingPdfParser()
    pdf = parser.load(source)
    try:
        parts = []
        for number in range(1, min(200, pdf.number_of_pages()) + 1):
            lines = pdf.get_page(number).textline_cells
            parts.append('\n'.join(line.text for line in lines))
            if sum(map(len, parts)) > MAX_TEXT:
                break
        return '\f'.join(parts)
    finally:
        pdf.unload()


def _pdf_text(source):
    target = source.with_suffix('.txt')
    subprocess.run(['pdftotext', '-layout', '-f', '1', '-l', '200', '-enc', 'UTF-8', str(source), str(target)],
                   timeout=10, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    with target.open(encoding='utf8', errors='replace') as text:
        return text.read(MAX_TEXT + 1)


def _ocr(source):
    prefix = source.parent / 'page'
    subprocess.run(['pdftoppm', '-png', '-gray', '-scale-to', '1800', '-f', '1', '-l', '3', str(source), str(prefix)],
                   timeout=10, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    parts = []
    for page in sorted(source.parent.glob('page-*.png'))[:3]:
        run = subprocess.run(['tesseract', str(page), 'stdout', '-l', 'eng', '--psm', '6'],
                             timeout=8, check=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        parts.append(run.stdout.decode('utf8', 'replace'))
    return '\f'.join(parts)


def documents(body):
    if not body.startswith(b'%PDF-'):
        return {}
    with tempfile.TemporaryDirectory() as folder:
        source = Path(folder) / 'source.pdf'
        source.write_bytes(body)
        # Avoid speculative OCR unless both local text readers found no text.
        for engine, method in [('pdftotext', _pdf_text), ('docling-parse', _lines), ('tesseract', _ocr)]:
            try:
                text = method(source)
            except Exception:
                continue
            if text.strip():
                return _receipt(engine, text, [engine], partial=True)
    return {}


def _sample_pdf(marker):
    stream = ('BT /F1 24 Tf 40 100 Td (' + marker + ') Tj ET').encode()
    data = b'%PDF-1.4\n'
    offsets = []
    for item in [b'<</Type/Catalog/Pages 2 0 R>>', b'<</Type/Pages/Kids[3 0 R]/Count 1>>',
                 b'<</Type/Page/Parent 2 0 R/MediaBox[0 0 600 200]/Resources<</Font<</F1 4 0 R>>>>/Contents 5 0 R>>',
                 b'<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>',
                 b'<</Length ' + str(len(stream)).encode() + b'>>\nstream\n' + stream + b'\nendstream']:
        offsets.append(len(data))
        data += f'{len(offsets)} 0 obj\n'.encode() + item + b'\nendobj\n'
    start = len(data)
    data += b'xref\n0 6\n0000000000 65535 f \n'
    for offset in offsets:
        data += f'{offset:010d} 00000 n \n'.encode()
    return data + b'trailer\n<</Root 1 0 R/Size 6>>\nstartxref\n' + str(start).encode() + b'\n%%EOF\n'


def probe(profile, challenge):
    if not re.fullmatch('[0-9a-f]{32}', challenge):
        return {}
    if profile == 'core':
        sample = ('<html><head><title>Example</title></head><body><article><p>' + challenge
                  + (' This sample verifies a captured article with enough content for the parser.' * 10)
                  + '</p></article><a href="/about">About</a></body></html>').encode()
        if _metadata(sample) != ('Example', ['/about']):
            return {}
        engines = ['scrapy', 'trafilatura', 'scrapling', 'readability', 'crawl4ai']
        if not all(challenge in _article(engine, sample) for engine in engines[1:]):
            return {}
    elif profile == 'browser':
        sample = f'<html><body><script>document.body.innerText="{challenge}"</script></body></html>'
        if asyncio.run(browser(sample.encode())).get('text') != challenge:
            return {}
        engines = ['crawlee', 'playwright']
    elif profile == 'documents':
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp) / 'probe.pdf'
            source.write_bytes(_sample_pdf('Gateway Research'))
            if not all('Gateway Research' in ' '.join(method(source).split()) for method in (_pdf_text, _lines, _ocr)):
                return {}
        engines = ['pdftotext', 'docling-parse', 'tesseract']
    else:
        return {}
    return {'profile': profile, 'challenge': challenge, 'engines': engines}


def run(profile, request):
    if request.get('operation') == 'probe':
        return probe(profile, request.get('challenge', ''))
    if request.get('operation') != 'extract':
        return {}
    body = base64.b64decode(request['data'], validate=True)
    if not 0 < len(body) <= MAX_BYTES:
        return {}
    if profile == 'browser':
        result = asyncio.run(browser(body))
    elif profile == 'core':
        result = html(body)
    elif profile == 'documents':
        result = documents(body)
    else:
        return {}
    if result:
        result['artifactHash'] = hashlib.sha256(body).hexdigest()
    return result


if __name__ == '__main__':
    # Silence SDKs and native parsers on both standard streams before opening any artifact.
    with os.fdopen(os.dup(1), 'wb') as wire, open(os.devnull, 'wb') as sink:
        os.dup2(sink.fileno(), 1)
        os.dup2(sink.fileno(), 2)
        try:
            data = sys.stdin.buffer.read(3 * 1024 * 1024 + 1)
            reply = run(sys.argv[1], json.loads(data)) if len(data) <= 3 * 1024 * 1024 else {}
            wire.write(json.dumps(reply, ensure_ascii=False).encode())
        except Exception:
            sys.exit(1)
