"""Explicit photo turns only. No model tools, credential forwarding or result persistence."""
import base64
import http.client
import json
import re
import threading
import time
from urllib.parse import urlsplit, urlunsplit
from uuid import UUID

import httpx

from v14.academic import _PinnedHTTPS
from v14.gateway_automatic import automatic_enabled, web_enabled
from v14.web_crawl_policy import WebError
from v14.web_discovery import searxng_address
from v14.web_intelligence import public_destination
from v14 import web_filters


_GOOGLE = {f"{prefix}tbn{i}.gstatic.com" for prefix in ("", "encrypted-") for i in range(4)}
_BING = {"th.bing.com"} | {f"tse{i}.mm.bing.net" for i in range(1, 5)}
HOSTS = {
    "brave.images": {"imgs.search.brave.com"},
    "google images": _GOOGLE,
    "bing images": _BING,
    "duckduckgo images": _BING | {"external-content.duckduckgo.com", "images.duckduckgo.com"},
    "google cse images": _GOOGLE,
    "qwant images": _BING | {f"{p}{i}.qwant.com" for p in ("s", "t") for i in range(1, 5)},
}
_MAX_IMAGE = 300 * 1024
_MAX_RESPONSE = 1_850_000
_MAX_DOWNLOADS = 8
_SLOTS = threading.BoundedSemaphore(4)
_HOST = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}")
_BAD_URL = re.compile(r"[\x00-\x20\x7f\\]")
_KEYS = {"operation", "schemaVersion", "operationId", "engine", "query"}


def _check(stop, deadline):
    if stop() or not automatic_enabled() or not web_enabled():
        raise WebError("CANCELLED")
    if time.monotonic() >= deadline:
        raise WebError("PHOTO_SEARCH_TIMEOUT", True)


def _json(endpoint, stop, deadline, data=None):
    """Loopback only, fixed by the PC operator. Never use HTTP environment credentials."""
    _check(stop, deadline)
    timeout = min(1.25 if data is None else 6, max(.1, deadline - time.monotonic()))
    method = "GET" if data is None else "POST"
    target = endpoint.removesuffix("/search") + "/config" if data is None else endpoint
    try:
        with httpx.Client(timeout=timeout, trust_env=False, follow_redirects=False) as client:
            with client.stream(method, target, data=data, headers={"Accept-Encoding": "identity"}) as response:
                if (response.status_code != 200 or response.headers.get("content-encoding", "identity") != "identity"
                        or response.headers.get("content-type", "").split(";")[0].strip() != "application/json"):
                    raise WebError("PHOTO_SERVICE_UNAVAILABLE", True)
                body = bytearray()
                for chunk in response.iter_bytes(chunk_size=32768):
                    _check(stop, deadline)
                    if len(body) + len(chunk) > 1024 * 1024:
                        raise WebError("PHOTO_RESPONSE_TOO_LARGE")
                    body.extend(chunk)
        value = json.loads(body)
    except (httpx.HTTPError, OSError, ValueError, RecursionError):
        raise WebError("PHOTO_SERVICE_UNAVAILABLE", True) from None
    if not isinstance(value, dict):
        raise WebError("INVALID_PHOTO_RESPONSE")
    return value


def _enabled(endpoint, stop, deadline):
    # SearXNG falls back to defaults for an unknown name and can override disabled
    # engines when explicitly selected. Verify its current engine registry first.
    rows = _json(endpoint, stop, deadline).get("engines")
    if not isinstance(rows, list):
        return []
    return sorted({r["name"] for r in rows if isinstance(r, dict)
                   and isinstance(r.get("name"), str) and r["name"] in HOSTS
                   and r.get("enabled") is True and r.get("safesearch") is True
                   and isinstance(r.get("categories"), list) and "images" in r["categories"]})


def available(stop):
    endpoint = searxng_address()
    if not endpoint or web_filters.price("local.searxng") != 0:
        return []
    try:
        return _enabled(endpoint, stop, time.monotonic() + 1.5)
    except WebError:
        return []


