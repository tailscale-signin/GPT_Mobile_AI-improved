"""Real Gateway marketplace admission, persisted grants and exclusive dispatch, with offline providers."""
import copy
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.control_store import ControlError, ControlStore
from desktop.gateway_plugins import plugins
from v14 import exclusive_contract, exclusive_tools, paired_catalog, paired_plugins
from v14.execution_binding import ExecutionBindingError


PHONE = 'paired:phone'
INSTALLATION = 'test-gateway'
OWNER = paired_plugins.owner_key(INSTALLATION, PHONE)
NASA = {'nasa-images': {'tools': ['images'], 'dailyLimit': 1, 'maxResults': 1}}
CLOCK = {'clockcrest': {'tools': ['get_current_time']}}
QUERY = {'query': 'Apollo'}
LOOKUP = {'operation': 'get_current_time', 'arguments': {'tz': 'UTC'}}


class Model:
    """A scripted model only. The real orchestrator still admits, validates, executes and journals calls."""
    def __init__(self, root):
        self.gateway_marketplace_root = root
        self.requests = []
        self.pending = []

    def v12_delegate_model_round(self, request, settings, *args):
        exclusive_contract.before_dispatch('http://localhost', copy.deepcopy(request))
        self.requests.append(copy.deepcopy(request))
        message = {'role': 'assistant'}
        if self.pending:
            name, arguments = self.pending.pop(0)
            message['tool_calls'] = [{'type': 'function', 'id': 'call' + str(len(self.requests)),
                                      'function': {'name': name, 'arguments': json.dumps(arguments)}}]
        else:
            message['content'] = request['messages'][-1]['content']
        return 200, {'choices': [{'message': message}]}

    @staticmethod
    def tool_result_to_text(result):
        return json.dumps(result)


class PairedPluginIntegrationTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / 'settings.json').write_text('{}', encoding='utf-8')
        self.controls = ControlStore(self.root)
        with self.controls.tx() as db:
            db.execute('INSERT INTO gateway_control_devices VALUES(?,?,?,?,?,?,?,0,0)',
                       ('phone', 'Phone', 'fixture', 'fixture', 'owner', '["update_mode"]', '[]'))
        self.model = Model(self.root)
        self.receipts, self.network = [], []
        self.after_response = lambda: None
        for change in (
            patch.dict(os.environ, {'GATEWAY_EXCLUSIVE_READ_TOOLS': '[]', 'GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE': '0'}),
            patch.object(paired_catalog, '_next_allowed', {}),
            patch.object(paired_plugins.socket, 'getaddrinfo', return_value=[(0, 0, 0, '', ('8.8.8.8', 443))]),
            patch.object(paired_plugins, '_PinnedHTTPS', side_effect=self.http),
        ):
            change.start()
            self.addCleanup(change.stop)

    def http(self, host, address):
        self.assertEqual('8.8.8.8', address)
        client = Mock()

        def request(method, path, headers, body):
            self.assertFalse({'authorization', 'cookie'} & {k.lower() for k in headers})
            if host == 'images-api.nasa.gov':
                self.assertEqual('GET', method)
                self.assertIn('Apollo', path)
                self.network.append('images')
                data = {'collection': {'items': [{'data': [{'nasa_id': title, 'center': 'JSC'}]}
                                                for title in ('Apollo 11', 'Apollo 12')]}}
            else:
                self.assertEqual(('clockcrest.com', 'POST', '/mcp'), (host, method, path))
                rpc = json.loads(body)
                name = rpc['method']
                self.network.append(name)
                if name == 'server/discover':
                    result = {'supportedVersions': ['2026-07-28'], 'capabilities': {'tools': {}}}
                elif name == 'tools/list':
                    schema = {'type': 'object', 'properties': {'tz': {'type': 'string'}}, 'required': ['tz']}
                    result = {'tools': [{'name': n, 'inputSchema': schema} for n in ('get_weather', 'get_current_time')]}
                else:
                    self.assertEqual('tools/call', name)
                    self.assertEqual('get_current_time', rpc['params']['name'])
                    self.assertEqual({'tz': 'UTC'}, rpc['params']['arguments'])
                    result = {'content': [{'type': 'text', 'text': '12:00 UTC'}]}
                data = {'jsonrpc': '2.0', 'id': rpc['id'], 'result': dict(result, resultType='complete')}
            response = Mock(status=200)
            response.getheaders.return_value = [('Content-Type', 'application/json')]
            response.read1.side_effect = [json.dumps(data).encode(), b'']
            client.getresponse.return_value = response
            self.after_response()

        client.request.side_effect = request
        return client

    def command(self, action, key, *, owner=OWNER, data=None):
        command = {'id': 'paired.' + key, 'action': action}
        if owner:
            command['managed_by'] = owner
        if data is not None:
            command['input'] = json.dumps(data)
        reply = plugins(self.root, command, owner=owner)
        if action == 'run':
            return json.loads(reply['output'])
        return next(item for item in reply['plugins'] if item['id'] == command['id'])

    def enable(self, provider):
        self.assertEqual('disabled', self.command('install', provider)['state'])
        self.assertEqual('enabled', self.command('enable', provider)['state'])

    def admit(self, grants, principal=PHONE, installation=INSTALLATION, **limits):
        payload = {'model': 'local', 'messages': [{'role': 'user', 'content': 'Look up the requested record.'}],
                   'gateway': {'command_id': 'command', 'client_conversation_id': 'conversation',
                               'profile_id': 'profile', 'store_conversation': True,
                               'exclusive_execution': {'version': 3, 'level': 'medium', 'marketplace': grants, **limits}}}
        contract = exclusive_contract.admit(payload, principal, installation, durable=True, can_chat=True,
                                             runtime=self.model)
        payload.pop('gateway')
        return payload, contract

    def execute(self, prepared, *calls):
        payload, contract = prepared
        exclusive_contract.verify(contract, principal=PHONE, installation=INSTALLATION, model='local')
        self.model.pending = list(calls)
        token = exclusive_contract.physical_observer.set((contract, lambda *args: None))
        try:
            status, reply = exclusive_tools.run(
                self.model, payload, contract,
                lambda kind, value: self.receipts.append((kind, dict(value))), lambda: True, None, None, None)
        finally:
            exclusive_contract.physical_observer.reset(token)
        self.assertEqual(200, status)
        return json.loads(reply['choices'][0]['message']['content'])

    def test_desktop_offer_is_offline_then_one_owner_links_and_dispatches_an_approved_read(self):
        row = self.command('install_enable', 'clockcrest', owner=None)
        self.assertEqual('enabled', row['state'])
        self.assertTrue(row['can_link'])
        self.assertNotIn('managed_by', row)
        self.assertIn('get_current_time', self.command('run', 'clockcrest', owner=None,
                                                       data={'action': 'list'})['operations'])
        with self.assertRaises(ExecutionBindingError):
            self.admit(CLOCK)
        with self.assertRaises(ControlError):
            self.command('enable', 'clockcrest')
        linked = self.command('install_enable', 'clockcrest')
        self.assertEqual(('enabled', OWNER), (linked['state'], linked['managed_by']))
        self.assertNotIn('can_link', linked)
        self.assertIn('get_current_time', linked['reviewed'])
        prepared = self.admit(CLOCK)
        self.assertEqual(linked, self.command('install_enable', 'clockcrest'))
        for other in [None, paired_plugins.owner_key(INSTALLATION, 'paired:other')]:
            with self.assertRaises(ControlError) as error:
                self.command('install_enable', 'clockcrest', owner=other)
            self.assertEqual(409, error.exception.status)
        self.assertFalse(self.network)
        result = self.execute(prepared, ('paired_clockcrest', LOOKUP))
        self.assertEqual('12:00 UTC', result['content'][0]['text'])
        self.assertEqual(1, self.network.count('tools/call'))

    def test_all_explicit_public_installs_are_ready_locally_without_contacting_any_provider(self):
        for provider in paired_plugins.PROVIDERS:
            with self.subTest(provider=provider):
                installed = self.command('install_enable', provider)
                self.assertEqual('enabled', installed['state'])
                result = self.command('run', provider, data={'action': 'list'})
                self.assertEqual(sorted(paired_plugins.operations(provider)), result['operations'])
                if provider in paired_catalog.PROVIDERS:
                    hint = installed['quick_search']
                    self.assertEqual(result['operations'], [hint['operation']])
                    self.assertEqual('coordinates' if provider == 'usgs' else 'query', hint['mode'])
                    self.assertEqual({'usgs': 0, 'polyhaven': 100}.get(provider, 250), hint['limit'])
                    for tool in result['tools']:
                        details = self.command('run', provider, data={'name': tool['name']})
                        self.assertFalse(details['isError'])
                        self.assertEqual(tool['inputSchema'], json.loads(details['content'][0]['text']))
                else:
                    self.assertNotIn('quick_search', installed)
                self.assertNotIn('quick_search', self.command('disable', provider))
                self.assertNotIn('quick_search', self.command('remove', provider))
        self.assertFalse(self.network)

    def test_verified_public_install_returns_its_snapshot_and_retries_without_rewriting(self):
        read = paired_plugins._read
        with patch.object(paired_plugins, '_read', wraps=read) as reads:
            installed = self.command('install_enable', 'clockcrest')
            self.assertEqual(2, reads.call_count)  # Initial read and verification.
        self.assertEqual('enabled', installed['state'])
        with patch.object(paired_plugins, 'atomic_json') as write:
            self.assertEqual(installed, self.command('install_enable', 'clockcrest'))
            write.assert_not_called()
        self.assertIn(installed, plugins(self.root, {})['plugins'])
        self.assertFalse(self.network)

    def test_public_input_limit_uses_utf8_bytes_and_reports_the_same_errors_as_local_tools(self):
        self.command('install_enable', 'clockcrest')
        command = {'id': 'paired.clockcrest', 'action': 'run', 'managed_by': OWNER}
        text = '{"action":"list"}'.ljust(16384)
        self.assertIn('get_current_time', plugins(self.root, dict(command, input=text), owner=OWNER)['output'])
        for value, status, code in [(text + ' ', 413, 'plugin_input_too_large'),
                                    ('é' * 8193, 413, 'plugin_input_too_large'),
                                    (None, 400, 'invalid_plugin_input'),
                                    ('{}', 422, 'invalid_plugin_input')]:
            with self.assertRaises(ControlError) as error:
                plugins(self.root, dict(command, input=value), owner=OWNER)
            self.assertEqual((status, code), (error.exception.status, error.exception.code))
        self.assertFalse(self.network)

    def test_stale_install_cannot_reenable_or_take_over_manual_connections(self):
        for provider, starting_owner in [('clockcrest', None), ('nasa-images', OWNER)]:
            self.command('install_enable', provider, owner=starting_owner)
            self.command('disable', provider, owner=starting_owner)
            for owner in [None, OWNER]:
                with self.assertRaises(ControlError) as error:
                    self.command('install_enable', provider, owner=owner)
                self.assertEqual(409, error.exception.status)
            self.assertFalse(paired_plugins.state(self.root)[provider]['enabled'])
            self.command('enable', provider, owner=None)
            with self.assertRaises(ControlError):
                self.command('install_enable', provider)
            self.command('remove', provider, owner=None)
        self.command('install', 'clockcrest', owner=None)
        with self.assertRaises(ControlError):
            self.command('install_enable', 'clockcrest')
        self.assertFalse(self.network)

    def test_pc_removal_survives_reconnect_and_stale_managed_install_until_explicit_reinstall(self):
        other = paired_plugins.owner_key(INSTALLATION, 'paired:second-phone')
        self.command('install_enable', 'clockcrest')
        prepared = self.admit(CLOCK)
        removed = self.command('remove', 'clockcrest', owner=None)
        self.assertEqual('available', removed['state'])
        self.assertTrue(removed['skip_auto_install'])
        self.assertFalse({'can_link', 'managed_by', 'reviewed'} & removed.keys())
        self.assertEqual(removed, self.command('remove', 'clockcrest', owner=None))
        for owner in (OWNER, other):
            for action in ('install', 'install_enable', 'enable', 'disable'):
                with self.subTest(action=action, owner=owner):
                    with self.assertRaises(ControlError) as error:
                        self.command(action, 'clockcrest', owner=owner)
                    self.assertEqual(('plugin_manually_removed', 409), (error.exception.code, error.exception.status))
        # A delayed managed removal may be acknowledged but must never erase the PC choice.
        self.assertEqual(removed, self.command('remove', 'clockcrest'))
        reloaded = next(row for row in paired_plugins.listings(self.root) if row['id'] == 'paired.clockcrest')
        self.assertEqual(removed, reloaded)
        with self.assertRaises(ControlError):
            self.command('run', 'clockcrest', owner=None, data={'action': 'list'})
        with self.assertRaises(ExecutionBindingError):
            self.admit(CLOCK)
        offer = self.command('install_enable', 'clockcrest', owner=None)
        self.assertTrue(offer['can_link'])
        self.assertNotIn('skip_auto_install', offer)
        self.assertEqual(OWNER, self.command('install_enable', 'clockcrest')['managed_by'])
        with self.assertRaises(ExecutionBindingError):
            self.execute(prepared, ('paired_clockcrest', LOOKUP))
        self.assertFalse(self.network)

    def test_manual_and_offered_removals_are_respected_but_auto_uninstall_is_reversible(self):
        for action in ('install', 'install_enable', 'install'):
            with self.subTest(action=action):
                row = self.command(action, 'nasa-images', owner=None)
                self.assertNotIn('skip_auto_install', row)
                self.assertEqual('enabled' if action == 'install_enable' else 'disabled', row['state'])
                self.assertTrue(self.command('remove', 'nasa-images', owner=None)['skip_auto_install'])
                with self.assertRaises(ControlError):
                    self.command('install_enable', 'nasa-images')
        self.command('install_enable', 'clockcrest')
        row = self.command('remove', 'clockcrest')
        self.assertEqual('available', row['state'])
        self.assertNotIn('skip_auto_install', row)
        self.assertEqual(OWNER, self.command('install_enable', 'clockcrest')['managed_by'])
        self.assertFalse(self.network)

    def test_failed_write_or_owner_check_never_reports_ready(self):
        request = {'id': 'paired.clockcrest', 'action': 'install_enable', 'managed_by': OWNER}
        with patch.object(paired_plugins, 'atomic_json') as write:
            with self.assertRaises(ControlError) as error:
                plugins(self.root, request, owner=OWNER)
            self.assertEqual(503, error.exception.status)
            write.assert_called_once()
        with self.assertRaises(ControlError):
            plugins(self.root, request, owner=paired_plugins.owner_key('other', PHONE))
        with self.assertRaises(ControlError):
            plugins(self.root, request, owner=OWNER, authorize=Mock(side_effect=ControlError('revoked', 403)))
        self.assertFalse(paired_plugins.state(self.root))

    def test_public_install_rechecks_authority_after_waiting_for_the_usage_writer(self):
        from v14.state_lock import StateDirectoryLock
        other = StateDirectoryLock(self.root / 'data' / 'paired-plugins' / 'usage.json')
        other.acquire()
        self.addCleanup(other.release)
        authorize = Mock()

        def revoke_during_wait(_):
            authorize.side_effect = ControlError('revoked', 403)
            other.release()

        command = {'id': 'paired.clockcrest', 'action': 'install_enable', 'managed_by': OWNER}
        with patch('desktop.gateway_plugins.sleep', side_effect=revoke_during_wait) as wait, \
                patch.object(paired_plugins, 'atomic_json') as write, self.assertRaises(ControlError) as error:
            plugins(self.root, command, owner=OWNER, authorize=authorize)
        self.assertEqual(403, error.exception.status)
        wait.assert_called_once()
        authorize.assert_called_once()
        write.assert_not_called()
        self.assertFalse(paired_plugins.state(self.root))

    def test_lookup_waiting_for_an_install_cannot_spend_quota_after_removal(self):
        from v14.state_lock import StateDirectoryLock
        self.enable('nasa-images')
        path = self.root / 'data' / 'paired-plugins' / 'usage.json'
        other = StateDirectoryLock(path.with_name('public-v1.json'))
        other.acquire()
        self.addCleanup(other.release)

        def remove_during_wait(_):
            other.release()
            self.command('remove', 'nasa-images', owner=None)

        request = {'name': 'images', 'arguments': QUERY, 'maxResults': 1, 'dailyLimit': 1}
        with patch('desktop.gateway_plugins.sleep', side_effect=remove_during_wait) as wait, self.assertRaises(ControlError) as error:
            self.command('run', 'nasa-images', data=request)
        wait.assert_called_once()
        self.assertEqual('plugin_disabled_or_changed', error.exception.code)
        self.assertFalse(path.exists())
        self.assertFalse(self.network)

    def test_disabled_install_is_owner_bound_and_local_takeover_ends_phone_management(self):
        with self.assertRaises(ExecutionBindingError):
            self.admit(CLOCK)
        row = self.command('install', 'clockcrest')
        self.assertEqual(('disabled', OWNER), (row['state'], row['managed_by']))
        with self.assertRaises(ExecutionBindingError):
            self.admit(CLOCK)
        with self.assertRaises(ControlError):
            self.command('enable', 'clockcrest', owner=paired_plugins.owner_key('other', PHONE))
        self.command('enable', 'clockcrest')
        self.assertEqual('enabled', self.command('install', 'clockcrest')['state'])
        prepared = self.admit(CLOCK)
        self.assertNotIn('managed_by', self.command('disable', 'clockcrest', owner=None))
        self.command('enable', 'clockcrest', owner=None)
        with self.assertRaises(ControlError):
            self.command('remove', 'clockcrest')
        with self.assertRaises(ExecutionBindingError):
            self.execute(prepared, ('paired_clockcrest', LOOKUP))
        self.assertEqual('available', self.command('remove', 'clockcrest', owner=None)['state'])
        self.assertEqual([], self.network)

    def test_revoked_device_missing_role_scope_and_wrong_installation_are_refused(self):
        self.enable('clockcrest')
        prepared = self.admit(CLOCK)
        for caller, installation in [(PHONE, 'other'), ('paired:missing', INSTALLATION), ('network:shared', INSTALLATION)]:
            with self.assertRaises(ExecutionBindingError):
                self.admit(CLOCK, caller, installation)
        for role, fields in [('viewer', '["update_mode"]'), ('owner', '[]')]:
            with self.controls.tx() as db:
                db.execute('UPDATE gateway_control_devices SET role=?,fields=? WHERE id=?', (role, fields, 'phone'))
            with self.assertRaises(ExecutionBindingError):
                self.admit(CLOCK)
        with self.controls.tx() as db:
            db.execute('UPDATE gateway_control_devices SET fields=? WHERE id=?', ('["update_mode"]', 'phone'))
        self.controls.revoke('phone')
        with self.assertRaises(ExecutionBindingError):
            self.execute(prepared, ('paired_clockcrest', LOOKUP))
        self.assertEqual([], self.model.requests)
        self.assertEqual([], self.network)

    def test_exclusive_mcp_describe_and_call_only_expose_selected_reads(self):
        self.enable('clockcrest')
        selected = copy.deepcopy(CLOCK)
        prepared = self.admit(selected)
        selected['clockcrest']['tools'].append('get_weather')
        self.assertEqual([], self.network)
        result = self.execute(prepared, ('paired_clockcrest', {'operation': 'get_current_time'}),
                              ('paired_clockcrest', LOOKUP))
        tool, = self.model.requests[0]['tools']
        self.assertEqual(['get_current_time'], tool['function']['parameters']['properties']['operation']['enum'])
        self.assertEqual('12:00 UTC', result['content'][0]['text'])
        self.assertEqual(['server/discover', 'tools/list', 'tools/list', 'tools/call'], self.network)
        self.assertEqual(['tool_begin', 'tool_result'] * 2, [kind for kind, _ in self.receipts])
        self.assertEqual('GATEWAY', self.receipts[-1][1]['execution_owner'])
        self.assertFalse(self.receipts[-1][1]['plugin_error'])
        self.assertNotIn('UTC', json.dumps(self.receipts))

    def test_ungranted_or_forged_operations_never_contact_a_provider(self):
        self.enable('clockcrest')
        for names in ([], ['delete'], ['get_current_time'] * 2, ['images']):
            with self.assertRaises(ExecutionBindingError):
                self.admit({'clockcrest': {'tools': names}})
        for name, args in [('paired_clockcrest', {'operation': 'get_weather', 'arguments': {}}),
                           ('paired_clockcrest', dict(LOOKUP, url='https://example.invalid')),
                           ('paired_nasa_images', QUERY)]:
            with self.assertRaises(ExecutionBindingError):
                self.execute(self.admit(CLOCK), (name, args))
        self.assertFalse(self.receipts)
        self.assertFalse(self.network)

    def test_reenable_invalidates_previous_binding_and_mid_discovery_revocation_stops_call(self):
        self.enable('clockcrest')
        first = self.admit(CLOCK)
        self.command('disable', 'clockcrest')
        self.command('enable', 'clockcrest')
        with self.assertRaises(ExecutionBindingError):
            self.execute(first, ('paired_clockcrest', LOOKUP))
        self.assertFalse(self.network)
        self.after_response = lambda: self.controls.revoke('phone') if self.network[-1] == 'tools/list' else None
        with self.assertRaises(ExecutionBindingError):
            self.execute(self.admit(CLOCK), ('paired_clockcrest', LOOKUP))
        self.assertEqual(['server/discover', 'tools/list'], self.network)
        self.assertEqual(['tool_begin'], [kind for kind, _ in self.receipts])

    def test_exclusive_native_results_are_bounded_and_quota_persists_across_reinstall(self):
        self.enable('nasa-images')
        result = self.execute(self.admit(NASA), ('paired_nasa_images', QUERY))
        body = json.loads(result['content'][0]['text'])
        self.assertTrue(body['truncated'])
        self.assertEqual(1, len(body['data']['results']))
        self.assertEqual(1, body['maxResults'])
        self.command('remove', 'nasa-images')
        self.enable('nasa-images')
        paired_catalog._next_allowed.clear()
        with self.assertRaises(ExecutionBindingError) as quota:
            self.execute(self.admit(NASA), ('paired_nasa_images', QUERY))
        self.assertEqual(('PLUGIN_DAILY_LIMIT', 429), (quota.exception.code, quota.exception.status))
        self.assertEqual(['images'], self.network)
        usage = (self.root / 'data' / 'paired-plugins' / 'usage.json').read_text(encoding='utf-8')
        self.assertNotIn('Apollo', usage)
        self.assertNotIn(OWNER, usage)

    def test_mcp_charge_is_per_lookup_and_shared_by_owner_and_exclusive_chat(self):
        self.enable('clockcrest')
        prepared = self.admit(CLOCK)
        lookup = {'name': 'get_current_time', 'arguments': {'tz': 'UTC'}}
        with patch.object(paired_plugins, 'DEFAULT_DAILY_LIMIT', 1):
            self.assertFalse(self.command('run', 'clockcrest', data=lookup)['isError'])
            row = next(item for item in paired_plugins.listings(self.root) if item['id'] == 'paired.clockcrest')
            self.assertIn('Used 1 of 1 lookups today (UTC)', row['description'])
            with self.assertRaises(ExecutionBindingError) as limit:
                self.execute(prepared, ('paired_clockcrest', LOOKUP))
            self.assertEqual(('PLUGIN_DAILY_LIMIT', 429), (limit.exception.code, limit.exception.status))
            self.command('remove', 'clockcrest')
            self.enable('clockcrest')
            with self.assertRaises(ControlError) as quota:
                self.command('run', 'clockcrest', data={'action': 'discover', 'names': ['get_current_time']})
            self.assertEqual(('plugin_daily_limit', 429), (quota.exception.code, quota.exception.status))
        self.assertEqual(['server/discover', 'tools/list', 'tools/call'], self.network)
        contents = (self.root / 'data' / 'paired-plugins' / 'usage.json').read_text(encoding='utf-8')
        self.assertEqual(1, json.loads(contents)['clockcrest'][1])
        self.assertNotIn('UTC', contents)

    def test_mcp_reuses_drained_connection_only_inside_one_lookup(self):
        self.enable('clockcrest')
        lookup = {'name': 'get_current_time', 'arguments': {'tz': 'UTC'}}

        def keepalive(host, address):
            client = self.http(host, address)
            send = client.request.side_effect

            def request(*args, **kwargs):
                send(*args, **kwargs)
                client.getresponse.return_value.will_close = False
                client.getresponse.return_value.isclosed.return_value = True

            client.request.side_effect = request
            return client

        with patch.object(paired_plugins, '_PinnedHTTPS', side_effect=keepalive) as connections:
            for _ in range(2):
                self.assertFalse(self.command('run', 'clockcrest', data=lookup)['isError'])
            self.assertEqual(2, connections.call_count)
        self.assertEqual(['server/discover', 'tools/list', 'tools/call', 'tools/list', 'tools/call'], self.network)

    def test_owner_discovery_filters_to_requested_names_and_never_calls_the_tool(self):
        self.enable('clockcrest')
        result = self.command('run', 'clockcrest', data={'action': 'discover', 'names': ['get_current_time', 'unsafe']})
        self.assertEqual(['get_current_time'], [tool['name'] for tool in result])
        self.assertEqual(['server/discover', 'tools/list'], self.network)

    def test_phone_lookup_and_exclusive_chat_share_a_daily_limit_with_actionable_status(self):
        self.enable('nasa-images')
        request = {'name': 'images', 'arguments': QUERY, 'maxResults': 1, 'dailyLimit': 1}
        result = self.command('run', 'nasa-images', data=request)
        self.assertFalse(result['isError'])
        self.assertEqual(1, len(json.loads(result['content'][0]['text'])['data']['results']))
        paired_catalog._next_allowed.clear()
        with self.assertRaises(ControlError) as quota:
            self.command('run', 'nasa-images', data=request)
        self.assertEqual(('plugin_daily_limit', 429), (quota.exception.code, quota.exception.status))
        paired_catalog._next_allowed.clear()
        with self.assertRaises(ExecutionBindingError) as chat:
            self.execute(self.admit(NASA), ('paired_nasa_images', QUERY))
        self.assertEqual('PLUGIN_DAILY_LIMIT', chat.exception.code)
        self.assertEqual(['images'], self.network)

    def test_only_dispatched_catalogue_requests_consume_allowance(self):
        self.enable('nasa-images')
        request = {'name': 'images', 'arguments': QUERY, 'maxResults': 1, 'dailyLimit': 2}
        self.assertTrue(self.command('run', 'nasa-images', data=dict(request, arguments={}))['isError'])
        self.assertFalse(self.command('run', 'nasa-images', data=request)['isError'])
        paired_catalog._next_allowed['nasa-images'] = float('inf')
        self.assertTrue(self.command('run', 'nasa-images', data=request)['isError'])
        paired_catalog._next_allowed.clear()
        self.assertFalse(self.command('run', 'nasa-images', data=request)['isError'])
        self.assertEqual(['images', 'images'], self.network)

    def test_chat_limit_caps_the_server_budget(self):
        self.enable('clockcrest')
        for limit in (0, -1, True, 129):
            with self.assertRaises(ExecutionBindingError):
                self.admit(CLOCK, max_calls=limit)
        with self.assertRaises(ExecutionBindingError) as error:
            self.execute(self.admit(CLOCK, max_calls=1), ('paired_clockcrest', LOOKUP), ('paired_clockcrest', LOOKUP))
        self.assertEqual('EXCLUSIVE_TOOL_BUDGET', error.exception.code)
        self.assertEqual(1, self.network.count('tools/call'))

    def test_grant_cannot_supply_url_or_invalid_daily_limits(self):
        self.enable('nasa-images')
        for override in ({'maxResults': 11}, {'dailyLimit': 0}, {'dailyLimit': True}, {'url': 'https://example.invalid'}):
            with self.assertRaises(ExecutionBindingError):
                self.admit({'nasa-images': dict(NASA['nasa-images'], **override)})
        self.assertEqual([], self.network)
