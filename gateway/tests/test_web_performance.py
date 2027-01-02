"""Gateway learning is durable, private, bounded and consumed by real routing."""
import contextlib
import json
import os
from pathlib import Path
import sqlite3
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from v14.web_discovery import search
from v14.web_intelligence import WebIntelligence, WebError, tool_definitions
from v14.web_performance import AGE_MS, MAX_ROUTES, MAX_SAMPLES, WebPerformance, context, key


class Access:
    allowed = True
    cancelled = False

    def __call__(self):
        return self.cancelled

    def retain_performance(self):
        return self.allowed


class PerformanceTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / 'gateway.sqlite3'
        self.access = Access()
        self.web = WebIntelligence(self.tx)
        self.addCleanup(self.web.acquisition.shutdown)
        self.now = [0.0]
        self.names = ['quick_irrelevant_web_search', 'slow_useful_web_search', 'quick_useful_web_search']
        definitions = {name: {'function': dict(tool_definitions()['web_search']['function'], name=name)} for name in self.names}
        patcher = patch('v14.web_discovery.catalog', return_value=(definitions, {n: 'binding:' + n for n in self.names}))
        patcher.start()
        self.addCleanup(patcher.stop)
        settings = patch.dict(os.environ, {'GATEWAY_EXCLUSIVE_READ_TOOLS': json.dumps(self.names),
                                          'WEB_INTELLIGENCE_SEARXNG': '', 'GATEWAY_WEB_PERFORMANCE_LEARNING': '1'})
        settings.start()
        self.addCleanup(settings.stop)

        def dispatch(name, args, **kwargs):
            self.now[0] += .001 if 'irrelevant' in name else .8 if name.startswith('slow') else .04
            title = 'Unrelated gardening material' if 'irrelevant' in name else 'Kotlin collections original documentation'
            return [dict(url='https://' + name.replace('_', '-') + '.example/' + str(n), title=title,
                         snippet=(title + ' with complete supporting details and source passages. ') * 2) for n in range(2)]
        self.runtime = SimpleNamespace(_execute_mcp_tool_single=Mock(side_effect=dispatch))
        self.web.search = lambda query, stop: search(self.runtime, query, stop)

    def tx(self, operation):
        with contextlib.closing(sqlite3.connect(self.path)) as db:
            with db:
                return operation(db)

    def run_search(self, level='pro', **options):
        with patch('v14.web_discovery.time.monotonic', side_effect=lambda: self.now[0]):
            return self.web.execute('owner', dict(operation='web_search', query='Kotlin collections private query marker',
                                                options=dict(level=level, **options)), self.access)

    def test_deeper_research_teaches_instant_after_restart_without_rewarding_irrelevance(self):
        for _ in range(3):
            result = self.run_search()
            self.assertEqual(3, result['physicalRequests'])
        saved = self.web.load('owner', WebPerformance.ID, WebPerformance.KIND)
        serialized = json.dumps(saved)
        self.assertNotIn('private query marker', serialized)
        self.assertNotIn('example', serialized)
        self.assertNotIn('quick_useful', serialized)
        restored = WebIntelligence(self.tx)
        self.addCleanup(restored.acquisition.shutdown)
        restored.search = self.web.search
        self.web = restored
        self.runtime._execute_mcp_tool_single.reset_mock()
        result = self.run_search('instant')
        self.assertEqual(['quick_useful_web_search'], [call.args[0] for call in self.runtime._execute_mcp_tool_single.call_args_list])
        self.assertEqual(1, result['physicalRequests'])
        route = key('engine', self.names[2], 'binding:' + self.names[2], {}, context({}))
        estimate = restored.performance.estimate('owner', route, lambda: True)
        self.assertGreaterEqual(estimate['samples'], 4)
        self.assertIsNone(estimate['p90'])
        self.assertIsNone(restored.performance.estimate('another-owner', route, lambda: True))
        self.assertIsNone(restored.performance.estimate('owner', key('engine', self.names[2], 'changed-binding', {}, context({})), lambda: True))

    def test_instant_latency_ignores_deep_timing_and_provider_cache(self):
        route = key('engine', self.names[2], 'binding:' + self.names[2], {}, context({}))
        for _ in range(4):
            self.run_search('ultra')
        def instant():
            return self.web.performance.estimate('owner', route, lambda: True, level='instant')
        self.assertGreater(instant()['usefulRate'], .65)
        self.assertEqual(1500, instant()['milliseconds'])
        self.assertIsNone(instant()['p50'])
        dispatch = self.runtime._execute_mcp_tool_single.side_effect
        self.runtime._execute_mcp_tool_single.side_effect = lambda *a, **kw: dict(cached=True, results=dispatch(*a, **kw))
        self.run_search('instant')
        self.assertEqual(4, instant()['samples'])
        self.runtime._execute_mcp_tool_single.side_effect = dispatch
        for _ in range(3):
            self.run_search('instant')
        self.assertAlmostEqual(40, instant()['p50'], delta=1)

    def test_late_alternate_reader_cannot_repopulate_a_reset(self):
        def complete(*args):
            self.web.performance.reset('owner')
            return dict(backend='alternate', text='A complete source passage', complete=True)
        control = SimpleNamespace(learning_allowed=lambda: True)
        with patch.object(self.web, '_read', side_effect=complete):
            self.web.read('owner', 'https://example.com/article', 100, control)
        self.assertEqual([], self.web.load('owner', WebPerformance.ID, WebPerformance.KIND)['routes'])

    def test_unrelated_page_text_does_not_earn_useful_latency(self):
        url = 'https://publisher.example/article'
        control = SimpleNamespace(learning_allowed=lambda: True, learning_query='ceramic turbine blades', level='instant')
        with patch.object(self.web, '_read', return_value=dict(text='A sourdough bread recipe ' * 10, complete=True)):
            for _ in range(3):
                self.web.read('owner', url, 100, control)
        self.assertEqual(2, self.web.performance.rank('owner', WebPerformance.page_key(url), lambda: True)[0])

    def test_private_temporary_cache_optout_and_revocation_never_record(self):
        for options in ({'caching': False}, {'temporary': True}, {'webFilters': {'retainPerformance': False}}):
            self.run_search(**options)
        self.access.allowed = False
        self.run_search()
        with self.assertRaisesRegex(WebError, 'NOT_FOUND'):
            self.web.load('owner', WebPerformance.ID, WebPerformance.KIND)
        self.access.allowed = True
        ticket = self.web.performance.begin('owner', key('fixture'), self.access.retain_performance)
        self.access.allowed = False
        self.web.performance.record(ticket, 'useful', 10, 100)
        with self.assertRaisesRegex(WebError, 'NOT_FOUND'):
            self.web.load('owner', WebPerformance.ID, WebPerformance.KIND)

    def test_a_new_or_changed_provider_binding_cannot_enter_an_accepted_turn(self):
        from v14.exclusive_contract import physical_observer
        bindings = {name: 'binding:' + name for name in self.names}
        bindings[self.names[-1]] = 'previous-credential-scope'
        marker = physical_observer.set(({'permissions': {'tools': bindings}}, lambda *args: None))
        try:
            with self.assertRaisesRegex(WebError, 'SEARCH_BINDING_CHANGED'):
                self.run_search('ultra')
        finally:
            physical_observer.reset(marker)
        self.runtime._execute_mcp_tool_single.assert_not_called()

    def test_reset_fences_old_completions_and_survives_restart(self):
        route = key('fixture')
        ticket = self.web.performance.begin('owner', route, lambda: True)
        for _ in range(3):
            self.web.performance.record(ticket, 'useful', 50, 100)
        self.assertIsNotNone(self.web.performance.estimate('owner', route, lambda: True))
        self.web.performance.reset('owner')
        self.web.performance.record(ticket, 'useful', 1, 100)
        restored = WebPerformance(self.web)
        self.assertIsNone(restored.estimate('owner', route, lambda: True))
        self.assertEqual([], self.web.load('owner', WebPerformance.ID, WebPerformance.KIND)['routes'])

    def test_live_page_learning_excludes_cache_and_keeps_query_strings_out_of_storage(self):
        url = 'https://publisher.example/report?secret=do-not-store'
        reader = SimpleNamespace(read=Mock(return_value=dict(finalUrl=url, text='Original evidence ' * 30,
                                 complete=True, title='Report', links=[], contentType='text/html')))
        self.web.reader = reader
        for _ in range(3):
            self.web.execute('owner', dict(operation='web_read', url=url, options={'level': 'instant'}), self.access)
        estimate = self.web.performance.estimate('owner', WebPerformance.page_key(url), lambda: True)
        self.assertEqual(3, estimate['samples'])
        state = json.dumps(self.web.load('owner', WebPerformance.ID, WebPerformance.KIND))
        self.assertNotIn('secret', state)
        self.assertNotIn('publisher', state)
        with patch.object(self.web, '_read', return_value=dict(text='Cached body', complete=True, cacheHit=True)):
            self.web.read('owner', url, self.now[0] + 30, SimpleNamespace(learning_allowed=lambda: True))
        self.assertEqual(3, self.web.performance.estimate('owner', WebPerformance.page_key(url), lambda: True)['samples'])

    def test_instant_reads_quick_relevant_pages_before_slow_peers_but_keeps_irrelevant_pages_last(self):
        urls = ['https://irrelevant.example/', 'https://slow.example/', 'https://quick.example/']
        for url, duration in zip(urls, [1, 900, 40]):
            ticket = self.web.performance.begin('owner', WebPerformance.page_key(url), lambda: True)
            for _ in range(3):
                self.web.performance.record(ticket, 'useful', duration, 100)
        rows = [dict(url=url, title='Garden supplies' if i == 0 else 'Kotlin collections documentation',
                     snippet=('Garden plants and fertilizer' if i == 0 else 'Kotlin collections official reference details') * 4)
                for i, url in enumerate(urls)]
        self.web.search = lambda query, stop: rows
        reads = []
        def read(url, deadline, control):
            control.reserve()
            reads.append(url)
            return dict(finalUrl=url, title='Reference', text='Distinct source body ' + url,
                        links=[], complete=True, contentType='text/html')
        self.web.reader = SimpleNamespace(read=read)
        result = self.web.execute('owner', dict(operation='web_research', query='Kotlin collections documentation',
                                              options=dict(level='instant', maxWorkers=1)), self.access)
        self.assertEqual([urls[2], urls[1]], reads)
        self.assertEqual(2, result['uniqueSources'])


