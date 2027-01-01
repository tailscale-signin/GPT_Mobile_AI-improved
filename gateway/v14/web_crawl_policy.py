"""Shared bounds for Gateway-owned search, acquisition and source accounting."""
from __future__ import annotations

import math
import os
import re
import threading
import time
from contextlib import contextmanager
from urllib.parse import urlsplit

from v14.research import url_identity


class WebError(Exception):
    def __init__(self, code, retryable=False, retry_after=None):
        super().__init__(code)
        self.code, self.retryable, self.retry_after = code, retryable, retry_after


# Distinct sources, attempted pages, metered requests, link depth and wall seconds.
LEVELS = {
    "instant": (2, 4, 12, 0, 15),
    "fast": (3, 6, 20, 1, 25),
    "medium": (5, 10, 35, 1, 40),
    "high": (10, 20, 85, 1, 90),
    "extra_high": (20, 50, 220, 2, 300),
    "pro": (40, 100, 500, 3, 900),
    "ultra": (60, 100, 500, 4, 180),
}

# Interactive turns share the Android IntelligenceEffort acquisition policy.
# Standalone crawler jobs retain their separate, persisted wall-time contracts.
TURN_ACQUISITION_SECONDS = {
    "instant": 3,
    "fast": 6,
    "medium": 20,
    "high": 30,
    "extra_high": 60,
    "pro": 120,
    "ultra": 180,
}


class AcquisitionWindow:
    """One lazily started acquisition clock shared by all calls in an accepted turn.

    Model preparation and final synthesis do not create or renew this clock.
    The exact monotonic deadline also guards a final fractional-second request.
    """
    def __init__(self, seconds, now=None):
        if type(seconds) is not int or not 1 <= seconds <= 900:
            raise ValueError("Invalid acquisition allowance")
        self.seconds = seconds
        self.now = now or time.monotonic
        self.deadline = None

    def remaining(self):
        now = self.now()
        if self.deadline is None:
            self.deadline = now + self.seconds
        remaining = self.deadline - now
        if remaining <= 0:
            raise WebError("WEB_ACQUISITION_EXHAUSTED")
        return min(self.seconds, math.ceil(remaining))

    def expired(self):
        return self.deadline is not None and self.now() >= self.deadline


def limits(options, operation, *, explicit_seeds=False):
    if not isinstance(options, dict):
        raise WebError("INVALID_OPTIONS")
    for field in ("automatic", "allowRemote", "allowPaid", "caching", "background"):
        if field in options and type(options[field]) is not bool:
            raise WebError("INVALID_OPTIONS")
    automatic = options.get("automatic", True) and os.getenv("GATEWAY_AUTOMATIC", "1") == "1"
    background = options.get("background", False)
    level = options.get("level", "high")
    if not isinstance(level, str) or level not in LEVELS:
        raise WebError("INVALID_LEVEL")
    single = operation in ("web_read", "web_extract")
    if single and (background or options.get("maxPages", 1) != 1 or options.get("maxDepth", 0) != 0):
        raise WebError("INVALID_BUDGET")
    # Keep older, explicitly scoped seed requests on their original defaults.
    legacy = "level" not in options and explicit_seeds
    sources, pages, requests, depth, seconds = LEVELS[level]
    if legacy:
        sources, pages, requests, depth, seconds = 100, 100, 500, 5, 900

    def cap(name, default, maximum, absolute, minimum=1):
        value = options.get(name, default)
        if type(value) is not int or not minimum <= value <= absolute:
            raise WebError("INVALID_BUDGET")
        return min(value, maximum)

    pages = cap("maxPages", 1 if single else 10 if legacy else pages, pages, 100)
    from v14.web_filters import normalize
    web = normalize(options.get("webFilters"))
    pages = min(pages, web.get("maxPages", pages))
    sources = cap("maxSources", sources, min(pages, sources), 100)
    requests = cap("maxPhysicalRequests", pages * 5 if legacy else requests, requests, 500)
    workers = min(8 if level == "ultra" else 4, web.get("maxWorkers", 8), sources, requests)
    if "allowedLinks" in web:
        depth = 0
    initial_depth = 0 if single else int(operation == "web_crawl") if legacy else depth
    return {
        "automatic": automatic, "background": background, "level": level, "webFilters": web,
        "maxPages": pages, "maxSources": sources,
        "maxPhysicalRequests": requests,
        "maxDepth": cap("maxDepth", initial_depth, depth, 5, 0),
        "maxWorkers": cap("maxWorkers", workers, workers, 8),
        "maxBytes": cap("maxBytes", 128 * 1024**2, 128 * 1024**2, 128 * 1024**2),
        "timeSeconds": cap("timeSeconds", 30 if legacy else seconds, seconds, 900),
        "maxCostMicrousd": cap("maxCostMicrousd", 0, 500000, 500000, 0),
        "allowPaid": options.get("allowPaid", False), "allowRemote": options.get("allowRemote", False),
        "allowCache": options.get("caching", True),
    }


