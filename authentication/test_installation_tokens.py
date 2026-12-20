import base64
import io
import json
import tempfile
import unittest
import urllib.error
from datetime import datetime, timezone
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

from authentication.github_broker import AuthorizationError, Config
from authentication.installation_tokens import InstallationTokens, InstallationError, RevocationError


class FakeGitHub:
    def __init__(self):
        self.calls = []
        self.responses = []

    def open(self, request, timeout):
        self.calls.append(request)
        if not 0 < timeout <= 10 or not self.responses:
            raise AssertionError("Unplanned request")
        response = self.responses.pop(0)
        if isinstance(response, Exception):
            raise response
        status, value = response
        payload = io.BytesIO(value if isinstance(value, bytes) else json.dumps(value).encode())
        if status >= 300:
            raise urllib.error.HTTPError(request.full_url, status, "upstream error", {}, payload)
        payload.status = status
        return payload


class InstallationTokensTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.key_path = Path(temp.name) / "test.pem"
        cls.key_path.write_bytes(cls.key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.TraditionalOpenSSL,
            serialization.NoEncryption()))
        cls.config = Config("Iv1.example", "test-secret", "https://auth.example.org/oauth/github/callback",
                            "https://auth.example.org", Path(temp.name) / "auth.sqlite")

    def test_production_key_must_be_encrypted_with_separate_password(self):
        import secrets
        password = secrets.token_urlsafe(32)
        for attempt in ("", password):
            with self.assertRaises(ValueError) as raised:
                InstallationTokens.from_secrets(self.config, self.key_path, attempt)
            self.assertNotIn(password, str(raised.exception))
        encrypted = self.key_path.with_name("encrypted.pem")
        encrypted.write_bytes(self.key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                                     serialization.BestAvailableEncryption(password.encode())))
        self.assertIsInstance(InstallationTokens.from_secrets(self.config, encrypted, password), InstallationTokens)

    def setUp(self):
        self.now = 1800000000
        self.remote = FakeGitHub()
        self.tokens = InstallationTokens(self.config, self.key_path, clock=lambda: self.now, opener=self.remote)
        self.installation = {"id": 73, "client_id": "Iv1.example", "target_type": "Organization", "suspended_at": None}
        self.scope = {"contents": "read"}
        self.token = "ghs_1234." + "z" * 220 + ".signature"
        self.minted = {"token": self.token, "expires_at": self.expires(3600), "repository_selection": "selected",
                       "permissions": {"contents": "read", "metadata": "read"},
                       "repositories": [{"id": 55, "full_name": "Owner/Repo"}]}

    def expires(self, seconds):
        return datetime.fromtimestamp(self.now + seconds, timezone.utc).isoformat().replace("+00:00", "Z")

    def lease(self):
        return self.tokens.scoped("owner", "repo", 55, self.scope)

    def queue(self, **changes):
        self.remote.responses.extend([(200, self.installation), (201, {**self.minted, **changes})])

    def assert_revoked(self, request, token):
        self.assertEqual("DELETE", request.get_method())
        self.assertEqual("https://api.github.com/installation/token", request.full_url)
        self.assertEqual("Bearer " + token, request.get_header("Authorization"))
        self.assertIsNone(request.data)

    def test_user_verification_uses_project_basic_auth_and_checks_account(self):
        valid = {"app": {"client_id": "Iv1.example"}, "user": {"id": 42}}
        self.remote.responses.append((200, valid))
        self.tokens.verify_user("ghu_test", "42")
        request = self.remote.calls[0]
        self.assertEqual("POST", request.get_method())
        self.assertEqual("https://api.github.com/applications/Iv1.example/token", request.full_url)
        self.assertEqual("Basic " + base64.b64encode(b"Iv1.example:test-secret").decode(),
                         request.get_header("Authorization"))
        self.assertEqual({"access_token": "ghu_test"}, json.loads(request.data))
        for value in [(200, {**valid, "user": {"id": 12}}), (200, {**valid, "user": {"id": True}}),
                      (200, {**valid, "app": {"client_id": "other"}}), (200, {}), (404, {"message": "ghu_test"})]:
            self.remote.responses.append(value)
            with self.assertRaises(AuthorizationError) as error:
                self.tokens.verify_user("ghu_test", "42")
            self.assertNotIn("ghu_test", str(error.exception))
        count = len(self.remote.calls)
        for token in ["ghp_personal", "ghs_installation", "ghu_bad\r\nheader", ""]:
            with self.assertRaises(AuthorizationError):
                self.tokens.verify_user(token, "42")
        self.assertEqual(count, len(self.remote.calls))

    def test_each_operation_signs_scopes_uses_and_revokes_its_own_credential(self):
        for token in [self.token, "ghs_next"]:
            self.queue(token=token)
            self.remote.responses.extend([(200, [{"number": 1}]), (204, None)])
            with self.lease() as issued:
                self.assertEqual(token, issued)
                self.assertEqual((200, [{"number": 1}]), self.tokens.request("GET", "/repos/owner/repo/commits", issued))
            lookup, mint, read, revoke = self.remote.calls[-4:]
            self.assertEqual("https://api.github.com/repos/owner/repo/installation", lookup.full_url)
            self.assertEqual("https://api.github.com/app/installations/73/access_tokens", mint.full_url)
            self.assertEqual("POST", mint.get_method())
            self.assertEqual({"repository_ids": [55], "permissions": {"contents": "read"}}, json.loads(mint.data))
            bearer = lookup.get_header("Authorization")
            self.assertTrue(bearer.startswith("Bearer "))
            self.assertEqual(bearer, mint.get_header("Authorization"))
            header, claims, signature = bearer[7:].split(".")
            self.assertEqual("RS256", json.loads(base64.urlsafe_b64decode(header + "=="))["alg"])
            self.assertEqual({"iss": self.config.client_id, "iat": self.now - 60, "exp": self.now + 300},
                             json.loads(base64.urlsafe_b64decode(claims + "==")))
            self.key.public_key().verify(base64.urlsafe_b64decode(signature + "=="),
                                         f"{header}.{claims}".encode(), padding.PKCS1v15(), hashes.SHA256())
            self.assertEqual("Bearer " + token, read.get_header("Authorization"))
            self.assert_revoked(revoke, token)
            self.assertNotIn(token, repr(vars(self.tokens)))
        self.assertEqual(8, len(self.remote.calls))

    def test_independent_sessions_do_not_revoke_each_other(self):
        self.queue()
        self.queue(token="ghs_concurrent")
        self.remote.responses.extend([(204, None), (204, None)])
        with self.lease() as first:
            with self.lease() as second:
                self.assertNotEqual(first, second)
            self.assert_revoked(self.remote.calls[-1], second)
        self.assert_revoked(self.remote.calls[-1], first)

    def test_unsafe_scope_and_non_get_data_requests_fail_without_network(self):
        for permissions in [{}, {"contents": "write"}, {"issues": "admin"}, {"administration": "read"}]:
            with self.assertRaises(AuthorizationError), self.tokens.scoped("owner", "repo", 55, permissions):
                self.fail("Unsafe scope accepted")
        for owner, repo, identity in [("x/v", "repo", 55), ("owner", "..", 55), ("owner", "r?b", 55),
                                      ("owner", "repo", 0), ("owner", "repo", True)]:
            with self.assertRaises(AuthorizationError), self.tokens.scoped(owner, repo, identity, self.scope):
                self.fail("Unsafe target accepted")
        for verb, path in [("DELETE", "/installation/token"), ("POST", "/graphql"), ("GET", "//host"),
                           ("GET", "https://example.org/"), ("GET", "/a#b"), ("GET", "/a\n")]:
            with self.assertRaises(AuthorizationError):
                self.tokens.request(verb, path, self.token)
        self.assertFalse(self.remote.calls)

    def test_redirect_missing_installation_and_suspension_block_minting(self):
        for status, value in [(301, {}), (404, {}), (200, {**self.installation, "client_id": "other"}),
                              (200, {**self.installation, "suspended_at": self.expires(0)}),
                              (200, {**self.installation, "target_type": "Enterprise"})]:
            self.remote.responses.append((status, value))
            with self.assertRaises(InstallationError), self.lease():
                self.fail("Wrong installation")
        self.assertEqual(["GET"] * 5, [r.get_method() for r in self.remote.calls])

    def test_unsafe_github_response_is_revoked_before_use(self):
        for changes in [{"permissions": {"contents": "write"}}, {"permissions": {"contents": "read", "issues": "read"}},
                        {"permissions": {}}, {"permissions": {"metadata": "read"}}, {"repository_selection": "all"},
                        {"repositories": []}, {"repositories": self.minted["repositories"] * 2},
                        {"repositories": [{"id": 56, "full_name": "owner/repo"}]},
                        {"repositories": [{"id": 55, "full_name": "owner/other"}]},
                        {"expires_at": self.expires(-1)}, {"expires_at": self.expires(3800)},
                        {"expires_at": "2099-01-01T00:00:00"}, {"expires_at": None}]:
            with self.subTest(changes=changes):
                self.queue(**changes)
                self.remote.responses.append((204, None))
                with self.assertRaises(InstallationError), self.lease():
                    self.fail("Unverified token admitted")
                self.assert_revoked(self.remote.calls[-1], self.token)

    def test_cancellation_releases_token_even_when_the_first_delete_times_out(self):
        self.queue()
        self.remote.responses.extend([TimeoutError(self.token), (204, None)])
        with self.assertRaises(KeyboardInterrupt), self.lease():
            raise KeyboardInterrupt()
        for request in self.remote.calls[-2:]:
            self.assert_revoked(request, self.token)

    def test_unconfirmed_cleanup_raises_a_bounded_safe_failure(self):
        self.queue()
        self.remote.responses.extend([(503, {"detail": self.token}), TimeoutError(self.token)])
        with self.assertRaises(RevocationError) as caught, self.lease():
            pass
        self.assertNotIn(self.token, str(caught.exception))
        self.assertEqual(4, len(self.remote.calls))
        self.assert_revoked(self.remote.calls[-1], self.token)

    def test_mint_timeout_is_never_replayed_and_transport_errors_are_sanitized(self):
        self.remote.responses.extend([(200, self.installation), TimeoutError("private-token")])
        with self.assertRaises(InstallationError) as caught, self.lease():
            self.fail("Missing token")
        self.assertNotIn("private-token", str(caught.exception))
        self.assertEqual(["GET", "POST"], [r.get_method() for r in self.remote.calls])
        self.tokens._MAX_BYTES = 10
        for payload in [b"{" + b" " * 100, b"invalid"]:
            self.remote.responses.append((200, payload))
            with self.assertRaises(InstallationError):
                self.tokens.request("GET", "/repos/owner/repo", self.token)


if __name__ == "__main__":
    unittest.main()
