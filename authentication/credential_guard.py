"""Bounded checks on whole GitHub fields before any truncation or line selection.

An uncertain field withholds the entire operation. No value, match or path belongs
in an exception. These checks complement restricted credentials and data consent.
"""
from __future__ import annotations

import re
from urllib.parse import unquote

from .github_broker import AuthorizationError


_PRIVATE_NAMES = {
    ".git", ".ssh", ".aws", ".azure", ".gnupg", ".kube", ".docker", ".netrc", ".envrc",
    ".git-credentials", ".npmrc", ".pypirc", ".htpasswd", ".pgpass", "credentials",
    "secrets", ".secrets", ".credentials", "local.properties", "key.properties", "keystore.properties", "signing.properties",
    "google-services.json", "googleservice-info.plist", "kubeconfig", "terraform.tfstate",
    "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519", "master.key",
}
_PRIVATE_CONFIG = re.compile(
    r"(?:(?:auth|secrets?|credentials?|(?:private|local)[._-]?config|config[._-]?(?:local|private))"
    r"(?:[._-][a-z0-9_-]+)?\.(?:json|ya?ml|toml|ini|properties|xml|conf|config)|"
    r".*(?:service[-_]?account|firebase-adminsdk|client[-_]?secret|private[-_]?key).*\.json)"
)
_PRIVATE_SUFFIXES = (".key", ".pem", ".jks", ".keystore", ".p12", ".pfx", ".ppk",
                     ".kdbx", ".ovpn", ".tfvars", ".tfstate", ".tfstate.backup", ".env")


def require_public_path(path: str) -> None:
    """Exclude credential stores even when their contents have no recognizable prefix."""
    for segment in path.casefold().split("/"):
        name = re.sub(r"(?:\.(?:bak|old|orig|backup)|~)$", "", segment.strip().rstrip(". "))
        if (name in _PRIVATE_NAMES or name.startswith(".env.") or name.endswith(_PRIVATE_SUFFIXES)
                or _PRIVATE_CONFIG.fullmatch(name)):
            raise AuthorizationError("This path cannot be shared by the GitHub read tool.")