def crawl_identity(url):
    # Fragment identifiers are never part of an HTTP request. Keep query order intact.
    value = url_identity(url)
    if (value and value.startswith("https://") and urlsplit(value).port is None
            and len(value.encode("utf-8")) <= 8192):
        return value.split("#", 1)[0]
    return None


def source_signature(text):
    """Order-sensitive similarity. Avoid collapsing revisions with changed amounts or negation."""
    words = re.findall(r"[+-]?\d+(?:[.,]\d+)*|[^\W\d_]+", text.casefold())
    markers = tuple(word for word in words if word[0] in "+-0123456789" or word in
                    ("no", "not", "without", "never", "except", "cannot", "false", "true"))
    if len(words) < 20:
        return markers, frozenset()
    return markers, frozenset(hash(tuple(words[i:i + 5])) for i in range(len(words) - 4))


class SourceIndex:
    """Compare all retained pages in one bounded job and preserve all URL receipts."""
    def __init__(self):
        self.exact, self.groups = {}, []

    def classify(self, page):
        ident = page["evidenceId"]
        if page["contentHash"] in self.exact:
            return {"duplicateOf": self.exact[page["contentHash"]]}
        markers, shingles = source_signature(page["text"])
        if shingles:
            for source, previous_markers, previous in self.groups:
                if markers == previous_markers and previous:
                    same = len(shingles.intersection(previous))
                    if same >= .9 * (len(shingles) + len(previous) - same):
                        self.exact[page["contentHash"]] = source
                        return {"nearDuplicateOf": source}
        self.groups.append((ident, markers, shingles))
        self.exact[page["contentHash"]] = ident
        return {}


class OriginPacer:
    """One shared limit across simultaneous jobs, including robots and redirects."""
    def __init__(self, now=time.monotonic, interval=1.0):
        self.now, self.interval = now, interval
        self.lock = threading.Condition()
        self.slots = {}

    @contextmanager
    def request(self, host, deadline, cancelled):
        with self.lock:
            while True:
                now = self.now()
                if cancelled() or now >= deadline:
                    raise WebError("CANCELLED")
                if len(self.slots) >= 2048:
                    self.slots = {k: v for k, v in self.slots.items() if v[0] > 0 or v[1] > now}
                    if host not in self.slots and len(self.slots) >= 2048:
                        raise WebError("RESOURCE_BUSY", True)
                in_flight, next_start = self.slots.get(host, (0, 0))
                if in_flight < 2 and now >= next_start:
                    self.slots[host] = (in_flight + 1, now + self.interval)
                    break
                self.lock.wait(min(.1, deadline - now))
        try:
            yield
        finally:
            with self.lock:
                count, next_start = self.slots[host]
                self.slots[host] = (count - 1, next_start)
                self.lock.notify_all()


