"""Scheduled GitHub App authentication against a controlled GitHub API."""
import base64
from contextlib import closing
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import sqlite3
import tempfile
from threading import Event
import time
import unittest
from unittest.mock import patch
from urllib.parse import urlsplit

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
import requests

from v14.engineering_crypto import EngineeringCipher
from v14.operator_schedule import OperatorSchedule
from v14.scheduled_app import AppScheduleReader, PROFILE, seal_profile
from v14.scheduled_engineering import history, run_scheduled
from v14.scheduled_engineering_reads import HEALTH_KIND, ISSUE_KIND, PR_KIND, SECURITY_KIND, SUITE_KIND, pull


def decode(text):
    return base64.urlsafe_b64decode(text + '=' * (-len(text) % 4))


class ScheduledAppTests(unittest.TestCase):
    repository = 'example/private-repository'
    prefix = '/repos/' + repository
    issue_token = '/app/installations/72/access_tokens'
    inventory = '/installation/repositories'
    head = 'a' * 40

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.data = self.root / 'data'
        self.data.mkdir()
        with closing(sqlite3.connect(self.data / 'jobs.sqlite3')) as db, db:
            db.execute('CREATE TABLE gateway_installation(key TEXT PRIMARY KEY,value TEXT NOT NULL)')
            db.execute("INSERT INTO gateway_installation VALUES('gateway_id','gateway-one')")
        self.config = self.root / 'app.json'
        self.key = self.root / 'host.pem'
        self.rotate()
        self.policy = dict(app_id=31, client_id='Iv1.schedule', installation_id=72, account_id=7,
                           repository=self.repository, repository_id=11, key_file=str(self.key),
                           operations=['pull', 'health', 'issues', 'security', 'validation'])
        self.write_config()
        self.enterContext(patch.dict(os.environ, {PROFILE: str(self.config), 'GATEWAY_DESKTOP_MANAGED': '0',
                                               'GATEWAY_ENGINEERING_GITHUB_HOST': 'github.com'}))
        for module in ('scheduled_engineering', 'scheduled_engineering_reads'):
            self.enterContext(patch('v14.' + module + '.configured_connection', side_effect=AssertionError('PAT fallback')))
        self.enterContext(patch('v14.scheduled_app.requests.request', side_effect=self.request))
        self.time = 100
        self.target = {'repository': self.repository, 'pull_number': 8}
        self.revision = {'id': 11, 'full_name': self.repository, 'default_branch': 'main'}
        self.site = dict(id=72, app_id=31, account=dict(login='example', id=7), suspended_at=None, target_type='Organization')
        self.overrides = {}
        self.calls, self.grants, self.tokens = [], [], []

    def rotate(self):
        self.signer = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        self.key.write_bytes(self.signer.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                                       serialization.NoEncryption()))
        self.key.chmod(0o600)

    def write_config(self):
        source = self.root / 'source.json'
        source.write_text(json.dumps(self.policy), encoding='utf8')
        source.chmod(0o600)
        candidate = self.root / 'candidate'
        seal_profile(self.root, source, candidate)
        candidate.replace(self.config)

    def store(self):
        return OperatorSchedule(self.data, now=lambda: self.time)

    def add(self, kind=PR_KIND):
        return self.store().add('Inspection', kind, 1, 1,
                                target=self.target if kind == PR_KIND else {'repository': self.repository})

    def run_due(self):
        self.time = 160
        run_scheduled(self.store(), Event())

    def retained(self, key):
        with closing(self.store().connect()) as db:
            owner = db.execute('SELECT owner_hash FROM engineering_schedule_bindings WHERE id=?', (key,)).fetchone()[0]
            row = db.execute('SELECT due,receipt FROM engineering_schedule_receipts WHERE id=?', (key,)).fetchone()
            aad = 'operator-engineering-schedule:' + key + ':' + owner + ':occurrence:' + str(row['due'])
            return json.loads(EngineeringCipher.decrypt(db, aad, row['receipt']))

    def request(self, method, url, **kwargs):
        parsed = urlsplit(url)
        path = parsed.path
        self.calls.append(path)
        self.assertEqual(('https', 'api.github.com', False), (parsed.scheme, parsed.netloc, kwargs['allow_redirects']))
        self.assertEqual('POST' if path == self.issue_token else 'GET', method)
        token = kwargs['headers']['Authorization'].removeprefix('Bearer ')
        if path in (self.issue_token, self.prefix + '/installation'):
            header, claims, signature = token.split('.')
            self.signer.public_key().verify(decode(signature), (header + '.' + claims).encode(),
                                            padding.PKCS1v15(), hashes.SHA256())
            self.assertEqual('RS256', json.loads(decode(header))['alg'])
            payload = json.loads(decode(claims))
            self.assertEqual('Iv1.schedule', payload['iss'])
            self.assertLess(payload['iat'], time.time())
            self.assertTrue(0 < payload['exp'] - time.time() <= 300)
        else:
            self.assertEqual(self.tokens[-1], token)
        status = 200
        if path == self.issue_token:
            self.assertEqual([11], kwargs['json']['repository_ids'])
            self.grants.append(kwargs['json']['permissions'])
            self.tokens.append('fixture-installation-only-' + str(len(self.grants)))
            status = 201
            value = dict(token=self.tokens[-1], permissions=self.grants[-1], repositories=[self.revision],
                         expires_at=(datetime.now(timezone.utc) + timedelta(hours=1)).isoformat())
        elif path == self.prefix + '/installation':
            value = self.site
        elif path == self.inventory:
            self.assertEqual('per_page=2', parsed.query)
            value = dict(total_count=1, repositories=[self.revision])
        elif path == self.prefix:
            value = self.revision
        elif path == self.prefix + '/pulls/8':
            value = dict(id=80, number=8, state='open', head=dict(sha=self.head),
                         base=dict(sha='b' * 40, repo=self.revision), user={'login': 'owner'})
        elif path == self.prefix + '/git/ref/heads/main':
            value = dict(ref='refs/heads/main', object={'sha': self.head})
        elif path == self.prefix + '/commits/' + self.head:
            value = {'sha': self.head}
        elif path.endswith('/check-runs'):
            value = dict(total_count=0, check_runs=[])
        elif path.endswith('/status'):
            value = dict(total_count=0, statuses=[])
        elif path.endswith(('/issues', '/pulls', '/alerts')):
            if path.endswith('/secret-scanning/alerts'):
                self.assertIn('hide_secret=true', parsed.query)
            value = []
        else:
            self.fail('Unexpected API path ' + path)
        if path in self.overrides:
            value, status = self.overrides[path](value, status)
        reply = requests.Response()
        reply.status_code, reply.url = status, url
        reply._content = json.dumps(value).encode()
        reply._content_consumed = True
        return reply

    def test_operator_schedule_rechecks_signed_identity_and_retains_no_secrets(self):
        key = self.add()
        self.rotate()
        self.write_config()
        self.run_due()
        receipt = history(self.store(), key)[0]
        self.assertEqual('OBSERVED', receipt['state'])
        self.assertEqual(3, len(self.grants))
        self.assertEqual(self.head, receipt['result']['source_sha'])
        self.assertEqual('gateway-one', receipt['binding']['installation_id'])
        app = receipt['binding']['github_app']
        self.assertEqual([31, 72, 7, 11], [app[k] for k in ('app_id', 'installation_id', 'account_id', 'repository_id')])
        self.assertEqual([self.issue_token], [r['path'] for r in receipt['physical_requests'] if r['method'] == 'POST'])
        self.assertFalse(receipt['github_mutations'])
        raw = json.dumps(receipt).encode() + b''.join(f.read_bytes() for f in self.data.iterdir() if f.is_file())
        for marker in (b'PRIVATE KEY', b'fixture-installation-only', b'eyJhbGci', bytes(self.key)):
            self.assertNotIn(marker, raw)

    def test_typed_reads_use_only_their_approved_repository_permissions(self):
        for kind, rights in ((PR_KIND, 'pull_requests'), (HEALTH_KIND, 'contents checks statuses'),
                             (ISSUE_KIND, 'contents issues'),
                             (SECURITY_KIND, 'contents pull_requests vulnerability_alerts security_events secret_scanning_alerts')):
            with self.subTest(kind=kind):
                self.time = 100
                key = self.add(kind)
                self.run_due()
                self.assertEqual('OBSERVED', self.retained(key)['state'])
                self.assertEqual(dict.fromkeys(['metadata', *rights.split()], 'read'), self.grants[-1])
        target = {'repository': self.repository, 'suite': 'TESTS'}
        reader = AppScheduleReader(self.root, SUITE_KIND, target)
        reader.authorize(target)
        reader.verify_commit(self.head)
        self.assertEqual({'metadata': 'read', 'contents': 'read'}, self.grants[-1])

    def test_near_expiry_renews_once_and_rechecks_inventory_before_read(self):
        reader = AppScheduleReader(self.root, PR_KIND, self.target)
        reader.authorize(self.target)
        reader._expiry = time.time() + 30
        for _ in range(2):
            self.assertEqual(self.head, pull(reader, 8)['head_sha'])
        self.assertEqual(2, len(self.grants))
        self.assertEqual(self.grants[0], self.grants[1])
        self.assertEqual([self.issue_token, self.inventory, self.prefix + '/pulls/8', self.prefix + '/pulls/8'], self.calls[-4:])
        reader._expiry = time.time() + 30
        self.site['account']['id'] += 1
        with self.assertRaises(PermissionError):
            pull(reader, 8)
        self.assertEqual(2, len(self.grants))
        self.assertIsNone(reader._bearer)

    def test_unapproved_operation_or_repository_never_reaches_network(self):
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_HOST': 'git.example.invalid'}):
            with self.assertRaises(PermissionError):
                self.add()
        self.policy['operations'] = ['health']
        self.write_config()
        with self.assertRaises(PermissionError):
            self.add()
        self.policy['operations'] = ['pull']
        self.policy['repository'] = 'example/other'
        self.write_config()
        with self.assertRaises(PermissionError):
            self.add()
        self.config.write_text('{"app_id":1,"app_id":2}', encoding='utf8')
        with self.assertRaises(PermissionError):
            self.add()
        self.assertEqual([], self.calls)

    def test_suspended_or_replaced_installation_denies_before_mint(self):
        for change in (dict(id=99), dict(app_id=10), dict(account=dict(login='other', id=7)),
                       dict(account=dict(login='example', id=5)), dict(suspended_at='today'), dict(target_type='Enterprise')):
            with self.subTest(change=change), patch.dict(self.site, change), self.assertRaises(PermissionError):
                self.add()
        self.assertFalse(self.grants)

    def test_excess_grants_wrong_inventory_and_invalid_lifetimes_fail_closed(self):
        for path, change in ((self.issue_token, dict(permissions=dict(contents='write'))),
                             (self.issue_token, dict(repositories=[self.revision, self.revision])),
                             (self.issue_token, dict(expires_at='2020-01-01T00:00:00Z')),
                             (self.issue_token, dict(expires_at='2099-01-01T00:00:00Z')),
                             (self.inventory, dict(total_count=2)),
                             (self.inventory, dict(repositories=[dict(self.revision, id=21)])),
                             (self.inventory, dict(repositories=[dict(self.revision, full_name='example/other')]))):
            self.overrides[path] = lambda value, status: (dict(value, **change), status)
            with self.subTest(change=change), self.assertRaises(PermissionError):
                self.add()
            del self.overrides[path]
        self.assertNotIn(self.prefix, self.calls)

    def test_revocation_and_missing_profile_block_history_and_due_work_without_pat_fallback(self):
        key = self.add()
        before = len(self.calls)
        self.policy['installation_id'] += 1
        self.write_config()
        with self.assertRaises(PermissionError):
            history(self.store(), key)
        del os.environ[PROFILE]
        self.run_due()
        self.assertEqual('BLOCKED', self.retained(key)['state'])
        with self.assertRaises(PermissionError):
            history(self.store(), key)
        self.assertEqual(before, len(self.calls))

    def test_unrelated_routes_and_unmasked_secret_reads_are_rejected(self):
        target = {'repository': self.repository, 'branch': 'main'}
        reader = AppScheduleReader(self.root, SECURITY_KIND, target)
        reader.authorize(target)
        before = len(self.calls)
        for path in ('/user', '/repos/other/name', self.prefix + '/git/ref/heads/%2e%2e',
                     self.prefix + '/git/ref/heads/other', self.prefix + '/pulls/1', self.prefix + '/issues',
                     self.prefix + '/secret-scanning/alerts?hide_secret=true&hide_secret=', self.prefix + '/secret-scanning/alerts'):
            with self.subTest(path=path), self.assertRaises(PermissionError):
                reader.api(path, projection=dict)
        with self.assertRaises(PermissionError):
            reader.current_credential()
        self.assertEqual(before, len(self.calls))

    def test_mid_read_key_rotation_or_durable_suspension_stops_cached_access(self):
        reader = AppScheduleReader(self.root, PR_KIND, self.target)
        reader.authorize(self.target)
        def suspend(value, status):
            with closing(sqlite3.connect(self.data / 'jobs.sqlite3')) as db, db:
                settings = json.dumps({'github_credentials_suspended': True})
                db.execute('CREATE TABLE gateway_control_settings(id,desired,effective)')
                db.execute('INSERT INTO gateway_control_settings VALUES(1,?,?)', (settings, settings))
            return value, status
        self.overrides[self.prefix + '/pulls/8'] = suspend
        with self.assertRaises(PermissionError):
            pull(reader, 8)
        before = len(self.calls)
        with self.assertRaises(PermissionError):
            pull(reader, 8)
        with closing(sqlite3.connect(self.data / 'jobs.sqlite3')) as db, db:
            db.execute('DROP TABLE gateway_control_settings')
        reader = AppScheduleReader(self.root, PR_KIND, self.target)
        reader.authorize(self.target)
        before = len(self.calls)
        self.rotate()
        self.write_config()
        with self.assertRaises(PermissionError):
            pull(reader, 8)
        self.assertEqual(before, len(self.calls))

    def test_redirect_denial_and_transport_loss_never_replay_or_retain_response(self):
        for code in (301, 401, 403):
            self.overrides[self.issue_token] = lambda value, status: (value, code)
            with self.assertRaises(requests.HTTPError) as failure:
                self.add()
            self.assertIsNone(failure.exception.request)
            self.assertEqual(code, failure.exception.response.status_code)
            self.assertFalse(failure.exception.response.content)
        def drop(value, status):
            raise requests.ConnectionError('lost ' + value['token'])
        self.overrides[self.issue_token] = drop
        with self.assertRaises(requests.ConnectionError) as failure:
            self.add()
        self.assertNotIn('fixture-installation', str(failure.exception))
        self.assertEqual(4, len(self.grants))
        self.assertNotIn(self.inventory, self.calls)

    def test_sealed_profile_is_private_tamper_evident_and_installation_bound(self):
        encrypted = self.config.read_bytes()
        self.assertNotIn(self.repository.encode(), encrypted)
        self.assertNotIn(b'PRIVATE KEY', encrypted)
        self.assertNotIn(bytes(self.key), encrypted)
        with self.assertRaises(FileExistsError):
            seal_profile(self.root, self.root / 'source.json', self.config)
        self.assertEqual(encrypted, self.config.read_bytes())
        self.key.unlink()
        self.add()
        before = len(self.calls)
        damaged = json.loads(encrypted)
        damaged['ciphertext'] = ('A' if damaged['ciphertext'][0] != 'A' else 'B') + damaged['ciphertext'][1:]
        self.config.write_text(json.dumps(damaged), encoding='utf8')
        with self.assertRaises(PermissionError):
            self.add()
        self.config.write_bytes(encrypted)
        with closing(sqlite3.connect(self.data / 'jobs.sqlite3')) as db, db:
            db.execute("UPDATE gateway_installation SET value='other-gateway'")
        with self.assertRaises(PermissionError):
            self.add()
        self.assertEqual(before, len(self.calls))

    def test_import_denies_duplicate_grants_bad_keys_and_insecure_permissions(self):
        self.policy['operations'].append('pull')
        with self.assertRaises(ValueError):
            self.write_config()
        self.policy['operations'].pop()
        if os.name != 'nt':
            self.key.chmod(0o644)
            with self.assertRaises(PermissionError):
                self.write_config()
            self.key.chmod(0o600)
        self.key.write_bytes(b'invalid private material')
        with self.assertRaises(PermissionError):
            self.write_config()
        self.assertFalse(self.calls)

    def test_denied_cached_credential_cannot_be_reused_or_silently_renewed(self):
        reader = AppScheduleReader(self.root, PR_KIND, self.target)
        reader.authorize(self.target)
        self.overrides[self.prefix + '/pulls/8'] = lambda value, status: (value, 401)
        with self.assertRaises(requests.HTTPError):
            pull(reader, 8)
        self.assertIsNone(reader._bearer)
        before = len(self.calls)
        with self.assertRaises(PermissionError):
            pull(reader, 8)
        self.assertEqual(before, len(self.calls))
        self.assertEqual(1, len(self.grants))
