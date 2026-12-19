"""Real stdio LSP framing with bounded hierarchy pages and explicit unknowns.

The server is a protocol fixture, not a compiler-accuracy qualification.
"""
import json
import os
from pathlib import Path
import sys
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_workspace_lsp as fixtures
from v14 import workspace_lsp, workspace_terminal
from v14.workspace_process import Processes


SERVER = r'''
import json, sys
docs = {}
span = {'start': {'line': 0, 'character': 0}, 'end': {'line': 0, 'character': 1}}
while True:
    header = sys.stdin.buffer.readline()
    if not header: break
    size = int(header.split(b':')[1]); sys.stdin.buffer.readline()
    message = json.loads(sys.stdin.buffer.read(size))
    method, params = message.get('method'), message.get('params', {})
    if method == 'textDocument/didOpen':
        doc = params['textDocument']; docs[doc['uri']] = doc['text']
    if method == 'textDocument/didChange':
        docs[params['textDocument']['uri']] = params['contentChanges'][0]['text']
    if 'id' not in message: continue
    error = None
    if method == 'initialize':
        result = {'capabilities': {'implementationProvider': True, 'callHierarchyProvider': True, 'typeHierarchyProvider': True}}
    elif method in {'textDocument/prepareCallHierarchy', 'textDocument/prepareTypeHierarchy'}:
        uri = params['textDocument']['uri']; text = docs[uri]; mode = text.splitlines()[0]
        if mode == 'no_valid': result = None
        elif mode == 'empty': result = []
        elif mode == 'malformed': result = {'invalid': 'not a list'}
        else:
            count = int(mode.split(':')[1]) if mode.startswith('count:') else 1
            result = [{'name': 'Item' + str(i), 'kind': 5, 'uri': uri, 'range': span, 'selectionRange': span,
                       'data': {'mode': mode}} for i in range(count)]
    elif method in {'typeHierarchy/supertypes', 'typeHierarchy/subtypes', 'callHierarchy/incomingCalls', 'callHierarchy/outgoingCalls'}:
        item = params['item']; mode = item['data']['mode']
        if mode == 'no_result': result = None
        elif mode == 'empty_relations': result = []
        elif mode == 'malformed_relations': result = {'invalid': True}
        elif mode == 'malformed_relation_items': result = [7]
        else:
            target = dict(item, name=method + ':' + item['name'])
            if mode == 'large': target['detail'] = 'x' * 4096
            if method.startswith('callHierarchy/'):
                result = [{'from' if method.endswith('incomingCalls') else 'to': target, 'fromRanges': [span]}]
            else: result = [target]
    elif method == 'textDocument/implementation':
        result = [{'uri': params['textDocument']['uri'], 'range': span}]
    else:
        result = None; error = {'code': -32601, 'message': 'Unsupported method'}
    value = {'jsonrpc': '2.0', 'id': message['id'], 'result': result}
    if error: value = {'jsonrpc': '2.0', 'id': message['id'], 'error': error}
    raw = json.dumps(value).encode()
    sys.stdout.buffer.write(b'Content-Length: ' + str(len(raw)).encode() + b'\r\n\r\n' + raw)
    sys.stdout.buffer.flush()
'''


