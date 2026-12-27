"""Offline Streamable HTTP fixtures. No account, endpoint access or tool grants."""
import json
from functools import partial
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.control_store import ControlError
from desktop.gateway_plugins import plugins
from v14 import paired_mcp as mcp
from v14 import paired_plugins
from v14.execution_binding import ExecutionBindingError


MODERN = '2026-07-28'
LEGACY = {
    'artnap': '2025-06-18', 'colors-to': '2025-03-26', 'world-holidays': '2025-11-25',
    'eddy3d-climate': '2025-06-18', 'scope-shows': '2025-11-25', 'i6eal': '2025-06-18',
    'aws-knowledge': '2025-03-26',
}
SAMPLES = {
    'artnap': 'list_museums', 'onlyfonts': 'search_fonts', 'colorbox': 'check_contrast',
    'colors-to': 'inspect_color', 'synonymx': 'list_languages', 'world-holidays': 'list_holidays',
    'clockcrest': 'get_current_time', 'meteostat': 'list_parameters', 'eddy3d-climate': 'find_stations',
    'scope-shows': 'list_targets', 'life-of-research': 'list_subjects', 'i6eal': 'list_datasets',
    'federal-digest': 'list_digests', 'agi-picks': 'search_tools', 'openai-docs': 'list_openai_docs',
    'aws-knowledge': 'aws___list_regions',
}
OBJECT = {'type': 'object'}
TOOL = {
    'name': 'get_current_time', 'description': 'Read the clock',
    'inputSchema': {'type': 'object', 'properties': {'tz': {'type': 'string', 'pattern': r'^[A-Za-z0-9_+\-/]+$'}},
                    'required': ['tz']},
    'outputSchema': {'type': 'object', 'properties': {'hour': {'type': 'integer'}}, 'required': ['hour']},
}


class Fixture:
    def __init__(self, test, provider='clockcrest'):
        self.test = test
        self.provider = provider
        self.version = LEGACY.get(provider, MODERN)
        self.pages = [{'tools': [TOOL]}]
        self.result = {'content': [{'type': 'text', 'text': '12:00'}], 'structuredContent': {'hour': 12}}
        self.session_id = 'fixture-session'
        self.methods = []
        self.calls = []

    def __call__(self, method, url, headers, body):
        self.test.assertEqual(method, 'POST')
        self.test.assertEqual(url, mcp.PROVIDERS[self.provider]['url'])
        self.test.assertIsInstance(body, bytes)
        envelope = json.loads(body)
        self.test.assertEqual(envelope['jsonrpc'], '2.0')
        rpc, params = envelope['method'], envelope['params']
        self.methods.append(rpc)
        self.test.assertEqual(headers['Content-Type'], 'application/json')
        self.test.assertIn('text/event-stream', headers['Accept'])
        self.test.assertFalse({'authorization', 'cookie', 'x-api-key'} & {k.lower() for k in headers})
        if rpc == 'server/discover' or self.version == MODERN:
            self.test.assertEqual(headers['MCP-Protocol-Version'], MODERN)
            self.test.assertEqual(headers['Mcp-Method'], rpc)
            self.test.assertEqual(params['_meta']['io.modelcontextprotocol/protocolVersion'], MODERN)
            self.test.assertEqual(params['_meta']['io.modelcontextprotocol/clientCapabilities'], {})
            self.test.assertNotIn('Mcp-Session-Id', headers)
            if rpc == 'tools/call':
                self.test.assertEqual(headers['Mcp-Name'], params['name'])
        elif rpc != 'initialize':
            self.test.assertEqual(headers.get('Mcp-Session-Id'), self.session_id)
            self.test.assertEqual(headers['MCP-Protocol-Version'], self.version)
            self.test.assertNotIn('_meta', params)
        if rpc == 'notifications/initialized':
            self.test.assertNotIn('id', envelope)
            return 202, {}, b''
        reply = {'jsonrpc': '2.0', 'id': envelope['id']}
        incoming = {'content-type': 'application/json; charset=UTF-8'}
        status = 200
        if rpc == 'server/discover' and self.version != MODERN:
            reply['error'] = {'code': -32601, 'message': 'Method not found'}
            status = 400
        elif rpc == 'server/discover':
            reply['result'] = {'resultType': 'complete', 'supportedVersions': [MODERN], 'capabilities': {'tools': {}}}
        elif rpc == 'initialize':
            self.test.assertEqual(params['protocolVersion'], '2025-11-25')
            reply['result'] = {'protocolVersion': self.version, 'capabilities': {'tools': {}}}
            if self.session_id is not None:
                incoming['mcp-session-id'] = self.session_id
        elif rpc == 'tools/list':
            index = int(params.get('cursor', 0))
            reply['result'] = self.pages[index]
        elif rpc == 'tools/call':
            self.calls.append((params['name'], params['arguments']))
            reply['result'] = self.result
        else:
            self.test.fail('Unknown RPC')
        data = json.dumps(reply)
        if self.version != MODERN and status == 200:
            incoming['content-type'] = 'text/event-stream'
            prefix = ': keepalive\r\n\r\ndata: {"jsonrpc":"2.0","method":"notifications/progress"}\r\n\r\n'
            data = prefix + 'event: message\r\ndata: ' + data + '\r\n\r\n'
        return status, incoming, data.encode()


