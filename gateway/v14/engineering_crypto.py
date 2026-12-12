"""Versioned authenticated encryption for private engineering records."""
import base64
import json
import os
from pathlib import Path
import secrets
from cryptography.hazmat.primitives.ciphers.aead import AESGCM


class EngineeringCipher:
    @staticmethod
    def key_path(db):
        path = next((row[2] for row in db.execute('PRAGMA database_list') if row[1] == 'main'), '')
        if not path:
            raise ValueError('Engineering encryption needs a persistent database')
        return Path(path).with_suffix('.engineering.key')

    @classmethod
    def key(cls, db, create=False):
        path = cls.key_path(db)
        if path.is_symlink():
            raise ValueError('Engineering key must not be a symbolic link')
        if not path.exists():
            # Never replace a lost key when ciphertext already exists.
            for table in ('engineering_memory', 'engineering_embedding_cache', 'engineering_evidence', 'engineering_ownership_history',
                          'engineering_workspace_evidence', 'code_graph_snapshots', 'code_graph_snapshot_summaries',
                          'code_graph_fragments', 'code_graph_fragment_refs', 'code_graph_notes', 'code_graph_index_jobs',
                          'code_graph_request_receipts', 'code_graph_sync_request_owners',
                          'code_graph_sync_request_receipts', 'code_graph_watches', 'engineering_artifact_chunks', 'engineering_profile_checks',
                          'engineering_cold_jobs', 'engineering_cold_artifacts', 'repository_lifecycle_requests',
                          'engineering_copilot_request_receipts', 'desktop_github_request_receipts',
                          'repository_provider_operations',
                          'engineering_schedule_bindings', 'engineering_schedule_receipts'):
                if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)).fetchone() and db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0]:
                    raise ValueError('Engineering key is missing; restore the protected key before reading or appending')
            if not create:
                raise ValueError('Engineering key is unavailable')
            # An entropy failure must not leave an empty protected key file.
            key = secrets.token_bytes(32)
            descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(descriptor, 'wb') as stream:
                stream.write(key)
                stream.flush()
                os.fsync(stream.fileno())
        key = path.read_bytes()
        if len(key) != 32:
            raise ValueError('Invalid engineering encryption key')
        return key

    @classmethod
    def records(cls, db, *, create=False):
        """Capture one verified key for records in the caller's SQLite transaction."""
        return _RecordCipher(AESGCM(cls.key(db, create)))

    @classmethod
    def encrypt(cls, db, identity, text):
        return cls.records(db, create=True).encrypt(identity, text)

    @classmethod
    def decrypt(cls, db, identity, envelope):
        return cls.records(db).decrypt(identity, envelope)


class _RecordCipher:
    def __init__(self, cipher):
        self.cipher = cipher

    def encrypt(self, identity, text):
        nonce = os.urandom(12)
        ciphertext = self.cipher.encrypt(nonce, text.encode(), ('engineering-v1:' + identity).encode())
        return json.dumps({'encryption_version': 1, 'algorithm': 'AES-256-GCM', 'nonce': base64.b64encode(nonce).decode(), 'ciphertext': base64.b64encode(ciphertext).decode()}, separators=(',', ':'))

    def decrypt(self, identity, envelope):
        value = json.loads(envelope)
        if value.get('encryption_version') != 1 or value.get('algorithm') != 'AES-256-GCM':
            raise ValueError('Unsupported engineering encryption metadata')
        return self.cipher.decrypt(base64.b64decode(value['nonce'], validate=True), base64.b64decode(value['ciphertext'], validate=True), ('engineering-v1:' + identity).encode()).decode()
