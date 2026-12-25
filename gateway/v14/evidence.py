"""Receipt-level verification independent of model sampling, review and prose."""
import hashlib
import hmac
import json
import re
import time
from v14.engineering_crypto import EngineeringCipher

MAX_AGE_MS = 120000
MAX_INLINE_BYTES = 128 * 1024
MAX_LEDGER_BYTES = 128 * 1024 * 1024
MAX_RECEIPTS = 10000
OMITTED = {'content', 'body', 'text', 'patch', 'message', 'summary', 'description', 'instructions', 'log', 'logs', 'error', 'error_message'}
CRITERION_TYPES = {'SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION', 'REMOTE_ACTION', 'DEVICE_QUALIFICATION', 'RELEASE_PUBLICATION'}
VERIFIED_CRITERIA = {'BEHAVIOR_VERIFIED', 'REMOTE_ACTION_VERIFIED', 'DEVICE_QUALIFIED', 'RELEASE_PUBLISHED'}
CRITERION_KINDS = {'SOURCE_CHANGE': {'behavior_test'}, 'BEHAVIOR_VERIFICATION': {'behavior_test'},
                   'REMOTE_ACTION': {'api_receipt'}, 'DEVICE_QUALIFICATION': {'device_trace'},
                   'RELEASE_PUBLICATION': {'artifact'}}
CRITERION_SOURCES = {'SOURCE_CHANGE': {'HOST_VALIDATION', 'GITHUB_TEST_REPORT', 'MANAGED_DEVICE_TRACE'},
                     'BEHAVIOR_VERIFICATION': {'HOST_VALIDATION', 'GITHUB_TEST_REPORT', 'MANAGED_DEVICE_TRACE'},
                     'REMOTE_ACTION': {'GITHUB_OPERATION_JOURNAL'}, 'DEVICE_QUALIFICATION': {'MANAGED_DEVICE_TRACE'},
                     'RELEASE_PUBLICATION': {'GITHUB_RELEASE_OBSERVATION'}}


def criterion_type(requirement):
    return requirement.get('type', 'SOURCE_CHANGE')


def verification_only(request):
    requirements = request.get('acceptance', [])
    return bool(requirements) and all(criterion_type(item) == 'BEHAVIOR_VERIFICATION' for item in requirements)


def verifies_existing_revision(request):
    requirements = request.get('acceptance', [])
    return bool(requirements) and all(criterion_type(item) != 'SOURCE_CHANGE' for item in requirements)


def criterion_observed(kind, row, target_sha):
    """Producer-specific success, separate from a successful transport or handler."""
    if row.get('status') != 'PASSED':
        return False
    if kind in {'SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION'}:
        return row.get('scope') == 'behavior'
    if kind == 'REMOTE_ACTION':
        return (row.get('scope') == 'remote_action' and row.get('authorized') is True
                and row.get('outcome') == 'CONFIRMED' and row.get('target_sha') == target_sha
                and isinstance(row.get('operation_id'), str) and row['operation_id'].startswith('operation_')
                and row.get('dispatch_observed') is True and row.get('remote_state_verified') is True)
    if kind == 'DEVICE_QUALIFICATION':
        return (row.get('scope') == 'device' and row.get('executed') is True and row.get('physical_device') is True
                and row.get('target_sha') == target_sha and bool(row.get('device_id')) and bool(row.get('platform'))
                and bool(row.get('execution_id')) and bool(re.fullmatch('[a-f0-9]{64}', str(row.get('artifact_sha256')))))
    if kind == 'RELEASE_PUBLICATION':
        return (row.get('scope') == 'release' and row.get('published') is True and row.get('draft') is False
                and row.get('prerelease') is False
                and row.get('target_sha') == target_sha and type(row.get('release_id')) is int and row['release_id'] > 0
                and bool(row.get('tag')) and type(row.get('asset_id')) is int and row['asset_id'] > 0
                and row.get('asset_verified') is True and bool(re.fullmatch('sha256:[a-f0-9]{64}', str(row.get('digest')))))
    return False


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False, allow_nan=False)


