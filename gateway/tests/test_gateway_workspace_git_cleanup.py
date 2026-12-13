"""Owned Git deletion with real object files and controlled Win32 boundaries."""
from contextlib import contextmanager
import ctypes
import errno
import os
from pathlib import Path
import stat
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import test_gateway_workspace_git as fixture
from v14 import workspace_git_retention as retention
from v14.retained_work_control import RetainedWorkError


# Capture the real library before the controlled boundary replaces WinDLL. On
# Windows the fixture must also delete read-only files without temporarily
# changing their attributes (including those shared by a late hard link).
_native = ctypes.WinDLL('kernel32', use_last_error=True) if os.name == 'nt' else None
if _native is not None:
    _native.CreateFileW.argtypes = [ctypes.c_wchar_p, ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p,
                                   ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p]
    _native.CreateFileW.restype = ctypes.c_void_p
    _native.SetFileInformationByHandle.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p, ctypes.c_uint32]
    _native.SetFileInformationByHandle.restype = ctypes.c_int
    _native.CloseHandle.argtypes = [ctypes.c_void_p]
    _native.CloseHandle.restype = ctypes.c_int


def unlink_fixture(path):
    if _native is None:
        path.unlink()
        return
    handle = _native.CreateFileW(str(path), 0x10000, 0, None, 3, 0x00200000, None)
    if handle in (None, ctypes.c_void_p(-1).value):
        raise OSError('The controlled fixture delete handle is unavailable')
    try:
        flags = ctypes.c_uint32(0x11)
        if not _native.SetFileInformationByHandle(handle, 21, ctypes.byref(flags), ctypes.sizeof(flags)):
            raise OSError('The controlled fixture requires atomic read-only deletion')
    finally:
        if not _native.CloseHandle(handle):
            raise OSError('The controlled fixture delete handle did not close')


def denied(code=5):
    error = PermissionError(errno.EACCES, 'Controlled Windows file refusal')
    error.winerror = code
    return error


class KernelFixture:
    """Real files; Windows handle/attribute/disposition responses are substituted."""
    def __init__(self, *, refuse_open=False, refuse_delete=False, file_attributes=None, file_links=None):
        self.handles, self.closed, self.dispositions, self.deleted = {}, [], [], []
        self.refuse_open, self.refuse_delete = refuse_open, refuse_delete
        self.file_attributes, self.file_links = file_attributes, file_links
        self.CreateFileW = Mock(side_effect=self.open)
        self.GetFileInformationByHandle = Mock(side_effect=self.info)
        self.GetFileInformationByHandleEx = Mock(side_effect=self.identity)
        self.GetFileType = Mock(return_value=1)
        self.SetFileInformationByHandle = Mock(side_effect=self.set_info)
        self.CloseHandle = Mock(side_effect=self.close)

    def open(self, name, access, share, security, disposition, flags, template):
        path = Path(name)
        observed = path.lstat()
        directory = stat.S_ISDIR(observed.st_mode)
        if self.refuse_open and not directory:
            return ctypes.c_void_p(-1).value
        # All opens must be non-following and names must deny deletion/rename.
        assert flags & 0x00200000 and not share & 4 and disposition == 3
        assert access == (0x80 if directory else 0x10080)
        assert share == (3 if directory else 0)
        assert bool(flags & 0x02000000) == directory
        handle = len(self.handles) + 1
        attributes = 0x10 if directory else 0x20 | (0 if observed.st_mode & stat.S_IWRITE else 1)
        if stat.S_ISLNK(observed.st_mode):
            attributes |= 0x400
        if not directory and self.file_attributes is not None:
            attributes = self.file_attributes
        self.handles[handle] = dict(path=path, identity=(observed.st_dev, observed.st_ino),
                                    attributes=attributes, links=observed.st_nlink, directory=directory, delete=False)
        return handle

    def info(self, handle, output):
        row = self.handles[handle]
        output._obj.attributes = row['attributes']
        output._obj.links = (self.file_links if not row['directory'] and self.file_links is not None else row['links'])
        return 1

    def identity(self, handle, kind, output, size):
        assert kind == 18 and size == 24
        volume, index = self.handles[handle]['identity']
        output._obj.volume = volume
        output._obj.file_id[:] = index.to_bytes(16, 'little')
        return 1

    def set_info(self, handle, kind, payload, size):
        row = self.handles[handle]
        current = os.lstat(row['path'])
        assert row['identity'] == (current.st_dev, current.st_ino)
        assert not row['directory'] and not stat.S_ISLNK(current.st_mode)
        assert kind == 21 and size == 4 and payload._obj.value == 0x11
        self.dispositions.append((row['path'], payload._obj.value))
        if self.refuse_delete:
            return 0
        row['delete'] = True
        return 1

    def close(self, handle):
        row = self.handles[handle]
        self.closed.append(handle)
        if row['delete']:
            unlink_fixture(row['path'])
            self.deleted.append(row['path'])
        return 1


