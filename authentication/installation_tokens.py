"""Single-operation GitHub App installation credentials for the hosted broker.

The authenticated caller must check the user's access to the selected repository
before entering scoped(). No installation credential is cached or sent to Android.
"""
from __future__ import annotations

import base64
import json
import re
import time
import urllib.error
import urllib.request
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

from .github_broker import AuthorizationError, Broker, Config, NoRedirect


class InstallationError(AuthorizationError):
    code = "GITHUB_TEMPORARY_ACCESS_UNAVAILABLE"
    status = 503


class RevocationError(InstallationError):
    code = "GITHUB_REVOCATION_UNCONFIRMED"


def _encoded(data: bytes) -> bytes:
    return base64.urlsafe_b64encode(data).rstrip(b"=")


class InstallationTokens:
    _PERMISSIONS = frozenset({"contents", "issues", "pull_requests", "metadata"})
    _MAX_BYTES = 4 * 1024 * 1024
    _TIMEOUT = 8

    def __init__(self, config: Config, private_key_file: Path, *, password: bytes | None = None, clock=time.time, opener=None):
        self._config = config
        self._clock = clock
        self._opener = opener or urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect)
        try:
            key = serialization.load_pem_private_key(private_key_file.read_bytes(), password=password)
            if not isinstance(key, rsa.RSAPrivateKey) or key.key_size < 2048:
                raise ValueError()
        except Exception:
            raise ValueError("Configure the GitHub App's server-side RSA private key.") from None
        self._key = key

    @classmethod
    def from_secrets(cls, config: Config, key_file: Path, password: str):
        # Do not silently accept a plaintext production key if secret injection fails.
        if not password:
            raise ValueError("The GitHub App key needs a separate secret-manager passphrase.")
        return cls(config, key_file, password=password.encode("utf-8"))

    def _jwt(self) -> str:
        now = int(self._clock())
        claims = {"iat": now - 60, "exp": now + 300, "iss": self._config.client_id}
        data = _encoded(b'{"alg":"RS256","typ":"JWT"}') + b"." + _encoded(json.dumps(claims).encode())
        signature = self._key.sign(data, padding.PKCS1v15(), hashes.SHA256())
        return (data + b"." + _encoded(signature)).decode("ascii")

    def _send(self, method, path, authorization, body=None):
        # Callers build paths from validated fields. Never follow GitHub redirects,
        # use server-returned URLs or include upstream error text in exceptions.
        try:
            if (not re.fullmatch(r"/[!-~]{1,8191}", path) or path.startswith("//")
                    or "#" in path or "\\" in path):
                raise ValueError()
            request = urllib.request.Request(
                "https://api.github.com" + path, method=method,
                data=json.dumps(body).encode() if body is not None else None,
                headers={"Authorization": authorization, "Accept": "application/vnd.github+json",
                         "Content-Type": "application/json", "User-Agent": "GPT-Mobile-GitHub-Auth/2",
                         "X-GitHub-Api-Version": "2026-03-10"},
            )
            deadline = time.monotonic() + self._TIMEOUT
            with self._opener.open(request, timeout=self._TIMEOUT) as response:
                if response.status not in (200, 201):
                    return response.status, None
                data = bytearray()
                while chunk := response.read1(65536):
                    if time.monotonic() >= deadline or len(data) + len(chunk) > self._MAX_BYTES:
                        raise ValueError()
                    data.extend(chunk)
                return response.status, json.loads(data)
        except urllib.error.HTTPError as error:
            error.close()
            return error.code, None
        except Exception:
            raise InstallationError("The GitHub response could not be verified.") from None

    def request(self, method: str, path: str, token: str, body: dict | None = None) -> tuple[int, object]:
        if method != "GET" or body is not None or not Broker.valid_token(token):
            raise AuthorizationError("An authenticated GitHub read is required.")
        return self._send(method, path, "Bearer " + token)

    def verify_user(self, user_token: str, account_id: str) -> None:
        if (not Broker.valid_token(user_token) or not user_token.startswith("ghu_")
                or not isinstance(account_id, str) or not re.fullmatch(r"[1-9][0-9]{0,19}", account_id)):
            raise AuthorizationError("Sign in with the project GitHub App.")
        client = self._config.client_id
        basic = base64.b64encode(f"{client}:{self._config.client_secret}".encode()).decode("ascii")
        status, value = self._send("POST", f"/applications/{client}/token", "Basic " + basic,
                                   {"access_token": user_token})
        if (status != 200 or not isinstance(value, dict)
                or not isinstance(value.get("app"), dict) or value["app"].get("client_id") != client
                or not isinstance(value.get("user"), dict) or type(value["user"].get("id")) is not int
                or str(value["user"]["id"]) != account_id):
            raise AuthorizationError("GitHub account verification failed.")

    def _validate_scope(self, result, full_name, repository_id, permissions):
        try:
            expiry = datetime.fromisoformat(result["expires_at"].replace("Z", "+00:00"))
            if expiry.tzinfo is None or not 30 < expiry.timestamp() - self._clock() <= 3660:
                raise ValueError()
        except (KeyError, AttributeError, ValueError, OverflowError, TypeError, OSError):
            raise InstallationError("Invalid GitHub token expiration.") from None
        repositories = result.get("repositories")
        if (result.get("repository_selection") != "selected"
                or not isinstance(repositories, list) or len(repositories) != 1
                or not isinstance(repositories[0], dict) or type(repositories[0].get("id")) is not int
                or repositories[0]["id"] != repository_id
                or not isinstance(repositories[0].get("full_name"), str)
                or repositories[0]["full_name"].lower() != full_name.lower()
                or result.get("permissions") not in (permissions, {**permissions, "metadata": "read"})):
            raise InstallationError("GitHub returned an unexpected token scope.")

    def _revoke(self, token):
        # Only cleanup may be retried. A lost mint response has no usable token
        # to revoke, so GitHub's own expiration remains the upper bound.
        for _ in range(2):
            try:
                status, _ = self._send("DELETE", "/installation/token", "Bearer " + token)
            except InstallationError:
                continue
            if status == 204:
                return
            if status < 500 and status != 408:
                break
        raise RevocationError("GitHub could not confirm temporary token revocation.") from None

    @contextmanager
    def scoped(self, owner: str, repo: str, repository_id: int, permissions: dict):
        if (not isinstance(owner, str) or not re.fullmatch(r"[A-Za-z0-9-]{1,39}", owner)
                or not isinstance(repo, str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,100}", repo)
                or repo in {".", ".."} or type(repository_id) is not int or repository_id <= 0
                or not isinstance(permissions, dict) or not permissions
                or not self._PERMISSIONS.issuperset(permissions)
                or any(level != "read" for level in permissions.values())):
            raise AuthorizationError("A selected repository and limited read permissions are required.")
        permissions = dict(permissions)
        jwt = self._jwt()
        status, installation = self.request("GET", f"/repos/{owner}/{repo}/installation", jwt)
        if (status != 200 or not isinstance(installation, dict)
                or type(installation.get("id")) is not int or installation["id"] <= 0
                or installation.get("client_id") != self._config.client_id
                or installation.get("target_type") not in {"User", "Organization"}
                or installation.get("suspended_at") is not None):
            raise InstallationError("Install the project GitHub App on the selected repository.")
        status, result = self._send("POST", f"/app/installations/{installation['id']}/access_tokens",
                                    "Bearer " + jwt, {"repository_ids": [repository_id], "permissions": permissions})
        token = result.get("token") if isinstance(result, dict) else None
        if not Broker.valid_token(token):
            raise InstallationError("GitHub did not issue a usable temporary token.")
        try:
            if status != 201:
                raise InstallationError("Unexpected GitHub token response.")
            self._validate_scope(result, f"{owner}/{repo}", repository_id, permissions)
            yield token
        finally:
            self._revoke(token)