class CrawlControl:
    """One control object per running root. Every worker shares the same durable debt."""
    def __init__(self, service, owner, job, cancelled):
        self.service, self.owner, self.job = service, owner, job
        self.mutex = threading.RLock()
        self.pause, self.cancel = threading.Event(), threading.Event()
        self.deadline = time.monotonic() + max(0, job["deadlineMs"] / 1000 - time.time())
        self.cancelled = cancelled
        self.automatic = job.get("automatic", True) and os.getenv("GATEWAY_AUTOMATIC", "1") == "1"
        self.level, self.max_sources = job.get("level", "high"), job.get("maxSources", job["maxPages"])
        self.web_filters = job.get("webFilters", {})
        # Remote renderers cannot enforce restrictions at each redirect.
        self.allow_remote = job.get("allowRemote", False) and not any(
            k in self.web_filters for k in ("allowedLinks", "includeDomains", "excludeDomains"))
        self.allow_cache = job.get("allowCache", False)
        self.allow_paid = job.get("allowPaid", False)
        from v14.web_performance import retention_allowed
        self.learning_allowed = lambda: self.allow_cache and self.web_filters.get('retainPerformance', True) and retention_allowed(self.cancelled)

    def __call__(self):
        from v14.gateway_automatic import automatic_enabled, web_enabled
        return (self.cancel.is_set() or time.monotonic() >= self.deadline or self.cancelled()
                or self.automatic and (not automatic_enabled() or not web_enabled()))

    def checkpoint(self):
        self.service.save(self.owner, self.job["jobId"], "job", self.job)

    def reserve_cost(self, amount):
        with self.mutex:
            job = self.job
            if (self() or not self.allow_remote or not self.allow_paid
                    or job.get("reservedCostMicrousd", 0) + amount > job.get("maxCostMicrousd", 0)
                    or "maxCostMicrousd" in self.web_filters and job.get("reservedCostMicrousd", 0) +
                    job.get("providerReservedMicrousd", 0) + amount > self.web_filters["maxCostMicrousd"]):
                raise WebError("COST_BUDGET_EXHAUSTED")
            job["reservedCostMicrousd"] = job.get("reservedCostMicrousd", 0) + amount
            self.checkpoint()

    def reserve(self):
        with self.mutex:
            if self():
                raise WebError("CANCELLED")
            if self.job["physicalRequests"] >= self.job["maxPhysicalRequests"]:
                raise WebError("PHYSICAL_BUDGET_EXHAUSTED")
            self.job["physicalRequests"] += 1
            self.checkpoint()

    def reserve_bytes(self, size):
        with self.mutex:
            if self():
                raise WebError("CANCELLED")
            job = self.job
            available = job["maxBytes"] - job["downloadedBytes"] - job["reservedBytes"]
            if available <= 0:
                raise WebError("BYTE_BUDGET_EXHAUSTED")
            allowance = min(available, size)
            job["reservedBytes"] += allowance
            self.checkpoint()
            return allowance

    def settle_bytes(self, reserved, received):
        with self.mutex:
            self.job["reservedBytes"] -= reserved
            self.job["downloadedBytes"] += received
            self.checkpoint()


def request_identity(value):
    if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9._:-]{1,192}", value):
        raise WebError("INVALID_OPERATION_ID")
    return value


def discovered(rows, limit):
    """Retain provider attribution but never count snippets as independent evidence."""
    found = {}
    for row in rows[:500]:
        if not isinstance(row, dict):
            continue
        url = crawl_identity(row.get("url"))
        if not url or (url not in found and len(found) >= limit):
            continue
        engines = row.get("foundBy") or [row.get("engine")]
        if not isinstance(engines, list):
            engines = []
        sources = found.setdefault(url, [])
        for name in engines:
            if isinstance(name, str) and 0 < len(name) <= 128 and name not in sources and len(sources) < 8:
                sources.append(name)
    return found
