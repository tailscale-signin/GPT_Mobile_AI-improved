"""Managed account boundary with an authenticated host substitute for Windows DPAPI."""
from contextlib import closing
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
import secrets

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import engineering_crypto as crypto
from v14.engineering_backup import backup, restore, verify


class WindowsRecordKeyTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.db_path = self.root / 'jobs.sqlite3'
        self.db = sqlite3.connect(self.db_path)
        self.addCleanup(self.db.close)
        self.db.execute('CREATE TABLE fixture(id INTEGER PRIMARY KEY)')
        self.db.commit()
        self.path = crypto.EngineeringCipher.key_path(self.db)
        self.account = AESGCM(secrets.token_bytes(32))
        for handle in (patch.object(crypto, '_managed_windows', return_value=True),
                       patch.object(crypto, '_protect', side_effect=self.protect)):
            handle.start()
            self.addCleanup(handle.stop)

    def protect(self, data, protect):
        if protect:
            nonce = secrets.token_bytes(12)
            return nonce + self.account.encrypt(nonce, data, b'host-port')
        return self.account.decrypt(data[:12], data[12:], b'host-port')

    def test_sealed_creation_survives_reopen_and_rejects_account_changes(self):
        key = crypto.EngineeringCipher.key(self.db, create=True)
        original = self.path.read_bytes()
        self.assertNotIn(key, original)
        with closing(sqlite3.connect(self.db_path)) as db:
            self.assertEqual(key, crypto.EngineeringCipher.key(db))
            with patch.object(crypto, '_protect', side_effect=OSError('account changed')), self.assertRaises(OSError):
                crypto.EngineeringCipher.key(db, create=True)
        self.assertEqual(original, self.path.read_bytes())

    def test_migration_keeps_old_ciphertext_and_never_writes_cleartext_to_a_temp_file(self):
        with patch.object(crypto, '_managed_windows', return_value=False):
            record = crypto.EngineeringCipher.encrypt(self.db, 'evidence', 'retained')
        old = self.path.read_bytes()
        self.assertEqual(32, len(old))
        self.assertEqual(old, crypto.EngineeringCipher.key(self.db))
        self.assertEqual(old, self.path.read_bytes())
        with patch.object(crypto.os, 'replace', side_effect=OSError('sharing violation')), self.assertRaises(OSError):
            crypto.EngineeringCipher.key(self.db, create=True)
        self.assertEqual([], list(self.root.glob('.engineering-key-*')))
        self.assertEqual(old, self.path.read_bytes())
        self.assertEqual(old, crypto.EngineeringCipher.key(self.db, create=True))
        self.assertNotIn(old, self.path.read_bytes())
        self.assertEqual('retained', crypto.EngineeringCipher.decrypt(self.db, 'evidence', record))

    def test_failed_protection_or_truncated_envelope_never_creates_a_fallback_key(self):
        with patch.object(crypto, '_protect', side_effect=OSError('unavailable')), self.assertRaises(OSError):
            crypto.EngineeringCipher.key(self.db, create=True)
        self.assertFalse(self.path.exists())
        crypto.EngineeringCipher.key(self.db, create=True)
        bad = self.path.read_bytes()[:32]
        self.path.write_bytes(bad)
        with self.assertRaises(ValueError):
            crypto.EngineeringCipher.key(self.db, create=True)
        self.assertEqual(bad, self.path.read_bytes())

    def test_password_archive_restores_under_a_different_account(self):
        record = crypto.EngineeringCipher.encrypt(self.db, 'evidence', 'private')
        original = crypto.EngineeringCipher.key(self.db)
        archive = self.root / 'backup.bin'
        password = secrets.token_hex(32)
        backup(self.db_path, archive, password)
        self.account = AESGCM(secrets.token_bytes(32))
        verify(archive, password)
        recovered = restore(archive, self.root / 'restored', password)
        with closing(sqlite3.connect(recovered)) as db:
            self.assertNotIn(original, crypto.EngineeringCipher.key_path(db).read_bytes())
            self.assertEqual(original, crypto.EngineeringCipher.key(db))
            self.assertEqual('private', crypto.EngineeringCipher.decrypt(db, 'evidence', record))

    @unittest.skipUnless(sys.platform == 'win32', 'Windows DPAPI is required')
    def test_native_dpapi_round_trip(self):
        from desktop.control_security import _dpapi
        with patch.object(crypto, '_protect', side_effect=_dpapi):
            key = crypto.EngineeringCipher.key(self.db, create=True)
            self.assertNotIn(key, self.path.read_bytes())
            self.assertEqual(key, crypto.EngineeringCipher.key(self.db))
