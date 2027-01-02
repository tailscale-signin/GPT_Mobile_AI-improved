"""Bounded Gateway-local routing observations, separate from retained evidence.

Only opaque route hashes, coarse context and measured outcomes are persisted in
the existing owner-encrypted store. Neither a query nor a visited URL is a key.
"""
from collections import OrderedDict
import hashlib
import json
import math
import os
import re
import threading
import time
from urllib.parse import urlsplit

from v14.web_crawl_policy import WebError

AGE_MS = 30 * 86400000
HALF_LIFE_MS = 7 * 86400000
MAX_ROUTES, MAX_SAMPLES, MAX_OWNERS = 256, 32, 32
LEVELS = ('instant', 'fast', 'medium', 'high', 'extra_high', 'pro', 'ultra')
OUTCOMES = {'useful', 'irrelevant', 'empty', 'failure', 'timeout', 'rate_limited', 'blocked', 'cancelled'}


def retention_allowed(control):
    """Only the authenticated caller installs this callback; model options cannot opt in."""
    permission = getattr(control, 'retain_performance', None)
    try:
        return (os.getenv('GATEWAY_WEB_PERFORMANCE_LEARNING', '1') == '1'
                and callable(permission) and permission() is True)
    except (OSError, ValueError, RuntimeError):
        return False


def context(filters):
    return (filters.get('language', 'und'), filters.get('region', 'unknown'),
            'dated' if filters.get('dateFrom') or filters.get('dateTo') else 'general')


def key(*parts):
    return hashlib.sha256(json.dumps(['gateway-web-v1', *parts], separators=(',', ':')).encode()).hexdigest()


def quality(query, row):
    """A relevance/readability hint, never a claim verifier or publisher trust score."""
    words = {w for w in re.findall(r'[^\W_]{3,}', query.casefold()) if w not in
             {'the', 'and', 'for', 'with', 'what', 'how', 'are', 'from', 'that', 'this', 'compare'}}
    text = ' '.join(str(row.get(k, '')) for k in ('title', 'snippet', 'description')).casefold()
    if not words or not any(w in text for w in words):
        return 0
    return 100 if len(text.strip()) >= 80 else 65 if len(text.strip()) >= 24 else 25


def failure_outcome(code):
    if code in {'DNS_FAILED', 'PRIVATE_DESTINATION', 'INVALID_URL', 'INVALID_QUERY', 'WEB_SITE_EXCLUDED',
                'SEARCH_BINDING_CHANGED', 'PHYSICAL_BUDGET_EXHAUSTED', 'COST_BUDGET_EXHAUSTED',
                'SEARCH_COST_UNAVAILABLE_OR_EXHAUSTED', 'RESOURCE_BUSY'}:
        return None
    if code == 'CANCELLED':
        return 'cancelled'
    if code in {'TIMEOUT', 'READ_TIMEOUT', 'NETWORK_TIMEOUT'}:
        return 'timeout'
    if code in {'RATE_LIMITED', 'ORIGIN_COOLDOWN'}:
        return 'rate_limited'
    if code in {'ACCESS_RESTRICTED', 'ROBOTS_DISALLOWED', 'CHALLENGE'}:
        return 'blocked'
    return 'failure'