class BoundsTests(unittest.TestCase):
    def test_retention_and_censoring_are_bounded_and_failures_are_not_fast_successes(self):
        class Store:
            saved = None
            def load(self, *args):
                if self.saved is None:
                    raise WebError('NOT_FOUND')
                return self.saved
            def save(self, owner, ident, kind, payload, **kwargs):
                self.saved = payload
        store, now = Store(), [1000]
        book = WebPerformance(store, lambda: now[0])
        route = key('target')
        ticket = book.begin('owner', route, lambda: True)
        for _ in range(3):
            book.record(ticket, 'useful', 300, 100)
        book.record(ticket, 'cancelled', 1)
        first = book.estimate('owner', route, lambda: True)
        self.assertEqual((3, 1, 300), (first['samples'], first['censored'], first['p50']))
        for _ in range(4):
            book.record(ticket, 'timeout', 3000)
        self.assertEqual(2, book.rank('owner', route, lambda: True)[0])
        for n in range(MAX_ROUTES + 2):
            book.record(book.begin('owner', key(str(n)), lambda: True), 'useful', 100, 100)
        self.assertEqual(MAX_ROUTES, len(store.saved['routes']))
        for _ in range(MAX_SAMPLES + 4):
            book.record(book.begin('owner', key('last'), lambda: True), 'empty', 100)
        self.assertLessEqual(max(len(row['samples']) for row in store.saved['routes']), MAX_SAMPLES)
        now[0] += AGE_MS + 1
        self.assertIsNone(WebPerformance(store, lambda: now[0]).estimate('owner', key('last'), lambda: True))