@contextmanager
def windows_kernel(kernel):
    # Only this module observes a Windows platform. Pathlib and unrelated tests
    # retain the real platform; no global os.name substitution is used.
    platform = SimpleNamespace(name='nt', path=os.path, unlink=os.unlink, remove=os.remove)
    with patch.object(retention, 'os', platform), \
            patch.object(ctypes, 'WinDLL', return_value=kernel, create=True), \
            patch.object(ctypes, 'get_last_error', return_value=5, create=True), \
            patch.object(ctypes, 'WinError', side_effect=denied, create=True):
        yield


class OwnedGitCleanupTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name) / 'owned'
        self.root.mkdir()
        self.target = self.root / 'checkout/.git/objects/pack' / ('pack-' + 'a' * 40 + '.idx')
        self.target.parent.mkdir(parents=True)
        self.target.write_bytes(b'private Git object')
        self.target.chmod(stat.S_IREAD)
        self.identity = retention.file_identity(self.root)

    def remove(self, kernel=None):
        kernel = kernel or KernelFixture()
        with windows_kernel(kernel):
            retention._remove_windows_readonly_object(self.root, self.identity, self.target)
        return kernel

    def test_same_handle_deletes_readonly_without_attributes_before_releasing_ancestors(self):
        kernel = self.remove()
        self.assertFalse(self.target.exists())
        self.assertEqual([(self.target, 0x11)], kernel.dispositions)
        self.assertEqual([self.target], kernel.deleted)
        self.assertEqual(list(reversed(kernel.handles)), kernel.closed)
        self.assertTrue(all(not row['delete'] for row in kernel.handles.values() if row['directory']))

    def test_acl_open_failure_or_nonreadonly_file_never_changes_attributes(self):
        for kernel in (KernelFixture(refuse_open=True), KernelFixture(file_attributes=0x20)):
            with self.subTest(kernel=kernel), self.assertRaises((PermissionError, ValueError)):
                self.remove(kernel)
            self.assertTrue(self.target.exists())
            self.assertEqual([], kernel.dispositions)
            self.assertEqual(list(reversed(kernel.handles)), kernel.closed)

    def test_exclusive_target_needs_no_second_pathname_stat(self):
        kernel = KernelFixture()
        original_stat = Path.lstat
        def guarded_stat(path, *args, **kwargs):
            if path == self.target and any(row['path'] == path for row in kernel.handles.values()):
                raise denied(32)
            return original_stat(path, *args, **kwargs)
        with patch.object(Path, 'lstat', guarded_stat):
            self.remove(kernel)
        self.assertFalse(self.target.exists())

    def test_unavailable_zero_or_changed_128_bit_handle_identity_refuses_mutation(self):
        for failure in ('unavailable', 'zero', 'high_bits'):
            kernel = KernelFixture()
            def native_identity(handle, kind, output, size):
                kernel.identity(handle, kind, output, size)
                if kernel.handles[handle]['path'] != self.target:
                    return 1
                if failure == 'unavailable':
                    return 0
                if failure == 'zero':
                    output._obj.file_id[:] = bytes(16)
                else:
                    output._obj.file_id[15] ^= 1
                return 1
            kernel.GetFileInformationByHandleEx.side_effect = native_identity
            with self.subTest(failure=failure), self.assertRaises((OSError, ValueError)):
                self.remove(kernel)
            self.assertTrue(self.target.exists())
            self.assertEqual([], kernel.dispositions)
            self.assertEqual(list(reversed(kernel.handles)), kernel.closed)

    def test_disposition_refusal_leaves_readonly_and_retains_failure(self):
        kernel = KernelFixture(refuse_delete=True)
        with self.assertRaises(PermissionError):
            self.remove(kernel)
        self.assertEqual([(self.target, 0x11)], kernel.dispositions)
        self.assertTrue(self.target.exists())
        self.assertFalse(self.target.stat().st_mode & stat.S_IWRITE)
        self.assertEqual(list(reversed(kernel.handles)), kernel.closed)

    def test_unsupported_atomic_disposition_retains_readonly_without_fallback(self):
        kernel = KernelFixture(refuse_delete=True)
        unsupported = OSError(errno.ENOTSUP, 'Atomic disposition unsupported')
        unsupported.winerror = 50
        with windows_kernel(kernel), patch.object(ctypes, 'get_last_error', return_value=50), \
                patch.object(ctypes, 'WinError', return_value=unsupported), \
                self.assertRaisesRegex(OSError, 'Atomic disposition unsupported'):
            retention._remove_windows_readonly_object(self.root, self.identity, self.target)
        self.assertEqual([(self.target, 0x11)], kernel.dispositions)
        self.assertTrue(self.target.exists())
        self.assertFalse(self.target.stat().st_mode & stat.S_IWRITE)
        self.assertEqual(list(reversed(kernel.handles)), kernel.closed)

    def test_close_refusal_reports_failure_after_attempting_every_handle(self):
        kernel = KernelFixture()
        def close_with_failure(handle):
            kernel.close(handle)
            return int(kernel.handles[handle]['path'] != self.target)
        kernel.CloseHandle.side_effect = close_with_failure
        with self.assertRaisesRegex(OSError, 'handle did not retire'):
            self.remove(kernel)
        self.assertEqual(list(reversed(kernel.handles)), kernel.closed)
        self.assertTrue(self.root.exists())

    def test_path_outside_git_objects_and_replaced_root_never_open_mutation_handle(self):
        kernel = KernelFixture()
        for identity, target in ((self.identity, self.root / 'checkout/unrelated.txt'),
                                 ([self.identity[0], self.identity[1] + 1], self.target)):
            with self.subTest(target=target), windows_kernel(kernel), self.assertRaises(ValueError):
                retention._remove_windows_readonly_object(self.root, identity, target)
        kernel.CreateFileW.assert_not_called()
        self.assertTrue(self.target.exists())

    def test_hardlink_and_changed_native_link_count_are_refused_without_mutation(self):
        kernel = KernelFixture(file_links=2)
        with self.assertRaises(ValueError):
            self.remove(kernel)
        self.assertEqual([], kernel.dispositions)
        outside = self.root.parent / 'external-hardlink'
        os.link(self.target, outside)
        kernel = KernelFixture()
        with self.assertRaises(ValueError):
            self.remove(kernel)
        kernel.CreateFileW.assert_not_called()
        self.assertEqual(b'private Git object', outside.read_bytes())
        self.assertFalse(outside.stat().st_mode & stat.S_IWRITE)

    def test_late_hardlink_keeps_external_content_and_readonly_attributes(self):
        kernel = KernelFixture()
        outside = self.root.parent / 'late-hardlink'
        def linked_disposition(handle, kind, payload, size):
            # Attribute-only source handles can add links after the observed
            # count. Deleting the owned link must never clear inode attributes.
            os.link(self.target, outside)
            return kernel.set_info(handle, kind, payload, size)
        kernel.SetFileInformationByHandle.side_effect = linked_disposition
        self.remove(kernel)
        self.assertFalse(self.target.exists())
        self.assertEqual(b'private Git object', outside.read_bytes())
        self.assertFalse(outside.stat().st_mode & stat.S_IWRITE)

    def test_reparse_file_or_directory_never_changes_external_attributes(self):
        kernel = KernelFixture(file_attributes=0x421)
        with self.assertRaises(ValueError):
            self.remove(kernel)
        self.assertEqual([], kernel.dispositions)
        kernel = KernelFixture()
        actual_info = kernel.info
        def reparse_parent(handle, output):
            actual_info(handle, output)
            if kernel.handles[handle]['path'] == self.target.parent:
                output._obj.attributes |= 0x400
            return 1
        kernel.GetFileInformationByHandle.side_effect = reparse_parent
        with self.assertRaises(ValueError):
            self.remove(kernel)
        self.assertEqual([], kernel.dispositions)

    def test_real_symlink_file_and_ancestor_keep_external_object_unchanged(self):
        external = self.root.parent / 'external'
        external.mkdir()
        outside = external / self.target.name
        outside.write_bytes(b'outside ownership')
        outside.chmod(stat.S_IREAD)
        self.target.chmod(stat.S_IREAD | stat.S_IWRITE)
        self.target.unlink()
        try:
            self.target.symlink_to(outside)
        except OSError:
            self.skipTest('Creating a real symlink requires host filesystem permission')
        kernel = KernelFixture()
        with self.assertRaises(ValueError):
            self.remove(kernel)
        kernel.CreateFileW.assert_not_called()
        self.target.unlink()
        self.target.parent.rmdir()
        self.target.parent.symlink_to(external, target_is_directory=True)
        kernel = KernelFixture()
        with self.assertRaises(ValueError):
            self.remove(kernel)
        self.assertEqual([], kernel.dispositions)
        self.assertEqual(b'outside ownership', outside.read_bytes())
        self.assertFalse(outside.stat().st_mode & stat.S_IWRITE)

    def test_target_replacement_before_open_is_rejected_before_attribute_change(self):
        kernel = KernelFixture()
        original_open = kernel.open
        retained = self.target.with_suffix('.original')
        def replace_before_open(*args):
            if Path(args[0]) == self.target:
                self.target.chmod(stat.S_IREAD | stat.S_IWRITE)
                self.target.rename(retained)
                self.target.write_bytes(b'substituted object')
                self.target.chmod(stat.S_IREAD)
            return original_open(*args)
        kernel.CreateFileW.side_effect = replace_before_open
        with self.assertRaises(ValueError):
            self.remove(kernel)
        self.assertEqual([], kernel.dispositions)
        self.assertEqual(b'private Git object', retained.read_bytes())
        self.assertEqual(b'substituted object', self.target.read_bytes())

    def test_only_windows_access_denied_from_unlink_enters_attribute_repair(self):
        errors = [(os.unlink, denied(32)), (os.rmdir, denied()), (os.unlink, OSError('other failure'))]
        with patch.object(retention, '_remove_windows_readonly_object') as repair:
            for function, error in errors:
                with self.subTest(function=function, error=error), self.assertRaises(type(error)):
                    retention._readonly_object_failure(self.root, self.identity, function, self.target,
                                                       (type(error), error, None))
            repair.assert_not_called()


