"""Exchange one line of JSON per request with the Kotlin managed crawl test.

Use the Gateway's own SQLite test fixture. Keep web traffic local to the
fixture, including the provider, reader and any subsequent job polling.
"""

import json
from pathlib import Path
import sys


def main():
    gateway = Path(__file__).resolve().parents[2] / 'gateway'
    sys.path[:0] = [str(gateway), str(gateway / 'tests')]
    from test_web_crawl_auto import ManagedCrawlTests

    queries = []

    def search(query, stop):
        stop.reserve()
        queries.append(query)
        return [{'url': 'https://news.example.org/source', 'publishedDate': '2026-05-02'}]

    fixture = ManagedCrawlTests()
    try:
        fixture.setUp()
        fixture.web.search = search
        for line in sys.stdin.buffer:
            request = json.loads(line)
            response = fixture.web.execute(fixture.owner, request)
            print(json.dumps(response, ensure_ascii=True), flush=True)
        # Six levels each exercise six searches, one link-only request and two blocked turns.
        fixture.assertEqual(36, len(queries))
        fixture.assertEqual(6, queries.count('film archives'))
        fixture.assertEqual(42, len(fixture.reader.calls))
    finally:
        fixture.doCleanups()


if __name__ == '__main__':
    main()
