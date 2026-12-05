"""Typed, source-free index failures; only proven cursor movement is retriable."""
import hashlib


class IndexFailure(ValueError):
    CODES = {
        'INDEX_CURSOR_CHANGED': ('index_admission', 'REFRESH_SAME_REVISION_CURSOR'),
        'INDEX_BATCH_STALLED': ('index_checkpoint', 'INSPECT_INDEX_CHECKPOINT'),
        'INDEX_OUTCOME_UNAVAILABLE': ('index_checkpoint', 'INSPECT_INDEX_CHECKPOINT'),
        'INDEX_STORAGE_CAPACITY': ('index_storage', 'REDUCE_INDEX_STORAGE'),
        'INDEX_STORAGE_INTEGRITY': ('index_storage', 'RESTORE_VERIFIED_INDEX'),
    }

    def __init__(self, code, *, cursor=None):
        if code not in self.CODES:
            raise ValueError('Unsupported typed index failure')
        super().__init__(code)
        self.code = code
        self.cursor_digest = hashlib.sha256(cursor.encode()).hexdigest() if isinstance(cursor, str) else None

    def receipt(self, revision):
        stage, recovery = self.CODES[self.code]
        return {'schema_version': 1, 'code': self.code, 'stage': stage,
                'commit_sha': revision, 'cursor_digest': self.cursor_digest,
                'recovery_action': recovery, 'retryable': self.code == 'INDEX_CURSOR_CHANGED'}
