"""Durable processing checkpoints alongside the existing crawler frontier."""
from __future__ import annotations

import json

from .contracts import canonical_json, digest, grant_payload, require
from .intelligence import deterministic_evidence, trusted_policy


class IntelligenceStore:
    @staticmethod
    def intelligence_schema(db):
        for statement in (
            'CREATE TABLE IF NOT EXISTS intelligence_processing ('
            'job_id TEXT NOT NULL REFERENCES jobs(id), revision TEXT NOT NULL, operation_id TEXT NOT NULL, '
            'generation INTEGER NOT NULL, state TEXT NOT NULL, result TEXT, error TEXT, '
            'PRIMARY KEY(job_id,revision))',
            'CREATE TABLE IF NOT EXISTS crawler_root_pages ('
            'principal TEXT NOT NULL, root_id TEXT NOT NULL, url TEXT NOT NULL, PRIMARY KEY(principal,root_id,url))',
            'CREATE TABLE IF NOT EXISTS crawler_root_limits ('
            'principal TEXT NOT NULL, root_id TEXT NOT NULL, max_pages INTEGER NOT NULL, PRIMARY KEY(principal,root_id))',
            'CREATE TABLE IF NOT EXISTS response_byte_reservations ('
            'attempt_id TEXT PRIMARY KEY REFERENCES attempts(id), grant_id TEXT NOT NULL, job_id TEXT NOT NULL, bytes INTEGER NOT NULL)',
        ):
            db.execute(statement)

    def reserve_response_bytes(self, attempt, grant, generation, maximum):
        with self.transaction() as db:
            row = db.execute('SELECT * FROM attempts WHERE id=?', (attempt,)).fetchone()
            require(row is not None and row['state'] == 'reserved', 'Physical attempt is not open.', 'ACCOUNTING_UNAVAILABLE')
            job = self._job(db, row['job_id'], grant)
            self._active(job, generation)
            require(job['grant_json'] == canonical_json(grant_payload(grant)), 'Work authorization changed.', 'PERMISSION_DENIED')
            parent = db.execute('SELECT downloaded FROM grants WHERE id=?', (grant.grant_id,)).fetchone()
            held = db.execute('SELECT COALESCE(SUM(bytes),0) FROM response_byte_reservations WHERE grant_id=?', (grant.grant_id,)).fetchone()[0]
            job_held = db.execute('SELECT COALESCE(SUM(bytes),0) FROM response_byte_reservations WHERE job_id=?', (row['job_id'],)).fetchone()[0]
            allowance = min(maximum, json.loads(job['effective'])['maxDownloadedBytes'] - job['downloaded'] - job_held,
                            grant.max_downloaded_bytes - parent[0] - held)
            allowance = max(0, allowance)
            if allowance:
                require(not db.execute('SELECT 1 FROM response_byte_reservations WHERE attempt_id=?', (attempt,)).fetchone(),
                        'The previous body read has no receipt.', 'ACCOUNTING_UNAVAILABLE')
                db.execute('INSERT INTO response_byte_reservations VALUES (?,?,?,?)', (attempt, grant.grant_id, row['job_id'], allowance))
            return allowance

    def release_response_bytes(self, attempt, downloaded, decoded=0):
        require(type(downloaded) is int and type(decoded) is int and downloaded >= 0 and decoded >= 0,
                'Invalid response read receipt.', 'ACCOUNTING_UNAVAILABLE')
        with self.transaction() as db:
            row = db.execute('SELECT * FROM response_byte_reservations WHERE attempt_id=?', (attempt,)).fetchone()
            require(row is not None and downloaded <= row['bytes'], 'A response exceeded its byte reservation.', 'ACCOUNTING_UNAVAILABLE')
            db.execute('UPDATE attempts SET downloaded=downloaded+?,decoded=decoded+? WHERE id=?', (downloaded, decoded, attempt))
            db.execute('UPDATE jobs SET downloaded=downloaded+?,decoded=decoded+?,receipt_seq=receipt_seq+1 WHERE id=?', (downloaded, decoded, row['job_id']))
            db.execute('UPDATE grants SET downloaded=downloaded+? WHERE id=?', (downloaded, row['grant_id']))
            db.execute('DELETE FROM response_byte_reservations WHERE attempt_id=?', (attempt,))

    def begin_intelligence(self, job_id, grant, revision):
        with self.transaction() as db:
            job = self._job(db, job_id, grant)
            self._active(job, job['generation'])
            row = db.execute('SELECT * FROM intelligence_processing WHERE job_id=? AND revision=?', (job_id, revision)).fetchone()
            if row:
                return dict(row)
            operation = digest(canonical_json([grant.principal, grant.root_run_id, job_id, revision, grant.policy_fingerprint]))
            db.execute("INSERT INTO intelligence_processing VALUES (?,?,?,?, 'pending',NULL,NULL)",
                       (job_id, revision, operation, job['generation']))
            return {'job_id': job_id, 'revision': revision, 'operation_id': operation,
                    'generation': job['generation'], 'state': 'pending', 'result': None, 'error': None}

    def intelligence_dispatched(self, record, grant):
        with self.transaction() as db:
            job = self._job(db, record['job_id'], grant)
            self._active(job, record['generation'])
            changed = db.execute("UPDATE intelligence_processing SET state='dispatched' WHERE job_id=? AND revision=? AND state='pending'",
                                 (record['job_id'], record['revision'])).rowcount
            require(changed == 1, 'Reconcile the original inference operation before dispatch.', 'INFERENCE_OUTCOME_UNKNOWN')

    def intelligence_complete(self, record, grant, result):
        with self.transaction() as db:
            job = self._job(db, record['job_id'], grant)
            self._active(job, record['generation'])
            # Refreshing the same original operation after a confirmed pause
            # does not create a new Gateway inference or replenish its budget.
            db.execute("UPDATE intelligence_processing SET state='completed',result=?,error=NULL WHERE job_id=? AND revision=?",
                       (canonical_json(result), record['job_id'], record['revision']))
            row = db.execute('SELECT metadata FROM documents WHERE job_id=? AND revision=?', (record['job_id'], record['revision'])).fetchone()
            if row:
                metadata = json.loads(row[0])
                metadata['intelligence'] = {'schemaVersion': 1, 'operationId': record['operation_id'], 'state': 'completed',
                                            'claimCount': len(result.get('claims', [])), 'method': result.get('method') or result.get('analysis', {}).get('method'),
                                            'model': result.get('model'), 'profileUid': result.get('profileUid'),
                                            'cacheHit': result.get('cacheHit', False), 'claimTruthVerified': False}
                db.execute('UPDATE documents SET metadata=? WHERE job_id=? AND revision=?', (canonical_json(metadata), record['job_id'], record['revision']))
            db.execute('UPDATE jobs SET receipt_seq=receipt_seq+1 WHERE id=?', (record['job_id'],))

    def intelligence_failed(self, record, error):
        with self.transaction() as db:
            state = 'not_dispatched' if error.details.get('dispatchState') == 'not_dispatched' else 'uncertain'
            db.execute('UPDATE intelligence_processing SET state=?,error=? WHERE job_id=? AND revision=? AND state!=?',
                       (state, error.code, record['job_id'], record['revision'], 'completed'))

    def intelligence_pending(self, job_id, grant):
        with self.lock:
            self._job(self.db, job_id, grant)
            rows = self.db.execute('SELECT d.revision,d.metadata,o.text FROM documents d JOIN jobs j ON j.id=d.job_id '
                                   'JOIN content_objects o ON o.scope=j.scope AND o.revision=d.revision '
                                   'LEFT JOIN intelligence_processing p ON p.job_id=d.job_id AND p.revision=d.revision '
                                   "WHERE d.job_id=? AND (p.state IS NULL OR p.state IN ('pending','dispatched','uncertain'))",
                                   (job_id,)).fetchall()
            return [dict(json.loads(row['metadata']), text=row['text']) for row in rows]

    def intelligence_status(self, db, job_id):
        rows = db.execute('SELECT state,result,error FROM intelligence_processing WHERE job_id=?', (job_id,)).fetchall()
        results = [json.loads(row['result']) for row in rows if row['state'] == 'completed']
        # These are root-wide snapshots, not per-page charges. Combining the
        # maximum spent with a reservation from an older receipt double counts
        # settled money. Preserve one atomic receipt, ordered by the Gateway.
        accounting = max(results, key=lambda result: (result.get('accountingRevision', 0),
                         result.get('spentCloudMicrousd', 0)), default={})
        return {'schemaVersion': 1, 'pendingInference': sum(row['state'] in {'pending', 'dispatched'} for row in rows),
                'uncertainInference': sum(row['state'] == 'uncertain' for row in rows),
                'declinedInference': sum(row['state'] == 'not_dispatched' for row in rows),
                'modelCalls': sum(result.get('modelCalls', 0) for result in results),
                'cacheHits': sum(result.get('cacheHit') is True for result in results),
                'relevantPages': sum(bool(result.get('claims')) for result in results),
                'verifiedSources': sum(bool(result.get('claims')) and result.get('verificationEnabled') is True for result in results),
                'modelComparisons': sum(len(result.get('comparisons', [])) for result in results),
                'conflictingComparisons': sum(comparison.get('relation') == 'contradicts' for result in results for comparison in result.get('comparisons', [])),
                'spentCloudMicrousd': accounting.get('spentCloudMicrousd', 0),
                'reservedCloudMicrousd': accounting.get('reservedCloudMicrousd', 0),
                'accountingRevision': accounting.get('accountingRevision', 0),
                'accountingStatus': 'latest_confirmed_root_snapshot',
                'verificationMethod': 'exact_source_passage', 'claimTruthVerified': False,
                'coverageMethod': 'lexical_query_terms', 'lastError': next((row['error'] for row in reversed(rows) if row['error']), None)}

    def pause(self, job_id, grant, reason='user_paused'):
        with self.transaction() as db:
            job = self._job(db, job_id, grant)
            if job['state'] not in {'completed', 'cancelled', 'failed', 'paused'}:
                db.execute("UPDATE jobs SET state='paused',reason=?,generation=generation+1,receipt_seq=receipt_seq+1 WHERE id=?", (reason, job_id))
                db.execute("UPDATE frontier SET state='queued',lease=NULL,lease_until=NULL WHERE job_id=? AND state='running'", (job_id,))
        return self.status(job_id, grant)

    def resume(self, job_id, grant):
        with self.transaction() as db:
            job = self._job(db, job_id, grant)
            require(job['state'] == 'paused', 'Only a paused original job can resume.', 'JOB_NOT_PAUSED')
            require(job['grant_json'] == canonical_json(grant_payload(grant)) and self.clock() < min(job['deadline'], grant.expires_at),
                    'The original acquisition authority expired or changed.', 'PERMISSION_DENIED')
            require(not db.execute("SELECT 1 FROM attempts WHERE job_id=? AND state IN ('reserved','uncertain')", (job_id,)).fetchone(),
                    'Reconcile physical acquisition before resuming.', 'ACCOUNTING_UNAVAILABLE')
            db.execute("UPDATE jobs SET state='queued',reason=NULL,receipt_seq=receipt_seq+1 WHERE id=?", (job_id,))
            db.execute('UPDATE intelligence_processing SET generation=? WHERE job_id=?', (job['generation'], job_id))
        return self.status(job_id, grant)