@unittest.skipUnless(os.name == 'posix', 'Workspace LSP servers run inside the isolated Linux container')
class HierarchyProtocolTests(unittest.TestCase):
    def setUp(self):
        fixtures.WarmSessionTests.setUp(self)
        self.pool.servers = {'python': (sys.executable, '-u', '-c', SERVER)}
        self.action['operation'] = 'subtypes'
        self.source('count:19')

    tearDown = fixtures.WarmSessionTests.tearDown

    def source(self, text):
        (self.root / 'use.py').write_text(text + '\n')

    def test_scoped_definition_links_and_references_bind_checkout_bytes_and_utf16(self):
        import hashlib
        text = 'a\U0001f600b\r\n'
        target = self.root / 'other.py'
        target.write_bytes(text.encode())
        region = {'start': {'line': 0, 'character': 1}, 'end': {'line': 0, 'character': 3}}
        span = {'start': {'line': 0, 'character': 0}, 'end': {'line': 0, 'character': 4}}
        link = {'targetUri': target.as_uri(), 'targetRange': span, 'targetSelectionRange': region}
        bad = dict(region, end={'line': 0, 'character': 2})
        reference = {'uri': target.as_uri(), 'range': region}
        (self.root / 'alias.py').symlink_to(target)
        refs = [reference, dict(reference, range=bad), dict(reference, uri=(self.root / 'alias.py').as_uri()),
                dict(reference, uri=(self.root.parent / 'outside.py').as_uri()), dict(reference, uri='https://example.invalid/'),
                dict(reference, range=dict(span, start={'line': True, 'character': 0}))]
        server = SERVER.replace("'implementationProvider': True", "'definitionProvider': True, 'referencesProvider': True")
        server = server.replace("elif method == 'textDocument/implementation':",
            "elif method == 'textDocument/definition': result = " + repr([link]) + "\n" +
            "    elif method == 'textDocument/references': result = " + repr(refs) + "\n" +
            "    elif method == 'textDocument/implementation':")
        self.pool.servers = {'python': (sys.executable, '-u', '-c', server)}
        first = self.pool.query(dict(self.action, operation='definition'))
        self.assertEqual('OBSERVED', first['location_evidence']['status'])
        location, = first['location_evidence']['locations']
        self.assertEqual(hashlib.sha256(text.encode()).hexdigest(), location['file_sha256'])
        self.assertEqual(('other.py', [0, 1], [0, 3], True),
                         (location['path'], location['start'], location['end'], location['cross_file']))
        second = self.pool.query(dict(self.action, operation='references'))['location_evidence']
        self.assertEqual(('PARTIAL', 5, [location]), (second['status'], second['omitted'], second['locations']))
        target.write_text('x\n')
        third = self.pool.query(dict(self.action, operation='definition'))['location_evidence']
        self.assertEqual(('PARTIAL', []), (third['status'], third['locations']))
        self.assertFalse(third['completion_authority'])

    def test_server_null_empty_and_excess_location_results_remain_distinct(self):
        origin = (self.root / 'use.py').as_uri()
        for raw, status, omitted in [(None, 'NO_SERVER_RESULT', 0), ([], 'OBSERVED_EMPTY', 0),
                                     ([{'uri': origin}] * 2000, 'PARTIAL', 2000)]:
            result = workspace_lsp._location_evidence(self.root, dict(resolution='language_server',
                operation='references', result=raw), origin, 'b' * 64)['location_evidence']
            self.assertEqual((status, omitted), (result['status'], result['omitted']))

    def test_every_prepared_item_is_reachable_over_bounded_pages(self):
        seen, cursor, counts, collections = [], None, [], set()
        for _ in range(4):
            action = dict(self.action, **({'hierarchy_cursor': cursor} if cursor else {}))
            result = self.pool.query(action)
            self.assertEqual(19, result['hierarchy_items_total'])
            self.assertFalse(result['hierarchy_complete'])
            self.assertTrue(result['hierarchy_page_complete'])
            collections.add(result['hierarchy_collection_id'])
            self.assertFalse(result['applied'])
            self.assertFalse(result['runtime_verified'])
            self.assertEqual(len(seen), result['hierarchy_item_offset'])
            counts.append(result['hierarchy_items_returned'])
            seen.extend(row['item']['name'] for row in result['result'])
            cursor = result['hierarchy_next_cursor']
            if not result['hierarchy_has_more']:
                break
        self.assertEqual([8, 8, 3], counts)
        self.assertEqual(['Item' + str(i) for i in range(19)], seen)
        self.assertIsNone(cursor)
        self.assertEqual(0, result['hierarchy_items_remaining'])
        self.assertEqual(1, len(collections))

    def test_byte_budget_keeps_an_exact_continuation_for_unreturned_seeds(self):
        first = self.pool.query(dict(self.action, hierarchy_limit=1))
        budget = len(json.dumps(first['result'][0], separators=(',', ':')).encode()) + 16
        with patch.object(workspace_lsp, 'MAX_HIERARCHY_BYTES', budget):
            page = self.pool.query(self.action)
            self.assertEqual(1, page['hierarchy_items_returned'])
            self.assertEqual(18, page['hierarchy_items_remaining'])
            self.assertTrue(page['hierarchy_has_more'])
            following = self.pool.query(dict(self.action, hierarchy_cursor=page['hierarchy_next_cursor']))
        self.assertEqual(1, following['hierarchy_item_offset'])
        self.assertEqual('Item1', following['result'][0]['item']['name'])
        self.assertEqual(page['hierarchy_collection_id'], following['hierarchy_collection_id'])

    def test_inheritance_implementation_and_call_direction_follow_advertised_protocol(self):
        self.source('count:1')
        for operation, method in [('callers', 'callHierarchy/incomingCalls'), ('callees', 'callHierarchy/outgoingCalls'),
                                  ('supertypes', 'typeHierarchy/supertypes'), ('subtypes', 'typeHierarchy/subtypes')]:
            with self.subTest(operation=operation):
                result = self.pool.query(dict(self.action, operation=operation))
                self.assertTrue(result['hierarchy_complete'])
                row = result['result'][0]['relationships'][0]
                target = row.get('from', row.get('to', row))
                self.assertEqual(method + ':Item0', target['name'])
        result = self.pool.query(dict(self.action, operation='implementations'))
        self.assertEqual((self.root / 'use.py').as_uri(), result['result'][0]['uri'])
        self.assertFalse(result['applied'])

    def test_no_item_null_relationship_and_observed_empty_are_distinct(self):
        self.source('no_valid')
        result = self.pool.query(self.action)
        self.assertEqual('NO_VALID_ITEM', result['hierarchy_status'])
        self.assertFalse(result['hierarchy_complete'])
        self.source('empty')
        result = self.pool.query(self.action)
        self.assertEqual('OBSERVED_EMPTY', result['hierarchy_status'])
        self.assertTrue(result['hierarchy_complete'])
        self.source('no_result')
        result = self.pool.query(self.action)
        self.assertIsNone(result['result'][0]['relationships'])
        self.assertEqual('NO_SERVER_RESULT', result['result'][0]['relationship_status'])
        self.assertFalse(result['hierarchy_complete'])
        self.source('empty_relations')
        result = self.pool.query(self.action)
        self.assertEqual([], result['result'][0]['relationships'])
        self.assertEqual('OBSERVED_EMPTY', result['result'][0]['relationship_status'])
        self.assertTrue(result['hierarchy_complete'])

    def test_continuations_reject_changed_input_query_and_server_session(self):
        for boundary in ('source', 'operation', 'position', 'session', 'prepared'):
            with self.subTest(boundary=boundary):
                self.source('count:19')
                first = self.pool.query(self.action)
                action = dict(self.action, hierarchy_cursor=first['hierarchy_next_cursor'])
                if boundary == 'source': self.source('count:19\nchanged')
                if boundary == 'operation': action['operation'] = 'supertypes'
                if boundary == 'position': action['column'] = 2
                if boundary == 'session': self.pool.invalidate()
                if boundary == 'prepared':
                    client = next(iter(self.pool.rows.values()))['client']
                    original = client.request
                    def changed(method, params):
                        value = original(method, params)
                        return list(reversed(value)) if method == 'textDocument/prepareTypeHierarchy' else value
                    with patch.object(client, 'request', side_effect=changed):
                        with self.assertRaisesRegex(ValueError, 'continuation changed'):
                            self.pool.query(action)
                else:
                    with self.assertRaisesRegex(ValueError, 'continuation changed'):
                        self.pool.query(action)

    def test_malformed_or_oversized_result_cannot_claim_a_complete_empty_graph(self):
        for content in ('malformed', 'malformed_relations', 'malformed_relation_items'):
            self.source(content)
            with self.assertRaisesRegex(ValueError, 'invalid hierarchy'):
                self.pool.query(self.action)
        self.source('large')
        with patch.object(workspace_lsp, 'MAX_HIERARCHY_BYTES', 1024):
            result = self.pool.query(self.action)
        self.assertEqual('unavailable', result['resolution'])
        self.assertEqual('HIERARCHY_ITEM_EXCEEDS_BUDGET', result['error'])
        self.assertFalse(result['hierarchy_complete'])
        self.assertEqual(0, result['hierarchy_items_returned'])
        self.assertEqual(1, result['hierarchy_items_total'])
        self.assertEqual(1, result['hierarchy_items_remaining'])
        self.assertFalse(result['hierarchy_page_complete'])

    def test_missing_provider_and_bad_bounds_do_not_silently_change_operation(self):
        self.pool.query(self.action)
        row = next(iter(self.pool.rows.values()))
        row['capabilities']['implementationProvider'] = False
        with patch.object(row['client'], 'request', side_effect=AssertionError('No unsupported dispatch')):
            self.assertEqual('unavailable', self.pool.query(dict(self.action, operation='implementations'))['resolution'])
        for values in ({'hierarchy_limit': 0}, {'hierarchy_limit': 9}, {'hierarchy_limit': True},
                       {'hierarchy_cursor': 'x' * 513}, {'operation': 'implementations', 'hierarchy_limit': 1}):
            with self.assertRaises(ValueError):
                self.pool.query(dict(self.action, **values))

    def test_process_boundary_carries_continuation_without_replaying_original_job(self):
        processes = Processes(self.root, self.control, time.time() + 30, lsp_pool=self.pool)
        def finish(name):
            deadline = time.monotonic() + 4
            while time.monotonic() < deadline:
                row = processes.dispatch({'action': 'terminal_poll', 'process_id': name})
                if row['exit_code'] is not None:
                    self.assertEqual(0, row['exit_code'], row['output'])
                    return json.loads(row['output'])
                time.sleep(.01)
            self.fail('Hierarchy process did not finish')
        try:
            first_action = dict(self.action, action='code_intelligence', process_id='hierarchy-first', hierarchy_limit=1)
            processes.dispatch(first_action)
            first = finish('hierarchy-first')
            self.assertEqual(1, first['hierarchy_items_returned'])
            second_action = dict(first_action, process_id='hierarchy-second', hierarchy_cursor=first['hierarchy_next_cursor'])
            processes.dispatch(second_action)
            second = finish('hierarchy-second')
            self.assertEqual(1, second['hierarchy_item_offset'])
            self.assertEqual('Item1', second['result'][0]['item']['name'])
            self.assertTrue(second['cache_hit'])
            processes.dispatch(first_action)
            self.assertEqual(first, finish('hierarchy-first'))
            with self.assertRaises(ValueError):
                processes.dispatch(dict(second_action, process_id='hierarchy-first'))
        finally:
            processes.close()


