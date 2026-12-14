"""Complete bounded RFC 9309 policy matching shared by every companion redirect."""
from urllib.parse import urlsplit

from .contracts import require

USER_AGENT = "GPTMobileCrawler/1.0"
PRODUCT_TOKEN = "gptmobilecrawler"
MAX_ROBOTS_BYTES = 1024 * 1024
POLICY_CONTRACT = {
    "version": 1,
    "userAgent": USER_AGENT,
    "robots": "RFC9309_COMPLETE_V1",
    "publicDestinations": True,
    "redirectsWithinScope": True,
    "sourceCooldown": True,
}
_UNRESERVED = frozenset(b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
_HEX = frozenset("0123456789abcdefABCDEF")


def normalize_octets(value):
    result, index = [], 0
    while index < len(value):
        char = value[index]
        if char == "%" and index + 2 < len(value) and set(value[index + 1:index + 3]) <= _HEX:
            octet = int(value[index + 1:index + 3], 16)
            result.append(chr(octet) if octet in _UNRESERVED else f"%{octet:02X}")
            index += 3
        else:
            result.append(char if ord(char) < 128 else "".join(f"%{octet:02X}" for octet in char.encode("utf-8")))
            index += 1
    return "".join(result)


def octet_length(value):
    count, index = 0, 0
    while index < len(value):
        index += 3 if value[index] == "%" and index + 2 < len(value) and set(value[index + 1:index + 3]) <= _HEX else 1
        count += 1
    return count


def matches(pattern, target):
    anchored = pattern.endswith("$")
    segments = pattern.removesuffix("$").split("*")
    if not target.startswith(segments[0]):
        return False
    offset = len(segments[0])
    for index, segment in enumerate(segments[1:], 1):
        if anchored and index == len(segments) - 1:
            return target.endswith(segment) and len(target) - len(segment) >= offset
        found = target.find(segment, offset)
        if found < 0:
            return False
        offset = found + len(segment)
    return not anchored or offset == len(target)


def robots_allows(body, url, complete=True):
    require(complete and len(body) <= MAX_ROBOTS_BYTES, "Robots policy is incomplete.", "ROBOTS_UNAVAILABLE")
    try:
        text = body.decode("utf-8-sig", errors="strict")
    except UnicodeError:
        require(False, "Robots policy encoding is invalid.", "ROBOTS_UNAVAILABLE")
    groups, agents, rules, records = [], [], [], False
    for line in text.splitlines():
        field, separator, value = line.split("#", 1)[0].strip().partition(":")
        field, value = field.strip().lower(), value.strip()
        if field == "user-agent":
            if records:
                groups.append((agents, rules))
                agents, rules, records = [], [], False
            agents.append(value.lower())
        elif field in ("allow", "disallow") and agents:
            records = True
            if value.startswith("/"):
                pattern = normalize_octets(value)
                rules.append((sum(octet_length(part) for part in pattern.removesuffix("$").split("*")), field == "allow", pattern))
    groups.append((agents, rules))
    chosen = [rules for agents, rules in groups if PRODUCT_TOKEN in agents]
    if not chosen:
        chosen = [rules for agents, rules in groups if "*" in agents]
    split = urlsplit(url)
    path = normalize_octets((split.path or "/") + ("?" + split.query if split.query else ""))
    selected = max((rule for rules in chosen for rule in rules if matches(rule[2], path)), default=None)
    return selected is None or selected[1]
