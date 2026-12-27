"""Gateway public catalogue contracts, with no external connections."""
from concurrent.futures import ThreadPoolExecutor
from email.utils import formatdate
import json
from pathlib import Path
import sys
import threading
import unittest
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import paired_catalog as catalog


# operation, fixed request endpoint, vendor response, trusted public link, projected field
_CASES = {
    "polyhaven": (
        "assets", "api.polyhaven.com/search",
        {"results": [{"slug": "rock_01", "url": "https://untrusted.invalid"}]},
        "https://polyhaven.com/a/rock_01", {"title": "rock 01"},
    ),
    "ambientcg": (
        "assets", "ambientcg.com/api/v3/assets",
        {"assets": [{"id": "Brick001", "title": "Bricks", "downloads": "untrusted"}]},
        "https://ambientcg.com/a/Brick001", {"title": "Bricks"},
    ),
    "cleveland-art": (
        "artworks", "openaccess-api.clevelandart.org/api/artworks",
        {"data": [{"accession_number": "1998.78.14", "title": "Lake", "share_license_status": "CC0"}]},
        "https://www.clevelandart.org/art/1998.78.14", {"title": "Lake", "share_license_status": "CC0"},
    ),
    "nasa-images": (
        "images", "images-api.nasa.gov/search",
        {"collection": {"items": [{"data": [{"nasa_id": "Apollo 11", "center": "JSC"}], "links": ["untrusted"]}]}},
        "https://images.nasa.gov/details/Apollo%2011", {"center": "JSC"},
    ),
    "wikisource": (
        "texts", "en.wikisource.org/w/api.php",
        {"query": {"search": [{"pageid": 1775247, "title": "Water", "wordcount": 68}]}},
        "https://en.wikisource.org/wiki/Special:Redirect/page/1775247", {"wordcount": 68},
    ),
    "wikidata": (
        "entities", "www.wikidata.org/w/api.php",
        {"search": [{"id": "Q42", "label": "Douglas Adams", "url": "untrusted"}]},
        "https://www.wikidata.org/wiki/Q42", {"label": "Douglas Adams"},
    ),
    "canada-data": (
        "datasets", "open.canada.ca/data/en/api/3/action/package_search",
        {"result": {"results": [{"id": "abc-1", "title_translated": {"en": "Parks"},
                                 "organization": {"title": "Canada"}, "resources": "untrusted"}]}},
        "https://open.canada.ca/data/en/dataset/abc-1", {"title": "Parks", "publisher": "Canada"},
    ),
    "gbif": (
        "datasets", "api.gbif.org/v1/dataset/search",
        {"results": [{"key": "abc-2", "title": "Birds", "contacts": "untrusted"}]},
        "https://www.gbif.org/dataset/abc-2", {"title": "Birds"},
    ),
    "ror": (
        "organizations", "api.ror.org/v2/organizations",
        {"items": [{"id": "https://ror.org/012345678", "names": [{"value": "untrusted"},
                   {"value": "College", "types": ["ror_display"]}], "locations": [
                       {"geonames_details": {"name": "Toronto", "country_name": "Canada"}}]}]},
        "https://ror.org/012345678", {"name": "College", "city": "Toronto", "country": "Canada"},
    ),
    "usgs": (
        "earthquakes", "earthquake.usgs.gov/fdsnws/event/1/query",
        {"features": [{"id": "abc1", "properties": {"time": 123, "mag": 3.5, "url": "untrusted"}}]},
        "https://earthquake.usgs.gov/earthquakes/eventpage/abc1", {"timeEpochMillis": 123, "mag": 3.5},
    ),
}
_QUERY = "  Sand &future=true#sample  "
_COORDINATES = {"latitude": 44.0, "longitude": -79.0}


def _args(provider):
    return _COORDINATES if provider == "usgs" else {"query": _QUERY}


def _call(provider, exchange):
    return catalog.call(provider, _CASES[provider][0], _args(provider), exchange)


def _reply(provider):
    return 200, {}, json.dumps(_CASES[provider][2]).encode()


