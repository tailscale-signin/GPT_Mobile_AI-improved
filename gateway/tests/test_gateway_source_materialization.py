"""Pinned Git archive bytes, attributes, and unchanged expansion/sandbox bounds."""
from contextlib import contextmanager
import io
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import threading
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import engineering_validation as validation


class SourceMaterializationTests(unittest.TestCase):
    @contextmanager
    def repository(self, files):
        environment = {key: value for key, value in os.environ.items() if not key.upper().startswith('GIT_')}
        environment.update(GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            repository = root / 'repository'
            repository.mkdir()
            for relative, content in files.items():
                target = repository / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(content)
            def git(*arguments):
                return subprocess.check_output(['git', '-C', str(repository), *arguments],
                                               env=environment, stderr=subprocess.PIPE)
            git('init', '-q')
            git('add', '.')
            git('-c', 'user.name=Source Fixture', '-c', 'user.email=fixture@example.invalid',
                '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Pinned source')
            head = git('rev-parse', 'HEAD').decode().strip()
            destination = root / 'materialized'
            destination.mkdir()
            yield repository, destination, {'data': {'head_sha': head}}, git

    def assert_checkout_bytes(self, checkout, expected):
        observed = {str(path.relative_to(checkout)).replace(os.sep, '/'): path.read_bytes()
                    for path in checkout.rglob('*') if path.is_file()}
        self.assertEqual(set(expected), set(observed))
        for relative, content in expected.items():
            actual = observed[relative]
            # A mismatch must not spend the suite deadline diffing a large byte payload.
            self.assertTrue(content == actual,
                            f'{relative}: pinned bytes differ (expected {len(content)}, observed {len(actual)})')

    def test_compressed_transport_preserves_all_pinned_files_beyond_raw_tar_allowance(self):
        files = {'source.py': b'print("pinned source")\n' * 2000,
                 'nested/data.txt': b'bounded fixture\n' * 1000, 'empty.txt': b''}
        with self.repository(files) as (repository, destination, job, git):
            self.assertGreater(len(git('archive', '--format=tar', job['data']['head_sha'])), 8192)
            # A working-tree edit and a configured compressor cannot replace the pinned source.
            (repository / 'source.py').write_text('uncommitted replacement')
            git('config', 'tar.tar.gz.command', 'unapproved-compressor-must-not-run')
            with patch.object(validation, 'MAX_SOURCE_ARCHIVE_BYTES', 8192):
                checkout = validation.materialize_checkout(job, repository / '.git', [], destination, None)
            self.assertLessEqual((destination / 'source.tar.gz').stat().st_size, 8192)
            self.assert_checkout_bytes(checkout, files)
            self.assertEqual(b'unapproved-compressor-must-not-run\n', git('config', 'tar.tar.gz.command'))

    def test_mirror_eol_defaults_cannot_change_pinned_lf_binary_or_explicit_raw_bytes(self):
        files = {'script.sh': b'#!/bin/sh\nprintf pinned\n',
                 'binary.bin': b'\x00binary\r\nbytes\n', 'literal.txt': b'explicit raw\r\n',
                 '.gitattributes': b'*.sh text\nliteral.txt -text\n'}
        for autocrlf in ('true', 'false'):
            with self.subTest(autocrlf=autocrlf), self.repository(files) as (repository, destination, job, git):
                git('config', 'core.autocrlf', autocrlf)
                git('config', 'core.eol', 'crlf')
                checkout = validation.materialize_checkout(job, repository / '.git', [], destination, None)
                self.assert_checkout_bytes(checkout, files)
                self.assertEqual((autocrlf + '\n').encode(), git('config', 'core.autocrlf'))
                self.assertEqual(b'crlf\n', git('config', 'core.eol'))

    def test_explicit_pinned_archive_eol_and_export_attributes_remain_honored(self):
        files = {'explicit.txt': b'pinned EOL\n', 'omitted.txt': b'not exported\n',
                 'expanded.txt': b'$Format:%H$\n',
                 '.gitattributes': b'explicit.txt text eol=crlf\nomitted.txt export-ignore\nexpanded.txt export-subst\n'}
        with self.repository(files) as (repository, destination, job, git):
            git('config', 'core.autocrlf', 'true')
            git('config', 'core.eol', 'crlf')
            checkout = validation.materialize_checkout(job, repository / '.git', [], destination, None)
            expected = {name: content for name, content in files.items() if name != 'omitted.txt'}
            expected['explicit.txt'] = b'pinned EOL\r\n'
            expected['expanded.txt'] = (job['data']['head_sha'] + '\n').encode()
            self.assert_checkout_bytes(checkout, expected)

    def test_candidate_patch_applies_only_after_pinned_archive_admission(self):
        with self.repository({'source.py': b'pinned', 'remove.txt': b'obsolete'}) as (repository, destination, job, _):
            changes = [{'path': 'source.py', 'content': 'patched', 'mode': '100755'},
                       {'path': 'remove.txt', 'content': None}, {'path': 'new.txt', 'content': 'new'}]
            checkout = validation.materialize_checkout(job, repository / '.git', changes, destination, None)
            self.assertEqual(b'patched', (checkout / 'source.py').read_bytes())
            self.assertEqual(b'new', (checkout / 'new.txt').read_bytes())
            self.assertFalse((checkout / 'remove.txt').exists())
            if os.name != 'nt':
                self.assertEqual(0o755, (checkout / 'source.py').stat().st_mode & 0o777)

    def test_compressed_transport_still_stops_at_its_byte_bound(self):
        with self.repository({'random.bin': os.urandom(32768)}) as (repository, destination, job, _):
            with patch.object(validation, 'MAX_SOURCE_ARCHIVE_BYTES', 1024), \
                    self.assertRaisesRegex(ValueError, 'Validation output exceeded its byte budget'):
                validation.materialize_checkout(job, repository / '.git', [], destination, None)
            self.assertLessEqual((destination / 'source.tar.gz').stat().st_size, 1024)
            self.assertFalse((destination / 'checkout').exists())

    def test_compressible_payload_cannot_bypass_expanded_content_bound(self):
        with self.repository({'large.txt': b'0' * 65536}) as (repository, destination, job, _):
            with patch.object(validation, 'MAX_SOURCE_EXPANDED_BYTES', 4096), \
                    self.assertRaisesRegex(ValueError, 'Expanded repository exceeds the validation budget'):
                validation.materialize_checkout(job, repository / '.git', [], destination, None)
            self.assertLess((destination / 'source.tar.gz').stat().st_size, 4096)
            self.assertEqual([], list((destination / 'checkout').iterdir()))

    def test_members_are_bounded_before_any_extraction(self):
        with self.repository({'a': b'a', 'b': b'b', 'c': b'c'}) as (repository, destination, job, _):
            with patch.object(validation, 'MAX_SOURCE_MEMBERS', 2), \
                    self.assertRaisesRegex(ValueError, 'Expanded repository exceeds the validation budget'):
                validation.materialize_checkout(job, repository / '.git', [], destination, None)
            self.assertEqual([], list((destination / 'checkout').iterdir()))

    def test_unsafe_paths_links_and_devices_remain_rejected_before_extraction(self):
        members = []
        for name in ('../escaped', '/absolute', 'C:/absolute', 'C:relative', r'..\\escaped', '.git/config', '.GIT/config'):
            members.append(tarfile.TarInfo(name))
        for kind in (tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.CHRTYPE):
            member = tarfile.TarInfo('linked')
            member.type, member.linkname = kind, 'safe.txt'
            members.append(member)
        for unsafe in members:
            with self.subTest(name=unsafe.name, kind=unsafe.type), tempfile.TemporaryDirectory() as directory:
                raw = io.BytesIO()
                with tarfile.open(fileobj=raw, mode='w:gz') as archive:
                    archive.addfile(tarfile.TarInfo('safe.txt'), io.BytesIO())
                    archive.addfile(unsafe)
                def archive_command(argv, cwd, timeout, maximum, destination):
                    destination.write(raw.getvalue())
                    return {'exit_code': 0}
                root = Path(directory)
                with patch.object(validation, 'run_bounded', side_effect=archive_command), \
                        self.assertRaisesRegex(ValueError, 'unsafe path or link'):
                    validation.materialize_checkout({'data': {'head_sha': 'a' * 40}}, root, [], root, None)
                self.assertEqual([], list((root / 'checkout').iterdir()))

    def test_cancelled_materialization_does_not_start_a_process(self):
        with tempfile.TemporaryDirectory() as directory:
            stopped = threading.Event()
            stopped.set()
            with patch.object(validation.subprocess, 'Popen') as start, self.assertRaises(InterruptedError):
                validation.materialize_checkout({'data': {'head_sha': 'a' * 40}}, Path(directory), [],
                                                Path(directory), stopped)
            start.assert_not_called()


if __name__ == '__main__':
    unittest.main()
