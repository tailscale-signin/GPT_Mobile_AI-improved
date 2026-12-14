import json
import unittest

from crawler_server.contracts import CrawlerError, tool_definitions
from crawler_server.robots import MAX_ROBOTS_BYTES, POLICY_CONTRACT, robots_allows


class RobotsPolicyTest(unittest.TestCase):
    def test_complete_policy_supports_more_than_500_kib_and_never_allows_a_prefix(self):
        body = b"# " + b"x" * (520 * 1024) + b"\nUser-agent: *\nDisallow: /private\n"
        self.assertFalse(robots_allows(body, "https://example.org/private"))
        self.assertTrue(robots_allows(body, "https://example.org/public"))
        for value, complete in ((body, False), (b"x" * (MAX_ROBOTS_BYTES + 1), True), (b"\xff", True)):
            with self.assertRaises(CrawlerError) as caught:
                robots_allows(value, "https://example.org/private", complete)
            self.assertEqual("ROBOTS_UNAVAILABLE", caught.exception.code)

    def test_encoded_unreserved_unicode_reserved_octets_wildcards_and_allow_ties(self):
        body = "User-agent: *\nDisallow: /private\nDisallow: /café\nDisallow: /a%2Fb\nDisallow: /*.pdf$\nAllow: /private/public\n".encode()
        for path in ("/%70rivate", "/caf%C3%A9", "/a%2fb", "/document.pdf"):
            self.assertFalse(robots_allows(body, "https://example.org" + path), path)
        for path in ("/private/public", "/a/b", "/document.pdf?preview=1"):
            self.assertTrue(robots_allows(body, "https://example.org" + path), path)
        self.assertTrue(robots_allows(b"User-agent: *\nDisallow: /a%62\nAllow: /ab\n", "https://example.org/ab"))

    def test_specific_product_groups_merge_and_empty_rule_separates_other_agents(self):
        body = b"User-agent: *\nDisallow: /\nUser-agent: GPTMobileCrawler\nDisallow:\nUser-agent: Other\nDisallow: /public\nUser-agent: gptmobilecrawler\nDisallow: /private\n"
        self.assertTrue(robots_allows(body, "https://example.org/public"))
        self.assertFalse(robots_allows(body, "https://example.org/private"))

    def test_only_fetch_advertises_the_enforced_destination_contract(self):
        tools = {tool["name"]: tool for tool in tool_definitions()}
        self.assertEqual(POLICY_CONTRACT, json.loads(tools["fetch"]["inputSchema"]["properties"]["url"]["$comment"].removeprefix("GPTMobileCrawlerPolicy/1 ")))
        self.assertNotIn("$comment", tools["start"]["inputSchema"]["properties"]["seeds"]["items"])