def inline_payload(value):
    """Stop aggregate serialization at the inline limit; larger values stream to artifacts."""
    parts, size = [], 0
    encoder = json.JSONEncoder(sort_keys=True, separators=(',', ':'), ensure_ascii=False, allow_nan=False)
    for part in encoder.iterencode(value):
        size += len(part.encode('utf-8'))
        if size > MAX_INLINE_BYTES:
            return None
        parts.append(part)
    return ''.join(parts)


def facts(result, limit=256):
    found = {}
    def visit(value, path, depth):
        if len(found) >= limit or depth > 12:
            return
        if isinstance(value, dict):
            for key, item in value.items():
                if key.lower() not in OMITTED and not re.search('token|secret|password|authorization|cookie', key, re.I):
                    visit(item, path + '/' + key.replace('~', '~0').replace('/', '~1'), depth + 1)
        elif isinstance(value, list):
            for index, item in enumerate(value[:100]):
                visit(item, path + '/' + str(index), depth + 1)
        elif value is not None and len(str(value)) <= 240:
            found[path] = value
    visit(result, '', 0)
    return found


def verify(claim, receipts, now_ms, epoch):
    receipt_id, pointer = claim.get('receipt_id', ''), claim.get('pointer', '')
    receipt = receipts.get(receipt_id, {})
    values = facts(receipt.get('result'))
    observed = values.get(pointer)
    timestamp = receipt.get('observed_at_ms', 0)
    if not receipt or pointer not in values or 'value' not in claim or receipt.get('success') is not True or receipt.get('trusted') is not True:
        status = 'NOT_MEASURED'
    elif timestamp <= 0 or timestamp > now_ms or (not receipt.get('immutable') and (now_ms - timestamp > MAX_AGE_MS or receipt.get('epoch') != epoch)):
        status = 'STALE'
    elif canonical(observed) != canonical(claim['value']):
        status = 'CONTRADICTED'
    else:
        status = 'VERIFIED'
    result = {'status': status, 'receipt_id': receipt_id, 'pointer': pointer, 'observed_at_ms': timestamp}
    if status in {'VERIFIED', 'CONTRADICTED'}:
        result['observed'] = observed
    return result