def _validate(payload):
    if (not isinstance(payload, dict) or set(payload) - {"includeDomains", "excludeDomains", "maxPreviews"} != _KEYS or payload["operation"] != "photo_search"
            or type(payload["schemaVersion"]) is not int or payload["schemaVersion"] != 1):
        raise WebError("INVALID_PHOTO_REQUEST")
    try:
        if str(UUID(str(payload["operationId"]))) != payload["operationId"]:
            raise ValueError
    except ValueError:
        raise WebError("INVALID_OPERATION_ID") from None
    engine = payload["engine"]
    if not isinstance(engine, str) or engine not in HOSTS:
        raise WebError("INVALID_PHOTO_ENGINE")
    query = payload["query"]
    # RawTextQuery supports bang routing and language / timeout directives.
    if (not isinstance(query, str) or not 1 <= len(query.strip()) <= len(query) <= 240
            or not query.isprintable() or re.search(r"[!<>:@\\]|(?:^|\s)www\.", query, re.I)):
        raise WebError("INVALID_PHOTO_QUERY")
    filters = web_filters.normalize({key: payload[key] for key in ("includeDomains", "excludeDomains") if key in payload})
    limit = payload.get("maxPreviews", 6)
    if type(limit) is not int or not 1 <= limit <= 6:
        raise WebError("INVALID_PHOTO_LIMIT")
    return engine, query.strip(), filters, limit


def _url(value, hosts=None):
    if (not isinstance(value, str) or not 10 <= len(value) <= 4096
            or not value.isprintable() or not value.startswith("https://") or _BAD_URL.search(value)):
        return None
    try:
        parsed = urlsplit(value)
        host = parsed.hostname
        if (not host or parsed.netloc.lower() != host or len(host) > 253 or not _HOST.fullmatch(host)
                or host.endswith((".local", ".localhost", ".internal", ".home.arpa", ".lan"))):
            return None
        if hosts is not None and (host not in hosts or parsed.fragment or not parsed.path.startswith("/")
                                  or parsed.path.startswith("//") or not value.isascii()):
            return None
        return value
    except ValueError:
        return None


def _matches(media_type, data):
    if media_type == "image/jpeg":
        return data.startswith(b"\xff\xd8\xff") and data.endswith(b"\xff\xd9")
    if media_type == "image/png":
        return data.startswith(b"\x89PNG\r\n\x1a\n") and data[12:16] == b"IHDR" and data[-8:-4] == b"IEND"
    if media_type == "image/webp":
        return (data.startswith(b"RIFF") and data[8:12] == b"WEBP"
                and int.from_bytes(data[4:8], "little") + 8 == len(data))
    return False


def _preview(url, stop, deadline):
    # Only called with a thumbnail from the chosen engine's fixed host set.
    _check(stop, deadline)
    parsed, address = public_destination(url)
    conn = _PinnedHTTPS(parsed.hostname, address)
    try:
        _check(stop, deadline)
        conn.timeout = min(2, max(.1, deadline - time.monotonic()))
        path = urlunsplit(("", "", parsed.path, parsed.query, ""))
        conn.request("GET", path, headers={"Accept": "image/jpeg,image/png,image/webp",
                                          "Accept-Encoding": "identity", "User-Agent": "NexusAI-PhotoSearch/1.0"})
        response = conn.getresponse()
        if response.status in (403, 429, 503) or response.getheader("cf-mitigated", "").lower() == "challenge":
            raise WebError("PHOTO_ENGINE_UNAVAILABLE")
        if response.status != 200 or response.getheader("Content-Encoding", "identity").lower() != "identity":
            return None
        mime = response.getheader("Content-Type", "").split(";")[0].strip().lower()
        length = response.getheader("Content-Length")
        if mime not in ("image/jpeg", "image/png", "image/webp") or (length and not 0 < int(length) <= _MAX_IMAGE):
            return None
        data = bytearray()
        while len(data) <= _MAX_IMAGE:
            _check(stop, deadline)
            chunk = response.read1(min(32768, _MAX_IMAGE + 1 - len(data)))
            if not chunk:
                break
            data.extend(chunk)
        if len(data) > _MAX_IMAGE or (length and len(data) != int(length)) or not _matches(mime, data):
            return None
        return base64.b64encode(data).decode("ascii")
    finally:
        conn.close()


