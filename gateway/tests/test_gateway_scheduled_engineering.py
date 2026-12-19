"""Actual schedule/transport/SQLite owners; GitHub HTTP and container I/O are fixtures."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager, closing
import asyncio
import copy
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
from threading import Event
import time
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

from cryptography.exceptions import InvalidTag
import requests

from desktop.workspace_actions import schedules
from v14.engineering_crypto import EngineeringCipher
from v14 import engineering_validation
from v14.operator_schedule import OperatorSchedule, schedule_lifespan
from v14.scheduled_engineering import history, preview_history, run_scheduled
from v14.scheduled_engineering_reads import HEALTH_KIND, ISSUE_KIND, PR_KIND, SECURITY_KIND, SUITE_KIND, ScheduleReader, triage
from v14.workspace_resources import GIB, ResourcePool


class Response:
    def __init__(self, value, url, status=200, headers=None):
        self.value, self.url, self.status_code = value, url, status
        self.headers = headers or {}

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def iter_content(self, chunk_size=65536):
        yield json.dumps(self.value).encode()

    def raise_for_status(self):
        if self.status_code >= 400:
            raise requests.HTTPError('Fixture HTTP ' + str(self.status_code), response=self)


class ScheduledEngineeringTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / 'data').mkdir()
        with closing(sqlite3.connect(self.root / 'data' / 'jobs.sqlite3')) as db, db:
            db.execute('CREATE TABLE gateway_installation(key TEXT PRIMARY KEY,value TEXT NOT NULL)')
            db.execute("INSERT INTO gateway_installation VALUES('gateway_id','schedule-installation-one')")
        self.now = 100
        self.connection, self.credential, self.actor = 'Selected connection', 'fixture-token-one', 7
        self.repository = 'example/private-repository'
        self.repository_id, self.allowed = 11, True
        self.head, self.base = 'a' * 40, 'b' * 40
        self.calls = []
        self.overrides = {}
        self.issue_rows = []
        self.check_rows = []
        self.status_rows = []
        self.security = {}
        self.pull_rows = []
        def connection(*_):
            if self.credential is None:
                raise PermissionError('Credential use suspended')
            return self.connection, self.credential
        for name in ['v14.scheduled_engineering_reads.configured_connection', 'v14.scheduled_engineering.configured_connection']:
            self.enterContext(patch(name, side_effect=connection))
        self.enterContext(patch('desktop.configuration.load', return_value={'mcp_config': ''}))
        self.enterContext(patch('v14.engineering_backend.requests.request', side_effect=self.request))
        self.enterContext(patch('v14.engineering_backend.requests.get', side_effect=lambda url, **kw: self.request('GET', url, **kw)))
        self.enterContext(patch.dict(os.environ, {'GATEWAY_DESKTOP_MANAGED': '0'}, clear=False))

    def store(self):
        return OperatorSchedule(self.root / 'data', now=lambda: self.now)

    def request(self, method, url, **kwargs):
        self.assertEqual('GET', method)
        self.assertEqual('api.github.com', urlsplit(url).netloc)
        self.assertFalse(kwargs['allow_redirects'])
        self.assertEqual('Bearer ' + self.credential, kwargs['headers']['Authorization'])
        parsed = urlsplit(url)
        self.calls.append((method, parsed.path, parsed.query))
        if parsed.path in self.overrides:
            result = self.overrides[parsed.path](parsed, kwargs)
            return result if isinstance(result, Response) else Response(result, url)
        if parsed.path == '/user':
            value = {'id': self.actor, 'login': 'account-name'}
        elif parsed.path == '/repos/' + self.repository:
            value = {'id': self.repository_id, 'full_name': self.repository, 'permissions': {'pull': self.allowed},
                     'default_branch': 'main', 'private': True, 'archived': False, 'disabled': False}
        elif parsed.path.endswith('/git/ref/heads/main'):
            value = {'ref': 'refs/heads/main', 'object': {'sha': self.head}}
        elif parsed.path.endswith('/pulls/8'):
            value = self.pull_value()
        elif parsed.path.endswith('/check-runs'):
            value = {'total_count': len(self.check_rows), 'check_runs': self.check_rows}
        elif parsed.path.endswith('/status'):
            value = {'total_count': len(self.status_rows), 'statuses': self.status_rows}
        elif parsed.path.endswith('/issues'):
            value = self.issue_rows
        elif parsed.path.endswith('/pulls'):
            value = self.pull_rows
        elif '/commits/' in parsed.path:
            value = {'sha': parsed.path.rsplit('/', 1)[-1]}
        elif parsed.path.rsplit('/repos/' + self.repository, 1)[-1] in self.security:
            value = self.security[parsed.path.rsplit('/repos/' + self.repository, 1)[-1]]
        else:
            self.fail('Unexpected scheduled HTTP path: ' + parsed.path)
        return Response(value, url)

    def pull_value(self, number=8, author='account-name'):
        return {'id': 800 + number, 'number': number, 'state': 'open', 'draft': True, 'title': 'Original PR',
                'head': {'sha': self.head}, 'base': {'sha': self.base, 'repo': {'full_name': self.repository}},
                'user': {'login': author}, 'updated_at': '2026-12-12T00:00:00Z'}

    def issue(self, number, labels=(), assigned=False, **extra):
        return {'id': number + 1000, 'number': number, 'state': 'open', 'title': 'Issue ' + str(number),
                'created_at': '2026-01-01T00:00:00Z', 'updated_at': '2026-12-12T00:00:00Z',
                'labels': [{'name': label} for label in labels], 'assignees': [{'login': 'assigned'}] if assigned else [],
                'milestone': None, 'comments': 0, **extra}

    def add(self, kind=PR_KIND, period=1, **values):
        selected = {'repository': self.repository}
        if kind == PR_KIND:
            selected['pull_number'] = 8
        selected.update(values)
        return self.store().add('Original schedule', kind, 1, period, target=selected)

    def run_due(self, lane='read'):
        self.now = max(self.now, 160)
        run_scheduled(self.store(), Event(), lane)

    def latest(self, key):
        return history(self.store(), key)[0]

    def raw_latest(self, key):
        with closing(self.store().connect()) as db:
            binding = db.execute('SELECT owner_hash FROM engineering_schedule_bindings WHERE id=?', (key,)).fetchone()[0]
            row = db.execute('SELECT due,receipt FROM engineering_schedule_receipts WHERE id=? ORDER BY due DESC LIMIT 1', (key,)).fetchone()
            aad = 'operator-engineering-schedule:' + key + ':' + binding + ':occurrence:' + str(row['due'])
            return json.loads(EngineeringCipher.decrypt(db, aad, row['receipt']))

    def test_operator_dispatch_binds_verified_account_repository_and_encrypted_history(self):
        key = schedules(self.root, 'schedule-add', {'title': 'Original schedule', 'kind': PR_KIND, 'delay': 1, 'hours': 1,
                        'target': {'repository': self.repository, 'pull_number': 8}})['id']
        # Operator dispatch uses the real wall clock; make this persisted slot due.
        with closing(self.store().connect()) as db, db:
            db.execute('UPDATE schedule SET due=160 WHERE id=?', (key,))
        self.run_due()
        receipt = schedules(self.root, 'schedule-evidence', {'id': key, 'due': 160})['receipt']
        self.assertEqual('OBSERVED', receipt['state'])
        self.assertEqual((7, 11, self.repository), tuple(receipt['binding'][key] for key in ('actor_id', 'repository_id', 'repository')))
        self.assertFalse(receipt['github_mutations'])
        self.assertEqual(0, receipt['model_requests'])
        self.assertTrue(receipt['physical_requests'])
        for row in receipt['physical_requests']:
            self.assertEqual('GET', row['method'])
            self.assertTrue(row['finished'])
        # Admission and evidence-export authorization both retain physical-read
        # timing under the existing desktop installation owner.
        with closing(sqlite3.connect(self.root / 'data' / 'jobs.sqlite3')) as db, db:
            requests = db.execute('SELECT installation_id,request_id,receipt FROM desktop_github_request_receipts ORDER BY rowid').fetchall()
            self.assertEqual(2, len(requests))
            for installation_id, request_id, envelope in requests:
                retained = json.loads(EngineeringCipher.decrypt(db, 'desktop-github-check:' + installation_id + ':' + request_id, envelope))
                self.assertEqual('SUCCEEDED', retained['state'])
                self.assertTrue(retained['physical_requests'])
                self.assertTrue(all(row['finished'] and row['method'] == 'GET' for row in retained['physical_requests']))
        for path in (self.store().path, self.root / 'data' / 'jobs.sqlite3'):
            stored = path.read_bytes()
            self.assertNotIn(self.repository.encode(), stored)
            self.assertNotIn(self.credential.encode(), stored)
        self.assertEqual(['OBSERVED', 'RUNNING'], [row['status'] for row in self.store().history(key)])

    def test_pr_head_change_is_detected_after_reopen_without_replaying_the_due_slot(self):
        key = self.add()
        self.run_due()
        count = len(self.calls)
        run_scheduled(self.store(), Event())
        self.assertEqual(count, len(self.calls))
        self.head = 'c' * 40
        self.now += 3600
        self.run_due()
        receipt = self.latest(key)
        self.assertTrue(receipt['changes']['head_changed'])
        self.assertEqual('a' * 40, receipt['changes']['previous_head_sha'])
        self.assertEqual('c' * 40, receipt['result']['source_sha'])
        self.assertEqual(2, len(self.store().occurrences(key)))
        self.assertEqual(1, len(self.store().notices(key)))

    def test_rotation_for_original_account_is_allowed_only_between_occurrences(self):
        key = self.add()
        self.run_due()
        self.credential = 'fixture-token-rotated'
        self.now += 3600
        self.run_due()
        self.assertEqual('OBSERVED', self.latest(key)['state'])
        self.assertNotIn('fixture-token', json.dumps(self.latest(key)))

    def test_account_connection_repository_identity_and_read_revocation_block_fresh_work(self):
        for changed, value in [('actor', 9), ('connection', 'Different connection'), ('repository_id', 12), ('allowed', False), ('credential', None)]:
            with self.subTest(changed=changed):
                original = getattr(self, changed)
                key = self.add(period=0)
                setattr(self, changed, value)
                self.calls.clear()
                self.now += 60
                self.run_due()
                result = self.raw_latest(key)
                self.assertEqual('BLOCKED', result['state'])
                self.assertNotIn('result', result)
                self.assertFalse(any(path.endswith('/pulls/8') for _, path, _ in self.calls))
                with self.assertRaises((ValueError, PermissionError)):
                    self.latest(key)
                setattr(self, changed, original)

    def test_source_credential_change_during_read_fences_the_entire_result(self):
        key = self.add()
        def rotate(parsed, _):
            self.credential = 'replacement'
            return self.pull_value()
        self.overrides['/repos/' + self.repository + '/pulls/8'] = rotate
        self.run_due()
        receipt = self.raw_latest(key)
        self.assertIn(receipt['state'], {'BLOCKED', 'INTERRUPTED'})
        self.assertNotIn('result', receipt)

    def test_installation_change_and_lost_cipher_key_never_rebind_a_schedule(self):
        key = self.add(period=0)
        with closing(sqlite3.connect(self.root / 'data' / 'jobs.sqlite3')) as db, db:
            db.execute("UPDATE gateway_installation SET value='other-installation'")
        self.calls.clear()
        self.run_due()
        self.assertEqual('BLOCKED', self.store().occurrences(key)[0]['status'])
        self.assertEqual([], self.calls)
        with self.assertRaises(PermissionError):
            self.latest(key)
        with closing(sqlite3.connect(self.root / 'data' / 'jobs.sqlite3')) as db, db:
            db.execute("UPDATE gateway_installation SET value='schedule-installation-one'")
        key2 = self.add(period=0)
        with closing(self.store().connect()) as db:
            key_path = EngineeringCipher.key_path(db)
        key_path.unlink()
        self.now += 60
        self.calls.clear()
        self.run_due()
        self.assertEqual('BLOCKED', self.store().occurrences(key2)[0]['status'])
        self.assertEqual([], self.calls)
        self.assertFalse(key_path.exists())

    def test_cancel_after_start_retains_physical_lane_until_late_response_retires(self):
        key = self.add()
        entered, release = Event(), Event()
        def blocked(parsed, _):
            entered.set()
            self.assertTrue(release.wait(5))
            return self.pull_value()
        self.overrides['/repos/' + self.repository + '/pulls/8'] = blocked
        self.now = 160
        with ThreadPoolExecutor(2) as pool:
            first = pool.submit(run_scheduled, self.store(), Event())
            self.assertTrue(entered.wait(5))
            try:
                self.store().cancel(key, 0)
                self.assertEqual('Cancelling', self.store().rows()[0]['state'])
                with self.assertRaisesRegex(ValueError, 'current occurrence finishes'):
                    self.store().change(key, 1, enabled=True)
                self.now += 10000
                before = len(self.calls)
                pool.submit(run_scheduled, self.store(), Event()).result(2)
                self.assertEqual(before, len(self.calls))
            finally:
                release.set()
            first.result(5)
        receipt = self.raw_latest(key)
        self.assertEqual('CANCELLED', receipt['state'])
        self.assertNotIn('result', receipt)
        self.assertEqual(['CANCELLED', 'CANCEL_REQUESTED', 'RUNNING'], [row['status'] for row in self.store().history(key)])

    def test_disable_preserves_already_started_observation_and_stops_future_runs(self):
        key = self.add()
        def pause(parsed, _):
            self.store().change(key, 0, enabled=False)
            return self.pull_value()
        self.overrides['/repos/' + self.repository + '/pulls/8'] = pause
        self.run_due()
        self.assertEqual('OBSERVED', self.raw_latest(key)['state'])
        before = len(self.calls)
        self.now += 7200
        self.run_due()
        self.assertEqual(before, len(self.calls))

    def test_process_owner_loss_marks_uncertain_occurrence_without_redispatch(self):
        key = self.add(period=0)
        def crash(*_):
            raise SystemExit('fixture process owner loss')
        self.overrides['/repos/' + self.repository + '/pulls/8'] = crash
        with self.assertRaises(SystemExit):
            self.run_due()
        self.assertEqual('RUNNING', self.raw_latest(key)['state'])
        self.calls.clear()
        self.overrides.clear()
        self.run_due()
        self.assertEqual([], self.calls)
        self.assertEqual('INTERRUPTED', self.raw_latest(key)['state'])
        self.assertIsNone(self.store().rows()[0]['due'])

    def test_issue_triage_ranks_observed_metadata_and_never_closes_or_labels(self):
        self.issue_rows = [self.issue(1, ['bug']), self.issue(2, ['security'], assigned=True),
                           self.issue(3, pull_request={'url': 'untrusted'}), self.issue(4, ['enhancement'])]
        key = self.add(ISSUE_KIND)
        self.run_due()
        result = self.latest(key)['result']
        self.assertEqual([2, 1, 4], [row['number'] for row in result['issues']['items']])
        self.assertEqual(3, result['issue_count'])
        proof = result['issues']['completeness']
        self.assertEqual((4, True, 'TERMINAL_LINK'), (proof['observed_count'], proof['complete'], proof['terminal_reason']))
        self.assertFalse(proof['completion_authority'])
        self.assertFalse(result['closure_authorized'])
        self.assertFalse(result['mutations'])
        self.issue_rows = [self.issue(2, ['security'], assigned=True), self.issue(5)]
        self.now += 3600
        self.run_due()
        changes = self.latest(key)['changes']
        self.assertEqual([5], changes['newly_observed'])
        self.assertEqual([1, 4], changes['no_longer_in_open_inventory'])
        self.assertFalse(changes['absence_proves_resolution'])
        self.assertTrue(all(method == 'GET' for method, _, _ in self.calls))

    def test_issue_age_uses_only_observed_timestamp_and_unknown_dates_do_not_invent_age(self):
        original = {'labels': [], 'assigned': True, 'updated_at': '2026-01-01T00:00:00Z'}
        now = 1800000000
        self.assertIn('NO_UPDATE_FOR_30_DAYS', triage(original, now)['reasons'])
        self.assertNotIn('NO_UPDATE_FOR_30_DAYS', triage(dict(original, updated_at='unknown'), now)['reasons'])

    def test_pagination_bound_is_partial_and_full_retained_evidence_is_exportable(self):
        def pages(parsed, _):
            page = int(parse_qs(parsed.query)['page'][0])
            rows = [self.issue((page - 1) * 50 + index) for index in range(1, 51)]
            link = 'https://api.github.com' + parsed.path + '?state=open&sort=created&direction=asc&per_page=50&page=' + str(page + 1)
            return Response(rows, parsed.geturl(), headers={'Link': '<' + link + '>; rel="next"'})
        self.overrides['/repos/' + self.repository + '/issues'] = pages
        key = self.add(ISSUE_KIND)
        self.run_due()
        receipt = self.latest(key)
        self.assertEqual('PARTIAL', receipt['state'])
        self.assertFalse(receipt['result']['complete'])
        self.assertEqual(500, len(receipt['result']['issues']['items']))
        preview = preview_history(self.store(), key)[0]
        self.assertEqual(12, len(preview['result']['issues']['items']))
        self.assertEqual(488, preview['result']['issues']['preview_omitted_items'])
        full = schedules(self.root, 'schedule-evidence', {'id': key, 'due': 160})['receipt']
        self.assertEqual(500, len(full['result']['issues']['items']))
        proof = full['result']['issues']['completeness']
        self.assertEqual((500, 10, False, 'PAGE_BOUND_REACHED'),
                         (proof['observed_count'], proof['pages'], proof['complete'], proof['terminal_reason']))
        self.assertEqual(proof, preview['result']['issues']['completeness'])

    def test_foreign_pagination_duplicate_records_and_wrong_issue_state_remain_unverified(self):
        scenarios = [
            lambda parsed, _: Response([self.issue(1)], parsed.geturl(), headers={'Link': '<https://evil.example/items?page=2>; rel="next"'}),
            lambda parsed, _: [self.issue(1), self.issue(1)],
            lambda parsed, _: [self.issue(1, state='closed')],
        ]
        for scenario in scenarios:
            key = self.add(ISSUE_KIND, period=0)
            self.overrides['/repos/' + self.repository + '/issues'] = scenario
            self.now += 60
            self.run_due()
            self.assertEqual('UNVERIFIED', self.raw_latest(key)['state'])
            self.assertNotIn('result', self.raw_latest(key))

    def test_health_is_source_bound_and_cannot_grant_merge_or_required_check_authority(self):
        self.check_rows = [{'id': 1, 'name': 'Unit tests', 'head_sha': self.head, 'status': 'completed', 'conclusion': 'failure'}]
        key = self.add(HEALTH_KIND)
        self.run_due()
        result = self.latest(key)['result']
        self.assertEqual('ATTENTION', result['health'])
        self.assertFalse(result['required_policy_verified'])
        self.assertFalse(result['merge_authorized'])
        self.assertEqual(self.head, result['source_sha'])
        self.check_rows[0]['head_sha'] = 'c' * 40
        self.now += 3600
        self.run_due()
        self.assertEqual('UNVERIFIED', self.raw_latest(key)['state'])

    def test_health_with_no_checks_or_skipped_checks_does_not_claim_all_checks_passed(self):
        key = self.add(HEALTH_KIND)
        self.run_due()
        self.assertEqual('UNKNOWN', self.latest(key)['result']['health'])
        self.check_rows = [{'id': 1, 'name': 'Optional', 'head_sha': self.head, 'status': 'completed', 'conclusion': 'skipped'}]
        self.now += 3600
        self.run_due()
        self.assertEqual('COMPLETED_WITH_SKIPS', self.latest(key)['result']['health'])

    def test_source_advancement_during_health_inspection_is_retained_as_partial(self):
        key = self.add(HEALTH_KIND)
        def advance(parsed, _):
            self.head = 'c' * 40
            return {'total_count': 0, 'check_runs': []}
        self.overrides['/repos/' + self.repository + '/commits/' + self.head + '/check-runs'] = advance
        self.run_due()
        result = self.latest(key)['result']
        self.assertFalse(result['complete'])
        self.assertEqual('SOURCE_CHANGED_DURING_OBSERVATION', result['reason'])
        self.assertEqual('a' * 40, result['source_sha'])
        self.assertEqual('c' * 40, result['observed_later_head'])

    def test_security_projects_reviewed_metadata_and_dependency_updates_without_secret_values(self):
        self.security = {
            '/dependabot/alerts': [{'number': 1, 'state': 'open', 'dependency': {'package': {'name': 'example', 'ecosystem': 'pip'}, 'manifest_path': 'requirements.txt'},
                                    'security_vulnerability': {'severity': 'high', 'first_patched_version': {'identifier': '2.0'}}, 'secret': 'PRIVATE_RAW_SECRET'}],
            '/code-scanning/alerts': [{'number': 2, 'state': 'open', 'rule': {'id': 'rule-1', 'severity': 'error'}, 'raw_blob': 'PRIVATE_RAW_SECRET'}],
            '/secret-scanning/alerts': [{'number': 3, 'state': 'open', 'secret_type': 'token', 'secret': 'PRIVATE_RAW_SECRET'}],
        }
        self.pull_rows = [self.pull_value(10, 'dependabot[bot]'), self.pull_value(11, 'person')]
        key = self.add(SECURITY_KIND)
        self.run_due()
        receipt = self.latest(key)
        self.assertEqual('OBSERVED', receipt['state'])
        self.assertNotIn('PRIVATE_RAW_SECRET', json.dumps(receipt))
        self.assertEqual([10], [row['number'] for row in receipt['result']['collections']['dependency_pull_requests']['items']])
        self.assertTrue(any(path.endswith('/secret-scanning/alerts') and 'hide_secret=true' in query for _, path, query in self.calls))
        self.assertFalse(receipt['result']['secret_values_requested'])

    def test_unavailable_security_capability_is_partial_and_rate_limit_is_deferred(self):
        self.security = {'/dependabot/alerts': [], '/code-scanning/alerts': [], '/secret-scanning/alerts': []}
        key = self.add(SECURITY_KIND)
        path = '/repos/' + self.repository + '/secret-scanning/alerts'
        self.overrides[path] = lambda parsed, _: Response({'message': 'restricted'}, parsed.geturl(), status=403)
        self.run_due()
        result = self.latest(key)['result']
        self.assertEqual('PARTIAL', result['status'])
        self.assertFalse(result['collections']['secret_scanning_alerts']['available'])
        self.now += 3600
        self.overrides[path] = lambda parsed, _: Response({'message': 'rate limit'}, parsed.geturl(), status=403, headers={'Retry-After': '60'})
        self.run_due()
        self.assertEqual('DEFERRED', self.raw_latest(key)['state'])
        self.assertNotIn('result', self.raw_latest(key))

    def test_owner_only_adapter_refuses_a_similarly_prefixed_other_repository(self):
        reader = ScheduleReader(self.root)
        reader.authorize({'repository': self.repository})
        with self.assertRaises(PermissionError):
            reader.api('/repos/' + self.repository + '-other/issues')
        with self.assertRaises(PermissionError):
            reader.backend.api('/repos/' + self.repository, method='PATCH', body={}, read_only=True)

    def test_schedule_inputs_never_admit_prompt_commands_or_extra_effect_parameters(self):
        for target in [{'repository': self.repository, 'pull_number': 8, 'command': ['rm', '-rf']},
                       {'repository': self.repository, 'pull_number': True},
                       {'repository': 'https://evil.example/repo', 'pull_number': 8}]:
            before = len(self.calls)
            with self.assertRaises(ValueError):
                self.store().add('Original schedule', PR_KIND, 1, 1, target=target)
            self.assertEqual(before, len(self.calls))

    def prepare_suite(self):
        source, mirror = self.root / 'source', self.root / 'mirror.git'
        def git(*args):
            return subprocess.check_output(['git', *map(str, args)], stderr=subprocess.PIPE, text=True).strip()
        git('init', '-q', source)
        (source / 'README.md').write_text('Scheduled validation source fixture.\n')
        git('-C', source, 'add', 'README.md')
        git('-C', source, '-c', 'user.name=Test', '-c', 'user.email=test@example.test', 'commit', '--allow-empty', '-qm', 'Fixture source')
        self.head = git('-C', source, 'rev-parse', 'HEAD')
        git('clone', '--bare', source, mirror)
        git('--git-dir=' + str(mirror), 'remote', 'set-url', 'origin', 'https://github.com/' + self.repository + '.git')
        policy = {'mirror': str(mirror), 'image': 'python@sha256:' + 'b' * 64,
                  'commands': [['python', '-V']], 'timeout_seconds': 60}
        path = self.root / 'approved-policy.json'
        path.write_text(json.dumps({self.repository: policy}))
        self.enterContext(patch.dict(os.environ, {'GATEWAY_ENGINEERING_VALIDATION_POLICY': str(path)}, clear=False))
        return path, policy

    def real_validator_fixture(self, key):
        original = engineering_validation.run_bounded
        self.container_calls, self.cleanup_calls = [], []
        self.retirement = True
        pool = ResourcePool(observe=lambda: dict(observed_monotonic=time.monotonic(),
            memory={'origin': 'MEASURED', 'total_bytes': 8 * GIB, 'available_bytes': 8 * GIB, 'reserve_bytes': 0},
            cpu={'origin': 'MEASURED', 'capacity_millis': 4000}))
        def execute(argv, cwd, timeout, maximum=4 * 1024 * 1024, destination=None, **kwargs):
            if argv[0] == 'git':
                return original(argv, cwd, timeout, maximum, destination, **kwargs)
            self.assertEqual('docker', argv[0])
            self.assertIn('--network=none', argv)
            name = next(value.split('=', 1)[1] for value in argv if value.startswith('--name='))
            recorded = self.raw_latest(key)['container_resources']
            self.assertEqual(1, len(recorded))
            self.assertEqual(name, recorded[0]['name'])
            self.assertFalse(recorded[0]['retirement_verified'])
            self.container_calls.append(name)
            # Docker is the external fixture; the known host fixture command
            # still produces actual elapsed time and output-digest evidence.
            # Binary output keeps the fixture's exact LF bytes on Windows too.
            output_command = 'import sys; sys.stdout.buffer.write(b"approved schedule fixture\\n")'
            return original([sys.executable, '-c', output_command], cwd, timeout)
        def cleanup(name, identity):
            self.cleanup_calls.append((name, identity))
            self.assertEqual('gpt-validation-' + identity, name)
            return self.retirement
        self.enterContext(patch('v14.engineering_validation.host_pool', pool))
        self.enterContext(patch('v14.engineering_validation.run_bounded', side_effect=execute))
        self.enterContext(patch('v14.engineering_validation.remove_validation_container', side_effect=cleanup))
        return pool

    def test_approved_suite_uses_exact_saved_commands_policy_mirror_and_fresh_source_access(self):
        path, policy = self.prepare_suite()
        calls = []
        def validate(job, changes, cancel):
            calls.append(copy.deepcopy(job))
            self.assertEqual([], changes)
            self.assertFalse(cancel.is_set())
            return {'status': 'PASSED', 'source_sha': self.head, 'complete_validation': True, 'network': 'disabled',
                    'commands': [{'exit_code': 0, 'elapsed_ms': 22, 'output_sha256': 'd' * 64}]}
        with patch('v14.scheduled_validation.validate', side_effect=validate):
            key = self.add(SUITE_KIND, suite='BENCHMARKS')
            self.run_due('validation')
            receipt = self.latest(key)
            self.assertEqual('PASSED', receipt['state'])
            self.assertEqual('BENCHMARKS', receipt['result']['suite'])
            self.assertEqual(22, receipt['result']['commands'][0]['elapsed_ms'])
            self.assertTrue(calls[0]['_scheduled_validation'])
            self.assertEqual(self.head, calls[0]['data']['head_sha'])
            self.assertEqual(receipt['binding']['policy_sha256'], calls[0]['data']['admission']['policy_sha256'])
            policy['commands'] = [['python', '--help']]
            path.write_text(json.dumps({self.repository: policy}))
            self.now += 3600
            self.run_due('validation')
            self.assertEqual('BLOCKED', self.raw_latest(key)['state'])
            self.assertEqual(1, len(calls))

    def test_revoked_source_access_blocks_suite_before_any_validation_dispatch(self):
        self.prepare_suite()
        key = self.add(SUITE_KIND)
        self.overrides['/repos/' + self.repository + '/commits/' + self.head] = lambda parsed, _: Response({'message': 'denied'}, parsed.geturl(), status=404)
        with patch('v14.scheduled_validation.validate') as validate:
            self.run_due('validation')
            validate.assert_not_called()
        self.assertEqual('BLOCKED', self.raw_latest(key)['state'])

    def test_long_validation_does_not_occupy_read_lane_and_cancel_discards_late_success(self):
        self.prepare_suite()
        suite = self.add(SUITE_KIND)
        watch = self.add()
        entered, release = Event(), Event()
        def validate(job, changes, cancel):
            entered.set()
            self.assertTrue(release.wait(5))
            return {'status': 'PASSED', 'source_sha': self.head, 'complete_validation': True, 'network': 'disabled',
                    'commands': [{'exit_code': 0, 'elapsed_ms': 22, 'output_sha256': 'd' * 64}]}
        self.now = 160
        with patch('v14.scheduled_validation.validate', side_effect=validate), ThreadPoolExecutor(2) as pool:
            future = pool.submit(run_scheduled, self.store(), Event(), 'validation')
            self.assertTrue(entered.wait(5))
            try:
                pool.submit(run_scheduled, self.store(), Event(), 'read').result(5)
                self.assertEqual('OBSERVED', self.raw_latest(watch)['state'])
                self.store().cancel(suite, 0)
            finally:
                release.set()
            future.result(5)
        self.assertEqual('CANCELLED', self.raw_latest(suite)['state'])
        self.assertNotIn('result', self.raw_latest(suite))

    def test_corrupt_one_schedule_does_not_adopt_other_owner_or_starve_following_work(self):
        bad = self.add(period=0)
        good = self.add(period=0)
        with closing(self.store().connect()) as db, db:
            db.execute("UPDATE engineering_schedule_bindings SET binding='{}' WHERE id=?", (bad,))
            db.execute('UPDATE schedule SET due=159 WHERE id=?', (bad,))
        self.run_due()
        self.assertEqual('BLOCKED', self.store().occurrences(bad)[0]['status'])
        self.run_due()
        self.assertEqual('OBSERVED', self.latest(good)['state'])

    def test_real_validator_records_original_container_before_dispatch_and_verified_retirement(self):
        self.prepare_suite()
        key = self.add(SUITE_KIND)
        pool = self.real_validator_fixture(key)
        self.run_due('validation')
        receipt = self.latest(key)
        self.assertEqual('PASSED', receipt['state'])
        self.assertEqual(1, len(self.container_calls))
        resource = receipt['container_resources'][0]
        self.assertTrue(resource['retirement_verified'])
        self.assertTrue(resource['dispatch_observed'])
        self.assertEqual((resource['name'], resource['id']), self.cleanup_calls[0])
        self.assertEqual(0, pool.snapshot()['active'])
        expected = hashlib.sha256(b'approved schedule fixture\n').hexdigest()
        self.assertEqual(expected, receipt['result']['commands'][0]['output_sha256'])

    def test_resource_receipt_failure_blocks_physical_container_creation(self):
        self.prepare_suite()
        key = self.add(SUITE_KIND)
        pool = self.real_validator_fixture(key)
        with patch('v14.scheduled_engineering.OccurrenceObserver.container_started', side_effect=OSError('journal unavailable')):
            self.run_due('validation')
        self.assertEqual([], self.container_calls)
        self.assertEqual([], self.cleanup_calls)
        self.assertEqual(0, pool.snapshot()['active'])
        self.assertEqual('UNVERIFIED', self.raw_latest(key)['state'])

    def test_unknown_cleanup_holds_ownership_through_cancel_expiry_and_reopen(self):
        self.prepare_suite()
        key = self.add(SUITE_KIND)
        pool = self.real_validator_fixture(key)
        self.retirement = False
        self.run_due('validation')
        first = self.raw_latest(key)
        self.assertEqual('CLEANUP_PENDING', first['state'])
        self.assertNotIn('result', first)
        resource = first['container_resources'][0]
        self.assertEqual(1, pool.snapshot()['held_for_cleanup'])
        self.store().cancel(key, 0)
        self.assertEqual('Cancelling', self.store().rows()[0]['state'])
        with self.assertRaisesRegex(ValueError, 'current occurrence finishes'):
            self.store().change(key, 1, enabled=True)
        with self.assertRaisesRegex(ValueError, 'original validation cleanup'):
            self.store().remove(key)
        self.now += 10000
        self.calls.clear()
        self.run_due('validation')
        self.assertEqual([], self.calls)
        self.assertEqual(1, len(self.container_calls))
        self.assertEqual('CLEANUP_PENDING', self.raw_latest(key)['state'])
        self.retirement = True
        self.run_due('validation')
        final = self.raw_latest(key)
        self.assertEqual('CANCELLED', final['state'])
        self.assertTrue(final['container_resources'][0]['retirement_verified'])
        self.assertIn('reconciled_at_ms', final['container_resources'][0])
        self.assertEqual({(resource['name'], resource['id'])}, set(self.cleanup_calls))
        self.assertEqual(1, len(self.container_calls))

    def test_restart_reconciles_original_registered_resource_and_never_repeats_occurrence(self):
        self.prepare_suite()
        key = self.add(SUITE_KIND, period=0)
        self.real_validator_fixture(key)
        with patch('v14.engineering_validation.remove_validation_container', side_effect=SystemExit('fixture owner loss during cleanup')):
            with self.assertRaises(SystemExit):
                self.run_due('validation')
        old = self.raw_latest(key)
        self.assertEqual('RUNNING', old['state'])
        self.assertFalse(old['container_resources'][0]['retirement_verified'])
        self.calls.clear()
        self.run_due('validation')
        final = self.raw_latest(key)
        self.assertEqual('INTERRUPTED', final['state'])
        self.assertTrue(final['container_resources'][0]['retirement_verified'])
        self.assertEqual([], self.calls)
        self.assertEqual(1, len(self.container_calls))
        self.assertIsNone(self.store().rows()[0]['due'])

    def test_missing_resource_telemetry_cannot_release_or_adopt_an_uncertain_container(self):
        self.prepare_suite()
        key = self.add(SUITE_KIND)
        self.real_validator_fixture(key)
        self.retirement = False
        self.run_due('validation')
        with closing(self.store().connect()) as db, db:
            token = db.execute('SELECT token FROM engineering_schedule_bindings WHERE id=?', (key,)).fetchone()[0]
            db.execute('DELETE FROM engineering_schedule_receipts WHERE id=?', (key,))
        self.now += 10000
        self.calls.clear()
        self.cleanup_calls.clear()
        self.run_due('validation')
        self.assertEqual([], self.calls)
        self.assertEqual([], self.cleanup_calls)
        self.assertEqual(1, len(self.container_calls))
        with closing(self.store().connect()) as db:
            self.assertEqual(token, db.execute('SELECT token FROM engineering_schedule_bindings WHERE id=?', (key,)).fetchone()[0])

    def test_due_order_is_fair_and_receipt_history_stays_bounded(self):
        first, second = self.add(), self.add()
        with closing(self.store().connect()) as db, db:
            db.execute('UPDATE schedule SET due=159 WHERE id=?', (first,))
        self.run_due()
        self.assertEqual([], self.store().occurrences(second))
        self.run_due()
        self.assertEqual('OBSERVED', self.raw_latest(second)['state'])
        self.store().change(second, 0, enabled=False)
        for _ in range(11):
            self.now += 3600
            self.run_due()
        self.assertEqual(10, len(history(self.store(), first)))
        self.assertEqual(1, len(history(self.store(), second)))

    def test_receipt_aad_rejects_copying_evidence_between_schedules(self):
        first, second = self.add(), self.add()
        self.run_due()
        self.run_due()
        with closing(self.store().connect()) as db, db:
            envelope = db.execute('SELECT receipt FROM engineering_schedule_receipts WHERE id=?', (first,)).fetchone()[0]
            db.execute('UPDATE engineering_schedule_receipts SET receipt=? WHERE id=?', (envelope, second))
        with self.assertRaises(InvalidTag):
            self.latest(second)
        self.assertEqual('OBSERVED', self.latest(first)['state'])

    def test_malformed_identity_or_status_response_is_unverified_without_killing_owner(self):
        for path, response in [('/user', []), ('/repos/' + self.repository + '/commits/' + self.head + '/status',
                                              {'total_count': 1, 'statuses': [{'id': 1, 'state': None}]})]:
            key = self.add(HEALTH_KIND, period=0)
            self.overrides[path] = lambda *_: response
            self.now += 60
            self.run_due()
            self.assertEqual('UNVERIFIED', self.raw_latest(key)['state'])
            self.overrides.clear()


class ScheduledEngineeringLifecycleTests(unittest.IsolatedAsyncioTestCase):
    async def test_real_gateway_lifespan_starts_both_physical_lanes_and_shares_shutdown(self):
        @asynccontextmanager
        async def existing(_):
            yield
        calls, ready = [], Event()
        def run(store, stop, lane):
            calls.append((store.directory, stop, lane))
            if {item[2] for item in calls} == {'read', 'validation'}:
                ready.set()
        with tempfile.TemporaryDirectory() as directory, patch('v14.operator_schedule.scheduled_engineering.run_scheduled', side_effect=run):
            root = Path(directory)
            async with schedule_lifespan(existing, root, root / 'data/jobs.sqlite3')(None):
                self.assertTrue(await asyncio.to_thread(ready.wait, 3))
                self.assertTrue(all(path == root / 'data' and not stop.is_set() for path, stop, _ in calls))
            self.assertEqual({'read', 'validation'}, {lane for _, _, lane in calls})
            self.assertTrue(all(stop.is_set() for _, stop, _ in calls))


if __name__ == '__main__':
    unittest.main()