class EvidenceLedger:
    """Append-only, hash-linked private records. No model can update or delete them."""
    def __init__(self, store):
        self.store = store

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS engineering_evidence ('
                   'job_id TEXT NOT NULL, sequence INTEGER NOT NULL, receipt_id TEXT NOT NULL UNIQUE, '
                   'observed_at_ms INTEGER NOT NULL, kind TEXT NOT NULL, payload TEXT NOT NULL, '
                   'previous_hash TEXT NOT NULL, hash TEXT NOT NULL, PRIMARY KEY(job_id,sequence))')
        db.execute("CREATE TRIGGER IF NOT EXISTS engineering_evidence_no_update BEFORE UPDATE ON engineering_evidence BEGIN SELECT RAISE(ABORT, 'Evidence is append-only'); END")
        db.execute("CREATE TRIGGER IF NOT EXISTS engineering_evidence_no_delete BEFORE DELETE ON engineering_evidence BEGIN SELECT RAISE(ABORT, 'Archive the ledger instead of deleting evidence'); END")
        db.execute('CREATE TABLE IF NOT EXISTS engineering_evidence_fact_index ('
                   'job_id TEXT NOT NULL, fact_hash TEXT NOT NULL, first_sequence INTEGER NOT NULL, '
                   'PRIMARY KEY(job_id,fact_hash))')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_evidence_yield ('
                   'job_id TEXT NOT NULL, sequence INTEGER NOT NULL, receipt_id TEXT NOT NULL UNIQUE, '
                   'operation_id TEXT, operation_id_kind TEXT NOT NULL, fact_count INTEGER NOT NULL, '
                   'new_fact_count INTEGER NOT NULL, PRIMARY KEY(job_id,sequence))')

    @staticmethod
    def _operation_identity(payload, receipt_id):
        if isinstance(payload, dict):
            for field, kind in (('physical_request_id', 'PHYSICAL_REQUEST'), ('operation_id', 'REMOTE_OPERATION'),
                                ('request_id', 'REQUEST'), ('tool_call_id', 'TOOL_CALL')):
                value = payload.get(field)
                if isinstance(value, str) and re.fullmatch(r'[A-Za-z0-9_-]{1,128}', value):
                    return value, kind
        # The append receipt is an observed local operation identity, not a
        # fabricated remote request or engineering job identifier.
        return receipt_id, 'EVIDENCE_APPEND'

    @staticmethod
    def _measure_yield(db, job_id, sequence, receipt_id, payload):
        result = payload.get('result') if isinstance(payload, dict) and 'result' in payload else payload
        observed = facts(result)
        key = EngineeringCipher.key(db, create=True)
        identities = [hmac.new(key, canonical([pointer, value]).encode('utf-8'), hashlib.sha256).hexdigest()
                      for pointer, value in sorted(observed.items())]
        novel = 0
        for identity in identities:
            inserted = db.execute('INSERT OR IGNORE INTO engineering_evidence_fact_index VALUES(?,?,?)',
                                  (job_id, identity, sequence)).rowcount
            novel += max(0, inserted)
        operation_id, operation_kind = EvidenceLedger._operation_identity(payload, receipt_id)
        db.execute('INSERT INTO engineering_evidence_yield VALUES(?,?,?,?,?,?,?)',
                   (job_id, sequence, receipt_id, operation_id, operation_kind, len(identities), novel))
        return {'operation_id': operation_id, 'operation_id_kind': operation_kind,
                'fact_count': len(identities), 'new_fact_count': novel}

    def append(self, job, kind, payload):
        # Private storage only. Headers, credentials and signed redirect URLs are never accepted.
        inline = inline_payload(payload)
        observed = int(self.store.now() * 1000)
        def save(db):
            self.schema(db)
            count, size = db.execute('SELECT COUNT(*),COALESCE(SUM(LENGTH(CAST(payload AS BLOB))),0) FROM engineering_evidence WHERE job_id=?', (job['id'],)).fetchone()
            if count >= MAX_RECEIPTS:
                raise ValueError('Job evidence capacity reached; retained receipts were not discarded')
            raw = inline
            if raw is None:
                from v14.engineering_artifacts import EngineeringArtifacts
                # Pins, content-addressed chunks, the receipt and its derived index
                # are one commit. A failed append cannot strand pinned evidence.
                reference = EngineeringArtifacts(self.store).put_json(
                    job, payload, 'evidence:' + kind[:80], transaction=db)
                raw = canonical({'result_ref': reference, 'source': payload.get('source'), 'success': payload.get('success'),
                                 'trusted': payload.get('trusted'), 'head_sha': payload.get('head_sha'),
                                 'observed_at_ms': payload.get('observed_at_ms'), 'facts': facts(payload)})
            previous = db.execute('SELECT hash FROM engineering_evidence WHERE job_id=? ORDER BY sequence DESC LIMIT 1', (job['id'],)).fetchone()
            previous_hash = previous[0] if previous else ''
            encrypted = EngineeringCipher.encrypt(db, job['id'] + ':' + str(count), raw)
            if size + len(encrypted.encode()) > MAX_LEDGER_BYTES:
                raise ValueError('Job evidence capacity reached; retained receipts were not discarded')
            row = canonical([job['id'], count, observed, kind, encrypted, previous_hash])
            digest = hashlib.sha256(row.encode()).hexdigest()
            receipt_id = 'ev_' + digest[:24]
            db.execute('INSERT INTO engineering_evidence VALUES(?,?,?,?,?,?,?,?)',
                       (job['id'], count, receipt_id, observed, kind, encrypted, previous_hash, digest))
            evidence_yield = self._measure_yield(db, job['id'], count, receipt_id, payload)
            if kind == 'github_api':
                from v14 import engineering_trace
                engineering_trace.github(db, job, payload, receipt_id)
            from v14.workspace_evidence import index as index_workspace
            index_workspace(db, job, payload, count, receipt_id)
            return {'receipt_id': receipt_id, 'sequence': count, 'observed_at_ms': observed, 'sha256': digest,
                    'payload_sha256': hashlib.sha256(raw.encode('utf-8')).hexdigest(),
                    'evidence_yield': evidence_yield}
        return self.store.tx(save)

    def yield_page(self, job_id, after=-1):
        if type(after) is not int or after < -1:
            raise ValueError('Invalid evidence-yield cursor')
        def read(db):
            self.schema(db)
            rows = db.execute('SELECT sequence,receipt_id,operation_id,operation_id_kind,fact_count,new_fact_count '
                              'FROM engineering_evidence_yield WHERE job_id=? AND sequence>? ORDER BY sequence LIMIT 101',
                              (job_id, after)).fetchall()
            visible = rows[:100]
            return {'operations': [{'sequence': row[0], 'receipt_id': row[1], 'operation_id': row[2],
                                    'operation_id_kind': row[3], 'fact_count': row[4],
                                    'new_fact_count': row[5]} for row in visible],
                    'has_more': len(rows) > 100,
                    'next_cursor': visible[-1][0] if visible else after}
        return self.store.tx(read)

    def page(self, job_id, after=-1):
        if type(after) is not int or after < -1:
            raise ValueError('Invalid evidence cursor')
        def read(db):
            self.schema(db)
            rows = db.execute('SELECT sequence,receipt_id,observed_at_ms,kind,previous_hash,hash FROM engineering_evidence WHERE job_id=? AND sequence>? ORDER BY sequence LIMIT 21', (job_id, after)).fetchall()
            # Metadata is the default. Raw source is fetched separately by receipt ID.
            return {'receipts': [{'sequence': row[0], 'receipt_id': row[1], 'observed_at_ms': row[2], 'kind': row[3], 'previous_hash': row[4], 'sha256': row[5]} for row in rows[:20]],
                    'has_more': len(rows) > 20, 'next_cursor': rows[min(len(rows), 20) - 1][0] if rows else after}
        return self.store.tx(read)

    def read(self, job_id, receipt_id):
        def fetch(db):
            self.schema(db)
            row = db.execute('SELECT sequence,observed_at_ms,kind,payload,previous_hash,hash FROM engineering_evidence WHERE job_id=? AND receipt_id=?', (job_id, receipt_id)).fetchone()
            if row is None:
                return None
            expected = hashlib.sha256(canonical([job_id, row[0], row[1], row[2], row[3], row[4]]).encode()).hexdigest()
            if expected != row[5]:
                raise ValueError('Evidence integrity mismatch')
            plaintext = EngineeringCipher.decrypt(db, job_id + ':' + str(row[0]), row[3])
            return {'receipt_id': receipt_id, 'observed_at_ms': row[1], 'kind': row[2], 'payload': json.loads(plaintext),
                    'sha256': row[5], 'payload_sha256': hashlib.sha256(plaintext.encode('utf-8')).hexdigest()}
        return self.store.tx(fetch)


