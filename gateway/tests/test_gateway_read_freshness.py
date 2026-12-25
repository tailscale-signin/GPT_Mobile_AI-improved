"""Exercise the real dispatcher, durable action ledger and immutable shared read cache."""
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_security import current_device
from v14.actions import ActionConflict, current_gateway_job_id
from v14.operations import IMMUTABLE_READ, MUTABLE_READ, operation_class, select_equivalent
from v14.tools import CatalogBindingError, install_exact_routing


class FreshnessTests(unittest.TestCase):
    def test_only_unambiguous_endpoint_version_selectors_pin_reads(self):
        for tool, field in [('get_file_contents', 'ref'), ('get_tree', 'tree_sha'),
                            ('get_blob', 'blob_sha'), ('get_commit', 'sha')]:
            for length in (40, 64):
                self.assertEqual(IMMUTABLE_READ, operation_class(tool, {field: 'b' * length}))
                for extra in ('tag', 'branch', 'revision'):
                    self.assertEqual(MUTABLE_READ, operation_class(tool, {field: 'b' * length, extra: 'main'}))
            for value in (12, int('1' * 40), 'a' * 41, None, 'a' * 39, 'main'):
                self.assertEqual(MUTABLE_READ, operation_class(tool, {field: value}))
        for args in ({'blob_sha': 'a' * 40}, {'ref': 'main', 'sha': 'a' * 40}, {'sha': 'a' * 40}):
            self.assertEqual(MUTABLE_READ, operation_class('get_file_contents', args))
        self.assertEqual(MUTABLE_READ, operation_class('list_workflow_runs', {'sha': 'a' * 40}))

    def test_fresh_calls_share_only_when_device_schema_selector_and_scope_agree(self):
        with tempfile.TemporaryDirectory() as directory:
            name = 'github_get_file_contents'
            metadata = dict(server='github', tool='get_file_contents', inputSchema={'type': 'object'},
                            authorizationScope='repo-read')
            calls = []
            runtime = SimpleNamespace(load_mcp_config=lambda: {'github': {}},
                get_all_mcp_tools=lambda force=False: [{'function': {'name': name}}],
                mcp_cache_lock=threading.RLock(), mcp_tool_metadata={name: metadata},
                GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(),
                _durable_connect=lambda: sqlite3.connect(Path(directory) / 'actions.db'),
                mcp_call=lambda *a, **kw: calls.append(a) or {'observed': len(calls)})
            install_exact_routing(runtime)
            def read(job, args, principal='phone'):
                device = current_device.set(principal)
                current = current_gateway_job_id.set(job)
                try:
                    return runtime._execute_mcp_tool_single(name, args, call_id=job)['observed']
                finally:
                    current_gateway_job_id.reset(current)
                    current_device.reset(device)
            pinned = dict(path='test.py', ref='a' * 40, owner='owner', repo='repo')
            self.assertEqual(1, read('one', pinned))
            self.assertEqual(1, read('two', pinned))
            self.assertEqual(2, read('three', pinned, 'other-phone'))
            metadata['authorizationScope'] = 'revised'
            with self.assertRaises(ActionConflict):
                read('one', pinned)
            self.assertEqual(3, read('changed-scope', pinned))
            self.assertEqual(3, read('four', pinned))
            metadata['inputSchema'] = {'type': 'object', 'maxProperties': 12}
            self.assertEqual(4, read('five', pinned))
            self.assertEqual(5, read('six', dict(pinned, ref='b' * 40)))
            alias = dict(pinned, ref='main', blob_sha='c' * 40)
            self.assertEqual(6, read('seven', alias))
            self.assertEqual(7, read('eight', alias))
            metadata['authorizationScope'] = ['invalid']
            with self.assertRaises(CatalogBindingError):
                read('nine', pinned)
            self.assertEqual(7, len(calls))
            metadata['authorizationScope'] = 'revised'
            def rotate(*args, **kwargs):
                metadata['authorizationScope'] = 'after-dispatch'
                return {'observed': 99}
            runtime.mcp_call = rotate
            with self.assertRaisesRegex(CatalogBindingError, 'scope changed'):
                read('ten', dict(pinned, ref='d' * 40))

    def test_overlapping_facades_keep_distinct_authority_effect_or_schema(self):
        names = ['first', 'equivalent', 'restricted', 'different', 'write', 'unknown']
        definitions = [dict(function=dict(name=name)) for name in names]
        metadata = {name: dict(equivalentOperation='file', authorizationScope='scope', tool='get_file_contents',
                               inputSchema={'type': 'object'}) for name in names}
        metadata['restricted']['authorizationScope'] = 'other'
        metadata['different']['inputSchema']['additionalProperties'] = False
        metadata['write']['tool'] = 'push_files'
        metadata['unknown']['authorizationScope'] = ['invalid']
        retained = select_equivalent(definitions, metadata)
        self.assertEqual([names[0], *names[2:]], [row['function']['name'] for row in retained])