class PairedCatalogTest(unittest.TestCase):
    def setUp(self):
        state = patch.object(catalog, "_next_allowed", {})
        self.addCleanup(state.stop)
        self.cooldowns = state.start()

    def evidence(self, response):
        self.assertFalse(response["isError"], response)
        block, = response["content"]
        self.assertEqual("text", block["type"])
        self.assertLessEqual(len(json.dumps(response, ensure_ascii=False).encode()), 65_536)
        self.assertNotIn("untrusted", block["text"])
        return json.loads(block["text"])

    def test_all_ten_advertise_only_the_reviewed_operations_and_dispatch_once(self):
        self.assertEqual(set(_CASES), set(catalog.PROVIDERS))
        self.assertIsInstance(catalog.HOSTS, frozenset)
        self.assertEqual({row[1].split("/")[0] for row in _CASES.values()}, catalog.HOSTS)
        for provider, (name, endpoint, _, link, fields) in _CASES.items():
            with self.subTest(provider=provider):
                descriptor = catalog.PROVIDERS[provider]
                tool, = descriptor["tools"]
                self.assertEqual(name, tool["name"])
                schema = tool["inputSchema"]
                self.assertFalse(schema["additionalProperties"])
                self.assertEqual(set(_args(provider)), set(schema["properties"]))
                self.assertEqual(set(_args(provider)), set(schema["required"]))
                exchange = Mock(return_value=_reply(provider))
                result = self.evidence(_call(provider, exchange))
                self.assertEqual(1, exchange.call_count)
                method, url = exchange.call_args.args
                headers = exchange.call_args.kwargs["headers"]
                self.assertEqual({"Accept", "User-Agent"}, set(headers))
                self.assertIn("NexusAI", headers["User-Agent"])
                self.assertIsNone(exchange.call_args.kwargs.get("body"))
                parsed = urlsplit(url)
                self.assertEqual(("GET", "https", endpoint, ""), (method, parsed.scheme, parsed.netloc + parsed.path, parsed.fragment))
                params = parse_qs(parsed.query)
                self.assertNotIn("future", params)
                if provider != "ror":
                    count_field = {"canada-data": "rows", "wikisource": "srlimit", "nasa-images": "page_size"}.get(provider, "limit")
                    self.assertEqual(["10"], params[count_field])
                if provider == "usgs":
                    self.assertEqual(["44.0"], params["latitude"])
                    self.assertEqual(["-79.0"], params["longitude"])
                    self.assertEqual(["200"], params["maxradiuskm"])
                    self.assertEqual(["earthquake"], params["eventtype"])
                else:
                    query_field = {"wikisource": "srsearch", "wikidata": "search", "ror": "query"}.get(provider, "q")
                    expected = {"polyhaven": _QUERY.strip().lower(), "ror": r"Sand \&future\=true#sample"}.get(provider, _QUERY.strip())
                    self.assertEqual([expected], params[query_field])
                    self.assertEqual(100 if provider == "polyhaven" else 250, schema["properties"]["query"]["maxLength"])
                if provider == "cleveland-art":
                    self.assertEqual(["1"], params["cc0"])
                if provider == "ambientcg":
                    self.assertEqual(["title,type,shortDescription"], params["include"])
                if provider == "nasa-images":
                    self.assertEqual(["image"], params["media_type"])
                self.assertEqual(descriptor["title"], result["provider"])
                self.assertTrue(result["source"].startswith("https://"))
                self.assertFalse(result["truncated"])
                self.assertTrue(result["attribution"])
                if provider == "polyhaven":
                    self.assertIn("Powered by Poly Haven", result["attribution"])
                    self.assertIn("Powered by Poly Haven", descriptor["description"])
                if provider == "canada-data":
                    self.assertIn("Open Government Licence", result["attribution"])
                record, = result["data"]["results"]
                self.assertEqual(link, record["url"])
                for key, expected in fields.items():
                    self.assertEqual(expected, record[key])

    def test_invalid_operations_and_arguments_cannot_spend_quota_or_send_a_request(self):
        exchange = Mock()
        for provider, (operation, *_) in _CASES.items():
            for arguments in ({}, None, [], {**_args(provider), "endpoint": "https://untrusted.invalid"}):
                self.assertTrue(catalog.call(provider, operation, arguments, exchange)["isError"])
            self.assertTrue(catalog.call(provider, "write", _args(provider), exchange)["isError"])
        for query in (7, True, " ", "one\ntwo", "a" * 101, "a".ljust(101), "İ" * 51, "🪨" * 51, "\ud800"):
            self.assertTrue(catalog.call("polyhaven", "assets", {"query": query}, exchange)["isError"])
        for coordinates in ({"latitude": 91}, {"longitude": -181}, {"latitude": True}, {"latitude": "0"},
                            {"longitude": float("inf")}, {"latitude": float("nan")}):
            self.assertTrue(catalog.call("usgs", "earthquakes", {**_COORDINATES, **coordinates}, exchange)["isError"])
        self.assertTrue(catalog.call("unknown", "assets", _args("ambientcg"), exchange)["isError"])
        exchange.assert_not_called()
        self.assertFalse(self.cooldowns)

    def test_untrusted_records_never_create_links_or_false_empty_success(self):
        malformed = [
            ("polyhaven", {"results": [{"slug": value}]}) for value in ("../private", "%2F", True, 12, None)
        ] + [
            ("cleveland-art", {"data": [{"accession_number": "1998.9", "share_license_status": "Copyrighted"}]}),
            ("wikidata", {"search": [{"id": "P42"}]}),
            ("ror", {"items": [{"id": "https://untrusted.invalid/012345678"}]}),
            ("wikisource", {"query": {"search": [{"pageid": -1}]}}),
            ("gbif", {"results": [], "error": {"message": "untrusted"}}),
            ("gbif", {"results": [], "success": False}),
            ("gbif", {"results": {}}),
        ]
        for provider, payload in malformed:
            self.cooldowns.clear()
            result = _call(provider, Mock(return_value=(200, {}, json.dumps(payload).encode())))
            self.assertTrue(result["isError"])
            self.assertNotIn("untrusted", str(result))

    def test_empty_usgs_and_empty_collection_are_successful(self):
        for provider, reply in (("usgs", (204, {}, b"")), ("gbif", (200, {}, b'{"results":[],"error":null}'))):
            self.assertEqual([], self.evidence(_call(provider, Mock(return_value=reply)))["data"]["results"])

    def test_output_is_bounded_ranked_json_with_omissions_marked(self):
        entries = [{"id": "asset_" + str(i), "title": "Title", "shortDescription": "x" * 4001} for i in range(20)]
        output = self.evidence(_call("ambientcg", Mock(return_value=(200, {}, json.dumps({"assets": entries}).encode()))))
        self.assertTrue(output["truncated"])
        self.assertEqual(["asset_" + str(i) for i in range(10)], [row["id"] for row in output["data"]["results"]])
        self.assertIsNone(output["data"]["results"][0]["shortDescription"])
        huge = [{"id": "a" + str(i), "title": "⚡" * 3999, "shortDescription": '"' * 3999} for i in range(10)]
        self.cooldowns.clear()
        result = self.evidence(_call("ambientcg", Mock(return_value=(200, {}, json.dumps({"assets": huge}).encode()))))
        self.assertTrue(result["truncated"])
        self.assertGreater(len(result["data"]["results"]), 0)

    def test_redirects_invalid_json_transport_errors_and_oversized_bodies_are_safe(self):
        transports = [Mock(side_effect=OSError("untrusted"))]
        for status, body in ((302, b"untrusted"), (401, b"untrusted"), (204, b""), (200, b"untrusted"),
                             (200, b"\xff"), (200, b" " * 2_000_001)):
            transports.append(Mock(return_value=(status, {"location": "https://untrusted.invalid"}, body)))
        for exchange in transports:
            self.cooldowns.clear()
            result = _call("gbif", exchange)
            self.assertTrue(result["isError"])
            self.assertNotIn("untrusted", str(result))
            self.assertEqual(1, exchange.call_count)

    def test_transport_cancellation_and_revocation_are_propagated(self):
        for error in (InterruptedError(), ValueError("stale grant")):
            self.cooldowns.clear()
            with self.assertRaises(type(error)):
                _call("gbif", Mock(side_effect=error))

    def test_short_cooldowns_wait_and_recheck_grants_while_long_delays_are_reported(self):
        exchange = Mock(return_value=_reply("ror"))
        with patch.object(catalog.time, "monotonic", return_value=50) as clock:
            def advance(seconds):
                self.assertLessEqual(seconds, .25)
                clock.return_value += seconds

            with patch.object(catalog.time, "sleep", side_effect=advance):
                for _ in range(3):
                    self.assertFalse(_call("ror", exchange)["isError"])
                self.assertEqual(64, clock.return_value)
                revoked = Mock(side_effect=[None, InterruptedError()])
                with self.assertRaises(InterruptedError):
                    catalog.call("ror", "organizations", _args("ror"), exchange, check=revoked)
                self.cooldowns["ror"] = clock.return_value + 31
                self.assertIn("31 seconds", _call("ror", exchange)["content"][0]["text"])
                self.assertEqual(3, exchange.call_count)

    @patch.object(catalog, "_MAX_WAIT", 0)
    def test_provider_cooldowns_and_retry_after_are_independent_and_bounded(self):
        with patch.object(catalog.time, "monotonic", return_value=50) as clock, patch.object(catalog.time, "time", return_value=1000):
            for provider, delay in (("ror", 7), ("wikisource", 4), ("polyhaven", 1)):
                clock.return_value = 50
                exchange = Mock(return_value=_reply(provider))
                self.assertFalse(_call(provider, exchange)["isError"])
                clock.return_value += delay - 0.01
                self.assertTrue(_call(provider, exchange)["isError"])
                clock.return_value = 50 + delay
                self.assertFalse(_call(provider, exchange)["isError"])
                self.assertEqual(2, exchange.call_count)
            for header, wait in (("0", 7), ("12", 12), ("90000", 86400), ("invalid", 60), (formatdate(1030, usegmt=True), 30)):
                clock.return_value = 100
                self.cooldowns.clear()
                exchange = Mock(return_value=(429, {"retry-after": header}, b"untrusted"))
                result = _call("ror", exchange)
                self.assertTrue(result["isError"])
                self.assertNotIn("untrusted", str(result))
                self.assertEqual(100 + wait, self.cooldowns["ror"])
                clock.return_value += wait - 0.01
                self.assertTrue(_call("ror", exchange)["isError"])
                self.assertEqual(1, exchange.call_count)

    @patch.object(catalog, "_MAX_WAIT", 0)
    def test_concurrent_dispatch_reserves_the_provider_before_io(self):
        start = threading.Barrier(4)
        exchange = Mock(return_value=_reply("ror"))

        def run():
            start.wait(timeout=5)
            return _call("ror", exchange)["isError"]

        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(lambda _: run(), range(4)))
        self.assertEqual(1, results.count(False))
        self.assertEqual(1, exchange.call_count)