def observation_failure(readiness, job=None):
    """Verify structured inventory receipts without treating the bounded check preview as the full population."""
    if not isinstance(readiness, dict):
        return 'Invalid PR observation'
    data = job['data'] if job else {}
    head, base, pr = (readiness.get(k) for k in ('head_sha', 'base_sha', 'pr'))
    if job and (data.get('head_sha') != head or data.get('pr') is not None and pr != data['pr']
                or data.get('base_sha') is not None and data['base_sha'] != base):
        return 'PR identity or base revision changed'
    if (data.get('admission', {}).get('policy_sha256') and readiness.get('checks_passed') is True
            and ('check_inventory' not in readiness or 'inventory_sha256' not in (readiness.get('changed_file_coverage') or {}))):
        return 'Missing revision-bound CI or changed-file inventory'
    if readiness.get('checks_failed') or readiness.get('checks_blocked'):
        return 'CI results are inconsistent'
    if 'check_inventory' in readiness:
        from v14.engineering_check_inventory import public_inventory_receipt
        inventory = readiness['check_inventory']
        receipt = inventory.get('completeness') if isinstance(inventory, dict) else None
        if not isinstance(receipt, dict) or not isinstance(receipt.get('repository'), str):
            return 'Missing CI context receipt'
        request = job['request'] if job else {'repository': receipt['repository']}
        checked = public_inventory_receipt({'request': request, 'data': {'readiness': readiness, 'head_sha': head, 'pr': pr}})
        if (not checked or checked['status'] != 'COMPLETE' or not checked['observed_count']
                or inventory.get('first_page_revalidated') is not True or inventory.get('checks_passed') is not True
                or inventory.get('aggregate_conflict') is not False or inventory.get('unsatisfied_count') != 0
                or inventory.get('blocked_count') != 0 or inventory.get('policy_observed') is not True
                or inventory.get('projected_count') != len(readiness.get('checks') or [])):
            return 'CI context inventory is stale or incomplete'
    if 'changed_file_coverage' not in readiness:
        return None
    coverage = readiness['changed_file_coverage']
    if not isinstance(coverage, dict) or coverage.get('complete') is not True:
        return 'Changed-file coverage is incomplete for this PR revision'
    if set(coverage) == {'complete'} and 'check_inventory' not in readiness:
        return None
    paths, renamed = readiness.get('changed_files'), coverage.get('renamed', {})
    if (not isinstance(paths, list) or not all(isinstance(path, str) and path for path in paths)
            or not isinstance(renamed, dict) or not set(renamed).issubset(paths)
            or not all(isinstance(old, str) and old for old in renamed.values())
            or coverage.get('head_sha') != head or coverage.get('base_sha') != base
            or coverage.get('remote_revision_revalidated') is not True or coverage.get('missing') != 0
            or type(coverage.get('expected')) is not int or type(coverage.get('observed_unique')) is not int
            or not len(set(paths)) == len(paths) == coverage['expected'] == coverage['observed_unique']):
        return 'Changed-file inventory is stale or inconsistent'
    if job and 'inventory_sha256' in coverage:
        from v14.github_collection import digest
        from v14.pull_file_inventory import inventory_binding
        binding = inventory_binding(job, pr, base, head, len(paths))
        if (coverage.get('page_scope_sha256', binding) != binding
                or coverage['inventory_sha256'] != digest([binding, sorted((p, renamed.get(p)) for p in paths)])):
            return 'Changed-file evidence no longer matches its observed scope'
    return None


