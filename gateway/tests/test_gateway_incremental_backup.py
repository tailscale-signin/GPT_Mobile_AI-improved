"""Execute encrypted incremental backup, chain verification and atomic offline restore."""
import base64
from contextlib import closing, redirect_stderr, redirect_stdout
import io
import json
import os
from pathlib import Path
import sqlite3
import struct
import sys
import tempfile
import tracemalloc
import unittest
from unittest.mock import patch

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering_archive_stream import (DELTA_MAGIC, apply_incremental_archive, file_digest,
                                            write_incremental_archive)
from v14.engineering_backup import (backup, derive, incremental_backup, restore, restore_incremental,
                                    verified_snapshot, verify, verify_incremental)
from v14.engineering_crypto import EngineeringCipher
from v14.engineering_incremental_backup import CHUNK_BYTES, MAGIC, MAX_CHAIN_ARCHIVES


class IncrementalBackupTests(unittest.TestCase):
    password = 'private backup phrase'

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.database = self.root / 'jobs.db'
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute('CREATE TABLE gateway_installation(key TEXT PRIMARY KEY,value TEXT)')
            db.execute("INSERT INTO gateway_installation VALUES('gateway_id','retained-gateway')")
            db.execute('CREATE TABLE engineering_jobs(id TEXT PRIMARY KEY,principal TEXT,request_id TEXT,'
                       'request_digest TEXT,state TEXT,revision INTEGER,next_at REAL,lease TEXT,data TEXT)')
            db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,?,?,?,?)', (
                'original-job', 'original-owner', 'original-request', 'original-digest', 'NEEDS_INPUT', 7, 0., None,
                json.dumps({'objective': 'private accepted objective', 'remaining': ['original-criterion']})))
            db.execute('CREATE TABLE engineering_operations(id TEXT PRIMARY KEY,job_id TEXT,state TEXT,payload TEXT)')
            db.execute('INSERT INTO engineering_operations VALUES(?,?,?,?)', (
                'original-operation', 'original-job', 'UNKNOWN_OUTCOME', '{"dispatched":true,"replay_allowed":false}'))
            db.execute('CREATE TABLE retained_payload(id INTEGER PRIMARY KEY, data BLOB)')
            db.execute('INSERT INTO retained_payload VALUES(1,zeroblob(?))', (3 * 1024 * 1024,))
            db.execute('CREATE TABLE saved_note(id INTEGER PRIMARY KEY, note TEXT)')
            db.execute("INSERT INTO saved_note VALUES(1,'before')")
            self.key = EngineeringCipher.key(db, create=True)
        self.full = self.root / 'full.enc'
        backup(self.database, self.full, self.password)

    def edit(self, value):
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute('UPDATE saved_note SET note=? WHERE id=1', (value,))

    def incremental(self, name, parents):
        target = self.root / name
        backup(self.database, target, self.password, parents=parents)
        return target

    def read_note(self, database):
        with closing(sqlite3.connect(database)) as db:
            return db.execute('SELECT note FROM saved_note WHERE id=1').fetchone()[0]

    def test_changed_blocks_are_encrypted_and_restore_original_identity_and_uncertainty(self):
        self.edit('private changed content')
        incremental = self.incremental('changed.enc', [self.full])
        self.assertLess(incremental.stat().st_size, self.full.stat().st_size // 4)
        self.assertNotIn(b'private changed content', incremental.read_bytes())
        self.assertNotIn(self.key, incremental.read_bytes())
        report = verify(incremental, self.password, parents=[self.full])
        self.assertEqual((3, 2, True), (report['format_version'], report['archive_count'], report['incremental']))
        self.assertFalse(report['remote_outcomes_verified'])
        self.assertFalse(report['live_storage_reclaimed'])
        self.assertEqual(1, report['record_counts']['engineering_operations'])
        self.assertEqual(0, report['record_counts']['engineering_ownership_history'])
        self.assertGreater(report['changed_blocks'], 0)
        restored = restore(incremental, self.root / 'restored', self.password, parents=[self.full])
        self.assertEqual('private changed content', self.read_note(restored))
        with closing(sqlite3.connect(restored)) as db:
            self.assertEqual(self.key, EngineeringCipher.key(db))
            self.assertEqual(('original-owner', 'original-request', 'original-digest', 7, None), db.execute(
                'SELECT principal,request_id,request_digest,revision,lease FROM engineering_jobs').fetchone())
            self.assertEqual(('UNKNOWN_OUTCOME', '{"dispatched":true,"replay_allowed":false}'), db.execute(
                'SELECT state,payload FROM engineering_operations').fetchone())

    def test_multi_generation_chain_reconstructs_only_with_all_ordered_parents(self):
        self.edit('first change')
        first = self.incremental('first.enc', [self.full])
        self.edit('second change')
        second = self.incremental('second.enc', [self.full, first])
        self.assertEqual(3, verify(second, self.password, parents=[self.full, first])['archive_count'])
        restored = restore(second, self.root / 'generation-two', self.password, parents=[self.full, first])
        self.assertEqual('second change', self.read_note(restored))
        for parents in ([], [self.full], [first, self.full], [self.full, first, first]):
            with self.subTest(parents=[p.name for p in parents]), self.assertRaises(ValueError):
                verify(second, self.password, parents=parents)

    def test_unchanged_snapshot_writes_no_data_blocks(self):
        incremental = self.incremental('unchanged.enc', [self.full])
        report = verify(incremental, self.password, parents=[self.full])
        self.assertEqual(0, report['changed_blocks'])
        self.assertEqual(0, report['changed_bytes'])
        self.assertLess(incremental.stat().st_size, 4096)

    def test_growing_and_shrinking_snapshot_reconstructs_exact_bytes(self):
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute('INSERT INTO retained_payload VALUES(2,zeroblob(?))', (CHUNK_BYTES + 123,))
        grown = self.incremental('grown.enc', [self.full])
        with closing(sqlite3.connect(self.database)) as db:
            db.execute('DELETE FROM retained_payload')
            db.commit()
            db.execute('VACUUM')
        shrunk = self.incremental('shrunk.enc', [self.full, grown])
        full_current = self.root / 'current.enc'
        backup(self.database, full_current, self.password)
        complete = verify(full_current, self.password)
        incremental = verify(shrunk, self.password, parents=[self.full, grown])
        self.assertEqual(complete['database_sha256'], incremental['database_sha256'])
        self.assertEqual(complete['database_bytes'], incremental['database_bytes'])
        self.assertLess(incremental['database_bytes'], verify(grown, self.password, parents=[self.full])['database_bytes'])

    def test_wrong_parent_corruption_truncation_and_trailing_data_never_publish_restore(self):
        self.edit('updated')
        incremental = self.incremental('changed.enc', [self.full])
        wrong = self.root / 'wrong-full.enc'
        backup(self.database, wrong, self.password)
        with self.assertRaisesRegex(ValueError, 'exact verified parent'):
            restore(incremental, self.root / 'wrong-restore', self.password, parents=[wrong])
        self.assertFalse((self.root / 'wrong-restore').exists())
        original = incremental.read_bytes()
        changed = bytearray(original)
        changed[-40] ^= 1
        for index, raw in enumerate((original[:-1], bytes(changed), original + b'extra')):
            broken = self.root / f'broken-{index}.enc'
            broken.write_bytes(raw)
            directory = self.root / f'unpublished-{index}'
            with self.subTest(index=index), self.assertRaises((ValueError, InvalidTag)):
                restore(broken, directory, self.password, parents=[self.full])
            self.assertFalse(directory.exists())

    def test_wrong_password_and_other_gateway_key_cannot_create_an_incremental(self):
        with self.assertRaises(InvalidTag):
            backup(self.database, self.root / 'wrong-password.enc', 'another password phrase', parents=[self.full])
        self.assertFalse((self.root / 'wrong-password.enc').exists())
        self.database.with_suffix('.engineering.key').write_bytes(os.urandom(32))
        with self.assertRaisesRegex(ValueError, 'another Gateway'):
            self.incremental('wrong-key.enc', [self.full])
        self.assertFalse((self.root / 'wrong-key.enc').exists())

    def test_failed_publication_preserves_source_parent_and_existing_destination(self):
        self.edit('latest')
        parent_hash, source_hash = file_digest(self.full), file_digest(self.database)
        failed = self.root / 'failed.enc'
        with patch('v14.engineering_incremental_backup.sync_directory', side_effect=OSError('interrupted sync')):
            with self.assertRaises(OSError):
                backup(self.database, failed, self.password, parents=[self.full])
        self.assertFalse(failed.exists())
        self.assertEqual(parent_hash, file_digest(self.full))
        self.assertEqual(source_hash, file_digest(self.database))
        failed.write_bytes(b'keep existing destination')
        with self.assertRaises(FileExistsError):
            backup(self.database, failed, self.password, parents=[self.full])
        self.assertEqual(b'keep existing destination', failed.read_bytes())

    def test_chain_and_frame_bounds_are_enforced_before_publication(self):
        with self.assertRaisesRegex(ValueError, 'chain'):
            verify(self.full, self.password, parents=[self.full] * MAX_CHAIN_ARCHIVES)
        with self.assertRaisesRegex(ValueError, 'chain'):
            self.incremental('too-many.enc', [self.full] * MAX_CHAIN_ARCHIVES)
        incremental = self.incremental('bounded.enc', [self.full])
        raw = bytearray(incremental.read_bytes())
        header_size = struct.unpack('>I', raw[len(MAGIC):len(MAGIC) + 4])[0]
        position = len(MAGIC) + 4 + header_size
        raw[position:position + 4] = struct.pack('>I', CHUNK_BYTES * 10)
        malformed = self.root / 'oversized.enc'
        malformed.write_bytes(raw)
        with self.assertRaisesRegex(ValueError, 'frame size'):
            verify(malformed, self.password, parents=[self.full])

    def test_authenticated_duplicate_or_unaligned_blocks_are_rejected(self):
        self.edit('changed')
        incremental = self.incremental('positions.enc', [self.full])
        raw = incremental.read_bytes()
        header_size = struct.unpack('>I', raw[len(MAGIC):len(MAGIC) + 4])[0]
        raw_header = raw[len(MAGIC) + 4:len(MAGIC) + 4 + header_size]
        header = json.loads(raw_header)
        prefix = base64.b64decode(header['nonce_prefix'])
        cipher = AESGCM(derive(self.password, base64.b64decode(header['salt'])))
        position = len(MAGIC) + 4 + header_size
        frame_size = struct.unpack('>I', raw[position:position + 4])[0]
        first = cipher.decrypt(prefix + (0).to_bytes(8, 'big'), raw[position + 4:position + 4 + frame_size],
                               MAGIC + raw_header + (0).to_bytes(8, 'big'))
        self.assertEqual(b'P', first[:1])
        for label, frames in [('duplicate', [first, first]), ('unaligned', [b'P' + struct.pack('>Q', 1) + first[9:]])]:
            candidate = bytearray(raw[:position])
            for sequence, plaintext in enumerate(frames):
                ordinal = sequence.to_bytes(8, 'big')
                encrypted = cipher.encrypt(prefix + ordinal, plaintext, MAGIC + raw_header + ordinal)
                candidate.extend(struct.pack('>I', len(encrypted)) + encrypted)
            invalid = self.root / f'{label}.enc'
            invalid.write_bytes(candidate)
            with self.subTest(label=label), self.assertRaisesRegex(ValueError, 'position or length'):
                verify(invalid, self.password, parents=[self.full])

    def test_incremental_chain_uses_bounded_memory_and_two_private_snapshots(self):
        self.edit('bounded change')
        tracemalloc.start()
        try:
            first = self.incremental('bounded-first.enc', [self.full])
            self.edit('bounded next')
            second = self.incremental('bounded-second.enc', [self.full, first])
            with verified_snapshot(second, self.password, parents=[self.full, first]) as (snapshot, key, report):
                self.assertEqual('bounded next', self.read_note(snapshot))
                self.assertEqual([snapshot], list(snapshot.parent.glob('snapshot-*.db')))
                self.assertEqual(self.key, key)
                self.assertEqual(3, report['archive_count'])
                _, peak = tracemalloc.get_traced_memory()
            self.assertLess(peak, 20 * 1024 * 1024)
        finally:
            tracemalloc.stop()

    def test_command_line_parent_arguments_reach_the_backup_and_restore_owners(self):
        from v14.engineering_backup import main
        self.edit('CLI change')
        incremental = self.root / 'cli.enc'
        with patch.object(sys, 'argv', ['backup', 'backup', str(self.database), str(incremental), '--parent', str(self.full)]), \
                patch('getpass.getpass', return_value=self.password):
            main()
        with patch.object(sys, 'argv', ['backup', 'restore', str(incremental), str(self.root / 'cli-restored'), '--parent', str(self.full)]), \
                patch('getpass.getpass', return_value=self.password):
            main()
        self.assertEqual('CLI change', self.read_note(self.root / 'cli-restored/jobs.db'))

    def test_both_committed_formats_share_verification_and_mixed_chain_restoration(self):
        self.edit('peer delta change')
        delta = self.root / 'peer.enc'
        incremental_backup(self.database, self.full, delta, self.password)
        self.assertTrue(delta.read_bytes().startswith(DELTA_MAGIC))
        report = verify(delta, self.password, parents=[self.full])
        self.assertEqual('DELTA_V1', report['archive_format'])
        self.assertEqual(report, verify_incremental(self.full, delta, self.password))

        self.edit('next v3 change')
        third = self.incremental('mixed-v3.enc', [self.full, delta])
        self.assertTrue(third.read_bytes().startswith(MAGIC))
        report = verify(third, self.password, parents=[self.full, delta])
        self.assertEqual(('CHANGED_BLOCKS_V3', 3), (report['archive_format'], report['archive_count']))

        self.edit('last peer change')
        current = self.root / 'current.enc'
        backup(self.database, current, self.password)
        last = self.root / 'mixed-peer.enc'
        with verified_snapshot(third, self.password, parents=[self.full, delta]) as (parent, key, _), \
                verified_snapshot(current, self.password) as (target, target_key, _):
            self.assertEqual(key, target_key)
            write_incremental_archive(parent, target, last, key, self.password, derive)
        report = verify(last, self.password, parents=[self.full, delta, third])
        self.assertEqual(('DELTA_V1', 4), (report['archive_format'], report['archive_count']))
        restored = restore(last, self.root / 'mixed-restored', self.password, parents=[self.full, delta, third])
        self.assertEqual('last peer change', self.read_note(restored))
        with closing(sqlite3.connect(restored)) as db:
            self.assertEqual(self.key, EngineeringCipher.key(db))
            self.assertEqual('UNKNOWN_OUTCOME', db.execute('SELECT state FROM engineering_operations').fetchone()[0])

    def test_compatibility_incremental_apis_can_read_the_v3_format(self):
        self.edit('v3 through compatibility APIs')
        archive = self.incremental('api-v3.enc', [self.full])
        expected = verify(archive, self.password, parents=[self.full])
        self.assertEqual(expected, verify_incremental(self.full, archive, self.password))
        restored = restore_incremental(self.full, archive, self.root / 'api-restored', self.password)
        self.assertEqual('v3 through compatibility APIs', self.read_note(restored))

    def test_peer_delta_key_must_match_its_authenticated_parent(self):
        archive = self.root / 'changed-key.enc'
        with verified_snapshot(self.full, self.password) as (parent, _key, _):
            write_incremental_archive(parent, parent, archive, os.urandom(32), self.password, derive)
        with self.assertRaisesRegex(ValueError, 'key does not match'):
            verify(archive, self.password, parents=[self.full])
        with self.assertRaisesRegex(ValueError, 'key does not match'):
            restore_incremental(self.full, archive, self.root / 'key-not-restored', self.password)
        self.assertFalse((self.root / 'key-not-restored').exists())

    def test_peer_delta_authenticates_first_frame_before_creating_a_target(self):
        self.edit('changed first frame')
        current = self.root / 'first-frame-current.enc'
        backup(self.database, current, self.password)
        with verified_snapshot(self.full, self.password) as (parent, key, _), \
                verified_snapshot(current, self.password) as (target, _target_key, _):
            for label, selected in (('unchanged', parent), ('changed', target)):
                archive = self.root / (label + '-first.enc')
                write_incremental_archive(parent, selected, archive, key, self.password, derive)
                destination = self.root / (label + '-not-copied.db')
                with self.subTest(label=label), archive.open('rb') as stream, \
                        patch('v14.engineering_archive_stream.os.open', side_effect=AssertionError('Unauthenticated target creation')):
                    with self.assertRaises(InvalidTag):
                        apply_incremental_archive(parent, stream, destination, 'wrong private password', derive)
                self.assertFalse(destination.exists())

    def test_both_incremental_writers_require_the_same_installation_identity(self):
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute("UPDATE gateway_installation SET value='another-installation' WHERE key='gateway_id'")
        for label, operation in (
                ('v3', lambda target: backup(self.database, target, self.password, parents=[self.full])),
                ('peer', lambda target: incremental_backup(self.database, self.full, target, self.password))):
            target = self.root / (label + '-foreign.enc')
            with self.subTest(label=label), self.assertRaisesRegex(ValueError, 'installation identity'):
                operation(target)
            self.assertFalse(target.exists())

    def test_compatibility_cli_aliases_use_the_common_verification_and_restore_owner(self):
        from v14.engineering_backup import main
        self.edit('compatibility CLI change')
        archive = self.root / 'cli-peer.enc'
        with patch.object(sys, 'argv', ['backup', 'incremental-backup', str(self.database), str(archive), '--base', str(self.full)]), \
                patch('getpass.getpass', return_value=self.password), redirect_stdout(io.StringIO()):
            main()
        receipts = []
        for action, option in (('verify', '--parent'), ('verify-incremental', '--base')):
            output = io.StringIO()
            with patch.object(sys, 'argv', ['backup', action, str(archive), option, str(self.full)]), \
                    patch('getpass.getpass', return_value=self.password), redirect_stdout(output):
                main()
            receipts.append(json.loads(output.getvalue()))
        self.assertEqual(receipts[0], receipts[1])
        with patch.object(sys, 'argv', ['backup', 'restore-incremental', str(archive), str(self.root / 'cli-peer-restored'),
                                       '--base', str(self.full)]), patch('getpass.getpass', return_value=self.password):
            main()
        self.assertEqual('compatibility CLI change', self.read_note(self.root / 'cli-peer-restored/jobs.db'))

    def test_cli_rejects_conflicting_archive_controls_before_password_or_io(self):
        from v14.engineering_backup import main
        source, target, base = str(self.database), str(self.root / 'unused.enc'), str(self.full)
        cases = [
            ['incremental-backup', source, target, '--base', base, '--parent', base],
            ['verify-incremental', target, '--base', base, '--parent', base],
            ['restore-incremental', source, target, '--base', base, '--parent', base],
            ['backup', source, target, '--base', base],
            ['incremental-backup', source, target, '--parent', base],
            ['register', source, target, '--parent', base],
            ['compact', source, target, '--parent', base],
            ['verify', source, target],
            ['backup', source, target] + ['--parent', base] * MAX_CHAIN_ARCHIVES,
        ]
        for arguments in cases:
            with self.subTest(action=arguments[0]), patch.object(sys, 'argv', ['backup', *arguments]), \
                    patch('getpass.getpass', side_effect=AssertionError('Invalid arguments requested a password')), \
                    patch('v14.engineering_backup._database_snapshot', side_effect=AssertionError('Invalid arguments read source')), \
                    patch('v14.engineering_backup.verified_snapshot', side_effect=AssertionError('Invalid arguments read archives')), \
                    redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as stopped:
                    main()
                self.assertEqual(2, stopped.exception.code)


if __name__ == '__main__':
    unittest.main()
