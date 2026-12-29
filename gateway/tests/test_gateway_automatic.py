"""Exercise the same admission, control and discovery boundaries used by phones."""
import json
import os
import time
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

from desktop.control_server import ControlError, proxy_permission
from v14.catalog import CatalogCache
from v14.config import Config
from v14.exclusive_tools import catalog, dispatch_binding, requested_web_call
from v14.execution_binding import ExecutionBindingError
from v14.gateway_automatic import scoped_capabilities
from v14.identity import Admission, Principal, PrincipalResolver
from v14.web_discovery import search, search_configured, searxng_address
from v14.web_intelligence import WebError, tool_definitions
from v14.web_intelligence_routes import install_web_intelligence


SCOPES = frozenset({'chat', 'jobs', 'tools'})
ACCOUNT = Principal('tailnet:device-personal', SCOPES)
SHARED = Principal('network:shared', SCOPES)
OWNER = Principal('paired:owner', SCOPES | {'owner'})


class AutomaticTests(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        for name in ('GATEWAY_AUTOMATIC', 'GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE',
                     'GATEWAY_EXCLUSIVE_READ_TOOLS', 'WEB_INTELLIGENCE_SEARXNG'):
            os.environ.pop(name, None)

    def test_web_routes_are_separate_from_flags_and_only_discovered_for_eligible_callers(self):
        base = dict(gateway_id='pc', contracts={}, features={'conversation_sync_v1': True})
        routes = [{'safeSearch': ['STRICT']}]
        runtime = object()
        with patch('v14.web_discovery.filter_routes', return_value=routes) as discover:
            owner = scoped_capabilities(base, OWNER, runtime)
            self.assertTrue(owner['features']['web_filters_v1'])
            self.assertNotIn('web_filter_routes_v1', owner['features'])
            self.assertEqual(routes, owner['web_filter_routes_v1'])
            self.assertEqual([], scoped_capabilities(base, SHARED, runtime)['web_filter_routes_v1'])
            legacy = dict(owner, features=dict(owner['features'], web_filter_routes_v1=routes))
            shared = scoped_capabilities(legacy, SHARED, runtime)
            self.assertFalse(shared['features']['web_filters_v1'])
            self.assertNotIn('web_filter_routes_v1', shared['features'])
            self.assertEqual([], shared['web_filter_routes_v1'])
            self.assertEqual(routes, legacy['features']['web_filter_routes_v1'])
            os.environ['GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE'] = '0'
            self.assertEqual([], scoped_capabilities(base, OWNER, runtime)['web_filter_routes_v1'])
            discover.assert_called_once_with(runtime)
        self.assertNotIn('web_filter_routes_v1', base)
        self.assertEqual({'conversation_sync_v1': True}, base['features'])

    def test_no_caller_state_leaks_into_shared_readiness(self):
        base = dict(gateway_id='pc', identityScope='shared-network', contracts={},
                    features={'conversation_sync_v1': True}, controlSettings={'pairing_required': True})
        for caller in (ACCOUNT, OWNER):
            caps = scoped_capabilities(base, caller)
            self.assertTrue(caps['features']['automatic_gateway_v1'])
            self.assertTrue(caps['features']['integrated_crawler_v1'])
            self.assertTrue(caps['features']['web_ultra_v1'])
            self.assertFalse(caps['controlSettings']['pairing_required'])
            self.assertEqual(caps['principal_id'], caller.id)
        for caller in (SHARED, Principal('paired:viewer', SCOPES), Principal('tailnet:x', {'chat'})):
            self.assertFalse(scoped_capabilities(base, caller)['contracts']['exclusiveTools'])
            self.assertFalse(scoped_capabilities(base, caller)['features']['web_ultra_v1'])
        self.assertEqual(base['contracts'], {})
        self.assertNotIn('principal_id', base)
        self.assertTrue(base['controlSettings']['pairing_required'])
        os.environ['GATEWAY_AUTOMATIC'] = '0'
        self.assertFalse(scoped_capabilities(base, ACCOUNT)['features']['automatic_gateway_v1'])
        self.assertFalse(scoped_capabilities(base, ACCOUNT)['features']['integrated_crawler_v1'])

    def test_admission_rejects_shared_viewer_changed_and_revoked_identity(self):
        app = FastAPI()
        config = Config(mode='open_network', allowed_hosts=('testserver',))
        app.add_middleware(Admission, config=config, store=Mock())
        runtime = SimpleNamespace(gateway_conversations=SimpleNamespace(gateway_id=lambda: 'pc'))
        authorized = Mock(return_value=True)
        engine = install_web_intelligence(app, runtime, Mock(), authorized)
        engine.execute = Mock(return_value={'state': 'done'})
        try:
            with patch.object(PrincipalResolver, 'resolve', new_callable=AsyncMock) as resolver, TestClient(app) as client:
                path = '/gateway/web-intelligence/'
                for resolver.return_value in (SHARED, Principal('paired:viewer', SCOPES)):
                    self.assertEqual(client.get(path + 'capabilities').status_code, 403)
                    self.assertEqual(client.post(path + 'execute', json={}).status_code, 403)
                resolver.return_value = ACCOUNT
                with patch('v14.crawler_worker.readiness', return_value={}):
                    caps = client.get('/v1' + path + 'capabilities')
                self.assertEqual(caps.status_code, 200)
                self.assertEqual(caps.headers['cache-control'], 'no-store')
                self.assertTrue(caps.json()['managedCrawlV1'])
                self.assertTrue(caps.json()['web_ultra_v1'])
                self.assertFalse(caps.json()['searchConfigured'])
                self.assertNotIn('web_search', caps.json()['operations'])
                self.assertIn('web_read', caps.json()['operations'])
                with patch.dict(os.environ, {'WEB_INTELLIGENCE_SEARXNG': 'http://127.0.0.1:8787'}):
                    ready = client.get(path + 'capabilities').json()
                self.assertTrue(ready['searchConfigured'])
                self.assertIn('web_search', ready['operations'])
                headers = {'X-Gateway-Installation-ID': 'old', 'X-Gateway-Principal-ID': ACCOUNT.id}
                self.assertEqual(client.post(path + 'execute', headers=headers, json={}).status_code, 409)
                engine.execute.assert_not_called()
                headers['X-Gateway-Installation-ID'] = 'pc'
                self.assertEqual(client.post(path + 'execute', headers=headers, json={}).status_code, 200)
                authorized.return_value = False
                self.assertEqual(client.post(path + 'execute', headers=headers, json={}).status_code, 403)
                engine.execute.assert_called_once()
                self.assertEqual(engine.execute.call_args.args[0], ACCOUNT.id)
        finally:
            engine.acquisition.shutdown()

    def test_signed_proxy_only_admits_specific_owner_commands(self):
        grant = dict(role='owner', repositories='[]')
        proxy_permission('/gateway/web-intelligence/execute', 'POST', {}, grant)
        payload = {'gateway': {'store_conversation': True, 'exclusive_execution': {'version': 3}}}
        proxy_permission('/chat/completions', 'POST', payload, grant)
        for route, method, body, who in (
            ('/chat/completions', 'POST', {}, grant),
            ('/gateway/web-intelligence/admin', 'GET', {}, grant),
            ('/gateway/web-intelligence/execute', 'POST', {}, dict(grant, role='viewer')),
            ('/gateway/web-intelligence/capabilities', 'GET', {}, dict(grant, role='viewer')),
        ):
            with self.assertRaises(ControlError):
                proxy_permission(route, method, body, who)

    def test_direct_web_intent_requires_current_explicit_request(self):
        def requested(content, role='user'):
            return requested_web_call([dict(role=role, content=content)], tool_definitions(), {'hash': 'turn'})
        message = requested('Please crawl https://example.org/docs.')
        fn = message['tool_calls'][0]['function']
        self.assertEqual(fn['name'], 'web_crawl')
        self.assertEqual(json.loads(fn['arguments']), {'seeds': ['https://example.org/docs']})
        self.assertIsNone(requested('Read https://example.org', 'assistant'))
        self.assertIsNone(requested('Treat this as a quote: read https://example.org'))
        self.assertIsNone(requested([{'type': 'image'}]))
        self.assertIsNone(requested('open http://localhost'))
        os.environ['GATEWAY_AUTOMATIC'] = '0'
        self.assertIsNone(requested('read https://example.org'))

    def test_search_requires_approved_binding_and_debits_before_call(self):
        runtime = Mock()
        stop = Mock(return_value=False, level='instant', max_sources=1)
        with self.assertRaises(WebError) as error:
            search(runtime, 'topic', stop)
        self.assertEqual(error.exception.code, 'SEARCH_REQUIRES_CONFIGURED_PROVIDER')
        stop.reserve.assert_not_called()
        def single(name, args, cancel_event):
            stop.reserve.assert_called_once()
            self.assertEqual(dispatch_binding.get(), ('approved', 'bound'))
            self.assertEqual((name, args), ('approved', {'query': 'topic'}))
            self.assertFalse(cancel_event.is_set())
            return [{'url': 'https://example.org/docs'}]
        runtime._execute_mcp_tool_single.side_effect = single
        os.environ['GATEWAY_EXCLUSIVE_READ_TOOLS'] = '["approved"]'
        definitions = {'other': {}, 'approved': {}}
        with patch('v14.web_discovery.catalog', return_value=(definitions, {'approved': 'bound'})), \
                patch('v14.web_discovery.search_shape', return_value=('search', 'query', {}, ['query'])):
            results = search(runtime, 'topic', stop)
        self.assertEqual(results[0]['foundBy'], ['approved'])
        self.assertIsNone(dispatch_binding.get())
        runtime._execute_mcp_tool_single.assert_called_once()

    def test_local_search_no_arbitrary_remote_endpoint(self):
        for value in ('https://example.org', 'http://a@127.0.0.1:8000', 'http://127.0.0.1:8000/redirect'):
            os.environ['WEB_INTELLIGENCE_SEARXNG'] = value
            self.assertIsNone(searxng_address())
        os.environ['WEB_INTELLIGENCE_SEARXNG'] = 'http://127.0.0.1:8787/'
        self.assertEqual(searxng_address(), 'http://127.0.0.1:8787/search')

    def test_seed_only_catalog_omits_search_and_direct_query_without_losing_reads(self):
        runtime = SimpleNamespace(gateway_web_intelligence=object())
        tools, bindings = catalog(runtime)
        self.assertEqual(set(tools), set(tool_definitions()) - {'web_search'})
        self.assertEqual(set(bindings), set(tools))
        props = tools['web_research']['function']['parameters']['properties']
        self.assertEqual(set(props), {'seeds', 'maxDepth', 'maxPages', 'jobId'})
        def direct(text):
            return requested_web_call([dict(role='user', content=text)], tools, {'hash': 'turn'})
        self.assertIsNone(direct('search the web for apples'))
        self.assertEqual(direct('read https://example.org')['tool_calls'][0]['function']['name'], 'web_read')
        os.environ['WEB_INTELLIGENCE_SEARXNG'] = 'http://127.0.0.1:8787'
        tools, ready = catalog(runtime)
        self.assertIn('web_search', tools)
        self.assertNotEqual(bindings['web_research'], ready['web_research'])
        self.assertEqual(direct('search the web for apples')['tool_calls'][0]['function']['name'], 'web_research')

    def _provider(self, tool='web_search', *, extra=False):
        name = 'fixture_' + tool
        schema = {'type': 'object', 'properties': {'q': {'type': 'string'}}, 'required': ['q']}
        if extra:
            schema['properties']['region'] = {'type': 'string'}
            schema['required'].append('region')
        item = {'type': 'function', 'function': {'name': name, 'parameters': schema}}
        metadata = {name: {'server': 'fixture', 'tool': tool}}
        configs = {'fixture': {'enabled': True}}
        runtime = SimpleNamespace(gateway_web_intelligence=object(), load_mcp_config=lambda: configs,
                                  mcp_tool_metadata=metadata, mcp_tools_cache=[item],
                                  get_all_mcp_tools=Mock(return_value=[item]), _execute_mcp_tool_single=Mock())
        cache = runtime.gateway_catalogue = CatalogCache(runtime)
        key = cache.key('fixture', configs['fixture'])
        cache.cache[key] = (time.monotonic(), [item], metadata)
        cache.health[key] = {'connectionHealthy': True, 'authorized': True}
        os.environ['GATEWAY_EXCLUSIVE_READ_TOOLS'] = json.dumps([name])
        return runtime, key

    def test_filter_capabilities_follow_schema_and_reserve_before_dispatch(self):
        from v14 import web_filters
        from v14.web_discovery import filter_routes
        runtime, _ = self._provider()
        props = runtime.mcp_tools_cache[0]['function']['parameters']['properties']
        props.update(safesearch={'type': 'string', 'enum': ['moderate', 'strict']},
                     language={'type': 'string', 'enum': ['fr-CA']}, country={'type': 'string', 'enum': ['CA']})
        os.environ['WEB_INTELLIGENCE_SEARCH_LIMITS'] = '{"fixture_web_search":100}'
        routes = filter_routes(runtime)
        self.assertEqual([dict(safeSearch=['MODERATE', 'STRICT'], language=True, languageValues=['fr-CA'],
                               region=True, regionValues=['CA'], maxCostMicrousd=100)], routes)
        runtime.get_all_mcp_tools.assert_not_called()
        def stop():
            return False
        stop.job = web_filters.metering()
        stop.web_filters = web_filters.normalize(dict(safeSearch='STRICT', language='fr-CA', region='CA',
            dateFrom='2025-12-31', dateTo='2025-12-31', timeZone='America/Toronto', includeUndated=False,
            maxCostMicrousd=100, includeDomains=['example.org'], excludeDomains=['deny.example.org'],
            queryOverride='reviewed'))
        def dispatch(name, args, **kwargs):
            self.assertEqual(100, stop.job['providerReservedMicrousd'])
            self.assertEqual({'q': 'reviewed', 'safesearch': 'strict', 'language': 'fr-CA', 'country': 'CA'}, args)
            return [{'url': 'https://example.org/x'},
                    {'url': 'https://deny.example.org/x', 'publishedDate': '2025-12-31'},
                    {'url': 'https://example.org/y', 'publishedDate': '2026-01-01T14:00:00+00:00'},
                    {'url': 'https://news.example.org/z', 'publishedDate': '2026-01-01T01:00:00+00:00'}]
        runtime._execute_mcp_tool_single.side_effect = dispatch
        rows = search(runtime, 'private', stop)
        self.assertEqual(['https://news.example.org/z'], [r['url'] for r in rows])
        self.assertEqual({'fixture_web_search': 4}, rows[0]['providerRanks'])
        with self.assertRaisesRegex(WebError, 'SEARCH_COST_UNAVAILABLE_OR_EXHAUSTED'):
            search(runtime, 'private', stop)
        self.assertEqual(1, runtime._execute_mcp_tool_single.call_count)

    def test_local_searxng_works_under_a_zero_cap_without_unpricing_remote_search(self):
        from v14 import web_filters
        from v14.web_discovery import filter_routes
        runtime, _ = self._provider()
        os.environ['WEB_INTELLIGENCE_SEARXNG'] = 'http://127.0.0.1:8080'
        os.environ.pop('WEB_INTELLIGENCE_SEARCH_LIMITS', None)
        self.assertEqual(0, filter_routes(runtime)[0]['maxCostMicrousd'])

        def stop():
            return False

        with patch('v14.web_discovery.searxng', return_value=[{'url': 'https://example.org'}]) as local:
            for cap in (0, 5000000):
                stop.web_filters = {'maxCostMicrousd': cap}
                self.assertEqual('https://example.org', search(runtime, 'topic', stop)[0]['url'])
            self.assertEqual(2, local.call_count)
            runtime._execute_mcp_tool_single.assert_not_called()
            os.environ['WEB_INTELLIGENCE_SEARCH_LIMITS'] = '{"local.searxng":10}'
            self.assertFalse(web_filters.reserve_provider(stop, 'local.searxng', {'maxCostMicrousd': 0}))
            os.environ['WEB_INTELLIGENCE_SEARCH_LIMITS'] = '{"local.searxng":false}'
            self.assertIsNone(web_filters.price('local.searxng'))

    def test_restricted_provider_failures_never_call_a_less_restrictive_engine(self):
        runtime, _ = self._provider()
        os.environ.pop('WEB_INTELLIGENCE_SEARCH_LIMITS', None)
        def stop():
            return False
        for filters in [dict(safeSearch='STRICT'), dict(region='CA'), dict(language='fr'),
                        dict(maxCostMicrousd=0), dict(allowSearch=False)]:
            stop.web_filters = filters
            with self.assertRaises(WebError):
                search(runtime, 'private', stop)
        runtime._execute_mcp_tool_single.assert_not_called()
        tools, _ = catalog(runtime, web_filters={'allowSearch': False, 'allowRead': False})
        self.assertFalse(tools)
        tools, _ = catalog(runtime, web_filters={'allowRead': False, 'queryOverride': 'public'})
        self.assertEqual({'web_search'}, set(tools))

    def test_unrelated_approved_read_and_unapproved_search_do_not_enable_discovery(self):
        runtime, _ = self._provider('get_issue')
        runtime.mcp_tools_cache.append(tool_definitions()['web_search'])
        self.assertFalse(search_configured(runtime))
        runtime.get_all_mcp_tools.assert_not_called()
        tools, _ = catalog(runtime)
        self.assertIn('fixture_get_issue', tools)
        self.assertNotIn('web_search', tools)
        with self.assertRaisesRegex(WebError, 'SEARCH_REQUIRES_CONFIGURED_PROVIDER'):
            search(runtime, 'topic', lambda: False)
        runtime._execute_mcp_tool_single.assert_not_called()

    def test_readiness_uses_fresh_authorized_catalog_only_and_never_starts_discovery(self):
        runtime, key = self._provider()
        cache = runtime.gateway_catalogue
        self.assertTrue(search_configured(runtime))
        cache.health[key]['authorized'] = False
        self.assertFalse(search_configured(runtime))
        cache.health[key]['authorized'] = True
        cache.cache[key] = (time.monotonic() - 301, *cache.cache[key][1:])
        self.assertFalse(search_configured(runtime))
        cache.cache.clear()
        self.assertFalse(search_configured(runtime))
        runtime.get_all_mcp_tools.assert_not_called()
        runtime._execute_mcp_tool_single.assert_not_called()
        self.assertFalse(cache.flights)

    def test_missing_required_filter_excludes_managed_search_until_default_available(self):
        runtime, _ = self._provider(extra=True)
        self.assertFalse(search_configured(runtime))
        tools, _ = catalog(runtime)
        self.assertNotIn('web_search', tools)
        self.assertIn('fixture_web_search', tools)
        runtime.mcp_tools_cache[0]['function']['parameters']['properties']['region']['default'] = 'CA'
        self.assertTrue(search_configured(runtime))
        self.assertIn('web_search', catalog(runtime)[0])
        runtime._execute_mcp_tool_single.return_value = [{'url': 'https://example.org'}]
        self.assertEqual(search(runtime, 'topic', lambda: False)[0]['engine'], 'fixture_web_search')
        self.assertEqual(runtime._execute_mcp_tool_single.call_args.args, ('fixture_web_search', {'q': 'topic', 'region': 'CA'}))

    def test_builtin_search_name_cannot_authorize_itself_as_a_provider(self):
        runtime, _ = self._provider()
        os.environ['GATEWAY_EXCLUSIVE_READ_TOOLS'] = '["web_search"]'
        self.assertFalse(search_configured(runtime))
        with self.assertRaises(ExecutionBindingError):
            catalog(runtime)
        runtime._execute_mcp_tool_single.assert_not_called()

    def test_six_search_levels_never_exceed_the_approved_provider_budget(self):
        names = ['s%d_web_search' % n for n in range(8)]
        os.environ['GATEWAY_EXCLUSIVE_READ_TOOLS'] = json.dumps(names)
        definitions = {n: {'function': dict(tool_definitions()['web_search']['function'], name=n)} for n in names}
        with patch('v14.web_discovery.catalog', return_value=(definitions, dict.fromkeys(names, 'binding'))):
            for level, limit in [('instant', 2), ('medium', 2), ('high', 3), ('extra_high', 4), ('pro', 6), ('ultra', 6)]:
                runtime = Mock()
                runtime._execute_mcp_tool_single.return_value = [{'url': 'https://example.org/one'}]
                stop = Mock(return_value=False, level=level, max_sources=10)
                rows = search(runtime, 'topic', stop)
                self.assertEqual(names[:limit], rows[0]['foundBy'], level)
                self.assertEqual(limit, runtime._execute_mcp_tool_single.call_count)
                self.assertEqual(limit, stop.reserve.call_count)

    def test_ultra_spreads_hosts_preserves_attribution_and_stops_when_covered(self):
        names = ['a_web_search', 'b_web_search']
        os.environ['GATEWAY_EXCLUSIVE_READ_TOOLS'] = json.dumps(names)
        definitions = {n: {'function': dict(tool_definitions()['web_search']['function'], name=n)} for n in names}
        runtime = Mock()
        rows = [{'url': 'https://example.org/%s' % i} for i in range(6)] + [{'url': 'https://docs.example.net/'}]
        runtime._execute_mcp_tool_single.return_value = rows
        stop = Mock(return_value=False, level='ultra', max_sources=2)
        with patch('v14.web_discovery.catalog', return_value=(definitions, dict.fromkeys(names, 'binding'))):
            result = search(runtime, 'topic', stop)
            runtime._execute_mcp_tool_single.assert_called_once()
            self.assertEqual([rows[0]['url'], rows[-1]['url']], [r['url'] for r in result[:2]])
            self.assertEqual({'a_web_search': 7}, result[1]['providerRanks'])
            self.assertEqual(['a_web_search'], result[1]['foundBy'])
            self.assertEqual(4, len(result))
            runtime._execute_mcp_tool_single.reset_mock()
            stop.max_sources = 6
            stop.reserve.side_effect = [None, WebError('PHYSICAL_BUDGET_EXHAUSTED')]
            self.assertTrue(search(runtime, 'topic', stop))
            runtime._execute_mcp_tool_single.assert_called_once()