def completion_gate(job, readiness, merged=False, *, semantic_receipts=()):
    """Check explicit acceptance contracts and actual CI. Model summaries are not inputs."""
    failures = []
    data = job['data']
    if readiness.get('head_sha') != data.get('head_sha'):
        failures.append('PR head changed')
    checks = readiness.get('checks', [])
    if not checks or readiness.get('checks_passed') is not True:
        failures.append('No complete successful CI receipt')
    for check in checks:
        if check.get('required') is True and check.get('status') != 'SUCCESS':
            failures.append('Required check did not pass: ' + str(check.get('name')))
    stale = observation_failure(readiness, job)
    if stale:
        failures.append(stale)
    authoritative = not failures
    changed = set(readiness.get('changed_files', []))
    passed = {check.get('name') for check in checks if check.get('status') == 'SUCCESS'}
    requirements, deferred = [], []
    if not job['request'].get('acceptance'):
        failures.append('No explicit feature acceptance manifest is available')
    for requirement in job['request'].get('acceptance', []):
        kind = criterion_type(requirement)
        tested = set(requirement['checks']) <= passed
        if requirement.get('phase') == 'POST_MERGE' and kind in {'REMOTE_ACTION', 'DEVICE_QUALIFICATION', 'RELEASE_PUBLICATION'} and not merged:
            # Admission must bind every deferred requirement to a host-approved
            # producer. Deferral permits merge only, never terminal completion.
            approved = job['data'].get('admission', {}).get('typed_acceptance_producers', [])
            expected = requirement.get('evidence', [])
            if expected and all(any(producer.get('requirement_id') == requirement['id'] and producer.get('type') == kind
                                    and producer.get('name') == item['name'] and producer.get('phase') == 'POST_MERGE'
                                    for producer in approved) for item in expected):
                if not tested:
                    failures.append('Acceptance CI evidence missing: ' + requirement['id'])
                deferred.append(requirement['id'])
                requirements.append(dict(requirement, type=kind, status='AWAITING_POST_MERGE_EVIDENCE', receipt_ids=[],
                                         changed_paths_required=False, head_sha=readiness.get('head_sha')))
                continue
        implemented = set(requirement['paths']) <= changed if kind == 'SOURCE_CHANGE' else True
        rows = [row for row in semantic_receipts if row.get('requirement_id') == requirement['id'] and row.get('trusted') is True
                and row.get('source') in CRITERION_SOURCES.get(kind, set()) and row.get('receipt_id')]
        current = [row for row in rows if row.get('head_sha') == readiness.get('head_sha') and row.get('repository') == job['request'].get('repository')
                   and row.get('branch') == job['request'].get('branch') and row.get('binding_id') == job['request'].get('execution_binding_id')]
        expected = requirement.get('evidence') or [{'kind': 'behavior_test', 'name': requirement['id']}]
        matching = [row for row in current if row.get('kind') in CRITERION_KINDS.get(kind, set())
                    and any(row.get('kind') == item['kind'] and row.get('name') == item['name'] for item in expected)]
        contradicted = any(row.get('status') in {'FAILED', 'CONTRADICTED'} for row in matching)
        target_sha = data.get('merge_sha') if merged and (kind in {'DEVICE_QUALIFICATION', 'RELEASE_PUBLICATION'} or requirement.get('phase') == 'POST_MERGE') else readiness.get('head_sha')
        verified = bool(expected) and all(any(row.get('kind') == item['kind'] and row.get('name') == item['name']
                                             and criterion_observed(kind, row, target_sha) for row in matching) for item in expected)
        success = {'SOURCE_CHANGE': 'BEHAVIOR_VERIFIED', 'BEHAVIOR_VERIFICATION': 'BEHAVIOR_VERIFIED',
                   'REMOTE_ACTION': 'REMOTE_ACTION_VERIFIED', 'DEVICE_QUALIFICATION': 'DEVICE_QUALIFIED',
                   'RELEASE_PUBLICATION': 'RELEASE_PUBLISHED'}.get(kind, 'UNAVAILABLE')
        status = 'CONTRADICTED' if contradicted else success if implemented and tested and verified else 'STALE' if rows and not current else 'IMPLEMENTED' if kind == 'SOURCE_CHANGE' and implemented else 'UNAVAILABLE'
        if not authoritative and status in VERIFIED_CRITERIA:
            status = 'STALE'
        requirements.append(dict(requirement, type=kind, status=status, receipt_ids=[row['receipt_id'] for row in matching],
                                 scope='Trusted producer evidence for this criterion and exact repository revision',
                                 changed_paths_required=kind == 'SOURCE_CHANGE', head_sha=readiness.get('head_sha'), target_sha=target_sha))
        if not implemented or not tested or not verified or contradicted:
            failures.append('Acceptance evidence missing: ' + requirement['id'])
    # Preserve the user-visible order, but settle prerequisites first. A
    # downstream test observation cannot certify a missing upstream objective.
    if any(row.get('depends_on') for row in requirements):
        from v14.acceptance_dependencies import ordered
        lookup = {item['id']: item for item in requirements}
        for key in ordered(requirements):
            row = lookup[key]
            missing = [prior for prior in row.get('depends_on', []) if lookup[prior]['status'] not in VERIFIED_CRITERIA]
            if missing and row['status'] in VERIFIED_CRITERIA:
                row.update(status='PREREQUISITE_UNVERIFIED', missing_dependencies=missing)
                failures.append('Acceptance dependencies missing: ' + key)
    if merged:
        result = data.get('result', {})
        if result.get('merged') is not True or result.get('merge_sha') != data.get('merge_sha'):
            failures.append('Actual merge result was not verified')
    return {'schema': 'github.completion.v2', 'passed': not failures and not deferred, 'merge_ready': not failures,
            'failures': failures + (['Post-merge acceptance evidence is pending'] if deferred else []), 'deferred_requirements': deferred,
            'head_sha': data.get('head_sha'), 'acceptance_configured': bool(job['request'].get('acceptance')), 'requirements': requirements,
            'verified_requirements': [item['id'] for item in requirements if item['status'] in VERIFIED_CRITERIA],
            'remaining_requirements': [item['id'] for item in requirements if item['status'] not in VERIFIED_CRITERIA],
            'next_action': 'REVIEW_EXACT_COMMIT_FOR_MERGE' if not failures and not merged else 'NONE' if not failures else 'VERIFY_REMAINING_REQUIREMENTS',
            'scope': 'Explicit typed feature acceptance evidence plus exact-head workflow and merge receipts.',
            'benchmark_status': 'NOT_MEASURED', 'local_test_execution': 'NOT_MEASURED'}
