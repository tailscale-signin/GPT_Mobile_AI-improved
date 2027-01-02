"""Verified installation behavior with real streams/state and no model downloads."""
import hashlib
import json
import os
from pathlib import Path
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import httpx

from v14 import image_download, image_market
from v14.image_catalog import Asset
from v14.image_comfy import ImageError
from v14.image_market_state import asset_target, file_observation, model_directory, read_state, state_path, write_state
from v14.image_catalog import discover_models
from v14.image_model_profiles import read_profiles
from v14.state_lock import StateDirectoryLock


class VerifiedImageDownloads(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.target = Path(directory.name) / 'test.safetensors'
        self.payload = b'verified image weights' * 100
        self.digest = hashlib.sha256(self.payload).hexdigest()
        self.real_client = httpx.Client

    def client(self, handler):
        return patch.object(image_download.httpx, 'Client',
                            side_effect=lambda **kw: self.real_client(transport=httpx.MockTransport(handler), **kw))

    def test_resume_uses_exact_range_and_verifies_complete_file(self):
        self.target.with_suffix('.partial').write_bytes(self.payload[:50])
        def serve(request):
            self.assertEqual(request.headers['range'], 'bytes=50-')
            return httpx.Response(206, content=self.payload[50:],
                                  headers={'Content-Range': f'bytes 50-{len(self.payload)-1}/{len(self.payload)}'})
        updates = []
        with self.client(serve):
            image_download.verified_download('https://huggingface.co/model', self.digest, self.target, updates.append)
        self.assertEqual(self.target.read_bytes(), self.payload)
        self.assertFalse(self.target.with_suffix('.partial').exists())
        self.assertEqual(updates[-1].progress, dict(downloadedBytes=len(self.payload), totalBytes=len(self.payload), phase='complete'))

    def test_full_response_does_not_append_to_saved_prefix(self):
        self.target.with_suffix('.partial').write_bytes(b'obsolete prefix')
        with self.client(lambda _: httpx.Response(200, content=self.payload)):
            image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertEqual(self.target.read_bytes(), self.payload)

    def test_invalid_range_never_activates_or_changes_prefix(self):
        partial = self.target.with_suffix('.partial')
        partial.write_bytes(b'prefix')
        with self.client(lambda _: httpx.Response(206, content=b'bad', headers={'Content-Range': 'bytes 0-2/3'})):
            with self.assertRaises(ValueError):
                image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertFalse(self.target.exists())
        self.assertEqual(partial.read_bytes(), b'prefix')

    def test_pause_before_atomic_activation_preserves_verified_partial(self):
        def progress(update):
            if update.progress['phase'] == 'complete':
                raise InterruptedError()
        with self.client(lambda _: httpx.Response(200, content=self.payload)):
            with self.assertRaises(InterruptedError):
                image_download.verified_download('https://huggingface.co/model', self.digest, self.target, progress)
        self.assertFalse(self.target.exists())
        self.assertEqual(self.target.with_suffix('.partial').read_bytes(), self.payload)
        with patch.object(image_download.httpx, 'Client', side_effect=AssertionError('Must not redownload verified bytes')):
            image_download.verified_download('https://unused', self.digest, self.target, lambda _: None)
        self.assertEqual(self.target.read_bytes(), self.payload)

    def test_pause_during_existing_file_verification_retains_original(self):
        self.target.write_bytes(self.payload)
        def pause(_):
            raise InterruptedError()
        with self.assertRaises(InterruptedError):
            image_download.verified_download('https://unused', self.digest, self.target, pause)
        self.assertEqual(self.target.read_bytes(), self.payload)

    def test_existing_file_mutation_after_hash_is_never_verified(self):
        self.target.write_bytes(self.payload)
        calls = 0
        def mutate(update):
            nonlocal calls
            if update.progress['phase'] == 'verifying':
                calls += 1
                if calls == 2:
                    self.target.write_bytes(b'x' * len(self.payload))
        with self.assertRaises(image_download.DownloadError) as error:
            image_download.verified_download('https://unused', self.digest, self.target, mutate)
        self.assertEqual(error.exception.code, 'IMAGE_DOWNLOAD_CHANGED')
        self.assertEqual(self.target.read_bytes(), b'x' * len(self.payload))

    def test_cached_component_rewrite_with_identical_stat_is_rejected(self):
        self.target.write_bytes(self.payload)
        before = self.target.lstat()
        with self.target.open('rb') as stream:
            handle = os.fstat(stream.fileno())
        changed = b'x' * len(self.payload)
        events = []

        def rewrite(update):
            events.append(update.progress['phase'])
            if len(events) == 2:
                self.target.write_bytes(changed)

        # Both Windows clocks can return the original tick after an in-place edit.
        with patch.object(Path, 'lstat', return_value=before), \
             patch.object(os, 'fstat', return_value=handle), \
             self.assertRaises(image_download.DownloadError) as error:
            image_download.verified_download('https://unused', self.digest, self.target, rewrite)
        self.assertEqual(error.exception.code, 'IMAGE_DOWNLOAD_CHANGED')
        self.assertEqual(events[:2], ['verifying', 'verifying'])
        self.assertEqual(self.target.read_bytes(), changed)

    def test_partial_replacement_after_hash_is_never_activated(self):
        partial = self.target.with_suffix('.partial')
        partial.write_bytes(self.payload)
        def replace(update):
            if update.progress['phase'] == 'complete':
                replacement = partial.with_suffix('.replacement')
                replacement.write_bytes(b'x' * len(self.payload))
                replacement.replace(partial)
        with self.assertRaises(image_download.DownloadError) as error:
            image_download.verified_download('https://unused', self.digest, self.target, replace)
        self.assertEqual(error.exception.code, 'IMAGE_DOWNLOAD_CHANGED')
        self.assertFalse(self.target.exists())

    def windows_handle(self, changes):
        # Simulate Windows fstat exposing ChangeTime while path stat has CreationTime.
        original = image_download.os.fstat
        def read(fd):
            info = original(fd)
            fields = {name: getattr(info, name) for name in
                      ('st_mode', 'st_nlink', 'st_size', 'st_ino', 'st_dev', 'st_mtime_ns')}
            birth = getattr(info, 'st_birthtime_ns', info.st_ctime_ns) if image_download.os.name == 'nt' else info.st_ctime_ns
            return SimpleNamespace(**fields, st_birthtime_ns=birth, st_ctime_ns=birth + next(changes))
        return patch.object(image_download.os, 'fstat', side_effect=read)

    def test_windows_birth_and_change_clocks_stay_distinct_across_rename(self):
        self.target.with_suffix('.partial').write_bytes(self.payload)
        with patch.object(image_download, '_WINDOWS', True), self.windows_handle(iter([100, 100, 100, 200])):
            observation = image_download.verified_download('https://unused', self.digest, self.target, lambda _: None)
        self.assertEqual(file_observation(self.target, self.digest), observation)

    def test_windows_change_clock_still_detects_mutation_before_activation(self):
        partial = self.target.with_suffix('.partial')
        partial.write_bytes(self.payload)
        for times in ([100, 200], [100, 100, 200]):
            with self.subTest(times=times), patch.object(image_download, '_WINDOWS', True), self.windows_handle(iter(times)):
                with self.assertRaises(image_download.DownloadError) as error:
                    image_download.verified_download('https://unused', self.digest, self.target, lambda _: None)
                self.assertEqual('IMAGE_DOWNLOAD_CHANGED', error.exception.code)
                self.assertFalse(self.target.exists())

    def test_download_returns_observation_bound_to_verified_file(self):
        with self.client(lambda _: httpx.Response(200, content=self.payload)):
            observation = image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertEqual(observation, file_observation(self.target, self.digest))
        self.target.write_bytes(b'x' * len(self.payload))
        self.assertNotEqual(observation, file_observation(self.target, self.digest))

    def test_size_preflight_rejects_before_writing_model_bytes(self):
        with self.client(lambda _: httpx.Response(200, content=self.payload)), \
             patch.object(image_download.shutil, 'disk_usage', return_value=SimpleNamespace(free=1)):
            with self.assertRaises(image_download.DownloadError) as error:
                image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertEqual(error.exception.code, 'IMAGE_STORAGE_LOW')
        self.assertFalse(self.target.exists())
        self.assertFalse(self.target.with_suffix('.partial').exists())

    def test_ignored_range_low_storage_keeps_prefix_for_a_later_resume(self):
        partial = self.target.with_suffix('.partial')
        prefix = self.payload[:50]
        partial.write_bytes(prefix)
        with self.client(lambda _: httpx.Response(200, content=self.payload)), \
             patch.object(image_download.shutil, 'disk_usage', return_value=SimpleNamespace(free=1)):
            with self.assertRaises(image_download.DownloadError) as error:
                image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertEqual(error.exception.code, 'IMAGE_STORAGE_LOW')
        self.assertFalse(self.target.exists())
        self.assertTrue(partial.exists())
        self.assertEqual(partial.read_bytes(), prefix)

        def resume(request):
            self.assertEqual(request.headers['range'], 'bytes=50-')
            return httpx.Response(206, content=self.payload[50:],
                                  headers={'Content-Range': f'bytes 50-{len(self.payload)-1}/{len(self.payload)}'})
        with self.client(resume), \
             patch.object(image_download.shutil, 'disk_usage', return_value=SimpleNamespace(free=10**9)):
            observation = image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertEqual(self.target.read_bytes(), self.payload)
        self.assertFalse(partial.exists())
        self.assertEqual(observation, file_observation(self.target, self.digest))

    def test_bad_digest_discards_only_incomplete_download(self):
        with self.client(lambda _: httpx.Response(200, content=b'wrong bytes')):
            with self.assertRaises(image_download.DownloadError) as error:
                image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertEqual(error.exception.code, 'IMAGE_DOWNLOAD_VERIFICATION_FAILED')
        self.assertFalse(self.target.exists())
        self.assertFalse(self.target.with_suffix('.partial').exists())

    def test_changed_existing_model_is_preserved(self):
        self.target.write_bytes(b'custom model')
        with self.assertRaises(ValueError):
            image_download.verified_download('https://unused', self.digest, self.target, lambda _: None)
        self.assertEqual(self.target.read_bytes(), b'custom model')

    def test_publisher_permission_failure_is_distinct_from_network_failure(self):
        with self.client(lambda _: httpx.Response(403)):
            with self.assertRaises(image_download.DownloadError) as error:
                image_download.verified_download('https://huggingface.co/model', self.digest, self.target, lambda _: None)
        self.assertEqual(error.exception.code, 'IMAGE_DOWNLOAD_PERMISSION')


class ImageInstallRecovery(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        # The worker expands Windows short names such as RUNNER~1 before deriving asset paths.
        self.root = Path(directory.name).resolve()
        base = model_directory(self.root)
        base.mkdir(parents=True)
        (base.parent / 'main.py').touch()
        def asset(name):
            payload = name.encode()
            return Asset('test/fixture', name, name, hashlib.sha256(payload).hexdigest())
        self.first = asset('diffusion_models/first.safetensors')
        self.second = asset('diffusion_models/second.safetensors')
        self.encoder = asset('text_encoders/shared.safetensors')
        self.vae = asset('vae/shared.safetensors')
        def spec(name, weights):
            return dict(name=name, family='qwen', speed='Quality', memory='Unverified', license='Test',
                        assets=(weights, self.encoder, self.vae))
        self.specs = {'first': spec('First', self.first), 'second': spec('Second', self.second)}
        self.addCleanup(patch.stopall)
        patch.object(image_market, 'CATALOG', self.specs).start()
        self.addCleanup(image_market.stop, self.root)

    def download(self, url, digest, target, report):
        report(image_download.DownloadProgress('Downloading fixture', downloaded=10, total=20))
        target.parent.mkdir(parents=True, exist_ok=True)
        if not target.exists():
            target.write_bytes(target.relative_to(model_directory(self.root)).as_posix().encode())
        self.assertEqual(hashlib.sha256(target.read_bytes()).hexdigest(), digest)
        return file_observation(target, digest)

    def wait_worker(self):
        deadline = time.monotonic() + 3
        while time.monotonic() < deadline:
            with image_market._guard:
                active = image_market._active.get(str(self.root.resolve()))
            if not active:
                return
            active['thread'].join(.02)
        self.fail('Installer did not finish')

    def install(self, key):
        with patch.object(image_market, 'verified_download', side_effect=self.download):
            image_market.install(self.root, key, lambda: True)
            self.wait_worker()

    def row(self, key, models=None):
        return next(x for x in image_market.catalog(self.root, models) if x['id'] == key)

    def test_receipts_are_retained_per_model_and_invalidated_after_change(self):
        self.install('first')
        self.install('second')
        self.assertEqual(set(read_state(self.root)), {'first', 'second'})
        self.assertTrue(self.row('first')['verified'])
        self.assertTrue(self.row('second')['verified'])
        asset_target(self.root, self.first).write_bytes(b'changed model')
        self.assertFalse(self.row('first')['verified'])
        self.assertFalse(self.row('first')['removable'])
        self.assertTrue(self.row('second')['verified'])

    def test_failed_install_is_not_lost_when_another_model_is_installed(self):
        with patch.object(image_market, 'verified_download', side_effect=image_download.DownloadError('IMAGE_STORAGE_LOW', 'Free storage')):
            image_market.install(self.root, 'first', lambda: True)
            self.wait_worker()
        self.install('second')
        self.assertEqual(self.row('first')['state'], 'failed')
        self.assertEqual(self.row('first')['failureCode'], 'IMAGE_STORAGE_LOW')
        self.assertEqual(self.row('second')['state'], 'installed')

    def test_installer_does_not_receipt_a_file_changed_after_download(self):
        def changed(url, digest, target, report):
            verified = self.download(url, digest, target, report)
            target.write_bytes(b'x' * verified['size'])
            return verified
        with patch.object(image_market, 'verified_download', side_effect=changed):
            image_market.install(self.root, 'first', lambda: True)
            self.wait_worker()
        self.assertEqual(self.row('first')['state'], 'failed')
        self.assertFalse(self.row('first')['verified'])
        self.assertNotIn(self.first.destination, read_state(self.root)['first']['verifiedFiles'])

    def test_same_length_edit_with_unchanged_file_metadata_invalidates_small_component(self):
        self.install('first')
        target = asset_target(self.root, self.encoder)
        before = target.stat()
        target.write_bytes(b'x' * before.st_size)
        os.utime(target, ns=(before.st_atime_ns, before.st_mtime_ns))
        # Reproduce a filesystem returning the original timestamp for both observations.
        with patch.object(Path, 'lstat', return_value=before):
            self.assertIsNone(file_observation(target, self.encoder.sha256))
        row = self.row('first')
        self.assertTrue(row['filesInstalled'])
        self.assertFalse(row['verified'])
        self.assertFalse(row['removable'])

    def test_file_presence_is_not_verification_or_runtime_success(self):
        for a in self.specs['first']['assets']:
            path = asset_target(self.root, a)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b'manually imported')
        row = self.row('first')
        self.assertEqual(row['state'], 'installed')
        self.assertFalse(row['verified'])
        self.assertFalse(row['generationVerified'])
        self.assertFalse(row['removable'])
        self.assertEqual(row['compatibility'], 'unverified')

    def test_live_catalog_binds_exact_selectable_ids_and_distinguishes_incompatibility(self):
        self.install('first')
        incompatible = dict(catalogId='first', id='qwen/nested/model.safetensors', compatibility='unsupported',
                            compatibilityMessage='Update the renderer')
        row = self.row('first', [incompatible])
        self.assertTrue(row['verified'])
        self.assertEqual(row['compatibility'], 'unsupported')
        self.assertEqual(row['modelIds'], [])
        usable = dict(incompatible, compatibility='compatible', compatibilityMessage='')
        self.assertEqual(self.row('first', [usable])['modelIds'], [usable['id']])
        self.assertEqual(self.row('first', [])['compatibility'], 'unavailable')

    def test_live_nested_variant_can_be_selected_without_duplicate_curated_installation(self):
        variant = dict(catalogId='first', id='qwen/nested/custom.safetensors', compatibility='compatible')
        row = self.row('first', [variant])
        self.assertEqual(row['state'], 'installed')
        self.assertEqual(row['modelIds'], [variant['id']])
        self.assertFalse(row['verifiable'])
        self.assertFalse(row['removable'])
        self.assertFalse(row['verified'])
        self.assertFalse(row['generationVerified'])

    def test_pause_waits_for_worker_acknowledgement_and_preserves_progress(self):
        entered, release = threading.Event(), threading.Event()
        calls = []
        def held(url, digest, target, report):
            calls.append(url)
            report(image_download.DownloadProgress('Downloading', downloaded=5, total=100))
            entered.set()
            self.assertTrue(release.wait(2))
            report('Continuing')
        with patch.object(image_market, 'verified_download', side_effect=held):
            image_market.install(self.root, 'first', lambda: True)
            self.assertTrue(entered.wait(2))
            image_market.install(self.root, 'first', lambda: True)
            self.assertEqual(len(calls), 1)
            with self.assertRaises(ImageError):
                image_market.install(self.root, 'second', lambda: True)
            paused = image_market.pause(self.root, 'first')
            self.assertEqual(next(x for x in paused if x['id'] == 'first')['state'], 'pausing')
            release.set()
            self.wait_worker()
        self.assertEqual(self.row('first')['state'], 'paused')
        self.assertEqual(self.row('first')['progress']['fileIndex'], 1)
        self.assertEqual(self.row('first')['progress']['totalBytes'], 100)

    def test_legacy_state_recovers_by_ownership_without_false_stale_timeout(self):
        state_path(self.root).write_text(json.dumps(dict(model='first', state='installing', message='Verifying')))
        self.assertEqual(self.row('first')['state'], 'paused')
        lock = StateDirectoryLock(self.root / 'image-studio' / 'catalog-install')
        lock.acquire()
        try:
            self.assertEqual(self.row('first')['state'], 'installing')
        finally:
            lock.release()
        self.assertEqual(self.row('first')['state'], 'paused')

    def test_new_worker_reconciles_other_interrupted_models_without_losing_receipts(self):
        target = asset_target(self.root, self.first)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(self.first.destination.encode())
        receipt = {self.first.destination: file_observation(target, self.first.sha256)}
        progress = dict(downloadedBytes=10, totalBytes=20, fileIndex=1, fileCount=3)
        write_state(self.root, {'first': dict(model='first', state='installing', verifiedFiles=receipt, progress=progress)})
        entered, release = threading.Event(), threading.Event()
        self.addCleanup(release.set)
        def held(url, digest, target, report):
            if target == asset_target(self.root, self.second):
                report('Downloading the second model')
                entered.set()
                self.assertTrue(release.wait(2))
            return self.download(url, digest, target, report)
        with patch.object(image_market, 'verified_download', side_effect=held):
            image_market.install(self.root, 'second', lambda: True)
            self.assertTrue(entered.wait(2))
            self.assertEqual(self.row('first')['state'], 'paused')
            self.assertEqual(self.row('second')['state'], 'installing')
            self.assertEqual(read_state(self.root)['first']['verifiedFiles'], receipt)
            self.assertEqual(self.row('first')['progress'], progress)
            image_market.pause(self.root, 'first')
            self.assertEqual(self.row('second')['state'], 'installing')
            release.set()
            self.wait_worker()
        self.assertEqual(self.row('first')['state'], 'paused')
        self.assertTrue(self.row('second')['verified'])
        self.install('first')
        self.assertEqual(self.row('first')['state'], 'installed')
        self.assertTrue(self.row('first')['verified'])
        self.assertTrue(self.row('second')['verified'])

    def test_malformed_saved_state_does_not_break_catalog(self):
        for value in ('[]', '{"schemaVersion":2,"models":[]}', '{bad'):
            state_path(self.root).write_text(value)
            self.assertEqual(len(image_market.catalog(self.root)), 2)

    def test_removal_keeps_shared_components_and_is_idempotent(self):
        self.install('first')
        self.install('second')
        image_market.remove(self.root, 'first')
        self.assertFalse(asset_target(self.root, self.first).exists())
        self.assertTrue(asset_target(self.root, self.encoder).exists())
        self.assertTrue(asset_target(self.root, self.second).exists())
        image_market.remove(self.root, 'first')
        self.assertEqual(self.row('first')['state'], 'available')
        self.assertTrue(self.row('second')['verified'])

    def test_removal_refuses_changed_files_before_deleting_any_component(self):
        self.install('first')
        asset_target(self.root, self.first).write_bytes(b'user changes')
        with self.assertRaises(ImageError):
            image_market.remove(self.root, 'first')
        self.assertTrue(asset_target(self.root, self.encoder).exists())
        self.assertEqual(asset_target(self.root, self.first).read_bytes(), b'user changes')

    def test_removal_keeps_components_for_custom_and_alternate_precision_profiles(self):
        for family, variant in (('qwen', 'custom-image.safetensors'), ('flux2', 'alternate-fp8.safetensors')):
            with self.subTest(family=family):
                self.install('first')
                base = model_directory(self.root)
                (base / 'diffusion_models' / variant).write_bytes(b'custom model weights')
                profile_path = self.root / 'image-studio' / 'model-profiles.json'
                profile_path.write_text(json.dumps(dict(schemaVersion=1, models=[dict(
                    name='Local variant', family=family, weights=variant,
                    encoder='shared.safetensors', vae='shared.safetensors')])))
                image_market.remove(self.root, 'first')
                self.assertFalse(asset_target(self.root, self.first).exists())
                self.assertTrue(asset_target(self.root, self.encoder).exists())
                self.assertTrue(asset_target(self.root, self.vae).exists())
                profiles, adapters, warnings = read_profiles(profile_path)
                self.assertFalse(warnings)
                files = {folder: [p.name for p in (base / folder).glob('*.safetensors')]
                         for folder in ('diffusion_models', 'text_encoders', 'vae')}
                live, warnings = discover_models(files, profiles, adapters)
                self.assertFalse(warnings)
                self.assertTrue(any(m['weights'] == variant and m['family'] == family for m in live))
                (base / 'diffusion_models' / variant).unlink()

    def test_removal_rechecks_authorization_before_deletion(self):
        self.install('first')
        calls = 0
        def authorized():
            nonlocal calls
            calls += 1
            return calls < 3
        with self.assertRaises(ImageError) as error:
            image_market.remove(self.root, 'first', authorized)
        self.assertEqual(error.exception.status, 403)
        self.assertTrue(asset_target(self.root, self.first).exists())

    def test_removal_preserves_weights_changed_during_the_last_authorization_check(self):
        self.install('first')
        target = asset_target(self.root, self.first)
        calls = 0
        replacement = b'Weights edited on the PC'
        def authorized():
            nonlocal calls
            calls += 1
            if calls == 3:
                target.write_bytes(replacement)
            return True
        with self.assertRaises(ImageError) as error:
            image_market.remove(self.root, 'first', authorized)
        self.assertEqual(error.exception.status, 409)
        self.assertEqual(target.read_bytes(), replacement)
        self.assertTrue(asset_target(self.root, self.encoder).exists())
        self.assertTrue(asset_target(self.root, self.vae).exists())
        self.assertFalse(self.row('first')['verified'])

    def test_removal_does_not_delete_imported_files(self):
        target = asset_target(self.root, self.first)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(b'not installed by Gateway')
        with self.assertRaises(ImageError):
            image_market.remove(self.root, 'first')
        self.assertTrue(target.exists())

    def test_symlinked_component_directory_is_not_installed_or_removed(self):
        outside = self.root / 'outside'
        outside.mkdir()
        (model_directory(self.root) / 'diffusion_models').symlink_to(outside, target_is_directory=True)
        with self.assertRaises(ValueError):
            asset_target(self.root, self.first)
        self.assertFalse(self.row('first')['verified'])


if __name__ == '__main__':
    unittest.main()