def _collect(engine, rows, stop, deadline, filters, limit):
    result = {"engine": engine, "results": []}
    seen, attempts = set(), 0
    for row in rows[:100]:
        if attempts >= _MAX_DOWNLOADS or len(result["results"]) >= limit or time.monotonic() >= deadline:
            break
        _check(stop, deadline)
        if not isinstance(row, dict) or row.get("engine") != engine:
            continue
        page = _url(row.get("url"))
        thumbnail = row.get("thumbnail_src")
        # Protocol-relative thumbnails still have to match this engine's exact HTTPS host list.
        if isinstance(thumbnail, str) and thumbnail.startswith("//"):
            thumbnail = "https:" + thumbnail
        thumbnail = _url(thumbnail, HOSTS[engine])
        if not page or not thumbnail or thumbnail in seen or page in seen or not web_filters.site_allowed(page, filters):
            continue
        title = row.get("title")
        if not isinstance(title, str):
            continue
        title = " ".join(re.sub(r"<[^>]*>", "", title[:512]).split())[:180]
        if not title or not title.isprintable():
            title = urlsplit(page).hostname
        seen.add(thumbnail)
        attempts += 1
        try:
            preview = _preview(thumbnail, stop, deadline)
        except WebError as error:
            if error.code == "CANCELLED":
                raise
            if error.code == "PHOTO_ENGINE_UNAVAILABLE":
                if not result["results"]:
                    raise
                result["engineUnavailable"] = True
                break
            if error.code == "PHOTO_SEARCH_TIMEOUT":
                break
            continue
        except (http.client.HTTPException, OSError, ValueError):
            continue
        if preview:
            item = {"title": title, "url": page, "thumbnail_src": thumbnail, "preview": preview}
            result["results"].append(item)
            if len(json.dumps(result)) > _MAX_RESPONSE:
                result["results"].pop()
                break
            seen.add(page)
    return result


def execute(payload, stop):
    engine, query, filters, limit = _validate(payload)
    endpoint = searxng_address()
    if not endpoint or not automatic_enabled() or not web_enabled():
        raise WebError("PHOTO_SEARCH_DISABLED")
    if not _SLOTS.acquire(blocking=False):
        raise WebError("PHOTO_SEARCH_BUSY", True)
    try:
        deadline = time.monotonic() + 13
        if engine not in _enabled(endpoint, stop, deadline):
            raise WebError("PHOTO_ENGINE_DISABLED")
        if not web_filters.reserve_provider(stop, "local.searxng", {"maxCostMicrousd": 0}):
            raise WebError("PHOTO_PROVIDER_NOT_FREE")
        # Do not also specify categories. SearXNG would add every image engine.
        response = _json(endpoint, stop, deadline, {
            "q": query, "engines": engine, "format": "json", "safesearch": "2",
        })
        rows = response.get("results")
        if not isinstance(rows, list):
            raise WebError("INVALID_PHOTO_RESPONSE")
        result = _collect(engine, rows, stop, deadline, filters, limit)
        if stop() or searxng_address() != endpoint or not automatic_enabled() or not web_enabled():
            raise WebError("CANCELLED")
        # SearXNG can return HTTP 200 with the selected engine suspended or offline.
        # Keep the translated provider message private and never retry a refusal automatically.
        unavailable = response.get("unresponsive_engines")
        if isinstance(unavailable, list) and any(
                isinstance(entry, list) and len(entry) >= 2 and entry[0] == engine for entry in unavailable):
            if not result["results"]:
                raise WebError("PHOTO_ENGINE_UNAVAILABLE")
            result["engineUnavailable"] = True
        return result
    finally:
        _SLOTS.release()