# Prefix checks operate on whitespace-compacted text, so wrapping the token or
# selecting the middle of a PEM file cannot leave an unrecognized suffix.
_COMPACT_TOKEN = re.compile(
    r"(?:gh[pousr]_|github_pat_)[a-z0-9_.-]{12}|-----[a-z]{0,20}PRIVATEKEY(?:BLOCK)?-----", re.I | re.ASCII
)
_PROVIDER = re.compile(
    r"(?<![A-Za-z0-9])(?:sk-|gsk_|nvapi-|hf_|glpat-|xox[baprs]-|sk_live_|rk_live_|npm_|GOCSPX-|ya29\.)[A-Za-z0-9_-]{18}|"
    r"AIza[A-Za-z0-9_-]{35}|(?:AKIA|ASIA)[A-Z0-9]{16}|"
    r"eyJ[A-Za-z0-9_-]{8,1024}\.eyJ[A-Za-z0-9_-]{8,8192}\.[A-Za-z0-9_-]{8}"
)
_URL = re.compile(r"\b[a-z][a-z0-9+.-]{0,31}://[^\s/@?#]{1,4096}@", re.I)
_FIELD = (
    r"(?:[a-z0-9]{0,16}[-_])?(?:api[-_ ]?key|access[-_ ]?key(?:[-_ ]?id)?|"
    r"(?:client[-_ ]?)?secret|private[-_ ]?key|pass(?:word|wd|phrase)|pwd|"
    r"(?:access|refresh|auth|installation|session|personal[-_ ]?access|oauth|id)[-_ ]?token|token|"
    r"cookie|authorization|jwt|bearer[-_ ]?token|(?:decrypted|plain[-_ ]?text)"
    r"(?:[-_ ]?(?:value|credentials?|password|secret|token|api[-_ ]?key))?)"
)
_ASSIGNMENT = re.compile(
    rf"(?:\b|[_-]){_FIELD}[\"']?\s{{0,32}}(?::\s{{0,8}}(?:string\??|str|bytes)\s{{0,8}}=|:(?!:)|=(?!=|>))|"
    rf"""["'](?:name|key|header)["']\s*:\s*["']{_FIELD}["']\s*,\s*["']value["']\s*:|"""
    rf"""<string\s+name=["']{_FIELD}["']\s*>|"""
    r"[?&#](?:key|auth|code|sig(?:nature)?|x-(?:amz|goog)-(?:credential|signature|security-token))=|"
    r"\bbearer\s+(?=[a-z0-9._~+/=-]{8})|\bbasic\s+(?=[a-z0-9+/]{12})", re.I | re.ASCII
)
_WORKFLOW = re.compile(r"""\s{0,64}["']?\$\{\{\s*(?:secrets|env|vars)\.[\w.]+\s*}}""", re.I)
_VALUE = re.compile(r"""\s{0,64}(?:(["'`])\s{0,64})?([^\s"'\x60,;&<>)}\]]{1,4096})""")
_PLACEHOLDER = re.compile(
    r"(?:\*+|x{3,}|\[?redacted|masked|placeholder|example|dummy|changeme|null|none|undefined|"
    r"(?:your[-_]?)?(?:api[-_]?)?(?:key|token|secret|password)(?:[-_]here)?|"
    r"\$(?:\{\{?\s*)?[a-z_][\w.]*|\{\{?[a-z_][\w.]*)", re.I
)
_REFERENCE = re.compile(
    r"(?:string\??|str|bytes|authentication|authorization|credentials?|"
    r"(?:os\.(?:environ|getenv)|process\.env|system\.getenv|getenv|env|secrets|config|settings|"
    r"vault|credentials)(?:\b|[.(\[])\S*)", re.I
)
_ESCAPES = re.compile(r"\\(?:u00|x)([0-9a-fA-F]{2})")
_WRAP = re.compile(r"\\(?:n|r|\r?\n)|[\u200b-\u200f\u2060\ufeff]")


def _suspect(text: str, credentials: tuple[str, ...]) -> bool:
    compact = "".join(text.split())
    if (any(secret and (secret in text or secret in compact) for secret in credentials)
            or _COMPACT_TOKEN.search(compact) or _PROVIDER.search(text) or _URL.search(text)
            or ("\n" in text and _PROVIDER.search(re.sub(r"\r?\n[ \t]*", "", text)))):
        return True
    for match in _ASSIGNMENT.finditer(text):
        value = _VALUE.match(text, match.end())
        if value is None or _WORKFLOW.match(text, match.end()):
            continue
        quote, literal = value.groups()
        # Inspect the value after the scheme separately, including quoted headers.
        if literal.lower() in {"basic", "bearer", "token"} and "authorization" in match[0].lower():
            auth = _VALUE.match(text, value.end())
            if not auth or _PLACEHOLDER.fullmatch(auth[2]) or _WORKFLOW.match(text, value.end()):
                continue
        elif _PLACEHOLDER.fullmatch(literal) or (not quote and _REFERENCE.fullmatch(literal)):
            continue
        return True
    return False


def require_safe_text(text: str, credentials: tuple[str, ...] = ()) -> str:
    """Inspect whole fields and up to two rounds of URL and ASCII escaping."""
    if len(text) > 1024 * 1024:
        raise AuthorizationError("GitHub content exceeds the inspection limit.")
    candidate = text
    for _ in range(3):
        if _suspect(candidate, credentials):
            raise AuthorizationError("Potentially sensitive GitHub content was withheld.")
        decoded = _WRAP.sub("", candidate).replace('\\"', '"').replace("\\'", "'")
        decoded = _ESCAPES.sub(lambda m: chr(int(m[1], 16)), decoded)
        if "%" in decoded:
            decoded = unquote(decoded)
        if decoded == candidate:
            return text
        candidate = decoded
    raise AuthorizationError("GitHub content could not be safely inspected.")