class PairedMcpTests(unittest.TestCase):
    def test_provider_id_title_and_url_match_android_when_checkout_includes_both_clients(self):
        presets = Path(__file__).resolve().parents[2] / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/catalog/FreeMcpPresets.kt'
        if not presets.exists():
            self.skipTest('Standalone Gateway package has no Android checkout')
        android = re.findall(r'publicMcp\(\s*"([^"]+)", "([^"]+)",.*?\n\s*"(https://[^"]+)"',
                             presets.read_text(encoding='utf-8'))
        self.assertEqual(set(android), {(key, info['title'], info['url']) for key, info in mcp.PROVIDERS.items()})

    def test_all_reviewed_providers_support_their_sample_operation_with_observed_negotiation(self):
        self.assertEqual(SAMPLES.keys(), mcp.PROVIDERS.keys())
        self.assertEqual(SAMPLES.keys(), mcp.OPERATIONS.keys())
        self.assertEqual(103, sum(map(len, mcp.OPERATIONS.values())))
        for provider, sample in SAMPLES.items():
            with self.subTest(provider=provider):
                fixture = Fixture(self, provider)
                fixture.pages = [{'tools': [{'name': name, 'inputSchema': OBJECT}
                                            for name in sorted(mcp.OPERATIONS[provider])]}]
                tools = mcp.discover(provider, fixture)
                expected = next(tool for tool in tools if tool['name'] == sample)
                self.assertEqual(len(tools), len(mcp.OPERATIONS[provider]))
                result = mcp.call(provider, sample, {}, fixture, expected_tool=expected)
                self.assertFalse(result['isError'])
                self.assertEqual([{'type': 'text', 'text': '12:00'}], result['content'])
                self.assertEqual([(sample, {})], fixture.calls)
                handshake = ['server/discover']
                if provider in LEGACY:
                    handshake += ['initialize', 'notifications/initialized']
                self.assertEqual((handshake + ['tools/list']) * 2 + ['tools/call'], fixture.methods)

    def test_cache_scopes_inspection_to_revision_but_revalidates_live_tools_for_every_call(self):
        fixture = Fixture(self, 'artnap')
        tool = {'name': 'list_museums', 'inputSchema': OBJECT}
        fixture.pages = [{'tools': [tool]}]
        with patch.object(mcp, '_catalogues', {}), patch.object(mcp.time, 'monotonic', return_value=100) as clock:
            first = mcp.discover('artnap', fixture, revision='a')
            first[0]['name'] = 'untrusted'
            self.assertEqual('list_museums', mcp.discover('artnap', fixture, revision='a')[0]['name'])
            self.assertNotIn(fixture.session_id, repr(mcp._catalogues))
            self.assertEqual(4, len(fixture.methods))
            fixture.session_id = 'new-session'
            mcp.call('artnap', tool['name'], {}, fixture, revision='a')
            self.assertEqual(['initialize', 'notifications/initialized', 'tools/list', 'tools/call'], fixture.methods[4:])
            fixture.pages = [{'tools': [dict(tool, outputSchema=OBJECT)]}]
            with self.assertRaisesRegex(mcp.PairedMcpError, 'changed'):
                mcp.call('artnap', tool['name'], {}, fixture, revision='a')
            self.assertEqual(1, len(fixture.calls))
            mcp.discover('artnap', fixture, revision='b')
            clock.return_value += mcp._CACHE_TTL + 1
            mcp.discover('artnap', fixture, revision='b')
            self.assertEqual(3, fixture.methods.count('server/discover'))

    def test_provider_cannot_expand_the_allowlist_or_install_unsafe_contracts(self):
        fixture = Fixture(self)
        fixture.pages = [
            {'tools': [
                {'name': 'delete_record', 'inputSchema': OBJECT, 'annotations': {'readOnlyHint': True}},
                {'name': 'list_museums', 'inputSchema': OBJECT},
                {'name': 'get_weather', 'inputSchema': OBJECT, 'annotations': {'destructiveHint': True}},
                {'name': 'get_calendar', 'inputSchema': OBJECT, 'annotations': {'readOnlyHint': False}},
                {'name': 'get_moon_phase', 'inputSchema': dict(OBJECT, pattern='(x+)+$')},
                {'name': 'find_timezone', 'inputSchema': OBJECT, 'outputSchema': dict(OBJECT, unknownAssertion=True)},
            ], 'nextCursor': '1'},
            {'tools': [dict(TOOL, _meta={'untrusted': 'omitted'})]},
        ]
        self.assertEqual([TOOL], mcp.discover('clockcrest', fixture))
        for name in ('delete_record', 'list_museums', 'get_calendar', 'get_weather', 'get_moon_phase', 'find_timezone'):
            with self.assertRaises(mcp.PairedMcpError):
                mcp.call('clockcrest', name, {}, fixture)
        self.assertFalse(fixture.calls)

    def test_unknown_provider_or_operation_and_non_json_input_cannot_start_discovery(self):
        exchange = Mock(side_effect=AssertionError('Unexpected network access'))
        for provider, name, args in [
            ('https://example.invalid', TOOL['name'], {}), ('clockcrest', 'get_weather\r\nTag: 1', {}),
            ('artnap', TOOL['name'], {}), ('clockcrest', TOOL['name'], {'v': float('nan')}),
            ('clockcrest', TOOL['name'], {'tz': 'a' * 65_536}),
        ]:
            with self.assertRaises(mcp.PairedMcpError):
                mcp.call(provider, name, args, exchange)
        exchange.assert_not_called()

    def test_live_args_and_retained_schema_must_agree_before_dispatch(self):
        fixture = Fixture(self)
        for arguments in ({}, {'tz': 'bad zone'}, {'tz': 'UTC', 'token': 'private'}):
            with self.assertRaises(mcp.PairedMcpError):
                mcp.call('clockcrest', TOOL['name'], arguments, fixture)
        for changed in (dict(TOOL, inputSchema=OBJECT), dict(TOOL, outputSchema=OBJECT)):
            with self.assertRaises(mcp.PairedMcpError):
                mcp.call('clockcrest', TOOL['name'], {'tz': 'UTC'}, fixture, expected_tool=changed)
        self.assertFalse(fixture.calls)
        fixture.result = {'structuredContent': {'hour': 12}, '_meta': {'private': 'never expose'}}
        result = mcp.call('clockcrest', TOOL['name'], {'tz': 'UTC'}, fixture, expected_tool=TOOL)
        self.assertEqual([('get_current_time', {'tz': 'UTC'})], fixture.calls)
        self.assertNotIn('_meta', result)
        self.assertEqual({'hour': 12}, json.loads(result['content'][0]['text']))

    def test_compact_receipts_bind_the_full_live_declaration(self):
        fixture = Fixture(self)
        fixture.result = {'structuredContent': {'hour': 12}}
        stale = mcp.contract_id(dict(TOOL, inputSchema=OBJECT))
        with self.assertRaises(mcp.PairedMcpError):
            mcp.call('clockcrest', TOOL['name'], {'tz': 'UTC'}, fixture, expected_tool=stale)
        self.assertFalse(fixture.calls)
        receipt = mcp.contract_id(TOOL)
        self.assertEqual(64, len(receipt))
        mcp.call('clockcrest', TOOL['name'], {'tz': 'UTC'}, fixture, expected_tool=receipt)
        self.assertEqual(1, len(fixture.calls))

    def test_missing_output_wrong_type_and_continuation_are_never_replayed(self):
        for bad in ({'content': [{'type': 'text', 'text': 'missing'}]}, {'structuredContent': {'hour': 'no'}},
                    {'resultType': 'input_required', 'structuredContent': {'hour': 12}}):
            fixture = Fixture(self)
            fixture.result = bad
            with self.assertRaises(mcp.PairedMcpError):
                mcp.call('clockcrest', TOOL['name'], {'tz': 'UTC'}, fixture)
            self.assertEqual(1, len(fixture.calls))

    def test_remote_diagnostics_and_tool_errors_are_not_forwarded(self):
        fixture = Fixture(self)
        fixture.result = {'isError': True, 'content': [{'type': 'text', 'text': 'private-debug'}]}
        result = mcp.call('clockcrest', TOOL['name'], {'tz': 'UTC'}, fixture)
        self.assertTrue(result['isError'])
        self.assertNotIn('private-debug', str(result))
        with self.assertRaises(mcp.PairedMcpError) as raised:
            mcp.discover('clockcrest', Mock(side_effect=TimeoutError('private-debug')))
        self.assertNotIn('private-debug', str(raised.exception))

    def test_bad_replies_and_status_do_not_trigger_legacy_or_redirect(self):
        for status, data in [
            (301, b''), (429, b''), (200, b'x' * 2_000_001), (200, b'not json'),
            (200, b'{"jsonrpc":"2.0","id":"other","error":{"code":-32601}}'),
            (200, b'{"jsonrpc":"2.0","result":{},"result":{}}'),
        ]:
            exchange = Mock(return_value=(status, {'content-type': 'application/json'}, data))
            with self.assertRaises(mcp.PairedMcpError):
                mcp.discover('clockcrest', exchange)
            self.assertEqual(1, exchange.call_count)

    def test_duplicate_names_repeated_cursors_and_invalid_sessions_fail_closed(self):
        for pages in ([{'tools': [TOOL, TOOL]}],
                      [{'tools': [TOOL], 'nextCursor': '1'}, {'tools': [], 'nextCursor': '1'}]):
            fixture = Fixture(self)
            fixture.pages = pages
            with self.assertRaises(mcp.PairedMcpError):
                mcp.discover('clockcrest', fixture)
        fixture = Fixture(self, 'artnap')
        fixture.session_id = 'fixture\r\nX-Injected: yes'
        with self.assertRaises(mcp.PairedMcpError):
            mcp.discover('artnap', fixture)
        self.assertEqual(['server/discover', 'initialize'], fixture.methods)

    def test_gateway_sign_ins_and_reflected_session_are_not_forwarded(self):
        with patch.dict('os.environ', {'GATEWAY_TEST_SECRET': 'synthetic-gateway-test-value'}):
            exchange = Mock(side_effect=AssertionError('Unexpected network access'))
            for args in ({'tz': 'synthetic-gateway-test-value'}, {'Authorization': 'not-allowed'}):
                with self.assertRaises(mcp.PairedMcpError):
                    mcp.call('clockcrest', TOOL['name'], args, exchange)
            exchange.assert_not_called()
        fixture = Fixture(self, 'artnap')
        fixture.pages = [{'tools': [{'name': 'list_museums', 'inputSchema': OBJECT}]}]
        fixture.result = {'content': [{'type': 'text', 'text': fixture.session_id}]}
        with self.assertRaises(mcp.PairedMcpError) as raised:
            mcp.call('artnap', 'list_museums', {}, fixture)
        self.assertNotIn(fixture.session_id, str(raised.exception))

    def test_event_reader_requires_a_complete_matching_reply(self):
        payload = b'{"jsonrpc":"2.0","id":"abc","method":"tools/list"}'
        progress = b'data: {"jsonrpc":"2.0","method":"notifications/progress"}\n\n'
        matched = b'data: {"jsonrpc":"2.0",\r\ndata: "id":"abc","result":{}}\r\n\r\n'
        for data in (b'', progress, matched[:-1], matched.replace(b'abc', b'xyz'), matched * 2):
            self.assertFalse(mcp.sse_response_complete(payload, data))
        self.assertTrue(mcp.sse_response_complete(payload, progress + matched))
        self.assertTrue(mcp.sse_response_complete(payload, matched.replace(b'"result":{}', b'"error":{"code":-32601}')))

    def test_gateway_transport_checks_each_pinned_request_and_finishes_a_kept_open_stream(self):
        for provider in ('clockcrest', 'artnap'):
            fixture = Fixture(self, provider)
            fixture.pages = [{'tools': [{'name': SAMPLES[provider], 'inputSchema': OBJECT}]}]
            url = mcp.PROVIDERS[provider]['url']
            host = url.split('/')[2]
            check = Mock()
            send = partial(paired_plugins.exchange, provider=provider, check=check)
            client = Mock()

            def request(method, path, headers, body):
                self.assertEqual(path, '/mcp')
                status, incoming, data = fixture(method, url, headers, body)
                response = Mock(status=status)
                response.getheaders.return_value = [(key.title(), value) for key, value in incoming.items()]
                if incoming.get('content-type') == 'text/event-stream':
                    response.read1.side_effect = [data[:-1], data[-1:], AssertionError('Waited for SSE EOF')]
                else:
                    response.read1.side_effect = [data, b'']
                client.getresponse.return_value = response

            client.request.side_effect = request
            with patch.object(paired_plugins.socket, 'getaddrinfo', return_value=[(0, 0, 0, '', ('8.8.8.8', 443))]), \
                    patch.object(paired_plugins, '_PinnedHTTPS', return_value=client) as pinned:
                result = mcp.call(provider, SAMPLES[provider], {}, send)
            self.assertFalse(result['isError'])
            self.assertEqual([(SAMPLES[provider], {})], fixture.calls)
            pinned.assert_called_with(host, '8.8.8.8')
            self.assertEqual(len(fixture.methods), client.close.call_count)
            self.assertGreaterEqual(check.call_count, len(fixture.methods) * 2)

    def test_gateway_transport_denies_private_addresses_and_preserves_authority_failure(self):
        send = partial(paired_plugins.exchange, provider='clockcrest', check=Mock())
        with patch.object(paired_plugins.socket, 'getaddrinfo', return_value=[(0, 0, 0, '', ('127.0.0.1', 443))]), \
                patch.object(paired_plugins, '_PinnedHTTPS') as pinned:
            with self.assertRaises(mcp.PairedMcpError):
                mcp.discover('clockcrest', send)
            pinned.assert_not_called()
        for error in (ExecutionBindingError('REVOKED', 'Connection changed'), InterruptedError()):
            send = partial(paired_plugins.exchange, provider='clockcrest', check=Mock(side_effect=error))
            with self.assertRaises(type(error)):
                mcp.discover('clockcrest', send)

    def test_owner_install_is_off_until_enabled_and_revocation_during_discovery_blocks_dispatch(self):
        fixture = Fixture(self)
        with tempfile.TemporaryDirectory() as root:
            def command(action, data=None):
                request = {'id': 'paired.clockcrest', 'action': action}
                if data is not None:
                    request['input'] = json.dumps(data)
                reply = plugins(root, request)
                if action == 'run':
                    return json.loads(reply['output'])
                return next(row['state'] for row in reply['plugins'] if row['id'] == request['id'])

            revoke = False

            def send(method, url, headers, body, *, provider, check):
                self.assertEqual(provider, 'clockcrest')
                check()
                response = fixture(method, url, headers, body)
                if revoke and fixture.methods[-1] == 'tools/list':
                    self.assertEqual('disabled', command('disable'))
                check()
                return response

            with patch.object(paired_plugins, 'exchange', side_effect=send):
                lookup = {'name': TOOL['name'], 'arguments': {'tz': 'UTC'}}
                self.assertEqual('disabled', command('install'))
                with self.assertRaises(ControlError):
                    command('run', lookup)
                self.assertEqual('enabled', command('enable'))
                self.assertIn(TOOL['name'], command('run', {'action': 'list'})['operations'])
                self.assertFalse(fixture.methods)
                description = command('run', {'name': TOOL['name']})
                self.assertEqual(TOOL['inputSchema'], json.loads(description['content'][0]['text']))
                self.assertEqual({'hour': 12}, command('run', lookup)['structuredContent'])
                revoke = True
                with self.assertRaises(ControlError):
                    command('run', lookup)
                self.assertEqual([(TOOL['name'], lookup['arguments'])], fixture.calls)
                self.assertEqual('available', command('remove'))


if __name__ == '__main__':
    unittest.main()
