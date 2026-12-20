"""Exercise the same admission, control and discovery boundaries used by phones."""
import json
import os
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

from desktop.control_server import ControlError, proxy_permission
from v14.config import Config
from v14.exclusive_tools import dispatch_binding, requested_web_call
from v14.gateway_automatic import scoped_capabilities
from v14.identity import Admission, Principal, PrincipalResolver
from v14.web_discovery import search, searxng_address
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

    def test_no_caller_state_leaks_into_shared_readiness(self):
        base = dict(gateway_id='pc', identityScope='shared-network', contracts={},
                    features={'conversation_sync_v1': True}, controlSettings={'pairing_required': True})
        for caller in (ACCOUNT, OWNER):
            caps = scoped_capabilities(base, caller)
            self.assertTrue(caps['features']['automatic_gateway_v1'])
            self.assertTrue(caps['features']['integrated_crawler_v1'])
            self.assertFalse(caps['controlSettings']['pairing_required'])
            self.assertEqual(caps['principal_id'], caller.id)
        for caller in (SHARED, Principal('paired:viewer', SCOPES), Principal('tailnet:x', {'chat'})):
            self.assertFalse(scoped_capabilities(base, caller)['contracts']['exclusiveTools'])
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
                self.assertFalse(caps.json()['searchConfigured'])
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
