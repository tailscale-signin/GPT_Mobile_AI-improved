"""Dashboard observations must preserve request/tool behavior and stay local."""
import asyncio
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.configuration import atomic_json
from desktop.dashboard_model import counters, read_snapshot, rows
from v14.activity import ActivityMiddleware, ActivityTracker, MAX_ACTIVITIES, MAX_DEVICES, current_peer, desktop_snapshot, client_snapshot
from v14.capability_inventory import capability_inventory, InventoryChanged
from v14.actions import current_gateway_job_id
from v14.identity import Principal
from gateway_security import DeviceStore, current_device


class ActivityTests(unittest.TestCase):
    def test_inventory_cursor_survives_live_health_and_execution_but_rejects_route_changes(self):
        health = {'authorized': True, 'schemaKnown': True, 'connectionHealthy': True,
                  'executionTool': 'one', 'executionAvailable': True}
        runtime = SimpleNamespace(
            get_all_mcp_tools=lambda: [{'function': {'name': name, 'parameters': {}}} for name in ('one', 'two')],
            load_mcp_config=lambda: {'repo': {}},
            gateway_catalogue=SimpleNamespace(key=lambda name, config: name, health={'repo': health}),
            mcp_tool_metadata={name: {'server': 'repo', 'tool': name} for name in ('one', 'two')})
        tracker = ActivityTracker()
        first = capability_inventory(runtime, tracker, 'owner', page_size=1, now=lambda: 1)
        health.update(executionTool='two', connectionHealthy=False, reasonCode='TRANSPORT_UNAVAILABLE')
        second = capability_inventory(runtime, tracker, 'owner', page_size=1, cursor=first['nextCursor'], now=lambda: 2)
        self.assertEqual('two', second['tools'][0]['name'])
        self.assertTrue(second['tools'][0]['executableNow'])
        self.assertEqual('PARTIAL', second['catalogStatus'])
        self.assertEqual(2, second['readinessObservedAt'])
        runtime.mcp_tool_metadata['two']['tool'] = 'replacement_route'
        with self.assertRaises(InventoryChanged):
            capability_inventory(runtime, tracker, 'owner', page_size=1, cursor=first['nextCursor'])

    def test_normalized_inventory_ids_and_metrics_are_shared_without_claiming_completeness(self):
        clock = [100.0]
        tracker = ActivityTracker(now=lambda: clock[0])
        identifier = tracker.begin('search', 'web_search')
        clock[0] = 100.25
        tracker.finish(identifier, 'completed')
        runtime = SimpleNamespace(
            get_all_mcp_tools=lambda: [
                {'type': 'function', 'function': {'name': 'web_search', 'description': 'Search public pages',
                    'parameters': {'type': 'object', 'properties': {'query': {'type': 'string'}}}}}
            ],
            mcp_tool_metadata={'web_search': {'server': 'public-web'}},
        )
        inventory = capability_inventory(runtime, tracker, now=lambda: 101.0)
        self.assertEqual('PARTIAL', inventory['status'])
        self.assertEqual(1, inventory['visibleCount'])
        self.assertEqual(64, len(inventory['tools'][0]['id']))
        self.assertEqual(1, inventory['tools'][0]['metrics']['success'])
        self.assertEqual(250, inventory['tools'][0]['metrics']['p50Millis'])
        self.assertIn('outside the selected Gateway', inventory['reason'])

    def test_full_contract_pages_keep_nested_constraints_and_revision_bound_output(self):
        fields = {'type': 'object', 'properties': {'items': {'type': 'array', 'items': {'type': 'integer'}}}, 'required': ['items']}
        runtime = SimpleNamespace(
            get_all_mcp_tools=lambda: [{'function': {'name': name, 'parameters': fields}} for name in ('one', 'two')],
            mcp_tool_metadata={name: {'server': 'github', 'outputSchema': {'type': 'boolean'}} for name in ('one', 'two')},
        )
        tracker = ActivityTracker()
        preview = capability_inventory(runtime, tracker, 'profile', page_size=1)
        self.assertNotIn('inputSchema', preview['tools'][0])
        first = capability_inventory(runtime, tracker, 'profile', page_size=1, include_contracts=True)
        self.assertEqual(fields, first['tools'][0]['inputSchema'])
        self.assertEqual({'type': 'boolean'}, first['tools'][0]['outputSchema'])
        runtime.mcp_tool_metadata['two']['outputSchema'] = {'type': 'integer'}
        with self.assertRaises(InventoryChanged):
            capability_inventory(runtime, tracker, 'profile', page_size=1, cursor=first['nextCursor'], include_contracts=True)

    def test_inventory_is_complete_only_for_fully_discovered_authorized_gateway_sources(self):
        tracker = ActivityTracker(now=lambda: 100.0)
        catalogue = SimpleNamespace(
            key=lambda name, config: name,
            health={'github': {'authorized': True, 'schemaKnown': True, 'connectionHealthy': True,
                               'lastDiscoverySuccessAtMs': 99_000}},
        )
        runtime = SimpleNamespace(
            get_all_mcp_tools=lambda: [
                {'type': 'function', 'function': {'name': 'github_read', 'parameters': {'type': 'object'}}}
            ],
            mcp_tool_metadata={'github_read': {'server': 'github', 'tool': 'read'}},
            gateway_catalogue=catalogue,
            load_mcp_config=lambda: {'github': {'url': 'local'}},
        )
        inventory = capability_inventory(runtime, tracker, now=lambda: 101.0)
        self.assertEqual('external-connections', inventory['tools'][0]['featureId'])
        self.assertIsNone(inventory['tools'][0]['executableNow'])
        self.assertEqual('COMPLETE', inventory['status'])
        self.assertEqual('COMPLETE', inventory['sources'][0]['discoveryState'])
        self.assertEqual(99.0, inventory['sources'][0]['lastVerifiedAt'])

    def test_paged_inventory_covers_the_full_catalog_and_detects_changes_beyond_the_first_page(self):
        names = [f'lookup_{n:04d}' for n in range(2063)]
        definitions = [{'function': {'name': name, 'parameters': {}}} for name in names]
        health = {'authorized': True, 'schemaKnown': True, 'connectionHealthy': True}
        runtime = SimpleNamespace(
            get_all_mcp_tools=lambda: definitions,
            mcp_tool_metadata={name: {'server': 'repo'} for name in names},
            gateway_catalogue=SimpleNamespace(key=lambda name, config: name, health={'repo': health}),
            load_mcp_config=lambda: {'repo': {}},
        )
        tracker = ActivityTracker()
        legacy = capability_inventory(runtime, tracker, 'device')
        self.assertEqual(2048, legacy['visibleCount'])
        self.assertTrue(legacy['hasMore'])
        def page(cursor=None, principal='device'):
            return capability_inventory(runtime, tracker, principal, page_size=128, cursor=cursor)
        first = page()
        rows, result = [], first
        while True:
            self.assertEqual(len(rows), result['pageOffset'])
            self.assertEqual('COMPLETE', result['catalogStatus'])
            rows.extend(tool['name'] for tool in result['tools'])
            if result['nextCursor'] is None:
                break
            result = page(result['nextCursor'])
        self.assertEqual(names, rows)
        cursor = first['nextCursor']
        with self.assertRaises(InventoryChanged):
            page(cursor, 'other-device')
        definitions[-1]['function']['parameters'] = {'type': 'object', 'properties': {'new_field': {}}}
        with self.assertRaises(InventoryChanged):
            page(cursor)
        cursor = page()['nextCursor']
        health['authorized'] = False
        with self.assertRaises(InventoryChanged):
            page(cursor)
        self.assertEqual([], page()['tools'])

    def test_revoked_source_cannot_supply_a_stale_discovered_route(self):
        runtime = SimpleNamespace(
            get_all_mcp_tools=lambda: [{'function': {'name': 'old_read', 'parameters': {}}}],
            mcp_tool_metadata={'old_read': {'server': 'old', 'tool': 'read'}},
            gateway_catalogue=SimpleNamespace(key=lambda name, cfg: name, health={'old': {'authorized': False}}),
            load_mcp_config=lambda: {'old': {}},
        )
        inventory = capability_inventory(runtime, ActivityTracker())
        self.assertEqual([], inventory['tools'])
        self.assertEqual(0, inventory['authorizedCount'])
        self.assertEqual('BLOCKED', inventory['sources'][0]['discoveryState'])
        runtime.load_mcp_config = lambda: {}
        self.assertEqual([], capability_inventory(runtime, ActivityTracker())['tools'])

    def test_inventory_projects_only_installed_local_tools_and_rechecks_graph_access(self):
        from v14.batch import install_batch
        from v14.code_graph.tools import install_graph_tool
        names = ['github_get_commit', 'lost_binding', 'pc_repository_graph', 'gateway_batch']
        external = [{'function': {'name': name, 'description': 'External description'}} for name in names]
        runtime = SimpleNamespace(
            GATEWAY_DURABLE_JOBS=True, LLAMA_BASE='http://127.0.0.1:8090', get_all_mcp_tools=lambda force=False: external,
            execute_mcp_tool=None, get_gateway_tool_route=None, load_mcp_config=lambda: {'github': {}},
            mcp_tool_metadata={'github_get_commit': {'server': 'github', 'tool': 'get_commit'}},
        )
        grants = {'owner'}
        service = SimpleNamespace(graph=SimpleNamespace(backend=SimpleNamespace(available=lambda: True)))
        install_batch(runtime)
        install_graph_tool(runtime, service, grants.__contains__)
        tracker = ActivityTracker()
        def page(principal, size=16, cursor=None):
            return capability_inventory(runtime, tracker, principal, page_size=size, cursor=cursor)
        def tools(principal):
            return {tool['name']: tool for tool in page(principal)['tools']}
        self.assertEqual({'github_get_commit', 'gateway_batch'}, set(tools('reader')))
        owner = tools('owner')
        self.assertEqual({'github_get_commit', 'gateway_batch', 'pc_repository_graph'}, set(owner))
        for name in ('gateway_batch', 'pc_repository_graph'):
            self.assertEqual('gateway-mcp', owner[name]['sourceId'])
            self.assertNotEqual('External description', owner[name]['description'])
        cursor = page('owner', 1)['nextCursor']
        grants.clear()
        with self.assertRaises(InventoryChanged):
            page('owner', 1, cursor)
        self.assertNotIn('pc_repository_graph', tools('owner'))
        self.assertIn('pc_repository_graph', tools(None))

    def test_connection_replacement_during_discovery_does_not_label_old_tools_as_authorized(self):
        config = {'repo': {'target': 'first'}}
        def discover():
            config['repo']['target'] = 'second'
            return [{'function': {'name': 'repo_lookup', 'description': 'Original connection'}}]
        runtime = SimpleNamespace(load_mcp_config=lambda: config, get_all_mcp_tools=discover,
                                  mcp_tool_metadata={'repo_lookup': {'server': 'repo'}})
        result = capability_inventory(runtime, ActivityTracker(), 'device', page_size=2)
        self.assertEqual('BLOCKED', result['catalogStatus'])
        self.assertEqual([], result['tools'])
        self.assertNotIn('Original connection', json.dumps(result))

    def test_streaming_passthrough_tracks_socket_not_forwarded_identity(self):
        tracker = ActivityTracker(now=lambda: 100)
        sent = []
        async def app(scope, receive, send):
            self.assertEqual(b'private prompt', (await receive())['body'])
            self.assertEqual('192.168.1.42', current_peer.get())
            await send({'type': 'http.response.start', 'status': 200})
            await send({'type': 'http.response.body', 'body': b'one', 'more_body': True})
            await send({'type': 'http.response.body', 'body': b'two', 'more_body': False})
        async def receive():
            return {'type': 'http.request', 'body': b'private prompt'}
        async def send(message):
            sent.append(message)
        scope = {'type': 'http', 'path': '/v1/chat/completions', 'client': ('192.168.1.42', 1234),
                 'headers': [(b'user-agent', b'Android'), (b'x-forwarded-for', b'10.0.0.1'), (b'authorization', b'secret')]}
        asyncio.run(ActivityMiddleware(app, tracker)(scope, receive, send))
        snapshot = tracker.snapshot()
        self.assertEqual(6, snapshot['sentBytes'])
        self.assertEqual(14, snapshot['receivedBytes'])
        self.assertEqual('192.168.1.42', snapshot['devices'][0]['address'])
        self.assertEqual(0, snapshot['devices'][0]['activeRequests'])
        self.assertEqual('completed', snapshot['activities'][0]['status'])
        self.assertEqual([b'one', b'two'], [m['body'] for m in sent[1:]])
        self.assertNotIn('private prompt', json.dumps(snapshot))
        self.assertNotIn('secret', json.dumps(snapshot))
        self.assertIsNone(current_peer.get())

    def test_cancellation_cleans_active_requests_and_context(self):
        tracker = ActivityTracker()
        async def broken(*args):
            raise asyncio.CancelledError()
        with self.assertRaises(asyncio.CancelledError):
            asyncio.run(ActivityMiddleware(broken, tracker)({'type': 'http', 'path': '/chat/completions', 'client': ('pc', 1)}, None, None))
        snapshot = tracker.snapshot()
        self.assertEqual(0, snapshot['devices'][0]['activeRequests'])
        self.assertEqual('interrupted', snapshot['activities'][0]['status'])
        self.assertEqual(1, snapshot['errors'])
        self.assertIsNone(current_peer.get())

    def test_admin_polls_do_not_appear_as_connected_devices(self):
        tracker = ActivityTracker()
        async def empty(*args):
            pass
        for path in ['/gateway/admin/dashboard', '/v1/gateway/admin/maintenance', '/gateway/live', '/gateway/ready', '/gateway/dashboard', '/v1/gateway/dashboard']:
            asyncio.run(ActivityMiddleware(empty, tracker)({'type': 'http', 'path': path}, None, None))
        self.assertEqual(0, tracker.snapshot()['requests'])

    def test_tools_keep_results_exceptions_and_job_context_without_arguments(self):
        result = {'content': 'private result'}
        runtime = SimpleNamespace(_execute_mcp_tool_single=lambda *args, **kw: result)
        tracker = ActivityTracker()
        tracker.install_tools(runtime)
        token = current_gateway_job_id.set('job-123')
        try:
            self.assertIs(result, runtime._execute_mcp_tool_single('web__search', {'query': 'private query'}))
        finally:
            current_gateway_job_id.reset(token)
        item = tracker.snapshot()['activities'][0]
        self.assertEqual(('search', 'completed', 'job-123'), (item['kind'], item['status'], item['job']))
        self.assertNotIn('private', json.dumps(item))
        def broken(*args):
            raise ValueError('original failure')
        runtime = SimpleNamespace(_execute_mcp_tool_single=broken)
        tracker.install_tools(runtime)
        with self.assertRaisesRegex(ValueError, 'original failure'):
            runtime._execute_mcp_tool_single('github__fetch', {})
        self.assertEqual('failed', tracker.snapshot()['activities'][-1]['status'])

    def test_bounded_history_and_interrupted_restart(self):
        clock = [100]
        tracker = ActivityTracker(now=lambda: clock[0])
        for i in range(MAX_ACTIVITIES + 5):
            tracker.begin('search', 'Search ' + str(i))
        for i in range(MAX_DEVICES + 5):
            tracker.enter(str(i), 'client')
            tracker.leave(str(i), 200, 0, 0)
        clock[0] = 200
        snapshot = tracker.snapshot()
        self.assertEqual(MAX_DEVICES, len(snapshot['devices']))
        self.assertEqual(MAX_ACTIVITIES, len(snapshot['activities']))
        self.assertEqual('idle', snapshot['devices'][0]['state'])
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'activity.json'
            atomic_json(path, {'activities': snapshot['activities']})
            restored = ActivityTracker(path).snapshot()
        self.assertEqual(MAX_ACTIVITIES, len(restored['activities']))
        self.assertTrue(all(item['status'] == 'interrupted' for item in restored['activities']))
        self.assertEqual([], restored['devices'])
        self.assertEqual(0, restored['requests'])

    def test_saved_jobs_project_metadata_only(self):
        with tempfile.TemporaryDirectory() as temp:
            path = str(Path(temp) / 'jobs.sqlite3')
            with closing(sqlite3.connect(path)) as db, db:
                db.execute('CREATE TABLE gateway_jobs(job_id, public_json, status, created_at, updated_at)')
                db.execute('INSERT INTO gateway_jobs VALUES(?,?,?,?,?)', ('chat-1', json.dumps({'model': 'model', 'prompt': 'private prompt', 'result': 'private answer'}), 'completed', 1, 2))
                db.execute('CREATE TABLE engineering_jobs(id,state,data,next_at)')
                db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?)', ('eng-1', 'CI', json.dumps({
                    'request': {'repository': 'owner/repo', 'branch': 'feature', 'token': 'secret', 'execution_mode': 'full'},
                    'data': {'integration_batch': {'schema_version': 1, 'execution_mode': 'full', 'revision': 2,
                        'controls': {'local_validation_workers': 3}, 'nodes': [
                            {'id': 'stage-0001', 'phase': 'PLAN', 'state': 'completed'},
                            {'id': 'stage-0002', 'phase': 'CI', 'state': 'running'}]}},
                    'created_at': 1, 'updated_at': 3, 'message': 'Checking CI'}), 3))
            runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(path))
            snapshot = desktop_snapshot(runtime, SimpleNamespace(snapshot=lambda: {'activeWorkers': 0}), ActivityTracker())
        self.assertIsNone(snapshot['historyError'])
        self.assertEqual('model', snapshot['jobs'][0]['title'])
        self.assertEqual('owner/repo', snapshot['engineering'][0]['title'])
        self.assertEqual('feature', snapshot['engineering'][0]['branch'])
        self.assertEqual({'schema_version': 1, 'mode': 'full', 'revision': 2, 'completed': 1, 'total': 2,
                          'current_phase': 'CI', 'current_state': 'running', 'local_validation_workers': 3,
                          'status': 'active'}, snapshot['engineering'][0]['batch_progress'])
        self.assertNotIn('private', json.dumps(snapshot))
        self.assertNotIn('secret', json.dumps(snapshot))