class WebPerformance:
    """One encrypted bounded document per principal; reset fences in-flight tickets."""
    ID, KIND = 'route-observations-v1', 'performance'

    def __init__(self, service, now=None):
        self.service, self.now = service, now or (lambda: int(time.time() * 1000))
        self.lock = threading.RLock()
        self.owners = OrderedDict()

    def _book(self, owner):
        if owner in self.owners:
            self.owners.move_to_end(owner)
            return self.owners[owner]
        book = {'generation': object(), 'routes': OrderedDict()}
        try:
            saved = self.service.load(owner, self.ID, self.KIND)
            if saved.get('schema') == 1 and isinstance(saved.get('routes'), list):
                for row in saved['routes'][-MAX_ROUTES:]:
                    if not isinstance(row, dict) or not re.fullmatch('[a-f0-9]{64}', str(row.get('id', ''))):
                        continue
                    samples = [s for s in row.get('samples', [])[-MAX_SAMPLES:] if self._valid(s)]
                    if samples:
                        book['routes'][row['id']] = samples
        except (WebError, OSError, ValueError, TypeError, RuntimeError):
            pass  # Optional preferences never block authorized fresh work.
        self.owners[owner] = book
        while len(self.owners) > MAX_OWNERS:
            self.owners.popitem(last=False)
        return book

    def _valid(self, sample):
        return (isinstance(sample, list) and len(sample) in (4, 5)
                and (len(sample) == 4 or sample[4] in LEVELS)
                and type(sample[0]) is int and 0 <= self.now() - sample[0] <= AGE_MS
                and type(sample[1]) is int and 0 <= sample[1] <= 300000
                and isinstance(sample[2], str) and sample[2] in OUTCOMES
                and type(sample[3]) is int and 0 <= sample[3] <= 100)

    def begin(self, owner, route, permitted):
        if not owner or not permitted():
            return None
        with self.lock:
            return owner, route, self._book(owner)['generation'], permitted

    def record(self, ticket, outcome, milliseconds, quality_value=0, *, level=None, reader=None):
        if ticket is None or outcome not in OUTCOMES:
            return
        owner, route, generation, permitted = ticket
        with self.lock:
            book = self.owners.get(owner)
            if book is None or book['generation'] is not generation or not permitted():
                return
            # An alternate reader is only known at completion. Keep the original
            # generation and permission callback even when attributing its work.
            if reader:
                route = key('reader', reader)
            routes = book['routes']
            sample = [self.now(), min(300000, max(0, int(milliseconds))),
                      outcome, min(100, max(0, int(quality_value)))]
            if level in LEVELS:
                sample.append(level)
            routes[route] = (routes.get(route, []) + [sample])[-MAX_SAMPLES:]
            routes.move_to_end(route)
            try:
                self._save(owner, book)
            except (WebError, OSError, ValueError, RuntimeError):
                pass

    def _save(self, owner, book):
        routes = book['routes']
        for route in list(routes):
            routes[route] = [s for s in routes[route] if self._valid(s)]
            if not routes[route]:
                del routes[route]
        while len(routes) > MAX_ROUTES:
            routes.popitem(last=False)
        payload = {'schema': 1, 'routes': [{'id': k, 'samples': v} for k, v in routes.items()]}
        self.service.save(owner, self.ID, self.KIND, payload, expires=self.now() + AGE_MS)

    def estimate(self, owner, route, permitted, *, level=None):
        if not permitted():
            return None
        with self.lock:
            samples = [s for s in self._book(owner)['routes'].get(route, []) if self._valid(s)]
        complete = [s for s in samples if s[2] != 'cancelled']
        if len(complete) < 3:
            return None
        weight = lambda s: math.pow(.5, (self.now() - s[0]) / HALF_LIFE_MS)
        total = sum(map(weight, complete))
        if total < 2.5:
            return None
        useful = [s for s in complete if s[2] == 'useful']
        useful_weight = sum(map(weight, useful))
        reliability = (useful_weight + 1) / (total + 2)
        observed_quality = sum(s[3] * weight(s) for s in complete) / total
        # Other levels inform usefulness only. Never use a slow research
        # request as an Instant timing sample, even after a process restart.
        timed = [s for s in useful if level is None or len(s) == 4 or s[4] == level]
        timed_weight = sum(map(weight, timed))
        ordered = sorted(timed, key=lambda s: s[1])
        def percentile(q, minimum):
            if len(ordered) < minimum:
                return None
            target, seen = timed_weight * q, 0
            for sample in ordered:
                seen += weight(sample)
                if seen >= target:
                    return sample[1]
            return ordered[-1][1]
        average = sum(s[1] * weight(s) for s in timed) / timed_weight if timed else 1500
        return dict(samples=len(complete), usefulRate=reliability, quality=observed_quality,
                    milliseconds=percentile(.9, 10) or average, p50=percentile(.5, 3),
                    p90=percentile(.9, 10), p95=percentile(.95, 20), censored=len(samples) - len(complete))

    def rank(self, owner, route, permitted):
        estimate = self.estimate(owner, route, permitted, level="instant")
        if estimate is None:
            return (1, 1500)
        # Speed can break ties only after useful-evidence eligibility.
        eligible = estimate['usefulRate'] >= .65 and estimate['quality'] >= 65
        return (0 if eligible else 2, estimate['milliseconds'] if eligible else -estimate['usefulRate'])

    def reset(self, owner):
        with self.lock:
            book = {'generation': object(), 'routes': OrderedDict()}
            self.owners[owner] = book
            self.owners.move_to_end(owner)
            while len(self.owners) > MAX_OWNERS:
                self.owners.popitem(last=False)
            self._save(owner, book)

    @staticmethod
    def page_key(url, reader='http'):
        parsed = urlsplit(url)
        return key('page', (parsed.hostname or '').casefold(), reader,
                   'pdf' if parsed.path.casefold().endswith('.pdf') else 'document')
