import unittest
from types import SimpleNamespace

from v14.identity import network_image_principal, network_mesh_principal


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


class NetworkMeshAccessTest(unittest.TestCase):
    config = SimpleNamespace(mode="open_network")

    def scope(self, path="/gateway/3d/models", method="GET", peer="192.168.1.5", headers=()):
        return {"path": path, "method": method, "client": (peer, 1234), "headers": headers}

    def test_private_peer_can_discover_and_submit_in_same_namespace(self):
        first = network_mesh_principal(self.config, self.scope())
        second = network_mesh_principal(self.config, self.scope("/v1/gateway/3d/jobs", "POST"))
        self.assertTrue(first.id.startswith("network:mesh:"))
        self.assertEqual(first, second)
        self.assertFalse(first.engineering_allowed)
        self.assertNotEqual(first.id, network_mesh_principal(self.config, self.scope(peer="192.168.1.6")).id)

    def test_dual_stack_private_peer_keeps_job_ownership_and_public_sources_stay_denied(self):
        for resolver, path in ((network_mesh_principal, "/v1/gateway/3d/models"),
                               (network_image_principal, "/v1/gateway/images/models")):
            for address in ("192.168.1.5", "100.65.10.2"):
                direct = resolver(self.config, self.scope(path=path, peer=address))
                self.assertIsNotNone(direct)
                self.assertEqual(direct, resolver(self.config, self.scope(path=path, peer="::ffff:" + address)))
            self.assertIsNone(resolver(self.config, self.scope(path=path, peer="::ffff:8.8.8.8")))

    def test_rejects_other_modes_routes_and_untrusted_requests(self):
        self.assertIsNone(network_mesh_principal(SimpleNamespace(mode="trusted_proxy"), self.scope()))
        for scope in (
            self.scope(peer="8.8.8.8"),
            self.scope("/gateway/3d/unreal/status"),
            self.scope("/gateway/engineering/graph", "POST"),
            self.scope("/gateway/3d/models", "POST"),
            self.scope(headers=((b"origin", b"https://example.org"),)),
            self.scope(headers=((b"x-forwarded-for", b"192.168.1.5"),)),
            self.scope(headers=((b"x-gateway-control-principal", b"paired:test"),)),
        ):
            self.assertIsNone(network_mesh_principal(self.config, scope))