class MobileDashboardTests(unittest.TestCase):
    def test_dashboard_and_tool_pages_follow_separate_admitted_scopes(self):
        import gateway_v14
        import httpx
        runtime = SimpleNamespace(
            GATEWAY_DURABLE_JOBS=False,
            get_all_mcp_tools=Mock(return_value=[{'function': {'name': 'repo_lookup'}}]),
            load_mcp_config=lambda: {'repo': {}}, mcp_tool_metadata={'repo_lookup': {'server': 'repo'}},
        )
        async def exercise():
            transport = httpx.ASGITransport(app=gateway_v14.app, client=('127.0.0.1', 1234))
            async with httpx.AsyncClient(transport=transport, base_url='http://127.0.0.1:8090') as client:
                for path in ('/gateway/dashboard', '/v1/gateway/dashboard'):
                    with patch('v14.identity.PrincipalResolver.resolve', return_value=Principal('guest', frozenset({'chat'}))):
                        for suffix in ('', '?inventory_preview=true'):
                            response = await client.get(path + suffix)
                            self.assertEqual(200, response.status_code)
                            self.assertNotIn('capabilityInventory', response.json())
                            self.assertFalse(response.json()['availability']['capabilities'])
                        self.assertEqual(403, (await client.get(path + '?inventory_page_size=1')).status_code)
                        runtime.get_all_mcp_tools.assert_not_called()
                    with patch('v14.identity.PrincipalResolver.resolve', return_value=Principal('reader', frozenset({'tools'}))):
                        self.assertEqual(403, (await client.get(path + '?inventory_preview=true')).status_code)
                        response = await client.get(path + '?inventory_page_size=1')
                        self.assertEqual(200, response.status_code)
                        self.assertEqual({'capabilityInventory'}, set(response.json()))
                        self.assertEqual(['repo_lookup'], [tool['name'] for tool in response.json()['capabilityInventory']['tools']])
                        runtime.get_all_mcp_tools.assert_called_once()
                        runtime.get_all_mcp_tools.reset_mock()
        with patch.object(gateway_v14, 'runtime', runtime):
            asyncio.run(exercise())

    def test_identity_filter_does_not_merge_two_principals_on_one_proxy_socket(self):
        tracker = ActivityTracker(now=lambda: 100)
        for owner, title, sent in [('first', 'First activity', 10), ('second', 'Hidden activity', 20)]:
            token = current_device.set(owner)
            try:
                peer = tracker.enter('127.0.0.1', 'Android')
                tracker.begin('chat', title, peer)
                tracker.leave(peer, 200, 5, sent)
            finally:
                current_device.reset(token)
        snapshot = tracker.snapshot('first')
        self.assertEqual(1, len(snapshot['devices']))
        self.assertEqual(1, snapshot['requests'])
        self.assertEqual(10, snapshot['sentBytes'])
        self.assertEqual(['First activity'], [item['title'] for item in snapshot['activities']])
        self.assertNotIn('Hidden activity', json.dumps(snapshot))
        self.assertNotIn('_principal', json.dumps(snapshot))
        self.assertEqual(2, tracker.snapshot()['requests'])

    def test_owned_history_and_complete_open_count_are_independent_of_displayed_history(self):
        with tempfile.TemporaryDirectory() as temp:
            path = str(Path(temp) / 'jobs.sqlite3')
            ownership = DeviceStore(Path(temp) / 'owners.sqlite3')
            with closing(sqlite3.connect(path)) as db, db:
                db.execute('CREATE TABLE gateway_jobs(job_id, public_json, status, created_at, updated_at)')
                for index in range(105):
                    ident = 'chat-' + str(index)
                    db.execute('INSERT INTO gateway_jobs VALUES(?,?,?,?,?)', (ident, '{}', 'running' if index == 0 else 'completed', 1, index))
                    ownership.claim(ident, 'first')
                db.execute('INSERT INTO gateway_jobs VALUES(?,?,?,?,?)', ('other-job', '{"model":"hidden model"}', 'running', 1, 200))
                ownership.claim('other-job', 'second')
                db.execute('CREATE TABLE engineering_jobs(id,state,data,next_at)')
                for owner in ['first', 'second']:
                    db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?)', ('eng-' + owner, 'NEEDS_INPUT', json.dumps({'principal': owner, 'request': {'repository': owner + '/repo'}}), 10))
            runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(path))
            service = SimpleNamespace(instance_id='a' * 32, snapshot=lambda: {'activeWorkers': 1, 'workerLimit': 2})
            snapshot = client_snapshot(runtime, service, ActivityTracker(), Principal('first', frozenset({'chat', 'tools'})), ownership)
            self.assertEqual(2, snapshot['openJobs'])
            self.assertTrue(snapshot['availability']['openJobs'])
            self.assertNotIn('chat-0', [item['id'] for item in snapshot['jobs']])
            self.assertNotIn('other-job', [item['id'] for item in snapshot['jobs']])
            self.assertEqual(['first/repo'], [item['title'] for item in snapshot['engineering']])
            self.assertNotIn('hidden model', json.dumps(snapshot))
            self.assertFalse(snapshot['availability']['usage'])

    def test_resources_are_scoped_and_measured_without_exposing_private_fields(self):
        from v14.activity import resource_snapshot
        tracker = ActivityTracker()
        memory = {'origin': 'MEASURED', 'source': 'PROC_MEMINFO', 'total_bytes': 100,
                  'available_bytes': 25, 'private': 'never publish'}
        with patch('v14.inference_resources.host_memory', return_value=memory) as reader:
            initial = resource_snapshot(tracker, clock=lambda: 10, cpu_clock=lambda: 1)
            cached = resource_snapshot(tracker, clock=lambda: 12, cpu_clock=lambda: 2)
            measured = resource_snapshot(tracker, clock=lambda: 15, cpu_clock=lambda: 11)
            self.assertIsNone(initial['processCpuPercent'])
            self.assertEqual(2000, cached['sampleAgeMs'])
            self.assertEqual(200, measured['processCpuPercent'])
            self.assertEqual({'source': 'PROC_MEMINFO', 'totalBytes': 100, 'availableBytes': 25}, measured['hostMemory'])
            self.assertEqual(2, reader.call_count)
            self.assertNotIn('private', json.dumps(measured))
        runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=False, durable_job_initialized=False)
        service = SimpleNamespace(instance_id='a' * 32, snapshot=lambda: {'activeWorkers': 0})
        with patch('v14.activity.resource_snapshot', return_value=measured) as observe:
            ordinary = client_snapshot(runtime, service, tracker, Principal('reader', frozenset({'chat'})), None)
            self.assertNotIn('resources', ordinary)
            observe.assert_not_called()
            engineering = client_snapshot(runtime, service, tracker, Principal('engineer', frozenset({'chat', 'engineering'})), None)
            self.assertEqual(measured, engineering['resources'])

    def test_system_cpu_rejects_invalid_and_missing_counter_intervals(self):
        from v14.activity import resource_snapshot, system_cpu_delta
        self.assertEqual({'source': 'PROC_STAT', 'utilizationPercent': 75},
                         system_cpu_delta(('PROC_STAT', 100, 20), ('PROC_STAT', 200, 45)))
        self.assertIsNone(system_cpu_delta(('PROC_STAT', 100, 20), ('PROC_STAT', 99, 20)))
        self.assertIsNone(system_cpu_delta(('PROC_STAT', 100, 20), ('PROC_STAT', 200, 19)))
        self.assertIsNone(system_cpu_delta(('PROC_STAT', 100, 20), ('WINDOWS_SYSTEM_TIMES', 200, 45)))
        tracker = ActivityTracker()
        samples = iter([('PROC_STAT', 100, 20), ('PROC_STAT', 200, 45), None, ('PROC_STAT', 400, 80)])
        with patch('v14.inference_resources.host_memory', return_value=None):
            results = [resource_snapshot(tracker, clock=lambda: stamp, cpu_clock=lambda: 0,
                                         system_clock=lambda: next(samples)) for stamp in (10, 15, 20, 25)]
        self.assertIsNone(results[0]['systemCpu'])
        self.assertEqual(75, results[1]['systemCpu']['utilizationPercent'])
        self.assertIsNone(results[2]['systemCpu'])
        self.assertIsNone(results[3]['systemCpu'])

    def test_unavailable_inventory_never_becomes_a_zero_job_measurement(self):
        runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=False, durable_job_initialized=False)
        service = SimpleNamespace(instance_id='a' * 32, snapshot=lambda: {'activeWorkers': 0})
        snapshot = client_snapshot(runtime, service, ActivityTracker(), Principal('first', frozenset({'chat', 'tools'})), None)
        self.assertIsNone(snapshot['openJobs'])
        self.assertFalse(snapshot['availability']['openJobs'])
        self.assertFalse(snapshot['availability']['history'])