class NativeWorkspaceCleanupTests(unittest.TestCase):
    def test_real_git_pack_readonly_failure_retains_plan_then_same_command_finishes(self):
        native = fixture.NativeGitWorkspaceTests('test_crash_between_physical_cleanup_and_sql_purge_retries_durable_plan')
        native.setUp()
        self.addCleanup(native.doCleanups)
        native.start()
        root = native.checkout().parent
        objects = list((native.checkout() / '.git/objects/pack').iterdir())
        self.assertTrue({'.pack', '.idx'} <= {path.suffix for path in objects})
        self.assertTrue(all(not path.stat().st_mode & stat.S_IWRITE for path in objects))
        control, payload = native.removal()
        original = retention.shutil.rmtree
        def windows_readonly(path, *args, **kwargs):
            for child in list(Path(path).rglob('*')):
                if child.is_file() and not child.is_symlink() and not child.stat().st_mode & stat.S_IWRITE:
                    error = denied()
                    if kwargs.get('onerror') is None:
                        raise error
                    kwargs['onerror'](os.unlink, str(child), (type(error), error, None))
            return original(path, *args, **kwargs)
        with patch.object(retention.shutil, 'rmtree', side_effect=windows_readonly), \
                patch.object(retention, '_remove_windows_readonly_object', side_effect=denied()):
            with self.assertRaises(RetainedWorkError) as failure:
                control.remove(native.job['id'], payload)
        self.assertEqual('retained_work_native_cleanup_incomplete', failure.exception.code)
        self.assertTrue(root.exists())
        self.assertIsNotNone(native.store.get(native.job['id']))
        retained = control.read(native.job['id'])['removal_cleanup']
        self.assertEqual(('FAILED', payload['command_id']), (retained['state'], retained['command_id']))
        kernel = KernelFixture()
        with patch.object(retention.shutil, 'rmtree', side_effect=windows_readonly), windows_kernel(kernel):
            result = control.remove(native.job['id'], payload)
        self.assertTrue(result['deleted'])
        self.assertFalse(root.exists())
        self.assertTrue({'.pack', '.idx'} <= {path.suffix for path in kernel.deleted})
        self.assertIsNone(native.store.get(native.job['id']))

    @unittest.skipUnless(os.name == 'nt', 'Native Win32 handle cleanup requires Windows')
    def test_native_windows_deletes_real_git_objects_with_the_original_task_receipt(self):
        native = fixture.NativeGitWorkspaceTests('test_crash_between_physical_cleanup_and_sql_purge_retries_durable_plan')
        native.setUp()
        self.addCleanup(native.doCleanups)
        native.start()
        root = native.checkout().parent
        objects = [path for path in (native.checkout() / '.git/objects/pack').iterdir()
                   if path.suffix in {'.pack', '.idx'}]
        self.assertEqual({'.pack', '.idx'}, {path.suffix for path in objects})
        self.assertTrue(all(not path.stat().st_mode & stat.S_IWRITE for path in objects))
        control, payload = native.removal()
        with patch.object(retention, '_remove_windows_readonly_object',
                          wraps=retention._remove_windows_readonly_object) as native_cleanup:
            self.assertTrue(control.remove(native.job['id'], payload)['deleted'])
        self.assertTrue({'.pack', '.idx'} <= {Path(call.args[2]).suffix for call in native_cleanup.call_args_list})
        self.assertFalse(root.exists())
        self.assertIsNone(native.store.get(native.job['id']))