class RouteTests(unittest.TestCase):
    def test_authenticated_retention_and_reset_remain_owner_scoped(self):
        from fastapi import FastAPI, Request
        from fastapi.testclient import TestClient
        from v14.gateway_automatic import crawler_path
        from v14.web_intelligence_routes import install_web_intelligence
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'gateway.sqlite3'
            def transaction(operation):
                with contextlib.closing(sqlite3.connect(path)) as db:
                    with db:
                        return operation(db)
            app = FastAPI()
            principal = SimpleNamespace(id='owner', scopes={'chat', 'tools'})
            permitted = [True]
            @app.middleware('http')
            async def identity(request: Request, call_next):
                request.state.principal = principal
                return await call_next(request)
            runtime = SimpleNamespace(gateway_conversations=SimpleNamespace(gateway_id=lambda: 'gateway'))
            engine = install_web_intelligence(app, runtime, transaction, lambda owner: permitted[0])
            self.addCleanup(engine.acquisition.shutdown)
            observed = []
            def search(query, control):
                observed.append(control.learning_allowed())
                return [dict(url='https://example.org', title='Observed source')]
            engine.search = search
            payload = dict(operation='web_search', query='public terms')
            with TestClient(app) as client:
                for headers, options, expected in [({}, {}, False), ({'X-Gateway-Conversation-Retention': 'full'}, {}, True),
                                                   ({'X-Gateway-Conversation-Retention': 'full'}, {'caching': False}, False),
                                                   ({'X-Gateway-Conversation-Retention': 'full'}, {'webFilters': {'retainPerformance': False}}, False)]:
                    response = client.post('/gateway/web-intelligence/execute', json=dict(payload, options=options), headers=headers)
                    self.assertEqual(200, response.status_code)
                    self.assertEqual(expected, observed[-1])
                self.assertEqual(400, client.post('/gateway/web-intelligence/execute', json=payload,
                                                 headers={'X-Gateway-Conversation-Retention': 'invalid'}).status_code)
                route = key('fixture')
                ticket = engine.performance.begin('owner', route, lambda: True)
                for _ in range(3):
                    engine.performance.record(ticket, 'useful', 20, 100)
                wrong = {'X-Gateway-Installation-ID': 'another', 'X-Gateway-Principal-ID': 'owner'}
                self.assertEqual(409, client.post('/gateway/web-intelligence/performance/reset', headers=wrong).status_code)
                self.assertIsNotNone(engine.performance.estimate('owner', route, lambda: True))
                permitted[0] = False
                self.assertEqual(403, client.post('/gateway/web-intelligence/performance/reset').status_code)
                permitted[0] = True
                correct = {'X-Gateway-Installation-ID': 'gateway', 'X-Gateway-Principal-ID': 'owner'}
                self.assertEqual(200, client.post('/gateway/web-intelligence/performance/reset', headers=correct).status_code)
                engine.performance.record(ticket, 'useful', 1, 100)
                self.assertIsNone(engine.performance.estimate('owner', route, lambda: True))
                self.assertTrue(crawler_path('/gateway/web-intelligence/performance/reset', 'POST'))


if __name__ == '__main__':
    unittest.main()
