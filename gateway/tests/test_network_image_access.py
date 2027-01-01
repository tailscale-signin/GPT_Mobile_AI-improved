import unittest
from types import SimpleNamespace

from v14.identity import network_image_principal


class NetworkImageAccessTest(unittest.TestCase):
    def scope(self, path="/v1/gateway/images/models", method="GET", peer="192.168.1.5", headers=()):
        return {"path": path, "method": method, "client": (peer, 1234), "headers": headers}

    def test_private_network_requires_explicit_open_mode(self):
        self.assertIsNone(network_image_principal(SimpleNamespace(mode="trusted_proxy"), self.scope()))
        principal = network_image_principal(SimpleNamespace(mode="open_network"), self.scope())
        self.assertTrue(principal.id.startswith("network:image:"))
        self.assertFalse(principal.engineering_allowed)

    def test_rejects_other_routes_public_peers_and_forwarded_requests(self):
        config = SimpleNamespace(mode="open_network")
        for scope in (
            self.scope(path="/v1/gateway/engineering/graph", method="POST"),
            self.scope(peer="8.8.8.8"),
            self.scope(headers=((b"x-forwarded-for", b"192.168.1.5"),)),
            self.scope(headers=((b"origin", b"https://example.org"),)),
        ):
            self.assertIsNone(network_image_principal(config, scope))

    def test_job_identity_is_scoped_to_peer(self):
        config = SimpleNamespace(mode="open_network")
        first = network_image_principal(config, self.scope())
        second = network_image_principal(config, self.scope(peer="192.168.1.6"))
        self.assertNotEqual(first.id, second.id)

    def test_marketplace_is_available_on_open_network(self):
        config = SimpleNamespace(mode="open_network")
        for path, method in (
            ("/v1/gateway/images/marketplace", "GET"),
            ("/v1/gateway/images/marketplace/install", "POST"),
            ("/v1/gateway/images/marketplace/pause", "POST"),
        ):
            self.assertIsNotNone(network_image_principal(config, self.scope(path=path, method=method)))
            self.assertIsNone(network_image_principal(SimpleNamespace(mode="trusted_proxy"), self.scope(path=path, method=method)))
