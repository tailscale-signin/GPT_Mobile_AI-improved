"""Exercise the Android-facing endpoint with only GitHub's network transport replaced."""
import base64
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock
from urllib.parse import parse_qs, urlsplit

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient

from authentication.app import create_app
from authentication.github_broker import Config
from authentication.installation_tokens import InstallationTokens
from authentication.test_installation_tokens import FakeGitHub


class TemporaryReadTest(unittest.TestCase):
    url = "/v2/github/temporary-read"
    root = "/repos/owner/project"
    user = "ghu_test"
    token = "ghs_temp"
    public = {"id": 123, "full_name": "Owner/Project", "visibility": "public", "private": False}
    private = {**public, "visibility": "private", "private": True, "permissions": {"pull": True}}

    @classmethod
    def setUpClass(cls):
        pem = rsa.generate_private_key(public_exponent=65537, key_size=2048).private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
        cls.key = Mock(spec=Path)
        cls.key.read_bytes.return_value = pem

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.config = Config("Iv1.test", "test-secret", "https://auth.example.org/oauth/github/callback",
                             "https://auth.example.org", Path(temp.name) / "state.sqlite")
        self.upstream = FakeGitHub()
        service = InstallationTokens(self.config, self.key, clock=lambda: 0, opener=self.upstream)
        self.client = self.enterContext(TestClient(create_app(self.config, installation_tokens=service),
                                                   base_url=self.config.public_url))
        self.base = {"owner": "owner", "repo": "project", "action": "get_repository",
                     "userToken": self.user, "accountId": "42", "visibility": "public"}
        self.identity = {"app": {"client_id": self.config.client_id}, "user": {"id": 42}}

    def post(self, **changes):
        response = self.client.post(self.url, json={**self.base, **changes})
        self.assertEqual("no-store", response.headers["cache-control"])
        for secret in (self.user, self.token, self.config.client_secret, "unfiltered"):
            self.assertNotIn(secret, response.text)
        return response

    def queue(self, scope, payload, *, repo=None, status=200, cleanup=204, final=None):
        repo = self.public if repo is None else repo
        installation = {"id": 99, "client_id": self.config.client_id, "target_type": "User", "suspended_at": None}
        grant = {"token": self.token, "expires_at": "1970-01-01T01:00:00Z", "permissions": {scope: "read"},
                 "repository_selection": "selected", "repositories": [repo]}
        self.upstream.responses.extend([(200, self.identity), (200, repo), (200, installation),
                                        (201, grant), (status, payload), (cleanup, None)])
        if final is not None:
            self.upstream.responses.append(final)

    def read(self, scope, suffix, payload, *, params=None, **request):
        repo = self.private if request.get("visibility") == "private" else self.public
        self.queue(scope, payload, repo=repo, final=(200, repo))
        response = self.post(**request)
        self.assertEqual(200, response.status_code, response.text)
        self.assertFalse(self.upstream.responses)
        identity, before, install, mint, read, revoke, after = self.upstream.calls[-7:]
        self.assertEqual("/applications/Iv1.test/token", urlsplit(identity.full_url).path)
        self.assertEqual({"access_token": self.user}, json.loads(identity.data))
        for check in (before, after):
            self.assertEqual("GET", check.get_method())
            self.assertEqual("https://api.github.com" + self.root, check.full_url)
            self.assertEqual("Bearer " + self.user, check.get_header("Authorization"))
        self.assertEqual(self.root + "/installation", urlsplit(install.full_url).path)
        self.assertEqual("/app/installations/99/access_tokens", urlsplit(mint.full_url).path)
        self.assertEqual({"repository_ids": [123], "permissions": {scope: "read"}}, json.loads(mint.data))
        self.assertEqual("GET", read.get_method())
        self.assertEqual(self.root + suffix, urlsplit(read.full_url).path)
        self.assertEqual({k: [str(v)] for k, v in (params or {}).items()}, parse_qs(urlsplit(read.full_url).query))
        self.assertEqual("DELETE", revoke.get_method())
        self.assertEqual("/installation/token", urlsplit(revoke.full_url).path)
        for call in read, revoke:
            self.assertEqual("Bearer " + self.token, call.get_header("Authorization"))
        envelope = response.json()
        self.assertEqual({"revoked", "visibility", "result"}, set(envelope))
        self.assertIs(envelope["revoked"], True)
        self.assertEqual(repo["visibility"], envelope["visibility"])
        result = envelope["result"]
        self.assertEqual("owner/project", result.pop("repository"))
        self.assertEqual(request.get("action", "get_repository"), result.pop("action"))
        return result

    def test_disabled_by_default_and_untrusted_origin_blocked(self):
        with TestClient(create_app(self.config), base_url=self.config.public_url) as disabled:
            self.assertFalse(disabled.get("/health/ready").json()["temporaryReads"])
            response = disabled.post(self.url, json=self.base)
            self.assertEqual(503, response.status_code)
            self.assertEqual({"error": "GITHUB_TEMPORARY_READS_DISABLED"}, response.json())
        self.assertTrue(self.client.get("/health/ready").json()["temporaryReads"])
        self.assertEqual(403, self.client.post(self.url, json=self.base, headers={"origin": "https://other.test"}).status_code)
        self.assertEqual(405, self.client.get(self.url).status_code)
        self.assertFalse(self.upstream.calls)

    def test_only_supported_string_fields_and_bounded_read_arguments_are_admitted(self):
        for changes in [{"action": "create_issue"}, {"action": "merge_pull_request"}, {"owner": "../another"},
                        {"repo": ".."}, {"url": "https://example.org"}, {"permissions": "contents"},
                        {"visibility": "internal"}, {"action": "get_issue"}, {"action": "get_issue", "number": 1},
                        {"action": "get_issue", "number": "2147483648"}, {"action": "list_commits", "ref": "%2e"},
                        {"action": "list_issues", "page": "0"}, {"action": "list_issues", "page": "1001"},
                        {"action": "list_pull_requests", "page": "1&override"}, {"page": "1"},
                        {"action": "get_file_contents"}, {"userToken": "ghp_test"}, {"accountId": "x"},
                        {"body": "x" * 8193}]:
            with self.subTest(fields=list(changes)):
                self.assertEqual(400, self.post(**changes).status_code)
        for changes in [{"path": path} for path in ("../file", "a/./b", "a//b", "/root", "x\\y", "a?jwt", "a#fragment",
                                                   "a%2fb", "a\x00b", "https://other.test", "a" * 1025)] + [
                {"path": "file", "start_line": "5", "end_line": "4"}, {"path": "file", "end_line": "201"},
                {"path": "file", "start_line": "1000001"}]:
            self.assertEqual(400, self.post(action="get_file_contents", **changes).status_code)
        self.assertEqual(400, self.client.post(self.url, content=b"{}").status_code)
        self.assertEqual(400, self.client.post(self.url, json={}).status_code)
        self.assertFalse(self.upstream.calls)

    def test_ambiguous_and_deeply_nested_requests_fail_before_authentication(self):
        duplicate = '{"visibility":"private",' + json.dumps(self.base)[1:]
        for data in (duplicate, "[" * 2400 + "]" * 2400):
            response = self.client.post(self.url, content=data, headers={"Content-Type": "application/json"})
            self.assertEqual(400, response.status_code)
            self.assertNotIn(self.user, response.text)
        self.assertFalse(self.upstream.calls)

    def test_scoped_read_must_match_the_authorized_target_and_type(self):
        repo = {**self.public, "id": 1}
        for fields in ({"id": True}, {"id": 2}, {"full_name": "other/project"}, {"private": True}):
            self.queue("metadata", {**repo, **fields}, repo=repo)
            self.assertEqual(400, self.post().status_code)
            self.assertEqual("DELETE", self.upstream.calls[-1].get_method())
        for record in ({"number": True}, {"number": 2}, {"number": 1, "pull_request": {}}):
            self.queue("issues", record)
            self.assertEqual(400, self.post(action="get_issue", number="1").status_code)
            self.assertEqual("DELETE", self.upstream.calls[-1].get_method())
        self.queue("issues", [{"number": n} for n in range(1, 22)])
        self.assertEqual(400, self.post(action="list_issues").status_code)

    def test_wrong_account_or_visibility_and_missing_private_grant_never_mint(self):
        self.upstream.responses.append((200, self.identity))
        self.assertEqual(400, self.post(accountId="7").status_code)
        for expected, actual in [("public", self.private), ("private", self.public),
                                 ("private", {**self.private, "permissions": {"pull": False}}),
                                 ("private", {**self.private, "permissions": {}}),
                                 ("public", {**self.public, "full_name": "other/project"}),
                                 ("public", {**self.public, "private": True})]:
            self.upstream.responses.extend([(200, self.identity), (200, actual)])
            self.assertEqual(400, self.post(visibility=expected).status_code)
        self.assertTrue(all(urlsplit(call.full_url).path in (self.root, "/applications/Iv1.test/token")
                            for call in self.upstream.calls))

    def test_public_and_private_reads_project_only_safe_fields(self):
        for repo in (self.public, self.private):
            payload = {**repo, "default_branch": "main", "temp_clone_token": "unfiltered", "owner": {"email": "unfiltered"}}
            self.assertEqual({"id": 123, "full_name": "Owner/Project", "visibility": repo["visibility"], "default_branch": "main"},
                             self.read("metadata", "", payload, visibility=repo["visibility"]))

    def test_repository_change_or_revocation_after_cleanup_withholds_data(self):
        for final in [(200, {**self.private, "id": 124}), (200, self.public), (401, {}),
                      (200, {**self.private, "permissions": {"pull": False}})]:
            self.queue("metadata", {**self.private, "description": "unfiltered"}, repo=self.private, final=final)
            response = self.post(visibility="private")
            self.assertEqual(400, response.status_code)
            self.assertNotIn("result", response.json())
            self.assertEqual("DELETE", self.upstream.calls[-2].get_method())

    def test_failure_and_uncertain_cleanup_do_not_release_results(self):
        self.queue("metadata", {"error": "unfiltered"}, status=404)
        self.assertEqual(400, self.post().status_code)
        self.assertEqual("DELETE", self.upstream.calls[-1].get_method())
        self.queue("metadata", {**self.public, "description": "unfiltered"}, cleanup=503)
        self.upstream.responses.append(TimeoutError("unfiltered"))
        response = self.post()
        self.assertEqual(503, response.status_code)
        self.assertEqual("GITHUB_REVOCATION_UNCONFIRMED", response.json()["error"])
        self.assertEqual(["DELETE", "DELETE"], [call.get_method() for call in self.upstream.calls[-2:]])

    def test_list_paging_distinguishes_issues_and_pull_requests(self):
        rows = [{"number": i, "title": f"Issue {i}", "body": "unfiltered"} for i in range(1, 20)]
        result = self.read("issues", "/issues", rows + [{"pull_request": {}}], action="list_issues", page="3",
                           params={"per_page": 20, "page": 3, "state": "all"})
        self.assertEqual(3, result["page"])
        self.assertTrue(result["may_have_more"])
        self.assertEqual(19, len(result["issues"]))
        pr = {"number": 5, "head": {"sha": "b" * 40, "repo": "unfiltered"}, "base": {"ref": "main"},
              "user": "unfiltered", "body": "unfiltered"}
        result = self.read("pull_requests", "/pulls", [pr], action="list_pull_requests",
                           params={"per_page": 20, "page": 1, "state": "all"})
        self.assertEqual([{"number": 5, "head": {"sha": "b" * 40}, "base": {"ref": "main"}}], result["pull_requests"])
        self.assertFalse(result["may_have_more"])

    def test_commit_and_detail_bounds_are_applied_after_revocation(self):
        sha = "b" * 40
        result = self.read("contents", "/commits", [{"sha": sha, "commit": {"message": "a" * 2000, "author": "unfiltered"}}],
                           action="list_commits", ref="feature/demo", params={"sha": "feature/demo", "per_page": 20, "page": 1})
        self.assertEqual([{"sha": sha, "message": "a" * 1024}], result["commits"])
        issue = {"number": 3, "body": "x" * 12001, "assignees": "unfiltered"}
        result = self.read("issues", "/issues/3", issue, action="get_issue", number="3")
        self.assertTrue(result["truncated"])
        self.assertEqual(12000, len(result["body"]))
        result = self.read("pull_requests", "/pulls/3", {**issue, "head": {"sha": sha}, "base": {"ref": "main"}},
                           action="get_pull_request", number="3")
        self.assertEqual({"sha": sha}, result["head"])

    def test_directory_paging_and_exact_file_line_ranges(self):
        entries = [{"path": str(i), "type": "file", "download_url": "unfiltered"} for i in range(21)]
        result = self.read("contents", "/contents", entries, action="get_file_contents", path="", page="2")
        self.assertEqual([{"path": "20", "type": "file"}], result["entries"])
        self.assertFalse(result["has_more"])
        raw = b"one\ntwo\nthree\nfour"
        file = {"type": "file", "encoding": "base64", "path": "src/a b", "size": len(raw), "sha": "c" * 40,
                "content": base64.b64encode(raw).decode(), "download_url": "unfiltered"}
        result = self.read("contents", "/contents/src/a%20b", file, action="get_file_contents", path="src/a b",
                           start_line="2", end_line="3", ref="feature/demo", params={"ref": "feature/demo"})
        self.assertEqual("two\nthree", result["text"])
        self.assertEqual(4, result["total_lines"])
        self.assertTrue(result["has_more"])

    def test_sensitive_file_paths_and_credential_arguments_fail_before_authentication(self):
        for path in (".env", ".envrc", "api/.env.production", "src/.Git/config", "secrets/settings.json",
                     "config/private-config.yml", "credentials.json", ".aws/credentials", ".ssh/id_rsa",
                     ".npmrc", ".netrc", "android/local.properties", "App/GoogleService-Info.plist",
                     "app/google-services.json", "service_account.json", "keys/private.PEM", "key.jks",
                     "release.keystore", "signing.key", "signing.key.bak", "signing.p12", "vars.tfvars", "db.kdbx"):
            with self.subTest(path=path):
                self.assertEqual(400, self.post(action="get_file_contents", path=path).status_code)
        token = "ghp_" + "n" * 36
        self.assertEqual(400, self.post(action="list_commits", ref=token).status_code)
        self.assertEqual(400, self.post(action="get_file_contents", path=self.user).status_code)
        self.assertFalse(self.upstream.calls)

    def test_synthetic_provider_keys_authentication_and_url_values_never_reach_the_client(self):
        value = "privateCanary" + "9" * 25
        basic = base64.b64encode(("test:" + value).encode()).decode()
        samples = [prefix + value for prefix in
                   ("ghp_", "ghu_", "gho_", "ghr_", "ghs_", "github_pat_", "sk-proj-", "sk-ant-api03-",
                    "sk-or-v1-", "gsk_", "nvapi-", "hf_", "AIza", "GOCSPX-", "xoxb-", "glpat-")]
        samples += ["AKIA" + "A" * 16, "ASIA" + "N" * 16, "Basic " + basic, "Bearer " + value,
                    "Authorization: token " + value, "Cookie: session=" + value, "x-api-key: " + value,
                    "https://user:" + value + "@example.test", "postgres://user:" + value + "@example.test",
                    "https://example.test/?X-Amz-Signature=" + value, "https://host/?x=1&sig=" + value,
                    "https://host/?access_token=" + value, "https://host/?key=" + value,
                    "https%3A%2F%2Fhost%2F%3Ftoken%3D" + value, "GITHUB_TOKEN=" + value,
                    "val apiKey: String = '" + value + "'", "decrypted value: " + value,
                    "plaintextPassword=" + value, "AWS_SECRET_ACCESS_KEY=" + value,
                    '<string name="API_KEY">' + value + '</string>', 'password = " ' + value + '"',
                    json.dumps({"name": "X-Api-Key", "value": value}),
                    json.dumps({"client_secret": value}), json.dumps(json.dumps({"password": value})),
                    r"\u0067hu_" + value, "gh" + "\u200b" + "s_" + value]
        for index, sample in enumerate(samples):
            with self.subTest(case=index):
                self.queue("issues", {"number": 3, "body": sample})
                response = self.post(action="get_issue", number="3")
                self.assertEqual(400, response.status_code)
                self.assertNotIn(sample, response.text)
                self.assertNotIn(value, response.text)
                self.assertNotIn("result", response.json())
                self.assertEqual("DELETE", self.upstream.calls[-1].get_method())

    def test_whole_decoded_file_is_checked_before_reading_a_subset_of_lines(self):
        pem_header = self.key.read_bytes().splitlines()[0].decode("ascii")
        for content in [pem_header + "\nopaque data\n", "ghp_abc\n" + "p" * 33,
                        "github_pa\nt_" + "n" * 50, "normal\nsafe looking line\npassword=privateCanary",
                        "normal\nsafe looking line\n" + self.token, "sk-proj-abc\n" + "D" * 24,
                        "ghu_\\n" + "z" * 33 + "\nsafe looking line"]:
            raw = content.encode()
            payload = {"type": "file", "encoding": "base64", "path": "data.txt", "size": len(raw),
                       "content": base64.b64encode(raw).decode()}
            self.queue("contents", payload)
            response = self.post(action="get_file_contents", path="data.txt", start_line="2", end_line="2")
            self.assertEqual(400, response.status_code)
            self.assertNotIn("result", response.json())
            self.assertEqual("DELETE", self.upstream.calls[-1].get_method())

    def test_all_projected_fields_are_checked_before_truncation(self):
        marker = "github_pat_" + "n" * 52
        for scope, request, payload in [
                ("metadata", {}, {**self.public, "description": "a" * 510 + marker}),
                ("issues", {"action": "get_issue", "number": "7"}, {"number": 7, "body": "b" * 11997 + marker}),
                ("issues", {"action": "list_issues"}, [{"number": 2, "title": "c" * 513 + self.user}]),
                ("pull_requests", {"action": "get_pull_request", "number": "5"},
                 {"number": 5, "head": {}, "base": {}, "body": "d" * 12001 + marker}),
                ("pull_requests", {"action": "list_pull_requests"}, [{"head": {"ref": marker}, "base": {}}]),
                ("contents", {"action": "list_commits"}, [{"commit": {"message": "e" * 1022 + marker}}]),
                ("contents", {"action": "get_file_contents", "path": ""}, [{"path": "config/" + marker}])]:
            self.queue(scope, payload)
            response = self.post(**request)
            self.assertEqual(400, response.status_code)
            self.assertNotIn("result", response.json())
            self.assertEqual("DELETE", self.upstream.calls[-1].get_method())

    def test_placeholders_variable_references_and_ordinary_text_still_pass(self):
        body = "\n".join(('api_key = os.getenv("API_KEY")', 'val token: String? = System.getenv("TOKEN")',
                          'password = process.env.PASSWORD', 'Authorization: Bearer ${TOKEN}',
                          'apiKey: String = "your_api_key_here"', "token: ${{ secrets.GITHUB_TOKEN }}",
                          "Authorization: Bearer <TOKEN>", "token: ***", "secret: [REDACTED]",
                          "Basic authentication in Asia Pacific. A task-controller in this repository."))
        result = self.read("issues", "/issues/1", {"number": 1, "body": body}, action="get_issue", number="1")
        self.assertEqual(body, result["body"])

    def test_bad_data_and_secret_bearing_output_are_revoked_and_withheld(self):
        good = {"type": "file", "encoding": "base64", "path": "test", "content": "QQ==", "size": 1}
        for changes in [{"path": "other"}, {"type": "symlink"}, {"content": "AA=="}, {"content": "!"},
                        {"submodule_git_url": "unfiltered"}, {"size": 2}, {"content": "/w=="}]:
            self.queue("contents", {**good, **changes})
            self.assertEqual(400, self.post(action="get_file_contents", path="test").status_code)
            self.assertEqual("DELETE", self.upstream.calls[-1].get_method())
        for secret in [self.user, self.token, "github_pat_" + "a" * 40, "ghs_" + "a" * 36 + ".opaque.signature",
                       self.key.read_bytes().splitlines()[0].decode("ascii")]:
            self.queue("issues", {"body": secret, "number": 3})
            response = self.post(action="get_issue", number="3")
            self.assertEqual(400, response.status_code)
            self.assertNotIn(secret, response.text)
            self.assertEqual("DELETE", self.upstream.calls[-1].get_method())


if __name__ == "__main__":
    unittest.main()
