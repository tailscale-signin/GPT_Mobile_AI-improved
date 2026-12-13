import sqlite3
import sys
import tempfile
import threading
from pathlib import Path
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.profile_checks import ProfileCheckRequestObserver, ProfileChecks
from v14.engineering_crypto import EngineeringCipher
from v14.execution_binding import fingerprint


class ProfileCheckTests(TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.db = sqlite3.connect(Path(root.name) / 'journal.db')
        self.addCleanup(self.db.close)
        self.enabled = True
        store = SimpleNamespace(tx=lambda op: op(self.db), admission_settings=lambda db, owner: {'enabled':self.enabled})
        self.backend = SimpleNamespace(api=Mock(return_value={'object':{'sha':'b'*40}}), stopping=threading.Event(), token=Mock(return_value='read-only'))
        self.api = ProfileChecks(SimpleNamespace(store=store, bindings=SimpleNamespace(boot_id='boot'), backend=self.backend))
        self.args = dict(repository='owner/repo',branch='main',head_sha='b'*40,profile_binding='c'*64)
        self.policy = {'remote_profile_checks':True}
        mock = patch('v14.profile_checks.load_policy', return_value=(self.policy, None, 'sha256:'+'a'*64, [['python','-V']], []))
        mock.start()
        self.addCleanup(mock.stop)

    def test_capability_requires_host_approval_owner_and_current_branch(self):
        self.assertEqual('gateway', self.api.execute('owner', dict(self.args,action='catalog'))['executor'])
        self.enabled = False
        with self.assertRaises(PermissionError):
            self.api.execute('owner', dict(self.args,action='catalog'))
        self.enabled = True
        self.policy['remote_profile_checks'] = False
        with self.assertRaises(PermissionError):
            self.api.execute('owner', dict(self.args,action='catalog'))
        self.policy['remote_profile_checks'] = True
        with self.assertRaisesRegex(ValueError,'advanced'):
            self.api.execute('owner',dict(self.args,action='catalog',head_sha='a'*40))

    def test_idempotent_dispatch_encrypted_output_and_recovery_fences(self):
        args = dict(self.args, action='run', request_id='case1', check_index=0)
        with patch('v14.profile_checks.threading.Thread') as thread:
            first = self.api.execute('user', args)
            self.assertEqual(first, self.api.execute('user',args))
            self.assertEqual(1, thread.call_count)
            with self.assertRaises(ValueError):
                self.api.execute('user', dict(args,changes=[dict(path='new',expected_blob_sha=None,content='change')]))
            with self.assertRaises(ValueError):
                self.api.execute('user', dict(self.args,action='status',request_id='case1',profile_binding='f'*64))
            with self.assertRaises(ValueError):
                self.api.execute('other', dict(self.args,action='status',request_id='case1'))
            self.backend.api.return_value={'tree':{'sha':'tree'}}
            with patch('v14.profile_checks.prepare_source'), patch('v14.profile_checks.validate',return_value={
                    'status':'PASSED','commands':[dict(exit_code=0, output_sha256='d'*64,output_tail='private-output',
                        report_snapshots={'result.xml': {'sha256': 'e'*64, 'cases': {'AppTest.repair': 'PASSED', 'AppTest.unsupported': 'UNAVAILABLE'}}})]}):
                self.api.run(*thread.call_args.kwargs['args'])
            self.backend.api.return_value={'object':{'sha':'b'*40}}
            result=self.api.execute('user',dict(self.args,action='status',request_id='case1'))
            self.assertEqual('private-output', result['output'])
            self.assertEqual('PASSED', result['state'])
            self.assertEqual([dict(name='AppTest.repair', status='PASSED', report_sha256='e'*64)], result['case_results'])
            self.assertEqual(0, result['changed_path_count'])
            self.assertNotIn('private-output',self.db.execute('SELECT receipt FROM engineering_profile_checks').fetchone()[0])

    def test_invalid_or_foreign_workspace_requests_do_not_dispatch_branch_reads(self):
        run = dict(self.args, action='run', request_id='preflight-case', check_index=0)
        status = dict(self.args, action='status', request_id='preflight-case')
        with patch('v14.profile_checks.threading.Thread') as thread:
            with self.assertRaises(ValueError):
                self.api.execute('user', dict(run, check_index=-1))
            with self.assertRaises(ValueError):
                self.api.execute('user', status)
            self.backend.api.assert_not_called()
            self.api.execute('user', run)
            self.backend.api.reset_mock()
            for owner, args in (
                ('other', status),
                ('user', dict(status, profile_binding='f'*64)),
                ('user', dict(run, changes=[dict(path='new', expected_blob_sha=None, content='change')])),
            ):
                with self.subTest(owner=owner, action=args['action']), self.assertRaises(ValueError):
                    self.api.execute(owner, args)
            self.backend.api.assert_not_called()
            self.assertEqual('RUNNING', self.api.execute('user', status)['state'])
            self.backend.api.assert_called_once()
            thread.assert_called_once()

    def test_non_string_revision_digests_are_rejected_before_physical_reads(self):
        run = dict(self.args, action='run', request_id='typed-digests', check_index=0)
        for args in (
            dict(self.args, action='catalog', head_sha=int('1' * 40)),
            dict(self.args, action='catalog', profile_binding=int('2' * 64)),
            dict(run, head_sha=int('1' * 40)),
            dict(run, profile_binding=int('2' * 64)),
            dict(run, changes=[dict(path='existing', expected_blob_sha=int('3' * 40),
                                    content='change')]),
        ):
            with self.subTest(action=args['action']), self.assertRaises(ValueError):
                self.api.execute('user', args)
        self.backend.api.assert_not_called()
        # Numeric-looking strings are still valid digest identities.
        self.backend.api.return_value = {'object': {'sha': '1' * 40}}
        catalog = self.api.execute('user', dict(self.args, action='catalog',
                                                head_sha='1' * 40, profile_binding='2' * 64))
        self.assertEqual('1' * 40, catalog['head_sha'])
        self.assertEqual('2' * 64, catalog['profile_binding'])
        self.backend.api.assert_called_once()

    def test_preflight_does_not_replace_transactional_identity_recheck(self):
        run = dict(self.args, action='run', request_id='preflight-race', check_index=0)
        with patch('v14.profile_checks.threading.Thread') as thread:
            self.api.execute('user', run)

            def changed_during_read(*args, **kwargs):
                self.db.execute("UPDATE engineering_profile_checks SET fingerprint=? WHERE request_id=?",
                                ('different', 'preflight-race'))
                return {'object': {'sha': 'b'*40}}

            self.backend.api.side_effect = changed_during_read
            with self.assertRaisesRegex(ValueError, 'identity changed'):
                self.api.execute('user', run)
            thread.assert_called_once()

    def test_owned_requests_retain_encrypted_physical_timing_without_a_fake_job(self):
        sequence = iter(range(1, 10))
        def api(path, **options):
            observer = options.get('physical_observer')
            if observer is not None:
                number = next(sequence)
                request_id = f"ghr_{number:032x}"
                observer.started(request_id, method='GET', path=path, preparation_ms=number,
                                 queue_wait_ms=number + 1, dispatch_preparation_ms=number + 2)
                observer.finished(request_id, status=200, success=True,
                                  response_headers_ms=number + 3, transport_and_decode_ms=number + 4)
            if '/git/commits/' in path:
                return {'tree': {'sha': 'd' * 40}}
            return {'object': {'sha': 'b' * 40}}
        self.backend.api.side_effect = api
        args = dict(self.args, action='run', request_id='owned-case', check_index=0)
        with patch('v14.profile_checks.threading.Thread') as thread:
            started = self.api.execute('user', args)
            self.assertEqual(1, len(started['physical_requests']))
            with patch('v14.profile_checks.prepare_source'), patch(
                    'v14.profile_checks.validate', return_value={'status':'PASSED','commands':[]}):
                self.api.run(*thread.call_args.kwargs['args'])
        result = self.api.execute('user', dict(self.args, action='status', request_id='owned-case'))
        requests = result['physical_requests']
        self.assertEqual(3, len(requests))
        self.assertEqual(3, len({row['physical_request_id'] for row in requests}))
        for row in requests:
            self.assertEqual(('PROFILE_CHECK', 'user', 'owned-case', True, 200, True),
                             tuple(row[key] for key in ('owner_kind','owner','request_id','finished','status','success')))
            self.assertNotIn('job_id', row)
            for key in ('preparation_ms','queue_wait_ms','dispatch_preparation_ms',
                        'response_headers_ms','transport_and_decode_ms'):
                self.assertGreaterEqual(row[key], 0)
        encrypted = self.db.execute('SELECT receipt FROM engineering_profile_checks').fetchone()[0]
        self.assertNotIn('owned-case', encrypted)
        self.assertNotIn('/repos/owner/repo', encrypted)

    def test_physical_read_receipts_do_not_revive_an_interrupted_check(self):
        sequence = iter(range(1, 4))
        def api(path, *, read_only, physical_observer):
            self.assertTrue(read_only)
            request_id = f"ghr_{next(sequence):032x}"
            physical_observer.started(request_id, method='GET', path=path,
                                      preparation_ms=1, queue_wait_ms=2,
                                      dispatch_preparation_ms=3)
            physical_observer.finished(request_id, status=200, success=True,
                                       response_headers_ms=4, transport_and_decode_ms=5)
            return {'object': {'sha': 'b' * 40}}
        self.backend.api.side_effect = api
        args = dict(self.args, action='run', request_id='interrupted-case', check_index=0)
        with patch('v14.profile_checks.threading.Thread') as thread:
            started = self.api.execute('user', args)
            self.assertEqual('RUNNING', started['state'])
            self.assertEqual(1, len(started['physical_requests']))
            self.api.boot = 'after-restart'
            status = self.api.execute('user', dict(self.args, action='status', request_id='interrupted-case'))
            self.assertEqual('INTERRUPTED', status['state'])
            self.assertEqual(2, len(status['physical_requests']))
            repeated = self.api.execute('user', args)
            self.assertEqual('INTERRUPTED', repeated['state'])
            self.assertEqual(3, len(repeated['physical_requests']))
            self.assertEqual(1, thread.call_count)
            self.assertEqual('INTERRUPTED', self.db.execute(
                'SELECT state FROM engineering_profile_checks WHERE request_id=?',
                ('interrupted-case',)).fetchone()[0])
            self.assertEqual('GatewayRestart', repeated['error_type'])
            # Even a delayed worker with the original boot must not revive
            # the durably interrupted admission or make another source read.
            self.api.boot = 'boot'
            reads = self.backend.api.call_count
            self.api.run(*thread.call_args.kwargs['args'])
            self.assertEqual(reads, self.backend.api.call_count)
        self.assertTrue(all(row['finished'] and row['owner'] == 'user'
                            for row in repeated['physical_requests']))

    def test_physical_receipt_rejects_duplicate_or_missing_admission(self):
        args = dict(self.args, action='run', request_id='receipt-fences', check_index=0)
        with patch('v14.profile_checks.threading.Thread'):
            self.api.execute('user', args)
        key = fingerprint(['user', 'receipt-fences'])
        observer = ProfileCheckRequestObserver(self.api, 'user', 'receipt-fences', key)
        observer.bind()

        def start(target, request_id):
            target.started(request_id, method='GET', path='/repos/owner/repo',
                           preparation_ms=1, queue_wait_ms=2, dispatch_preparation_ms=3)

        def finish(target, request_id):
            target.finished(request_id, status=200, success=True,
                            response_headers_ms=4, transport_and_decode_ms=5)

        start(observer, 'ghr_one')
        with self.assertRaises(ValueError):
            start(observer, 'ghr_one')
        finish(observer, 'ghr_one')
        with self.assertRaises(ValueError):
            finish(observer, 'ghr_one')
        other = ProfileCheckRequestObserver(self.api, 'user', 'receipt-fences', key)
        other.bind()
        with self.assertRaises(ValueError):
            start(other, 'ghr_one')
        start(observer, 'ghr_two')
        row = self.db.execute('SELECT receipt FROM engineering_profile_checks').fetchone()
        import json
        receipt = json.loads(EngineeringCipher.decrypt(self.db, key, row[0]))
        self.assertTrue(receipt['physical_requests'][0]['finished'])
        self.assertFalse(receipt['physical_requests'][1]['finished'])
        receipt['physical_requests'].pop()
        self.db.execute('UPDATE engineering_profile_checks SET receipt=?',
                        (EngineeringCipher.encrypt(self.db, key, json.dumps(receipt)),))
        with self.assertRaises(ValueError):
            finish(observer, 'ghr_two')
        self.db.execute('DELETE FROM engineering_profile_checks')
        with self.assertRaises(ValueError):
            start(observer, 'ghr_three')

    def test_prebind_receipt_batch_is_atomic_and_bounded(self):
        import json

        args = dict(self.args, action='run', request_id='receipt-batch', check_index=0)
        with patch('v14.profile_checks.threading.Thread'):
            self.api.execute('user', args)
        key = fingerprint(['user', 'receipt-batch'])

        def observer():
            return ProfileCheckRequestObserver(self.api, 'user', 'receipt-batch', key)

        def start(target, request_id):
            target.started(request_id, method='GET', path='/repos/owner/repo',
                           preparation_ms=1, queue_wait_ms=2, dispatch_preparation_ms=3)

        def finish(target, request_id):
            target.finished(request_id, status=200, success=True,
                            response_headers_ms=4, transport_and_decode_ms=5)

        def retained():
            row = self.db.execute('SELECT receipt FROM engineering_profile_checks').fetchone()
            return json.loads(EngineeringCipher.decrypt(self.db, key, row[0]))['physical_requests']

        with patch.object(ProfileCheckRequestObserver, 'LIMIT', 2):
            existing = observer()
            existing.bind()
            start(existing, 'existing')
            finish(existing, 'existing')
            original = retained()
            for second in ('existing', 'overflow'):
                pending = observer()
                start(pending, 'new')
                start(pending, second)
                with self.assertRaises(ValueError):
                    pending.bind()
                self.assertFalse(pending.bound)
                self.assertEqual(original, retained())
            pending = observer()
            start(pending, 'one')
            start(pending, 'two')
            with self.assertRaisesRegex(ValueError, 'capacity'):
                start(pending, 'three')
            self.assertEqual(2, len(pending.pending))
            valid = observer()
            start(valid, 'valid')
            finish(valid, 'valid')
            valid.bind()
            valid.bind()
            self.assertEqual(['existing', 'valid'], [row['physical_request_id'] for row in retained()])
            self.assertTrue(all(row['finished'] for row in retained()))

    def test_failed_initial_receipt_binding_rolls_back_admission(self):
        def transactional(op):
            with self.db:
                return op(self.db)

        self.api.store.tx = transactional
        counter = iter(range(1, 3))

        def api(path, *, read_only, physical_observer):
            request_id = f"ghr_{next(counter):032x}"
            physical_observer.started(request_id, method='GET', path=path,
                                      preparation_ms=1, queue_wait_ms=2,
                                      dispatch_preparation_ms=3)
            physical_observer.finished(request_id, status=200, success=True,
                                       response_headers_ms=4, transport_and_decode_ms=5)
            return {'object': {'sha': 'b' * 40}}

        self.backend.api.side_effect = api
        args = dict(self.args, action='run', request_id='atomic-admission', check_index=0)
        with patch('v14.profile_checks.threading.Thread') as thread:
            with patch.object(ProfileCheckRequestObserver, '_store_many',
                              side_effect=ValueError('receipt persistence failed')):
                with self.assertRaisesRegex(ValueError, 'receipt persistence failed'):
                    self.api.execute('user', args)
            self.assertIsNone(self.db.execute(
                'SELECT request_id FROM engineering_profile_checks WHERE request_id=?',
                ('atomic-admission',)).fetchone())
            thread.assert_not_called()
            result = self.api.execute('user', args)
            self.assertEqual('RUNNING', result['state'])
            self.assertEqual(1, len(result['physical_requests']))
            thread.assert_called_once()

    def test_worker_launch_failure_is_durable_and_preserves_receipts(self):
        sequence = iter(range(1, 10))

        def api(path, *, read_only, physical_observer):
            request_id = f"ghr_{next(sequence):032x}"
            physical_observer.started(request_id, method='GET', path=path,
                                      preparation_ms=1, queue_wait_ms=2,
                                      dispatch_preparation_ms=3)
            physical_observer.finished(request_id, status=200, success=True,
                                       response_headers_ms=4, transport_and_decode_ms=5)
            return {'object': {'sha': 'b' * 40}}

        self.backend.api.side_effect = api
        args = dict(self.args, action='run', request_id='dispatch-failure', check_index=0)
        status_args = dict(self.args, action='status', request_id='dispatch-failure')
        with patch('v14.profile_checks.threading.Thread') as thread:
            def fail_launch():
                # A status read may persist a new physical receipt between
                # admission and the unsuccessful thread launch.
                self.assertEqual('RUNNING', self.api.execute('user', status_args)['state'])
                raise RuntimeError('private host error')

            thread.return_value.start.side_effect = fail_launch
            result = self.api.execute('user', args)
            self.assertEqual('INTERRUPTED', result['state'])
            self.assertEqual('RuntimeError', result['error_type'])
            self.assertTrue(result['dispatch_failed'])
            self.assertEqual(2, len(result['physical_requests']))
            self.assertNotIn('private host error', str(result))
            self.assertEqual('INTERRUPTED', self.db.execute(
                'SELECT state FROM engineering_profile_checks WHERE request_id=?',
                ('dispatch-failure',)).fetchone()[0])
            repeated = self.api.execute('user', args)
            self.assertEqual('INTERRUPTED', repeated['state'])
            self.assertEqual(3, len(repeated['physical_requests']))
            thread.assert_called_once()

    def test_worker_oserror_does_not_leave_running_admission(self):
        args = dict(self.args, action='run', request_id='dispatch-oserror', check_index=0)
        with patch('v14.profile_checks.threading.Thread') as thread:
            thread.return_value.start.side_effect = OSError('unavailable')
            result = self.api.execute('user', args)
            self.assertEqual('INTERRUPTED', result['state'])
            self.assertEqual('OSError', result['error_type'])
            self.assertTrue(result['dispatch_failed'])
            self.assertEqual('INTERRUPTED', self.api.execute('user', args)['state'])
            thread.assert_called_once()

    def test_running_worker_cannot_overwrite_durable_restart_interruption(self):
        self.db.row_factory = sqlite3.Row
        args = dict(self.args, action='run', request_id='late-worker', check_index=0)
        status = dict(self.args, action='status', request_id='late-worker')
        with patch('v14.profile_checks.threading.Thread') as thread:
            self.api.execute('user', args)
            self.backend.api.return_value = {'tree': {'sha': 'tree'}}

            def finish_after_restart(*unused, **kwargs):
                self.api.boot = 'after-restart'
                self.backend.api.return_value = {'object': {'sha': 'b' * 40}}
                try:
                    self.assertEqual('INTERRUPTED', self.api.execute('user', status)['state'])
                finally:
                    self.api.boot = 'boot'
                return {'status': 'PASSED', 'commands': []}

            with patch('v14.profile_checks.prepare_source'), patch(
                    'v14.profile_checks.validate', side_effect=finish_after_restart) as validate:
                self.api.run(*thread.call_args.kwargs['args'])
                validate.assert_called_once()
            result = self.api.execute('user', status)
            self.assertEqual('INTERRUPTED', result['state'])
            self.assertEqual('GatewayRestart', result['error_type'])
            self.assertNotIn('patch_identity', result)
            self.assertEqual('INTERRUPTED', self.db.execute(
                'SELECT state FROM engineering_profile_checks WHERE request_id=?',
                ('late-worker',)).fetchone()[0])
            thread.assert_called_once()
