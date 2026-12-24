"""Production patch and Git-upload boundaries must reject generated credentials."""
import base64
import copy
from contextlib import redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering_backend import GitHubEngineeringBackend, blob_sha, prepare_changes
from v14.engineering_secret_scan import findings, hold_credential, model_projection, require_clean_model_content, require_safe_publication
from v14.engineering_validation import patch_identity
from v14.execution_binding import ExecutionBindingError


class GeneratedSecretScanTests(unittest.TestCase):
    def samples(self):
        return [prefix + ('A' * count) for prefix, count in [
            ('ghp_', 36), ('ghs_', 36), ('github_pat_', 60), ('sk-proj-', 32), ('gsk_', 32),
            ('nvapi-', 32), ('AIza', 35), ('GOCSPX-', 20), ('AKIA', 16)]] + [
                '-----BEGIN ' + 'PRIVATE KEY-----', '-----BEGIN ' + 'OPENSSH PRIVATE KEY-----',
                '-----BEGIN ' + 'DSA PRIVATE KEY-----', '-----BEGIN ' + 'ENCRYPTED PRIVATE KEY-----',
                'ghs_' + '123456_' + 'H' * 20 + '.' + 'P_-' * 140 + '.' + 'S' * 67]

    def test_ordinary_conversations_read_passwords_and_keys_exactly(self):
        # The Gateway never receives a private conversation, so nothing is hidden by its wording.
        content = [sample for sample in self.samples() if not sample.startswith('ghs_')] + [
            'val password: String = "example"', '{"client_secret":"unfinished', 'Bearer opaque.fixture',
            'https://reader:fixture@repo.test/path?sig=private', '{"inner":"Bearer value","inner":0}',
            '-----BEGIN ' + 'PRIVATE KEY-----\nbody\n-----END ' + 'PRIVATE KEY-----']
        source = {'result': content, 'password': 'abc', 'headers': [['Authorization', 'Basic abc'], {'name': 'Set-Cookie', 'value': 'x'}]}
        self.assertEqual(source, model_projection(source))
        require_clean_model_content(source)

    def test_sign_ins_of_this_gateway_never_reach_a_model(self):
        environment, saved, quoted = 'fixture-management-value', 'fixture-saved-github-value', 'fixture"quoted\\value'
        with patch.dict(os.environ, {'GATEWAY_MANAGEMENT_TOKEN': environment, 'VENDOR_API_KEY': quoted, 'FEATURE_TOKEN': 'disabled'}), \
                patch('v14.engineering_secret_scan._held', {}):
            self.assertEqual(saved, hold_credential(saved))
            basic = base64.b64encode(('x-access-token:' + saved).encode()).decode()
            source = {'result': ['X-Gateway-Management: ' + environment, json.dumps({'key': quoted}), 'AUTHORIZATION: basic ' + basic, saved],
                      'text': 'This option is disabled.', 'commit': 'a' * 40}
            projected = model_projection(source)
            for secret in (environment, saved, basic, json.dumps(quoted)[1:-1]):
                self.assertNotIn(secret, json.dumps(projected) + str(projected))
            self.assertEqual(('This option is disabled.', 'a' * 40), (projected['text'], projected['commit']))
            self.assertEqual(projected, model_projection(projected))
            self.assertEqual(saved, source['result'][-1])
            with self.assertRaises(ExecutionBindingError) as caught:
                require_clean_model_content(source)
            self.assertNotIn(saved, str(caught.exception))
            with self.assertRaises(ExecutionBindingError) as caught:
                model_projection({'prefix ' + saved: 1})
            self.assertNotIn(saved, str(caught.exception))
        for sample in (self.samples()[1], self.samples()[-1]):
            self.assertEqual('found [REDACTED_CREDENTIAL] here', model_projection('found ' + sample + ' here'))

    def test_held_sign_ins_are_bounded_and_ignore_short_values(self):
        with patch('v14.engineering_secret_scan._held', {}):
            hold_credential('short'); hold_credential(None)
            for index in range(80):
                hold_credential('fixture-credential-' + str(index))
            self.assertEqual('short', model_projection('short'))
            self.assertEqual('fixture-credential-x', model_projection('fixture-credential-x'))
            self.assertEqual('[REDACTED_CREDENTIAL]', model_projection('fixture-credential-79'))

    def fixture(self, content='print("safe")\n', summary='Repair behavior'):
        change = {'path': 'src/main.py', 'content': content, 'expected_blob_sha': None, 'mode': '100644'}
        head, new_head = 'a' * 40, 'b' * 40
        job = {'id': 'eng_original', 'principal': 'original-owner', 'revision': 7, 'state': 'COMMIT',
               'created_at': 1000., 'deadline': time.time() + 60,
               'request': {'repository': 'owner/repo', 'branch': 'fix', 'base': 'main', 'task_scope': 'implement'},
               'data': {'head_sha': head, 'tree': {}, 'changes': [change], 'summary': summary,
                        'review': {'approved': True},
                        'local_validation': {'status': 'PASSED', 'scope': 'complete', 'patch_identity': patch_identity(head, [change])}}}
        backend = GitHubEngineeringBackend(SimpleNamespace())
        backend.identity = Mock(return_value={'id': 1, 'login': 'owner'})
        backend.ref = Mock(side_effect=[head, head, new_head])
        calls = []

        def api(path, method='GET', body=None, job=None, **kwargs):
            calls.append((path, method, copy.deepcopy(body)))
            if method == 'GET' and '/git/commits/' in path:
                return {'sha': head, 'tree': {'sha': 'c' * 40}}
            if path.endswith('/git/trees'):
                return {'sha': 'd' * 40}
            if path.endswith('/git/commits'):
                return {'sha': new_head}
            if '/git/refs/heads/' in path:
                return {'object': {'sha': new_head}}
            raise AssertionError((path, method))

        backend.api = Mock(side_effect=api)
        return backend, job, calls

    def test_exact_reconstructed_patch_is_checked_before_any_source_upload(self):
        head = 'a' * 40
        # The completed replacement contains a signature assembled across the
        # anchor boundary; scanning only model-supplied replacement fragments misses it.
        source = 'token = "ghp_OLD"\n'
        original_sha = blob_sha(source)
        files = {'main.py': {'content': source, 'sha': original_sha, 'source_exposure': {
            'head_sha': head, 'blob_sha': original_sha, 'ranges': [[0, len(source)]]}}}
        tree = {'main.py': {'sha': original_sha, 'mode': '100644'}}
        proposal = {'changes': [{'path': 'main.py', 'expected_blob_sha': original_sha,
                                 'edits': [{'old': 'OLD', 'new': 'A' * 36}]}]}
        with self.assertRaises(ExecutionBindingError) as failure:
            prepare_changes(proposal, files, tree, head_sha=head)
        self.assertEqual('GENERATED_SECRET_DETECTED', failure.exception.code)
        self.assertNotIn('A' * 36, str(failure.exception))

    def test_review_and_validation_cannot_override_any_detected_credential(self):
        for sample in self.samples():
            with self.subTest(signature=sample[:5]):
                backend, job, calls = self.fixture(content='header\nvalue = "' + sample + '"\n')
                with self.assertRaises(ExecutionBindingError) as failure:
                    backend.step(job, 'COMMIT')
                self.assertEqual('GENERATED_SECRET_DETECTED', failure.exception.code)
                self.assertIn('line 2', str(failure.exception))
                self.assertNotIn(sample, str(failure.exception))
                self.assertEqual([], calls)
                backend.ref.assert_not_called()

    def test_commit_message_and_filename_cannot_exfiltrate_detected_credentials(self):
        for sample, target in ((sample, target) for sample in (self.samples()[0], self.samples()[-1])
                               for target in ('summary', 'path')):
            with self.subTest(signature=sample[:4], target=target):
                backend, job, calls = self.fixture()
                if target == 'summary':
                    job['data']['summary'] = 'debug ' + sample
                else:
                    job['data']['changes'][0]['path'] = 'src/' + sample + '.txt'
                job['data']['local_validation']['patch_identity'] = patch_identity(job['data']['head_sha'], job['data']['changes'])
                with self.assertRaises(ExecutionBindingError) as failure:
                    backend.step(job, 'COMMIT')
                self.assertNotIn(sample, str(failure.exception))
                self.assertEqual([], calls)

    def test_private_key_and_configuration_paths_are_stopped_without_file_bytes(self):
        for path in ('.env', '.env.production', 'release.keystore', 'keys/signing.p12', 'runtime/local.properties'):
            with self.subTest(path=path):
                backend, job, calls = self.fixture()
                job['data']['changes'][0]['path'] = path
                job['data']['local_validation']['patch_identity'] = patch_identity(job['data']['head_sha'], job['data']['changes'])
                with self.assertRaises(ExecutionBindingError) as failure:
                    backend.step(job, 'COMMIT')
                self.assertEqual('GENERATED_PRIVATE_FILE', failure.exception.code)
                self.assertEqual([], calls)

    def test_windows_private_basenames_are_blocked_before_any_publication(self):
        for path in ('.ENV', '.Env.Production', 'runtime/LOCAL.PROPERTIES', 'app/Google-Services.Json'):
            with self.subTest(path=path):
                backend, job, calls = self.fixture()
                job['data']['changes'][0]['path'] = path
                job['data']['local_validation']['patch_identity'] = patch_identity(job['data']['head_sha'], job['data']['changes'])
                with self.assertRaises(ExecutionBindingError) as failure:
                    backend.step(job, 'COMMIT')
                self.assertEqual('GENERATED_PRIVATE_FILE', failure.exception.code)
                self.assertEqual([], calls)
                backend.ref.assert_not_called()
        templates = [{'path': path, 'content': 'API_KEY=${API_KEY}\n'} for path in ('.Env.Example', '.ENV.SAMPLE')]
        self.assertEqual(2, require_safe_publication(templates)['scanned_files'])

    def test_safe_publication_retains_digest_bound_receipt_and_exact_atomic_tree(self):
        backend, job, calls = self.fixture()
        expected = copy.deepcopy(job['data']['changes'])
        result = backend.step(job, 'COMMIT')
        scan = result['generated_secret_scan']
        self.assertEqual('PASSED', scan['status'])
        self.assertEqual(1, scan['scanned_files'])
        self.assertEqual(job['data']['local_validation']['patch_identity'], scan['patch_identity'])
        self.assertEqual('b' * 40, result['head_sha'])
        self.assertFalse(scan['credential_liveness_checked'])
        self.assertFalse(scan['full_history_scanned'])
        tree = next(body for path, method, body in calls if path.endswith('/git/trees'))
        self.assertEqual(expected[0]['content'], tree['tree'][0]['content'])
        self.assertEqual(expected, job['data']['changes'])

    def test_retained_candidate_is_scanned_again_even_after_a_previous_pass(self):
        backend, job, calls = self.fixture()
        job['data']['generated_secret_scan'] = require_safe_publication(job['data']['changes'], job['data']['summary'])
        job['data']['changes'][0]['content'] = self.samples()[0]
        job['data']['local_validation']['patch_identity'] = patch_identity(job['data']['head_sha'], job['data']['changes'])
        with self.assertRaises(ExecutionBindingError):
            backend.step(job, 'COMMIT')
        self.assertEqual([], calls)

    def test_secret_removal_and_placeholder_templates_remain_permitted(self):
        changes = [{'path': '.env', 'content': None}, {'path': '.env.example', 'content': 'API_KEY=${API_KEY}\n'}]
        report = require_safe_publication(changes, 'Remove exposed local configuration')
        self.assertEqual(1, report['scanned_files'])
        self.assertEqual([], findings(b'placeholder=${API_KEY}\n'))
        first = require_safe_publication(changes)['changes_sha256']
        changes[1]['content'] += 'MODE=development\n'
        self.assertNotEqual(first, require_safe_publication(changes)['changes_sha256'])

    def test_repository_cli_uses_identical_rules_and_reports_only_locations(self):
        path = Path(__file__).resolve().parents[2] / 'scripts/scan_secrets.py'
        spec = importlib.util.spec_from_file_location('shared_repository_secret_scanner', path)
        scanner = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(scanner)
        for sample in self.samples():
            data = ('first\n' + sample + '\nlast').encode()
            self.assertEqual([2], scanner.findings(data))
            self.assertEqual(findings(data), scanner.findings(data))

    def test_repository_cli_blocks_windows_basenames_and_pem_variants(self):
        path = Path(__file__).resolve().parents[2] / 'scripts/scan_secrets.py'
        spec = importlib.util.spec_from_file_location('publication_scanner_cli', path)
        scanner = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(scanner)
        original_directory = Path.cwd()
        with tempfile.TemporaryDirectory() as temporary:
            try:
                os.chdir(temporary)
                names = ['.ENV', 'LOCAL.PROPERTIES', 'Google-Services.Json', 'dsa.pem', 'encrypted.pem']
                for name in names[:3]:
                    Path(name).write_text('placeholder\n')
                for name, kind in zip(names[3:], ('DSA', 'ENCRYPTED')):
                    Path(name).write_text('-----BEGIN ' + kind + ' PRIVATE KEY-----\nplaceholder\n')
                output = io.StringIO()
                with patch.object(sys, 'argv', ['scan_secrets.py']), \
                        patch.object(scanner.subprocess, 'check_output', return_value=('\0'.join(names) + '\0').encode()), \
                        redirect_stdout(output):
                    self.assertEqual(1, scanner.main())
                text = output.getvalue()
                for name in names:
                    self.assertIn(name, text)
                self.assertNotIn('placeholder', text)
                self.assertNotIn('PRIVATE KEY', text)
            finally:
                os.chdir(original_directory)

    def test_repeated_credentials_are_bounded_and_same_line_is_counted_once(self):
        token = self.samples()[0].encode()
        data = (token + b' ' + token + b'\n') * 5000
        self.assertEqual(list(range(1, 5001)), findings(data))
        with self.assertRaises(ExecutionBindingError) as failure:
            require_safe_publication([{'path': 'many.txt', 'content': data.decode()}])
        self.assertIn('line 1', str(failure.exception))
        self.assertNotIn(token.decode(), str(failure.exception))


if __name__ == '__main__':
    unittest.main()