class GatewayHierarchyAdmissionTests(unittest.TestCase):
    def test_host_forwards_pages_and_binds_source_and_workspace_to_saved_ownership(self):
        head, policy, container, identity = 'a' * 40, 'b' * 64, 'c' * 64, 'd' * 64
        saved = {'session_id': 'session', 'container': container, 'identity': identity,
                 'head_sha': head, 'policy_sha256': policy}
        job = {'id': 'job', 'principal': 'paired:fixture', 'deadline': time.time() + 30,
               'request': {'repository': 'owner/repo', 'scope': 'implement'},
               'data': {'head_sha': head, 'terminal_session': saved}}
        action = {'action': 'code_intelligence', 'session_id': 'session', 'process_id': 'page-two',
                  'language': 'kotlin', 'operation': 'subtypes', 'path': 'Base.kt', 'line': 4, 'column': 2,
                  'hierarchy_cursor': 'retained-page', 'hierarchy_limit': 3,
                  'workspace_identity': 'caller-controlled', 'source_sha': 'caller-controlled'}
        requests = []

        def dispatch(argv, root, **kwargs):
            if argv[0] == 'container':
                return container + ' ' + identity + ' true'
            requests.append(json.loads(argv[-1]))
            return json.dumps({'process_id': 'page-two', 'state': 'RUNNING', 'output': ''})

        with patch.object(workspace_terminal, 'catalog', return_value=(policy, [])), \
                patch.object(workspace_terminal, 'load_policy', return_value=(
                    {'workspace_terminal': True}, None, 'fixture@sha256:' + 'e' * 64, [], [])), \
                patch.object(workspace_terminal, 'docker', side_effect=dispatch):
            result = workspace_terminal.act(SimpleNamespace(cancellation=lambda job: threading.Event()), job, action)
        self.assertEqual('retained-page', requests[0]['hierarchy_cursor'])
        self.assertEqual(3, requests[0]['hierarchy_limit'])
        self.assertEqual(identity, requests[0]['workspace_identity'])
        self.assertEqual(head, requests[0]['source_sha'])
        self.assertNotIn('session_id', requests[0])
        self.assertEqual(head, result['head_sha'])


if __name__ == '__main__':
    unittest.main()