class PresentationTests(unittest.TestCase):
    def test_stale_or_stopped_data_never_claims_live_connections(self):
        with tempfile.TemporaryDirectory() as temp:
            atomic_json(Path(temp) / 'dashboard.json', {'capturedAt': 100, 'devices': [{'state': 'recent'}]})
            atomic_json(Path(temp) / 'status.json', {'state': 'running'})
            self.assertEqual(1, counters(read_snapshot(temp, now=105))[0])
            self.assertIsNone(counters(read_snapshot(temp, now=111))[0])
            atomic_json(Path(temp) / 'status.json', {'state': 'stopped'})
            self.assertIsNone(counters(read_snapshot(temp, now=105))[0])

    def test_tabs_filter_and_order_actual_metadata(self):
        snapshot = {'activities': [{'kind': 'search', 'title': 'Web search', 'updated': 5}, {'kind': 'github', 'title': 'github fetch', 'updated': 6}],
                    'engineering': [{'title': 'owner/repo', 'branch': 'feature', 'status': 'COMPLETED', 'updated': 10}],
                    'jobs': [{'title': 'Chat', 'status': 'running', 'updated': 8}], 'fresh': True}
        self.assertEqual('Web search', rows(snapshot, 'Search jobs')[0]['title'])
        self.assertEqual(2, len(rows(snapshot, 'GitHub jobs')))
        self.assertEqual('owner/repo', rows(snapshot, 'Recent activity', 'FEATURE')[0]['title'])
        self.assertEqual(1, counters(snapshot)[1])
        self.assertEqual([], rows(snapshot, 'Devices'))

    def test_tools_page_uses_the_same_normalized_inventory_and_searches_source(self):
        snapshot = {'capabilityInventory': {'tools': [
            {'id': 'a' * 64, 'name': 'github_read', 'sourceId': 'github', 'category': 'GitHub',
             'description': 'Read repository data', 'metrics': {'lastUsed': 8}},
            {'id': 'b' * 64, 'name': 'web_search', 'sourceId': 'public-web', 'category': 'Web',
             'description': 'Search public pages', 'metrics': {'lastUsed': 9}},
        ]}}
        self.assertEqual(['github_read'], [item['name'] for item in rows(snapshot, 'Tools', 'repository')])
        self.assertEqual(['web_search'], [item['name'] for item in rows(snapshot, 'Tools', 'public-web')])

    def test_dashboard_entry_dispatch_does_not_run_firewall(self):
        from desktop.entry import main
        # A module stand-in also allows this test on Python installs without Tk.
        fake = SimpleNamespace(show=lambda *a, **k: None)
        with tempfile.TemporaryDirectory() as temp, patch.dict(sys.modules, {'desktop.dashboard': fake}), \
                patch.object(fake, 'show') as show, patch('desktop.firewall.apply') as firewall, \
                patch.object(sys, 'argv', ['Gateway', 'dashboard', '--root', temp, '--smoke-ui']):
            self.assertEqual(0, main())
            show.assert_called_once_with(Path(temp).resolve(), smoke=True, view='Overview')
            firewall.assert_not_called()


if __name__ == '__main__':
    unittest.main()
