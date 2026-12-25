import base64
import copy
import json
from pathlib import Path
import sys
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering_backend import blob_sha
from v14.engineering_workspace import act
from v14.execution_binding import canonical
from v14.workspace_discovery import instruction, tools
from v14.workspace_repository_assets import remote


class RepositoryAssetsTests(unittest.TestCase):
    def setUp(self):
        self.sources = {
            '.gitmodules': '[submodule "library"]\n path = vendor/library\n url = https://user:PRIVATE_PASSWORD@example.org/lib.git?token=PRIVATE_QUERY#PRIVATE_FRAGMENT\n update = !PRIVATE_COMMAND\n',
            '.lfsconfig': '[lfs]\n url = https://user:PRIVATE_PASSWORD@example.org/lfs?token=PRIVATE_QUERY\n',
            '.gitattributes': '*.bin filter=lfs diff=lfs merge=lfs -text\nassets/*.png filter=lfs\n',
            'assets/.gitattributes': 'skip.bin -filter\n',
            'assets/data.bin': 'version https://git-lfs.github.com/spec/v1\noid sha256:' + 'b' * 64 + '\nsize 123456789\n',
            'package.json': json.dumps({'dependencies': {'safe': '^1.0', 'private': 'git+https://user:PRIVATE_PASSWORD@example.org/lib.git?PRIVATE_QUERY#PRIVATE_FRAGMENT'},
                                       'devDependencies': {'test-only': '~2.0'}}),
            'pyproject.toml': '[project]\nname = "sample"\ndependencies = ["core>=1", "download @ https://user:PRIVATE_PASSWORD@example.org/pkg.whl?PRIVATE_QUERY#PRIVATE_FRAGMENT"]\n[project.optional-dependencies]\ndependencies = ["extra==2"]\n',
            'build.gradle.kts': 'exec { commandLine("DO_NOT_EXECUTE") }\n',
            'README.md': 'Repository documentation\n'}
        self.job = {'id': 'assets-job', 'principal': 'owner', 'request': {'repository': 'owner/repo'},
                    'data': {'head_sha': 'a' * 40, 'tree': {}, 'files': {}}}
        self.cancel = threading.Event()
        self.store = SimpleNamespace(assert_claim=Mock())
        self.backend = SimpleNamespace(private_artifacts=SimpleNamespace(store=self.store),
            root=lambda job: 'https://api.github.com/repos/owner/repo', api=Mock(side_effect=self.read_blob),
            cancellation=lambda job: self.cancel)
        self.refresh()
        self.job['data']['tree']['vendor/library'] = {'mode': '160000', 'sha': 'd' * 40}
        self.job['data']['tree']['vendor/orphan'] = {'mode': '160000', 'sha': 'e' * 40}

    def refresh(self):
        self.job['data']['tree'].update({path: {'mode': '100644', 'sha': blob_sha(value)} for path, value in self.sources.items()})
        self.job['data']['files'] = {}

    def read_blob(self, path, **kwargs):
        self.assertEqual(self.job['id'], kwargs['job']['id'])
        for value in self.sources.values():
            if path == self.backend.root(self.job) + '/git/blobs/' + blob_sha(value):
                return {'encoding': 'base64', 'size': len(value.encode()), 'content': base64.b64encode(value.encode()).decode()}
        self.fail('Unexpected request beyond exact source blobs: ' + path)

    def run_action(self, operation, **arguments):
        return act(self.backend, self.job, dict(action='repository_assets', head_sha='a' * 40, operation=operation, **arguments))

    def test_native_discovery_and_inventory_identify_exact_source_without_fetching(self):
        self.assertIn('repository_assets', tools(self.job)['actions'])
        self.assertIn('lfs_pointer', instruction(self.job))
        result = self.run_action('inventory')
        rows = {row['path']: row for row in result['items']}
        self.assertEqual('submodule', rows['vendor/library']['kind'])
        self.assertEqual('d' * 40, rows['vendor/library']['object_sha'])
        self.assertEqual('dependency_manifest', rows['package.json']['kind'])
        self.assertEqual('lfs_attributes', rows['assets/.gitattributes']['kind'])
        self.assertNotIn('assets/data.bin', rows)  # Contents must be inspected separately.
        self.assertNotIn('README.md', rows)
        self.assertFalse(result['external_content_read'])
        self.assertFalse(result['execution_authority'])
        self.backend.api.assert_not_called()
        self.assertEqual(2, self.store.assert_claim.call_count)

    def test_submodule_gitlinks_configurations_and_credentials_remain_distinct(self):
        self.sources['.gitmodules'] += '[submodule "missing"]\n path = vendor/missing\n url = ../related.git?PRIVATE_QUERY\n'
        self.refresh()
        result = self.run_action('submodules')
        rows = {row['path']: row for row in result['items']}
        linked, missing, orphan = (rows[path] for path in ('vendor/library', 'vendor/missing', 'vendor/orphan'))
        self.assertEqual('d' * 40, linked['commit_sha'])
        self.assertTrue(linked['configuration_observed'])
        self.assertTrue(linked['custom_update_defined'])
        self.assertTrue(linked['location']['credentials_omitted'])
        self.assertFalse(missing['gitlink_observed'])
        self.assertEqual('../related.git', missing['location']['path'])
        self.assertFalse(orphan['configuration_observed'])
        self.assertTrue(orphan['gitlink_observed'])
        self.assertNotIn('PRIVATE_', canonical(result))
        self.assertEqual(1, self.backend.api.call_count)

    def test_lfs_rules_configuration_and_pointer_never_download_external_objects(self):
        rules = self.run_action('lfs_attributes', path='.gitattributes')['items']
        self.assertEqual(['*.bin', 'assets/*.png'], [row['pattern'] for row in rules])
        self.assertTrue(all(not row['resolved_file_match'] for row in rules))
        override = self.run_action('lfs_attributes', path='assets/.gitattributes')['items'][0]
        self.assertEqual('-filter', override['filter'])
        config = self.run_action('lfs_configuration', path='.lfsconfig')
        self.assertNotIn('PRIVATE_', canonical(config))
        row = self.run_action('lfs_pointer', path='assets/data.bin')['items'][0]
        self.assertEqual('LFS_POINTER_IDENTIFIED', row['status'])
        self.assertEqual('b' * 64, row['oid_sha256'])
        self.assertEqual(123456789, row['object_bytes'])
        self.assertFalse(row['external_content_read'])
        self.assertTrue(all('/git/blobs/' in call.args[0] for call in self.backend.api.call_args_list))

    def test_invalid_or_oversized_lfs_pointers_cannot_become_verified_objects(self):
        original = self.sources['assets/data.bin']
        cases = [original + 'size 456\n', original.replace('size 123456789', 'size -1'),
                 original.replace('sha256:', 'sha1:'), original + 'ext-1-big ' + 'x' * 1024 + '\n']
        for value in cases:
            with self.subTest(value=value[:100]):
                self.sources['assets/data.bin'] = value
                self.refresh()
                self.assertEqual('MALFORMED_LFS_POINTER', self.run_action('lfs_pointer', path='assets/data.bin')['items'][0]['status'])
        self.assertEqual('NOT_LFS_POINTER', self.run_action('lfs_pointer', path='README.md')['items'][0]['status'])

    def test_static_dependencies_keep_groups_and_sanitize_direct_remote_references(self):
        npm = self.run_action('manifest', path='package.json')
        rows = {row['package']: row for row in npm['items'][1:]}
        self.assertEqual('^1.0', rows['safe']['specification']['value'])
        self.assertEqual('devDependencies', rows['test-only']['group'])
        self.assertEqual('example.org', rows['private']['specification']['location']['host'])
        python = self.run_action('manifest', path='pyproject.toml')
        rows = {row['package']: row for row in python['items'][1:]}
        self.assertEqual('dependencies', rows['core']['group'])
        self.assertEqual('optional-dependencies.dependencies', rows['extra']['group'])
        self.assertEqual('example.org', rows['download']['specification']['location']['host'])
        self.assertNotIn('PRIVATE_', canonical([npm, python]))
        self.assertTrue(all(not row['resolved_or_installed'] for row in npm['items'] + python['items']))

    def test_ambiguous_urls_and_local_drives_cannot_reflect_private_authority_as_a_location(self):
        for value in ('https:user:PRIVATE_PASSWORD@example.org/repo.git',
                      'SSH:user:PRIVATE_PASSWORD@example.org/repo.git',
                      'https://PRIVATE_TOKEN%40example.org/repo.git',
                      'git+https://PRIVATE_TOKEN%3Asecret%40example.org/repo.git',
                      'https://user:PRIVATE_PASSWORD@bad_host/repo.git',
                      'C:\\PRIVATE_PASSWORD\\repository', 'C:/PRIVATE_PASSWORD/repository',
                      'C:PRIVATE_PASSWORD/repository', 'C:PRIVATE_PASSWORD', 'c:PRIVATE_PASSWORD/repository'):
            with self.subTest(value=value):
                result = remote(value)
                self.assertIn(result['kind'], {'INVALID_DECLARATION', 'UNSUPPORTED_OR_LOCAL_REFERENCE'})
                self.assertNotIn('PRIVATE_', canonical(result))
        self.assertEqual('example.org', remote('git@example.org:org/repo.git')['host'])
        self.assertEqual('::1', remote('ssh://git@[::1]:2222/org/repo.git')['host'])
        self.sources['.gitmodules'] = '[submodule "library"]\npath=vendor/library\nurl=https:user:PRIVATE_PASSWORD@example.org/repo.git\n'
        self.refresh()
        result = self.run_action('submodules')
        self.assertNotIn('PRIVATE_', canonical(result))
        self.sources['.gitmodules'] = '[submodule "library"]\npath=vendor/library\nurl=C:PRIVATE_PASSWORD/repository\n'
        self.refresh()
        result = self.run_action('submodules')
        self.assertNotIn('PRIVATE_', canonical(result))

    def test_nonstring_operation_is_rejected_before_any_source_read(self):
        for operation in ([], {}, None, 1, True):
            with self.subTest(operation=operation), self.assertRaisesRegex(ValueError, 'named repository'):
                self.run_action(operation)
        self.backend.api.assert_not_called()

    def test_dynamic_and_unparsed_manifests_keep_explicit_incomplete_coverage(self):
        self.sources['pyproject.toml'] = '[project]\nname="sample"\ndynamic=["dependencies"]\n[tool.poetry.dependencies]\npython="^3.11"\n'
        self.refresh()
        result = self.run_action('manifest', path='pyproject.toml')['items']
        self.assertEqual(1, len(result))
        self.assertEqual('PEP621_DECLARATIONS_ONLY', result[0]['coverage'])
        self.assertEqual(['dependencies'], result[0]['dynamic_dependency_fields'])
        gradle = self.run_action('manifest', path='build.gradle.kts')['items'][0]
        self.assertEqual('MANIFEST_IDENTIFIED', gradle['status'])
        self.assertEqual('SOURCE_INSPECTION_REQUIRED', gradle['parser_status'])
        self.assertNotIn('DO_NOT_EXECUTE', canonical(gradle))

    def test_duplicate_ambiguous_or_escaping_declarations_are_rejected(self):
        originals = copy.deepcopy(self.sources)
        for path, body in [
            ('package.json', '{"dependencies":{"x":"1","x":"2"}}'),
            ('package.json', '{"dependencies":{"x":{"script":"evil"}}}'),
            ('.gitmodules', '[submodule "x"]\npath = ../escape\nurl=https://example.org/x\n'),
            ('.gitmodules', '[submodule "x"]\npath=vendor/x\n[submodule "y"]\npath=vendor/x\n'),
            ('.lfsconfig', '[DEFAULT]\nurl=https://example.org/private\n[lfs]\n')]:
            with self.subTest(path=path, body=body):
                self.sources = dict(originals, **{path: body})
                self.refresh()
                operation = 'manifest' if path == 'package.json' else 'submodules' if path == '.gitmodules' else 'lfs_configuration'
                with self.assertRaises(ValueError):
                    self.run_action(operation, **({} if operation == 'submodules' else {'path': path}))

    def test_inventory_pages_cover_many_modules_with_a_byte_bounded_result(self):
        for number in range(1501):
            self.job['data']['tree']['modules/' + str(number) + '/package.json'] = {'mode': '100644', 'sha': 'c' * 40}
        expected = {path for path in self.job['data']['tree'] if path.endswith('package.json')}
        seen, offset = set(), 0
        while True:
            result = self.run_action('inventory', offset=offset)
            self.assertLessEqual(len(canonical(result).encode()), 12000)
            seen.update(row['path'] for row in result['items'] if row['path'].endswith('package.json'))
            if result['next_offset'] is None:
                break
            self.assertGreater(result['next_offset'], offset)
            offset = result['next_offset']
        self.assertEqual(expected, seen)
        self.backend.api.assert_not_called()

    def test_unpinned_inputs_cached_blob_changes_and_symlinks_cannot_be_inspected(self):
        with self.assertRaises(ValueError):
            act(self.backend, self.job, {'action': 'repository_assets', 'head_sha': 'f' * 40})
        with self.assertRaises(ValueError):
            self.run_action('manifest', path='package.json', url='https://attacker.example')
        with self.assertRaises(ValueError):
            self.run_action('manifest', path='../package.json')
        self.job['data']['tree']['symlink'] = {'mode': '120000', 'sha': 'b' * 40}
        with self.assertRaises(ValueError):
            self.run_action('lfs_pointer', path='symlink')
        self.run_action('manifest', path='package.json')
        self.job['data']['files']['package.json']['content'] = '{}'
        with self.assertRaisesRegex(ValueError, 'pinned tree'):
            self.run_action('manifest', path='package.json')

    def test_cancelled_and_retired_execution_cannot_deliver_repository_details(self):
        self.cancel.set()
        with self.assertRaises(InterruptedError):
            self.run_action('inventory')
        self.backend.api.assert_not_called()
        self.cancel.clear()
        self.store.assert_claim.side_effect = [None, ValueError('lease changed')]
        with self.assertRaisesRegex(ValueError, 'lease changed'):
            self.run_action('manifest', path='package.json')
        self.assertEqual(1, self.backend.api.call_count)


if __name__ == '__main__':
    unittest.main()
