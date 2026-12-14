"""Atomic research-request spending and idempotent crawler inference checkpoints."""
from __future__ import annotations

import copy
import json
import sqlite3
import time

from v14.crawler_contracts import CrawlerInferenceError, canonical, digest, require


class CrawlerLedger:
    def __init__(self, transaction, clock=time.time):
        self.transaction, self.clock = transaction, clock
        self.tx(lambda db: None)

    @staticmethod
    def schema(db):
        db.row_factory = sqlite3.Row
        statements = (
            'CREATE TABLE IF NOT EXISTS crawler_intelligence_budgets ('
            'principal TEXT NOT NULL, root_id TEXT NOT NULL, limit_usd INTEGER NOT NULL, receipt_seq INTEGER NOT NULL DEFAULT 0, '
            'PRIMARY KEY(principal,root_id))',
            'CREATE TABLE IF NOT EXISTS crawler_intelligence_operations ('
            'principal TEXT NOT NULL, operation_id TEXT NOT NULL, root_id TEXT NOT NULL, '
            'fingerprint TEXT NOT NULL, policy TEXT NOT NULL, route TEXT NOT NULL, '
            'state TEXT NOT NULL, reserved INTEGER NOT NULL, spent INTEGER NOT NULL DEFAULT 0, '
            'result TEXT, error TEXT, created REAL NOT NULL, updated REAL NOT NULL, identity TEXT, '
            'PRIMARY KEY(principal,operation_id))',
            'CREATE INDEX IF NOT EXISTS crawler_intelligence_root '
            'ON crawler_intelligence_operations(principal,root_id)',
            'CREATE TABLE IF NOT EXISTS crawler_intelligence_cache ('
            'key TEXT PRIMARY KEY, principal TEXT NOT NULL, policy TEXT NOT NULL, '
            'result TEXT NOT NULL, created REAL NOT NULL, expires REAL NOT NULL)',
        )
        for statement in statements:
            db.execute(statement)
        if 'identity' not in {row[1] for row in db.execute('PRAGMA table_info(crawler_intelligence_operations)')}:
            db.execute('ALTER TABLE crawler_intelligence_operations ADD COLUMN identity TEXT')
        if 'receipt_seq' not in {row[1] for row in db.execute('PRAGMA table_info(crawler_intelligence_budgets)')}:
            db.execute('ALTER TABLE crawler_intelligence_budgets ADD COLUMN receipt_seq INTEGER NOT NULL DEFAULT 0')

    def tx(self, action):
        def run(db):
            self.schema(db)
            return action(db)
        return self.transaction(run)

    @staticmethod
    def totals(db, principal, root):
        row = db.execute('SELECT COALESCE(SUM(spent),0),COALESCE(SUM(reserved),0) '
                         'FROM crawler_intelligence_operations WHERE principal=? AND root_id=?',
                         (principal, root)).fetchone()
        return {'spentCloudMicrousd': row[0], 'reservedCloudMicrousd': row[1]}

    @staticmethod
    def bump(db, principal, root):
        db.execute('UPDATE crawler_intelligence_budgets SET receipt_seq=receipt_seq+1 WHERE principal=? AND root_id=?',
                   (principal, root))

    def receipt(self, db, principal, root):
        row = db.execute('SELECT receipt_seq FROM crawler_intelligence_budgets WHERE principal=? AND root_id=?',
                         (principal, root)).fetchone()
        return dict(self.totals(db, principal, root), accountingRevision=row[0] if row else 0)

    def recover(self):
        """A reserved dispatch is never replayed automatically after process death."""
        def run(db):
            for row in db.execute("SELECT DISTINCT principal,root_id FROM crawler_intelligence_operations WHERE state IN ('reserved','dispatched')").fetchall():
                self.bump(db, row['principal'], row['root_id'])
            db.execute("UPDATE crawler_intelligence_operations SET state='uncertain',error='PROCESS_INTERRUPTED',updated=? "
                       "WHERE state='dispatched'", (self.clock(),))
            db.execute("UPDATE crawler_intelligence_operations SET state='not_dispatched',reserved=0,error='PROCESS_INTERRUPTED_BEFORE_DISPATCH',updated=? "
                       "WHERE state='reserved'", (self.clock(),))
        self.tx(run)

    def previous(self, principal, request):
        def run(db):
            row = db.execute('SELECT * FROM crawler_intelligence_operations WHERE principal=? AND operation_id=?',
                             (principal, request['operationId'])).fetchone()
            if row is None:
                return None
            require(row['fingerprint'] == digest(canonical(request)),
                    'The operation identity already belongs to different crawler work.', 'CRAWLER_OPERATION_CONFLICT', 409)
            if row['state'] == 'completed':
                return dict(json.loads(row['result']), **self.receipt(db, principal, row['root_id']))
            if row['state'] == 'not_dispatched':
                return None
            raise CrawlerInferenceError('INFERENCE_OUTCOME_UNKNOWN' if row['state'] in {'uncertain', 'dispatched'} else 'CRAWLER_OPERATION_ACTIVE',
                                        'Reconcile the original crawler operation before trying it again.', 409)
        return self.tx(run)

    def reserve(self, principal, request, route, maximum):
        require(type(maximum) is int and 0 <= maximum <= 500000, 'The next paid request exceeds the crawler budget.', 'CRAWLER_BUDGET_EXHAUSTED', 409)
        def run(db):
            fingerprint = digest(canonical(request))
            previous = db.execute('SELECT * FROM crawler_intelligence_operations WHERE principal=? AND operation_id=?',
                                  (principal, request['operationId'])).fetchone()
            if previous:
                require(previous['fingerprint'] == fingerprint, 'Crawler operation identity changed.', 'CRAWLER_OPERATION_CONFLICT', 409)
                require(previous['state'] == 'not_dispatched', 'The original operation must be reconciled.', 'CRAWLER_OPERATION_ACTIVE', 409)
            db.execute('INSERT OR IGNORE INTO crawler_intelligence_budgets (principal,root_id,limit_usd) VALUES (?,?,?)',
                       (principal, request['rootRunId'], request['cloudBudgetMicrousd']))
            limit = db.execute('SELECT limit_usd FROM crawler_intelligence_budgets WHERE principal=? AND root_id=?',
                               (principal, request['rootRunId'])).fetchone()[0]
            # A new job or policy cannot replenish the accepted research budget.
            limit = min(limit, request['cloudBudgetMicrousd'])
            db.execute('UPDATE crawler_intelligence_budgets SET limit_usd=? WHERE principal=? AND root_id=?',
                       (limit, principal, request['rootRunId']))
            used = self.totals(db, principal, request['rootRunId'])
            require(sum(used.values()) + maximum <= limit, 'The shared research request has no remaining paid allowance.',
                    'CRAWLER_BUDGET_EXHAUSTED', 409)
            if previous:
                db.execute("UPDATE crawler_intelligence_operations SET state='reserved',route=?,reserved=?,error=NULL,updated=? "
                           'WHERE principal=? AND operation_id=?',
                           (route, maximum, self.clock(), principal, request['operationId']))
            else:
                count = db.execute("SELECT COUNT(*) FROM crawler_intelligence_operations WHERE principal=? AND state IN ('reserved','dispatched')",
                                   (principal,)).fetchone()[0]
                require(count < 32, 'Crawler processing queue is full.', 'CRAWLER_QUEUE_FULL', 429)
                db.execute('INSERT INTO crawler_intelligence_operations '
                           '(principal,operation_id,root_id,fingerprint,policy,route,state,reserved,created,updated,identity) '
                           "VALUES (?,?,?,?,?,?,'reserved',?,?,?,?)",
                           (principal, request['operationId'], request['rootRunId'], fingerprint,
                            request['policyFingerprint'], route, maximum, self.clock(), self.clock(), canonical({
                                'profileUid': request['profileUid'], 'model': request['model'],
                                'sourceId': request['source']['sourceId'], 'contentHash': request['source']['contentHash']})))
            self.bump(db, principal, request['rootRunId'])
        self.tx(run)

    def dispatched(self, principal, operation):
        def run(db):
            changed = db.execute("UPDATE crawler_intelligence_operations SET state='dispatched',updated=? "
                                 "WHERE principal=? AND operation_id=? AND state='reserved'", (self.clock(), principal, operation)).rowcount
            require(changed == 1, 'The crawler operation cannot dispatch again.', 'CRAWLER_OPERATION_CONFLICT', 409)
        self.tx(run)

    def failed(self, principal, operation, code):
        def run(db):
            row = db.execute('SELECT state,root_id FROM crawler_intelligence_operations WHERE principal=? AND operation_id=?',
                             (principal, operation)).fetchone()
            if row is None or row['state'] == 'completed':
                return
            state = 'not_dispatched' if row['state'] in {'reserved', 'not_dispatched'} else 'uncertain'
            db.execute('UPDATE crawler_intelligence_operations SET state=?,reserved=CASE WHEN ? THEN 0 ELSE reserved END,error=?,updated=? '
                       'WHERE principal=? AND operation_id=?',
                       (state, state == 'not_dispatched', code, self.clock(), principal, operation))
            self.bump(db, principal, row['root_id'])
        self.tx(run)

    def cached(self, principal, request, key):
        def run(db):
            row = db.execute('SELECT * FROM crawler_intelligence_cache WHERE key=? AND principal=? AND policy=?',
                             (key, principal, request['policyFingerprint'])).fetchone()
            if row is None or not row['created'] <= self.clock() < row['expires']:
                return None
            if self.clock() - row['created'] > request['freshnessSeconds']:
                return None
            result = copy.deepcopy(json.loads(row['result']))
            result.update(operationId=request['operationId'], sourceId=request['source']['sourceId'], cacheHit=True,
                          inputTokens=0, outputTokens=0, modelCalls=0, costStatus='cached_no_request')
            result['analysis']['reusedAt'] = self.clock()
            for claim in result['claims']:
                claim.update(sourceId=request['source']['sourceId'], url=request['source']['url'],
                             fetchedAt=request['source'].get('fetchedAt'), publishedAt=request['source'].get('publishedAt'))
            for comparison in result.get('comparisons', []):
                comparison.update(leftSourceId=request['source']['sourceId'], leftUrl=request['source']['url'])
            return result
        return self.tx(run)

    def prior_evidence(self, principal, request, evidence_scope):
        """Only committed, previously passage-checked evidence in the same scope."""
        def run(db):
            rows = db.execute("SELECT result FROM crawler_intelligence_operations WHERE principal=? AND root_id=? "
                              "AND policy=? AND state='completed' ORDER BY updated DESC LIMIT 32",
                              (principal, request['rootRunId'], request['policyFingerprint'])).fetchall()
            evidence, sources = [], set()
            for row in rows:
                result = json.loads(row['result'])
                if result.get('analysis', {}).get('evidenceScope') != evidence_scope:
                    continue
                content_hash = result.get('contentHash')
                if content_hash == request['source']['contentHash'] or content_hash in sources:
                    continue
                added = 0
                for claim in result.get('claims', [])[:2]:
                    if claim.get('verification') != 'source_passage_match':
                        continue
                    passage = claim['passage'][:1200]
                    evidence.append({'sourceId': claim['sourceId'], 'contentHash': content_hash,
                                     'passage': passage, 'passageHash': digest(passage), 'url': claim['url'],
                                     'claim': claim['claim'][:800], 'fetchedAt': claim.get('fetchedAt')})
                    added += 1
                if added:
                    sources.add(content_hash)
                if len(sources) >= 4 or len(evidence) >= 8:
                    break
            return evidence
        return self.tx(run)

    def complete(self, principal, request, result, actual, cache_key=None):
        require(actual is None or type(actual) is int and actual >= 0, 'Invalid provider usage receipt.', 'CRAWLER_USAGE_INVALID', 409)
        def run(db):
            row = db.execute('SELECT * FROM crawler_intelligence_operations WHERE principal=? AND operation_id=?',
                             (principal, request['operationId'])).fetchone()
            require(row is not None and row['state'] in {'reserved', 'dispatched'}, 'Crawler completion has no active owner.', 'CRAWLER_OPERATION_CONFLICT', 409)
            # Missing usage retains the entire reservation. An anomalous receipt
            # is recorded, freezes future paid work, and is never rounded down.
            stored = dict(result)
            if actual is not None and actual > row['reserved']:
                stored['costStatus'] = 'provider_receipt_exceeded_reservation'
            db.execute("UPDATE crawler_intelligence_operations SET state='completed',spent=?,reserved=?,result=?,updated=? "
                       'WHERE principal=? AND operation_id=?',
                       (actual or 0, row['reserved'] if actual is None else 0, canonical(stored), self.clock(), principal, request['operationId']))
            self.bump(db, principal, request['rootRunId'])
            if cache_key and request['caching'] and request['freshnessSeconds'] > 0:
                db.execute('INSERT INTO crawler_intelligence_cache VALUES (?,?,?,?,?,?) '
                           'ON CONFLICT(key) DO UPDATE SET result=excluded.result,created=excluded.created,expires=excluded.expires',
                           (cache_key, principal, request['policyFingerprint'], canonical(stored), self.clock(),
                            self.clock() + request['freshnessSeconds']))
                db.execute('DELETE FROM crawler_intelligence_cache WHERE expires<=?', (self.clock(),))
                # Cache has a fixed bound per principal; job receipts remain
                # separately durable and cannot be evicted to reset spending.
                db.execute('DELETE FROM crawler_intelligence_cache WHERE principal=? AND key NOT IN '
                           '(SELECT key FROM crawler_intelligence_cache WHERE principal=? ORDER BY created DESC LIMIT 512)',
                           (principal, principal))
            return dict(stored, **self.receipt(db, principal, request['rootRunId']))
        return self.tx(run)

    def status(self, principal, operation):
        def run(db):
            row = db.execute('SELECT * FROM crawler_intelligence_operations WHERE principal=? AND operation_id=?',
                             (principal, operation)).fetchone()
            require(row is not None, 'Crawler operation is not available in this account.', 'CRAWLER_OPERATION_NOT_FOUND', 404)
            result = {'schemaVersion': 1, 'operationId': operation, 'rootRunId': row['root_id'],
                      **json.loads(row['identity'] or '{}'), 'state': row['state'], 'error': row['error'],
                      **self.receipt(db, principal, row['root_id'])}
            if row['state'] == 'completed':
                result['result'] = dict(json.loads(row['result']), **self.receipt(db, principal, row['root_id']))
            return result
        return self.tx(run)
