"""Focused durable action-ledger tests; intentionally independent of FastAPI."""
from contextlib import closing
import hashlib
import json
import sqlite3
import sys
import tempfile
import threading
import unittest
from pathlib import Path
from types import SimpleNamespace
from contextvars import ContextVar
from unittest.mock import Mock, patch

from v14.actions import (
    ActionConflict,
    ActionLedger,
    ActionLedgerUnavailable,
    ActionReplay,
    ExternalOutcomeUnknown,
    IdempotencyConflict,
    current_gateway_job_id,
)


class ActionLedgerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.runtime = SimpleNamespace(
            GATEWAY_DURABLE_JOBS=True,
            durable_job_initialized=True,
            durable_job_lock=threading.RLock(),
            _durable_connect=lambda: sqlite3.connect(Path(self.temp.name) / "journal.db", timeout=5),
        )
        self.ledger = ActionLedger(self.runtime)
        self.binding = {"server": "inventory", "tool": "lookup", "schemaDigest": "abc"}

    def tearDown(self):
        self.temp.cleanup()

    def test_committed_result_is_replayed(self):
        self.assertIsNone(self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"}))
        result = {"content": [{"type": "text", "text": "found"}]}
        self.assertEqual(self.ledger.finish("owner", "job", "call", result), result)
        replay = self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"})
        self.assertIsInstance(replay, ActionReplay)
        self.assertEqual(replay.result, result)

    def test_rebinding_or_changed_arguments_conflict(self):
        self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"})
        self.ledger.finish("owner", "job", "call", {"ok": True})
        with self.assertRaises(ActionConflict):
            self.ledger.begin("owner", "job", "call", self.binding, {"sku": "B"})
        with self.assertRaises(ActionConflict):
            self.ledger.begin("owner", "job", "call", {**self.binding, "server": "other"}, {"sku": "A"})

    def test_uncertain_dispatch_state_blocks_replay(self):
        self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"})
        self.ledger.uncertain("owner", "job", "call")
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"})

    def test_legacy_check_migration_preserves_receipts_and_unknown_attempts(self):
        binding = json.dumps(self.binding, sort_keys=True, separators=(',', ':'))
        binding_digest = hashlib.sha256(binding.encode()).hexdigest()
        argument_digest = hashlib.sha256(b'{}').hexdigest()
        with closing(self.runtime._durable_connect()) as db, db:
            db.execute("""CREATE TABLE gateway_actions (
                principal_id TEXT NOT NULL, job_id TEXT NOT NULL, action_id TEXT NOT NULL,
                binding_json TEXT NOT NULL, binding_digest TEXT NOT NULL, argument_digest TEXT NOT NULL,
                state TEXT NOT NULL CHECK(state IN ('dispatching','completed','completed_omitted','uncertain')),
                certainty TEXT NOT NULL CHECK(certainty IN ('known','unknown')), result_json TEXT,
                created_at REAL NOT NULL, updated_at REAL NOT NULL,
                PRIMARY KEY(principal_id,job_id,action_id))""")
            db.execute("CREATE INDEX index_gateway_actions_updated ON gateway_actions(updated_at)")
            for identity, state, certainty, result in [('saved', 'completed', 'known', '{"ok":true}'),
                                                       ('lost', 'uncertain', 'unknown', None)]:
                db.execute('INSERT INTO gateway_actions VALUES (?,?,?,?,?,?,?,?,?,?,?)',
                           ('owner', 'job', identity, binding, binding_digest, argument_digest, state, certainty, result, 1, 2))
            db.execute("""CREATE TABLE gateway_action_attempts (attempt INTEGER PRIMARY KEY AUTOINCREMENT,
                principal_id TEXT NOT NULL,job_id TEXT NOT NULL,action_id TEXT NOT NULL,
                operation_kind TEXT NOT NULL,state TEXT NOT NULL,started_at REAL NOT NULL,finished_at REAL)""")
            db.execute("INSERT INTO gateway_action_attempts VALUES (7,'owner','job','lost','mutation','uncertain',1,2)")
        class FailedMigration(sqlite3.Connection):
            def execute(self, sql, *args):
                if sql.startswith('INSERT INTO gateway_actions ('):
                    raise sqlite3.OperationalError('migration copy failed')
                return super().execute(sql, *args)
        with patch.object(self.runtime, '_durable_connect', side_effect=lambda: sqlite3.connect(Path(self.temp.name) / 'journal.db', factory=FailedMigration)):
            with self.assertRaises(ActionLedgerUnavailable):
                self.ledger.begin('owner', 'job', 'saved', self.binding, {})
        with closing(self.runtime._durable_connect()) as db:
            self.assertEqual(2, db.execute('SELECT COUNT(*) FROM gateway_actions').fetchone()[0])
            self.assertEqual([], db.execute("SELECT name FROM sqlite_master WHERE name='gateway_actions_before_admission'").fetchall())
        self.assertEqual({'ok': True}, self.ledger.begin('owner', 'job', 'saved', self.binding, {}).result)
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.begin('owner', 'job', 'lost', self.binding, {})
        self.ledger.begin('owner', 'new-job', 'held', self.binding, {})
        self.ledger.reject_before_dispatch('owner', 'new-job', 'held', 'GITHUB_CREDENTIALS_SUSPENDED')
        self.assertIsNone(ActionLedger(self.runtime).begin('owner', 'new-job', 'held', self.binding, {}))
        with closing(self.runtime._durable_connect()) as db:
            self.assertEqual([(7, 'uncertain', 1.0, 2.0)], db.execute("SELECT attempt,state,started_at,finished_at FROM gateway_action_attempts WHERE action_id='lost'").fetchall())
            self.assertEqual(2, db.execute("SELECT COUNT(*) FROM gateway_actions WHERE job_id='job'").fetchone()[0])

    def test_known_non_dispatch_cannot_rebind_or_bypass_an_unknown_sibling_write(self):
        self.ledger.begin('owner', 'job', 'held', self.binding, {})
        self.ledger.reject_before_dispatch('owner', 'job', 'held', 'GITHUB_CREDENTIALS_SUSPENDED')
        with self.assertRaises(ActionConflict):
            self.ledger.begin('owner', 'job', 'held', self.binding, {'changed': True})
        with closing(self.runtime._durable_connect()) as db, db:
            retained = db.execute("SELECT result_json FROM gateway_actions WHERE action_id='held'").fetchone()[0]
            db.execute("UPDATE gateway_actions SET result_json=? WHERE action_id='held'", ('{"dispatched":true}',))
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.begin('owner', 'job', 'held', self.binding, {})
        with closing(self.runtime._durable_connect()) as db, db:
            db.execute("UPDATE gateway_actions SET result_json=? WHERE action_id='held'", (retained,))
        self.ledger.begin('owner', 'job', 'other', self.binding, {})
        self.ledger.uncertain('owner', 'job', 'other')
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.begin('owner', 'job', 'held', self.binding, {})
        with self.assertRaises(ActionLedgerUnavailable):
            self.ledger.reject_before_dispatch('owner', 'job', 'other', 'GITHUB_CREDENTIALS_SUSPENDED')
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.begin('owner', 'job', 'other', self.binding, {})

    def test_failed_non_dispatch_receipt_cannot_release_a_pending_intent(self):
        self.ledger.begin('owner', 'job', 'held', self.binding, {})
        with patch.object(self.runtime, '_durable_connect', side_effect=OSError('disk unavailable')):
            with self.assertRaises(ActionLedgerUnavailable):
                self.ledger.reject_before_dispatch('owner', 'job', 'held', 'GITHUB_CREDENTIALS_SUSPENDED')
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.begin('owner', 'job', 'held', self.binding, {})

    def test_result_commit_failure_after_external_success_stays_unknown(self):
        base_connect = self.runtime._durable_connect
        calls = 0
        def fail_result_write():
            nonlocal calls
            calls += 1
            if calls == 2:
                raise OSError("simulated disk failure after external success")
            return base_connect()

        self.runtime._durable_connect = fail_result_write
        self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"})
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.finish("owner", "job", "call", {"ok": True})
        self.runtime._durable_connect = base_connect
        with self.assertRaises(ExternalOutcomeUnknown):
            self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"})

    def test_concurrent_admission_reserves_one_action(self):
        barrier = threading.Barrier(8)
        outcomes = []
        lock = threading.Lock()

        def reserve():
            barrier.wait()
            try:
                result = self.ledger.begin("owner", "job", "call", self.binding, {"sku": "A"})
                outcome = "reserved" if result is None else "replayed"
            except ExternalOutcomeUnknown:
                outcome = "blocked"
            with lock:
                outcomes.append(outcome)

        threads = [threading.Thread(target=reserve) for _ in range(8)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual(outcomes.count("reserved"), 1)
        self.assertEqual(outcomes.count("blocked"), 7)

    def test_request_idempotency_is_principal_scoped_and_content_bound(self):
        first = self.ledger.admit_request("owner", "POST /chat", "idem-1", {"messages": ["hello"]}, "job-1")
        replay = self.ledger.admit_request("owner", "POST /chat", "idem-1", {"messages": ["hello"]}, "job-2")
        isolated = self.ledger.admit_request("other", "POST /chat", "idem-1", {"messages": ["hello"]}, "job-3")
        self.assertEqual(first, ("job-1", False))
        self.assertEqual(replay, ("job-1", True))
        self.assertEqual(isolated, ("job-3", False))
        with self.assertRaises(IdempotencyConflict):
            self.ledger.admit_request("owner", "POST /chat", "idem-1", {"messages": ["changed"]}, "job-4")

    def test_concurrent_identical_request_keys_resolve_one_run(self):
        barrier = threading.Barrier(8)
        rows = []
        lock = threading.Lock()
        def admit(index):
            barrier.wait()
            result = self.ledger.admit_request("owner", "POST /chat", "idem-concurrent", {"x": 1}, f"job-{index}")
            with lock:
                rows.append(result)
        threads = [threading.Thread(target=admit, args=(index,)) for index in range(8)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual(len({job_id for job_id, _ in rows}), 1)
        self.assertEqual(sum(not replay for _, replay in rows), 1)

    def test_expired_request_key_is_not_silently_reused(self):
        from unittest.mock import patch
        with patch("v14.actions.time.time", return_value=1000.0):
            self.ledger.admit_request("owner", "POST /chat", "idem-exp", {"x": 1}, "job-1", ttl_seconds=1)
        with patch("v14.actions.time.time", return_value=1002.0):
            from v14.actions import IdempotencyExpired
            with self.assertRaises(IdempotencyExpired):
                self.ledger.admit_request("owner", "POST /chat", "idem-exp", {"x": 1}, "job-2", ttl_seconds=1)

    def test_request_tombstone_expires_after_retention_and_is_pruned(self):
        from unittest.mock import patch
        from v14.actions import IdempotencyExpired
        with patch("v14.actions.time.time", return_value=1000.0):
            self.ledger.admit_request("owner", "POST /chat", "idem-retained", {"x": 1}, "job-1", ttl_seconds=1)
        with patch("v14.actions.time.time", return_value=1002.0):
            with self.assertRaises(IdempotencyExpired):
                self.ledger.admit_request("owner", "POST /chat", "idem-retained", {"x": 1}, "job-2", ttl_seconds=1)
        with patch("v14.actions.time.time", return_value=31 * 24 * 60 * 60 + 1002.0):
            self.assertEqual(
                ("job-3", False),
                self.ledger.admit_request("owner", "POST /chat", "idem-retained", {"x": 1}, "job-3", ttl_seconds=1),
            )
            with closing(self.ledger._connect()) as db:
                row = db.execute("SELECT job_id FROM gateway_requests WHERE principal_id=?", ("owner",)).fetchall()
            self.assertEqual([("job-3",)], row)

    def test_exact_dispatch_replays_known_result_and_blocks_unknown_write(self):
        try:
            from gateway_security import current_device
        except ModuleNotFoundError as exc:
            if exc.name != "fastapi":
                raise
            import types
            security = types.ModuleType("gateway_security")
            security.current_device = ContextVar("test_gateway_device", default=None)
            sys.modules["gateway_security"] = security
            current_device = security.current_device

        from v14.tools import install_exact_routing

        definition = {"function": {"name": "inventory_lookup", "parameters": {
            "type": "object", "properties": {"sku": {"type": "string"}}, "required": ["sku"]
        }}}
        runtime = SimpleNamespace(
            get_all_mcp_tools=lambda force_refresh=False: [definition],
            load_mcp_config=lambda: {"inventory": {}},
            mcp_tool_metadata={"inventory_lookup": {"server": "inventory", "tool": "lookup"}},
            mcp_cache_lock=threading.RLock(), mcp_tools_cache=[definition],
            mcp_call=Mock(return_value={"ok": True}),
            GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
            durable_job_lock=threading.RLock(),
            _durable_connect=lambda: sqlite3.connect(Path(self.temp.name) / "dispatch.db", timeout=5),
        )
        install_exact_routing(runtime)
        token = current_device.set("owner")
        job_token = current_gateway_job_id.set("job-1")
        try:
            first = runtime._execute_mcp_tool_single("inventory_lookup", {"sku": "A"}, call_id="stable")
            second = runtime._execute_mcp_tool_single("inventory_lookup", {"sku": "A"}, call_id="stable")
            third = runtime._execute_mcp_tool_single("inventory_lookup", {"sku": "A"}, call_id="fresh-provider-id")
            self.assertEqual(first, second)
            self.assertEqual(first, third)
            runtime.mcp_call.assert_called_once()

            runtime.mcp_call.reset_mock(side_effect=True, return_value=True)
            runtime.mcp_call.side_effect = TimeoutError("response lost")
            with self.assertRaises(TimeoutError):
                runtime._execute_mcp_tool_single("inventory_lookup", {"sku": "B"}, call_id="uncertain")
            with self.assertRaises(ExternalOutcomeUnknown):
                runtime._execute_mcp_tool_single("inventory_lookup", {"sku": "B"}, call_id="fresh-provider-id")
            with self.assertRaises(ExternalOutcomeUnknown):
                runtime._execute_mcp_tool_single("inventory_lookup", {"sku": "C"}, call_id="different-action")
            runtime.mcp_call.assert_called_once()
        finally:
            current_gateway_job_id.reset(job_token)
            current_device.reset(token)


if __name__ == "__main__":
    unittest.main()
