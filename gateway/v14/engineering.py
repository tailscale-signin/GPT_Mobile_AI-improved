"""Durable engineering state machine and supervisor. No model can grant approval."""
from v14.pull_change_review import current_review, record_findings
from v14.engineering_branch_review import current_branch_review
from v14.engineering_scope import accepted_scope
from v14.adaptive_sampling import validate_policy
import json
import hashlib
import contextvars
import os
import re
import threading
from concurrent.futures import ThreadPoolExecutor
from copy import deepcopy
import sqlite3
import time
import uuid
import logging
from contextlib import asynccontextmanager
import asyncio

from v14.actions import canonical_json
from v14.batch import BatchTransportWait, digest, is_rate_limit_response, provider_rate_limit_delay, retry_delay
from v14.evidence import CRITERION_KINDS, CRITERION_TYPES, EvidenceLedger, completion_gate, criterion_type, observation_failure, verification_only, verifies_existing_revision
from v14.engineering_memory import EngineeringMemory
from v14.execution_binding import ExecutionBindings, ExecutionBindingError, fingerprint, template_controls
from v14.inference_capabilities import InferenceCapabilities
from v14.inference_scheduler import install_scheduler
from v14.graph_context import public_graph_receipt
from v14.engineering_artifacts import EngineeringArtifacts
from v14.engineering_backup import ENGINEERING_RETAINED_HISTORY_LIMIT, history_capacity, history_schema
from v14.engineering_operations import EngineeringOperations
from v14.engineering_recovery import CONTINUOUS_SESSIONS, SESSION_REPAIRS, SESSION_STEPS, continuous_progress, retry_summary, record_workspace_progress, progress_summary, classify_failure
from v14.engineering_defaults import EXECUTION_BUDGET_LIMITS, new_request_defaults, retained_request_defaults, effective_execution_budget
from v14.engineering_batch_policy import authorize_request, load_policy as load_batch_policy
from v14.engineering_batch_plan import new_plan, claimed as batch_claimed, transition as batch_transition, control_transition as batch_control, summary as batch_summary
from v14.debug import capture_context_snapshot, execution_diagnostic_context
from v14.conversations import Conversations, ConversationConflict, short_title
from v14 import engineering_ci_wake, engineering_intelligence, engineering_pause, engineering_team

PHASES = ('PLAN', 'READ', 'IMPLEMENT', 'REVIEW', 'COMMIT', 'OPEN_PR', 'CI', 'PROMOTE', 'MERGE_READY', 'MERGE', 'VERIFY', 'COMPLETED')
PAUSED = {'MERGE_READY', 'NEEDS_INPUT', 'COMPLETED', 'CANCELLED', 'FAILED', 'CANCELLING'}
MUTATIONS = {'COMMIT', 'OPEN_PR', 'PROMOTE', 'MERGE'}
ENGINEERING_HISTORY_LIMIT = 4096
SHA = re.compile(r'^[0-9a-f]{40}$')


def resumes_objective(request):
    # Match the entire user turn. Extra clauses, pasted reports and changed
    # constraints need normal intent compilation and must never be discarded
    # when restoring the saved acceptance contract.
    return re.fullmatch(
        r'(?:please\s+)?(?:continue|resume|keep going|continue\s+all\s+development|'
        r'continue\s+(?:all missing|all remaining|the remaining|remaining|unfinished)\s+'
        r'(?:features?|requirements?|work|implementation)|'
        r'continue\s+and\s+(?:fully\s+)?(?:finish|complete)(?:\s+(?:(?:the|this)\s+)?(?:(?:original|saved)\s+)?(?:task|work))?)'
        r'(?:\s+please)?[.!?]?', request['objective'].strip(), re.I) is not None


def original_task(previous, request):
    """Recover intent without transferring a wider task scope or an approval."""
    original = previous['request']
    if previous['state'] == 'MERGE_READY':
        raise ConversationConflict('Review the current PR and explicitly approve or request changes.')
    if (accepted_scope(original) != accepted_scope(request)
            or any(original.get(k) != request.get(k) for k in (
                'github_host', 'repository', 'branch', 'base', 'execution_binding_id', 'review_scope_paths', 'draft_repair'))
            or request.get('acceptance') and request['acceptance'] != original.get('acceptance', [])
            or request.get('adopt_pr') and request['adopt_pr'] != original.get('adopt_pr')):
        raise ConversationConflict('The saved task scope changed. Refresh its objective and acceptance requirements.')
    resumed = dict(request, objective=original['objective'], acceptance=original.get('acceptance', []))
    from v14.engineering_intent import retained as retained_intent
    retained_intent(previous)
    for key in ('adopt_pr', 'sampling_policy', 'memory_mode', 'specialist_roles', 'batch_preferences', 'engineering_team_protocol'):
        if key in request and request[key] != original.get(key):
            raise ConversationConflict('The saved execution settings changed. Submit the revised task explicitly.')
        if key in original:
            resumed[key] = original[key]
    return resumed


class EngineeringControlRejected(ValueError):
    """A control failed its transactional precheck before changing the job."""


def record_verified_mutation_reconciliation(job, phase, recovered, *, operation, result_ref):
    """Store proof of a previously uncertain dispatch confirmed by a host read.

    Called only after the backend independently checks the exact remote commit,
    pull request or merge identity. Never authorizes a second mutation.
    """
    if (phase not in MUTATIONS or not isinstance(recovered, dict) or not recovered
            or not isinstance(operation, dict) or operation.get('dispatched') is not True
            or operation.get('state') not in {'DISPATCHED', 'UNKNOWN_OUTCOME'}
            or operation.get('job_id') != job.get('id')
            or operation.get('binding_id') != job.get('request', {}).get('execution_binding_id')
            or type(operation.get('revision')) is not int or operation['revision'] != job.get('revision')
            or not isinstance(operation.get('request_ref'), dict)
            or not isinstance(result_ref, dict)
            or not isinstance(operation.get('operation_id'), str)):
        return None
    row = {'schema': 'gateway.mutation-reconciliation.v2',
           'job_id': job['id'], 'operation_id': operation['operation_id'], 'phase': phase,
           'operation_revision': operation['revision'],
           'binding_sha256': fingerprint(operation['binding_id']),
           'request_ref_sha256': fingerprint(operation['request_ref']),
           'remote_result_ref': result_ref,
           'original_state': operation['state'], 'original_dispatch_observed': True,
           'remote_state_verified': True, 'replay_performed': False,
           'source_head_sha': job['data'].get('head_sha'),
           'verified_head_sha': recovered.get('head_sha', job['data'].get('head_sha')),
           'verified_pr': recovered.get('pr', job['data'].get('pr')),
           'verified_merge_sha': recovered.get('merge_sha'),
           'remote_result_sha256': fingerprint(recovered)}
    previous = job['data'].get('mutation_reconciliations', [])
    previous = previous if isinstance(previous, list) else []
    if not any(isinstance(item, dict) and item.get('operation_id') == row['operation_id'] for item in previous):
        job['data']['mutation_reconciliations'] = (previous + [row])[-32:]
    return row


def principal_authorized(config, principal, devices):
    if principal.startswith('paired:'):
        from v14.identity import control_grant
        grant = control_grant(config, principal)
        return bool(grant and grant['role'] == 'owner' and json.loads(grant['repositories']))
    if config.mode == 'open_network':
        from v14.identity import account_authorized
        return account_authorized(config, principal) or config.remote_engineering and principal == 'network:shared'
    if config.mode == 'loopback':
        return principal == 'local:single-user' or config.legacy_bearer and any(row[0] == principal and not row[2] for row in devices.list_devices())
    return any(principal == 'tailnet:' + grant['principalId'] and 'engineering' in grant.get('scopes', []) for grant in config.trusted_users.values())


def validate_request(request):
    allowed = {'github_host', 'repository', 'branch', 'base', 'objective', 'model', 'duration_hours', 'repair_attempts', 'chat_id', 'request_id', 'acceptance', 'profile_id', 'memory_mode', 'context_variant', 'next_action_policy', 'execution_binding_id', 'execution_budget', 'task_scope', 'scope', 'profile_name', 'source_branch', 'source_sha', 'conversation_id', 'client_conversation_id', 'command_id', 'expected_revision', 'draft_repair', 'adopt_pr', 'sampling_policy', 'execution_mode', 'batch_policy_version', 'batch_preferences', 'specialist_roles', 'review_scope_paths', 'engineering_team_protocol'}
    if not isinstance(request, dict) or set(request) - allowed:
        raise ValueError('Unsupported engineering request fields')
    result = dict(request)
    if 'github_host' in result:
        from v14.github_origins import GitHubOrigins
        if not isinstance(result['github_host'], str) or not result['github_host']:
            raise ValueError('Select one explicit GitHub host')
        result['github_host'] = GitHubOrigins.from_endpoint(result['github_host']).host
    if 'review_scope_paths' in result:
        from v14.engineering_backend import safe_path
        paths = result['review_scope_paths']
        if not isinstance(paths, list) or not 1 <= len(paths) <= 256:
            raise ValueError('Review scope requires 1 to 256 literal paths or directory prefixes')
        for path in paths:
            safe_path(path.removesuffix('/') if isinstance(path, str) else path)
        if len(set(paths)) != len(paths):
            raise ValueError('Duplicate review scope path')
    if 'engineering_team_protocol' in result and (type(result['engineering_team_protocol']) is not int or result['engineering_team_protocol'] != 1):
        raise ValueError('Unsupported engineering team protocol')
    if 'specialist_roles' in result:
        from v14.engineering_specialists import ROLES
        roles = result['specialist_roles']
        if not isinstance(roles, list) or len(roles) > 6 or any(not isinstance(role, str) or role not in ROLES for role in roles) or len(roles) != len(set(roles)):
            raise ValueError('Choose up to six distinct read-only specialist roles')
    if 'sampling_policy' in result:
        result['sampling_policy'] = validate_policy(result['sampling_policy'])
    if 'execution_mode' in result and result['execution_mode'] not in {'standard', 'smart', 'full'}:
        raise ValueError('Unsupported Gateway execution mode')
    if 'batch_policy_version' in result and (type(result['batch_policy_version']) is not int or result['batch_policy_version'] != 1):
        raise ValueError('Unsupported batch policy protocol')
    if 'batch_preferences' in result and (not isinstance(result['batch_preferences'], dict) or
            set(result['batch_preferences']) - {'enable_provider_native_batch', 'max_git_api_inflight', 'allow_parallel_local_tests', 'resume_after_transient_limits'}):
        raise ValueError('Invalid batch preferences')
    if 'scope' in result:
        result['task_scope'] = accepted_scope(result)
        result.pop('scope')
    if 'profile_name' in result and (not isinstance(result['profile_name'], str) or not 1 <= len(result['profile_name']) <= 256 or any(ord(c) < 32 for c in result['profile_name'])):
        raise ValueError('Invalid profile name')
    if 'source_sha' in result and (not isinstance(result['source_sha'], str) or not SHA.fullmatch(result['source_sha'])):
        raise ValueError('Source revision must be an exact commit SHA')
    binding_id = result.get('execution_binding_id')
    if binding_id is not None and (not isinstance(binding_id, str) or not re.fullmatch(r'bind_[a-f0-9]{32}', binding_id)):
        raise ExecutionBindingError('EXECUTION_BINDING_INVALID', 'Use the verified binding returned by this gateway.')
    budget = result.get('execution_budget', {})
    if not isinstance(budget, dict) or set(budget) - {'model_calls', 'model_tokens', 'verification_calls', 'final_calls', 'final_seconds'}:
        raise ValueError('Unsupported engineering budget')
    for key, value in budget.items():
        maximum = EXECUTION_BUDGET_LIMITS[key]
        if type(value) is not int or not 1 <= value <= maximum:
            raise ValueError('Invalid engineering budget')
    if result.get('memory_mode', 'HYBRID') not in {'SESSION_ONLY', 'PERSISTENT', 'HYBRID'}:
        raise ValueError('Invalid engineering memory mode')
    if result.get('next_action_policy', 'LEGACY') not in ('LEGACY', 'SHADOW', 'ACTIVE'):
        raise ValueError('Invalid next action policy')
    if 'context_variant' in result:
        from v14.task_context import variant as context_variant
        result['context_variant'] = context_variant(result['context_variant'])
    if 'profile_id' in result and (not isinstance(result['profile_id'], str) or not 1 <= len(result['profile_id']) <= 128):
        raise ValueError('Invalid engineering profile scope')
    if not re.fullmatch(r'[A-Za-z0-9-]+/[A-Za-z0-9_.-]+', str(result.get('repository', ''))):
        raise ValueError('Select a valid repository')
    for key in ('branch', 'base', *(['source_branch'] if 'source_branch' in result else [])):
        value = result.get(key, 'main' if key == 'base' else '')
        if not isinstance(value, str) or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_./-]{0,199}', value) or any(x in value for x in ('..', '//', '@{')) or value.endswith(('/', '.', '.lock')):
            raise ValueError('Invalid branch')
        result[key] = value
    if accepted_scope(result) not in {'read', 'plan', 'implement'}:
        raise ValueError('Unsupported task scope')
    if 'adopt_pr' in result:
        adopt = result['adopt_pr']
        if (not isinstance(adopt, dict) or set(adopt) != {'number', 'head_sha', 'base_sha'}
                or type(adopt['number']) is not int or adopt['number'] < 1
                or any(not isinstance(adopt[key], str) or not SHA.fullmatch(adopt[key]) or adopt[key] == '0' * 40 for key in ('head_sha', 'base_sha'))
                or adopt['head_sha'] != result.get('source_sha') or result.get('source_branch') != result['branch']
                or result['branch'] == result['base'] or accepted_scope(result) != 'implement' or 'draft_repair' in result):
            raise ValueError('PR adoption requires exact head/base revisions and the selected writable source branch')
    if 'draft_repair' in result:
        repair = result['draft_repair']
        fields = {'repository', 'pull_number', 'head_sha', 'source_branch', 'base_branch'}
        if not isinstance(repair, dict) or not fields <= repair.keys() or repair.keys() - fields - {'run_id', 'attempt'}:
            raise ValueError('Invalid draft repair identity')
        run_id, attempt = repair.get('run_id'), repair.get('attempt')
        if (accepted_scope(result) != 'implement' or type(repair['pull_number']) is not int or repair['pull_number'] < 1
                or not isinstance(repair['repository'], str) or repair['repository'].lower() != result['repository'].lower()
                or repair['head_sha'] != result.get('source_sha') or not result.get('source_sha') or repair['head_sha'] == '0' * 40
                or repair['source_branch'] != result.get('source_branch') or repair['base_branch'] != result['base']
                or result['branch'] in {result['base'], repair['source_branch']}
                or not ((run_id is None and attempt is None) or (type(run_id) is int and run_id > 0 and type(attempt) is int and attempt > 0))):
            raise ValueError('Draft repair does not match the exact admitted source and workflow attempt')
    for name in ('conversation_id', 'client_conversation_id', 'command_id'):
        if name in result:
            Conversations.bounded_id(result[name], name)
    if 'expected_revision' in result and (type(result['expected_revision']) is not int or result['expected_revision'] < 0):
        raise ValueError('Invalid conversation revision')
    if accepted_scope(result) == 'implement' and result['branch'] == result['base']:
        if result.get('task_scope') != 'implement':
            raise ValueError('Base-branch implementation requires explicit task scope')
        if not result.get('source_sha'):
            raise ValueError('Base-branch implementation requires a pinned source revision')
        result.setdefault('source_branch', result['branch'])
        result['branch'] = 'codex/gateway-' + digest([result.get('request_id'), result['repository'], result['source_sha']])[:20]
    for key, maximum in (('objective', 16000), ('model', 200), ('request_id', 128)):
        if not isinstance(result.get(key), str) or not 1 <= len(result[key].strip()) <= maximum:
            raise ValueError('Missing or oversized ' + key)
    hours, retries = result.get('duration_hours', 3), result.get('repair_attempts', 5)
    if type(hours) is not int or hours not in (0, 3, 6, 12, 24) or type(retries) is not int or not 1 <= retries <= 5:
        raise ValueError('Choose 3, 6, 12, 24 hours or bounded until-complete; repair attempts are 1–5')
    result.update(duration_hours=hours, repair_attempts=retries)
    acceptance = result.get('acceptance', [])
    if not isinstance(acceptance, list) or len(acceptance) > 256:
        raise ValueError('At most 256 explicit acceptance requirements are supported')
    ids = set()
    for requirement in acceptance:
        if not isinstance(requirement, dict) or not {'id', 'paths', 'checks'} <= requirement.keys() or requirement.keys() - {'id', 'paths', 'checks', 'evidence', 'type', 'phase', 'depends_on'}:
            raise ValueError('Acceptance needs id, paths and checks')
        kind = criterion_type(requirement)
        if not isinstance(kind, str) or kind not in CRITERION_TYPES:
            raise ValueError('Acceptance needs a supported explicit criterion type')
        if requirement.get('phase', 'PRE_MERGE') not in {'PRE_MERGE', 'POST_MERGE'} or (
                requirement.get('phase') == 'POST_MERGE' and kind in {'SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION'}):
            raise ValueError('Source and behavior acceptance must be verified before merge')
        if not isinstance(requirement['id'], str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,80}', requirement['id']) or requirement['id'] in ids:
            raise ValueError('Acceptance IDs must be unique and bounded')
        ids.add(requirement['id'])
        specifications = requirement.get('evidence', [])
        if not isinstance(specifications, list) or len(specifications) > 32:
            raise ValueError('Requirement evidence must be bounded')
        for specification in specifications:
            if not isinstance(specification, dict) or set(specification) != {'kind', 'name'} or specification['kind'] not in {'behavior_test', 'api_receipt', 'device_trace', 'model_runtime', 'artifact'} or not isinstance(specification['name'], str) or not 1 <= len(specification['name']) <= 200:
                raise ValueError('Requirement evidence needs a supported kind and exact case/resource name')
            if 'type' in requirement and specification['kind'] not in CRITERION_KINDS[kind]:
                raise ValueError('Evidence kind does not match the acceptance criterion type')
        for key in ('paths', 'checks'):
            if not isinstance(requirement[key], list) or len(requirement[key]) > 32 or any(not isinstance(item, str) or not item.strip() or len(item) > 400 for item in requirement[key]):
                raise ValueError('Acceptance paths/checks must be bounded strings')
        if not requirement['checks'] or kind == 'SOURCE_CHANGE' and not requirement['paths']:
            raise ValueError('Source changes need changed paths; every requirement needs successful CI check names')
        if kind not in {'SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION'} and not specifications:
            raise ValueError('This criterion requires explicit typed producer evidence')
        if any(path.startswith('/') or '\\' in path or any(part in {'', '.', '..', '.git'} for part in path.split('/')) for path in requirement['paths']):
            raise ValueError('Acceptance paths must be repository-relative files')
    if acceptance:
        from v14.acceptance_dependencies import ordered
        ordered(acceptance)
        result['acceptance'] = acceptance
    if type(result.get('chat_id', 0)) is not int or result.get('chat_id', 0) < 0:
        raise ValueError('Invalid conversation')
    return result


class EngineeringStore:
    def __init__(self, runtime, now=time.time):
        self.runtime, self.now = runtime, now
        self._connection = contextvars.ContextVar('engineering_store_connection', default=None)
        self.bindings = None
        self.conversations = getattr(runtime, 'gateway_conversations', None) or Conversations(runtime, now)

    def tx(self, operation):
        if not self.runtime.GATEWAY_DURABLE_JOBS:
            raise ValueError('Engineering requires durable gateway storage')
        if not self.runtime.durable_job_initialized:
            self.runtime.init_durable_job_store()
        with self.runtime.durable_job_lock:
            db = self.runtime._durable_connect()
            try:
                with db:
                    db.execute('BEGIN IMMEDIATE')
                    self.schema(db)
                    return self._invoke(db, operation)
            finally:
                db.close()

    def _invoke(self, db, operation):
        token = self._connection.set(db)
        try:
            return operation(db)
        finally:
            self._connection.reset(token)

    def schema(self, db):
        db.row_factory = sqlite3.Row
        try:
            row = db.execute("SELECT value FROM gateway_installation WHERE key='engineering_store_schema'").fetchone()
            if row and row[0] == '2':
                from v14.engineering_state_history import schema as state_history_schema
                state_history_schema(db)
                engineering_pause.schema(db)
                return
            if row and row[0] != '1':
                raise sqlite3.DatabaseError('Unsupported engineering store schema')
        except sqlite3.OperationalError as error:
            if 'no such table' not in str(error):
                raise
        db.execute('CREATE TABLE IF NOT EXISTS engineering_jobs ('
                   'id TEXT PRIMARY KEY, principal TEXT NOT NULL, request_id TEXT NOT NULL, request_digest TEXT NOT NULL, '
                   'state TEXT NOT NULL, revision INTEGER NOT NULL, next_at REAL NOT NULL, lease TEXT, data TEXT NOT NULL, '
                   'UNIQUE(principal,request_id))')
        history_schema(db)
        db.execute('CREATE TABLE IF NOT EXISTS engineering_receipts ('
                   'job_id TEXT NOT NULL, revision INTEGER NOT NULL, phase TEXT NOT NULL, status TEXT NOT NULL, '
                   'input_digest TEXT NOT NULL, output_json TEXT, PRIMARY KEY(job_id,revision))')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_events ('
                   'job_id TEXT NOT NULL, revision INTEGER NOT NULL, data TEXT NOT NULL, PRIMARY KEY(job_id,revision))')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_webhooks (principal TEXT NOT NULL, delivery TEXT NOT NULL, digest TEXT NOT NULL, received_at REAL NOT NULL, PRIMARY KEY(principal,delivery))')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_owner_epochs (job_id TEXT PRIMARY KEY, epoch INTEGER NOT NULL)')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_recoveries ('
                   'parent_job_id TEXT PRIMARY KEY, child_job_id TEXT NOT NULL UNIQUE)')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_model_attempts ('
                   'id TEXT PRIMARY KEY, job_id TEXT NOT NULL, binding_id TEXT NOT NULL, revision INTEGER NOT NULL, '
                   'state TEXT NOT NULL, dispatched INTEGER NOT NULL, reserved_tokens INTEGER NOT NULL, payload TEXT NOT NULL)')
        db.execute('CREATE INDEX IF NOT EXISTS engineering_attempts_by_job ON engineering_model_attempts(job_id,dispatched)')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_admission_settings ('
                   'principal TEXT PRIMARY KEY, enabled INTEGER NOT NULL, revision INTEGER NOT NULL)')
        EngineeringArtifacts.schema(db)
        self.conversations.schema(db, force=True)
        from v14.workspace_commands import WorkspaceCommands
        WorkspaceCommands.schema(db)
        from v14.engineering_state_history import schema as state_history_schema
        state_history_schema(db)
        engineering_pause.schema(db)
        db.execute("INSERT INTO gateway_installation VALUES('engineering_store_schema','2') ON CONFLICT(key) DO UPDATE SET value=excluded.value")

    def read(self, operation):
        """Read a consistent retained snapshot without taking the writer lock."""
        if not self.runtime.GATEWAY_DURABLE_JOBS:
            raise ValueError('Engineering requires durable gateway storage')
        if not self.runtime.durable_job_initialized:
            self.runtime.init_durable_job_store()
        from v14.journal import read_connection
        for attempt in range(2):
            db = read_connection(self.runtime)
            try:
                with db:
                    db.execute('BEGIN')
                    exists = db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_installation'").fetchone()
                    row = db.execute("SELECT value FROM gateway_installation WHERE key='engineering_store_schema'").fetchone() if exists else None
                    history = db.execute(
                        "SELECT value FROM gateway_installation WHERE key='engineering_state_history_schema'"
                    ).fetchone() if exists else None
                    pause = db.execute("SELECT value FROM gateway_installation WHERE key='engineering_pause_schema'").fetchone() if exists else None
                    validation_resources = db.execute("SELECT value FROM gateway_installation WHERE key='engineering_validation_resources_schema'").fetchone() if exists else None
                    if row and row[0] == '2' and history and history[0] == '1' and pause and pause[0] == '1' and validation_resources and validation_resources[0] == '1':
                        return self._invoke(db, operation)
            finally:
                db.close()
            if attempt == 0:
                self.tx(lambda db: None)
        raise sqlite3.DatabaseError('Engineering schema initialization failed')

    @staticmethod
    def admission_settings(db, principal):
        row = db.execute('SELECT revision FROM engineering_admission_settings WHERE principal=?',
                         (principal,)).fetchone()
        # Engineering is the Gateway experience. This compatibility observation
        # is not a grant: HTTP identity, repository ownership and readiness still
        # admit each job, and a legacy OFF value cannot disable the feature.
        return {'enabled': True, 'revision': row[0] if row else 0}

    def change_admission_settings(self, principal, payload):
        if (set(payload) != {'enabled', 'revision'} or type(payload['enabled']) is not bool or
                type(payload['revision']) is not int or payload['revision'] < 0):
            raise ExecutionBindingError('ENGINEERING_SETTINGS_INVALID', 'Read the current setting before changing it.', 400)
        def change(db):
            current = self.admission_settings(db, principal)
            if current['revision'] != payload['revision']:
                raise ExecutionBindingError('ENGINEERING_SETTINGS_CHANGED', 'Refresh the Gateway setting before editing.')
            if not payload['enabled']:
                raise ExecutionBindingError('ENGINEERING_ALWAYS_ON', 'Engineering is built into Gateway. Stop or cancel individual jobs from Jobs.', 409)
            return current
        return self.tx(change)

    def require_new_jobs(self, db, principal):
        if principal.startswith('paired:'):
            from desktop.control_store import ControlStore
            grant = ControlStore.device(db, principal)
            if not grant or grant['role'] != 'owner' or not json.loads(grant['repositories']):
                raise ExecutionBindingError('PAIRED_OWNER_REQUIRED', 'Pair an owner with repository permission on this PC.', 403)

    def accept_webhook(self, principal, delivery, body_digest, payload):
        """Durable replay filter. A delivery identifier cannot be rebound to another payload."""
        def accept(db):
            existing = db.execute('SELECT digest FROM engineering_webhooks WHERE principal=? AND delivery=?', (principal, delivery)).fetchone()
            if existing:
                if existing[0] != body_digest:
                    raise PermissionError('Webhook delivery identifier changed payload')
                return False
            db.execute('DELETE FROM engineering_webhooks WHERE received_at < ?', (self.now() - 7 * 86400,))
            if db.execute('SELECT COUNT(*) FROM engineering_webhooks').fetchone()[0] >= 100000:
                raise ValueError('Webhook replay filter is full; polling remains available')
            db.execute('INSERT INTO engineering_webhooks VALUES(?,?,?,?)', (principal, delivery, body_digest, self.now()))
            engineering_ci_wake.schedule(db, principal, payload, self.now())
            return True
        return self.tx(accept)

    def decode(self, row, db=None):
        if row is None:
            return None
        job = json.loads(row[0])
        if job.get('cold_history_ref'):
            if (job.get('state'), job.get('revision')) != (row[1], row[2]):
                raise ValueError('Archived job state changed without reconciliation')
            from v14.engineering_cold_history import job_payload
            connection = db if db is not None else self._connection.get()
            job = job_payload(connection, row[0]) if connection is not None else self.read(lambda db: job_payload(db, row[0]))
        job.update(state=row[1], revision=row[2])
        connection = db if db is not None else self._connection.get()
        pause = engineering_pause.latest(connection, job['id']) if connection is not None else self.read(lambda db: engineering_pause.latest(db, job['id']))
        if pause:
            job['_pause'] = pause
        else:
            job.pop('_pause', None)
        return job

    @staticmethod
    def event(db, job, state, revision, now):
        value = {'revision': revision, 'state': state, 'message': job['message'], 'created_at': now}
        db.execute('INSERT OR REPLACE INTO engineering_events VALUES(?,?,?)', (job['id'], revision, json.dumps(value)))

    def updates(self, job_id, after=-1, through=2**63 - 1):
        return self.read(lambda db: [json.loads(row[0]) for row in db.execute(
            'SELECT data FROM engineering_events WHERE job_id=? AND revision>? AND revision<=? ORDER BY revision LIMIT 201', (job_id, after, through))])

    def reconstruct(self, job_id, principal, sequence=None):
        """Rebuild retained task state for its owner without restoring a lease."""
        from v14.engineering_state_history import reconstruct
        def read(db):
            if db.execute('SELECT 1 FROM engineering_jobs WHERE id=? AND principal=?',
                          (job_id, principal)).fetchone() is None:
                return None
            return reconstruct(db, job_id, sequence)
        return self.read(read)

    def _record_owner(self, db, job_id, kind, before=None, after=None):
        from v14.engineering_ownership import record
        process_id = (getattr(self.runtime, 'gateway_instance_id', None)
                      or getattr(getattr(self.runtime, 'gateway_service', None), 'instance_id', None))
        return record(db, job_id, kind, before_lease=before, after_lease=after,
                      now=self.now(), process_id=process_id)

    def ownership_history(self, job_id, principal, after=-1):
        from v14.engineering_ownership import page
        def read(db):
            if db.execute('SELECT 1 FROM engineering_jobs WHERE id=? AND principal=?', (job_id, principal)).fetchone() is None:
                return None
            return page(db, job_id, after)
        return self.read(read)

    def create(self, principal, request, *, admission=None, recovery_of=None):
        if recovery_of is not None:
            self.assert_claim(recovery_of)
            if (recovery_of['principal'] != principal or
                    any(recovery_of['request'].get(key) != request.get(key)
                        for key in ('github_host', 'repository', 'base', 'execution_binding_id'))):
                raise ValueError('Recovery cannot change repository, owner or execution authority')
            existing = self.recovery_for(recovery_of)
        else:
            existing = self.existing_request(principal, request)
        if existing:
            return existing
        default_policy = (recovery_of['request'].get('next_action_policy', 'LEGACY') if recovery_of is not None else
                          self.conversations.read(lambda db: self.conversations.engineering_next_action_policy(db, principal, request)))
        request = validate_request(new_request_defaults(request, default_policy))
        batch_policy = load_batch_policy() if request.get('execution_mode') == 'full' else None
        authorize_request(request, durable=self.runtime.GATEWAY_DURABLE_JOBS, policy=batch_policy)
        request_hash = digest(request)
        if admission is not None:
            if not admission.get('ready'):
                raise ValueError('Admission has unresolved prerequisites')
            if (('validation_objective_sha256' in admission or 'objective_sha256' in admission) and
                    admission.get('objective_sha256') != hashlib.sha256(request['objective'].encode()).hexdigest()):
                raise ValueError('Preflight does not match the submitted objective')
            normalized = dict(request, acceptance=admission['acceptance'])
            if admission.get('adopt_pr'):
                if request.get('adopt_pr') not in (None, admission['adopt_pr']):
                    raise ValueError('Preflight changed the selected pull request')
                normalized['adopt_pr'] = admission['adopt_pr']
            request = validate_request(normalized)
        if self.bindings is None:
            raise ExecutionBindingError('EXECUTION_BINDING_REQUIRED', 'Verify the selected execution profile before admitting a new job.')
        binding = self.bindings.read(principal, request.get('execution_binding_id'))
        if request['model'] != binding['requested_model_id'] or request.get('profile_id') != binding['profile_uid']:
            raise ExecutionBindingError('EXECUTION_SELECTION_MISMATCH', 'The job model/profile differs from its immutable execution binding.')
        now = self.now()
        job = {'id': 'eng_' + uuid.uuid4().hex, 'principal': principal, 'request': request,
               'created_at': now, 'deadline': now + (request['duration_hours'] or 72) * 3600,
               'updated_at': now, 'steps': 0, 'milestones': [], 'repairs': {}, 'patches': [], 'stalls': 0,
               'message': 'Queued for repository inspection', 'data': {}, 'approval': None,
               'execution_binding': binding}
        if request['duration_hours'] == 0 and recovery_of is None:
            job['execution_session'] = {'number': 1, 'start_steps': 0, 'start_repairs': 0}
        if recovery_of is not None:
            if recovery_of['principal'] != principal or recovery_of['request']['repository'] != request['repository']:
                raise ValueError('Recovery cannot change repository or owner')
            job.update(recovery_of=recovery_of['id'], recovery_depth=recovery_of.get('recovery_depth', 0) + 1,
                       recovery_objective=recovery_of.get('recovery_objective', recovery_of['request']['objective']),
                       deadline=min(job['deadline'], recovery_of['deadline']))
            job['data']['ci'] = deepcopy(recovery_of['data'].get('post_merge', {}))
        if request.get('execution_mode') == 'full':
            job['data']['integration_batch'] = new_plan(job, batch_policy)
        if admission is not None:
            job['data']['admission'] = admission
        capture = capture_context_snapshot(principal, self.runtime)
        if capture is not None:
            job['diagnostic_capture'] = capture
        def insert(db):
            recovery_source = None
            if recovery_of is not None:
                parent = db.execute('SELECT state,revision,lease,data FROM engineering_jobs WHERE id=? AND principal=?',
                                    (recovery_of['id'], principal)).fetchone()
                epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (recovery_of['id'],)).fetchone()
                if (not parent or tuple(parent[:3]) != (recovery_of['state'], recovery_of['revision'], recovery_of.get('_execution_lease'))
                        or parent[2] is None or not epoch or epoch[0] != recovery_of.get('_owner_epoch')):
                    raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'Recovery admission lost its original job owner.')
                recovery_source = self.decode((parent[3], parent[0], parent[1]), db)
                self._verify_intent_lineage(db, recovery_source)
                if (request['objective'] != recovery_source['request']['objective']
                        or recovery_of['request'] != recovery_source['request']):
                    raise ExecutionBindingError('TASK_INTENT_LINEAGE_CHANGED', 'Recovery cannot replace the retained accepted objective.', 409)
                retained = self._recovery_in_transaction(db, recovery_of)
                if retained is not None:
                    return retained
            old = db.execute('SELECT data,state,revision,request_digest FROM engineering_jobs WHERE principal=? AND request_id=?', (principal, request['request_id'])).fetchone()
            if old:
                if recovery_of is not None:
                    raise ExecutionBindingError('POST_MERGE_RECOVERY_IDENTITY_UNAVAILABLE', 'The recovery request belongs to another retained job.')
                if old[3] != request_hash:
                    raise ValueError('Request identity was reused with different settings')
                return self.decode(old[:3])
            if recovery_of is None:
                self.require_new_jobs(db, principal)
            history = history_capacity(db)
            if history['retained'] >= ENGINEERING_RETAINED_HISTORY_LIMIT:
                raise ExecutionBindingError(
                    'ENGINEERING_HISTORY_CAPACITY',
                    'The absolute retained engineering history limit is reached. Archive registration cannot reclaim disk space or permit more retained records.',
                    409)
            if history['uncredited'] >= ENGINEERING_HISTORY_LIMIT:
                raise ExecutionBindingError(
                    'ENGINEERING_HISTORY_CAPACITY',
                    'The uncredited engineering history limit is reached. Stop the Gateway and register a verified encrypted backup of exact terminal jobs. '
                    'Existing execution identities and evidence remain retained; archive verification alone does not grant admission credit.',
                    409)
            def replace_paused(db, previous_id):
                prior = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?', (previous_id, principal)).fetchone()
                previous = self.decode(prior)
                if previous is None or prior[3] is not None or previous['state'] not in {'MERGE_READY', 'NEEDS_INPUT'}:
                    raise ConversationConflict('The preceding job is still active; wait for its safe checkpoint')
                if resumes_objective(request):
                    self.resume_paused_objective(db, previous, job, now)
                if previous.get('recovery_of'):
                    self.replace_paused_recovery(db, previous, job, now)
                else:
                    # An explicit amendment still replaces this paused task.
                    # It cannot silently retire the preceding user restrictions.
                    # Completed, unrelated conversation turns do not enter here.
                    self._verify_intent_lineage(db, previous)
                    from v14.engineering_intent import inherit
                    job['intent_lineage'] = inherit(previous, job, 'CONTINUATION')
                previous.update(approval=None, updated_at=now, finished_at=now, superseded_by=job['id'],
                                message='Stopped at its paused checkpoint by an explicit follow-up. Earlier operation receipts and uncertain outcomes remain retained.')
                batch_control(previous, 'CANCELLED', 'superseded')
                db.execute("UPDATE engineering_jobs SET state='CANCELLED',revision=revision+1,data=? WHERE id=? AND revision=? AND lease IS NULL", (json.dumps(previous), previous_id, previous['revision']))
                self.event(db, previous, 'CANCELLED', previous['revision'] + 1, now)
                self.conversations.engineering_projection(db, previous, 'CANCELLED')
            conversation_binding = {key: request.get(key) for key in ('profile_id', 'profile_name', 'model', 'github_host', 'repository', 'branch', 'base', 'source_sha')}
            conversation_binding.update(source_branch=request.get('source_branch', request['branch']), working_branch=request['branch'],
                                        execution_binding=binding, execution_mode=request.get('execution_mode', 'standard'),
                                        context_variant=request.get('context_variant', 'TASK'),
                                        next_action_policy=request.get('next_action_policy', 'LEGACY'))
            receipt = self.conversations.admission(db, principal, request.get('command_id', request['request_id']), 'engineering', job['id'], request,
                conversation_binding, request['objective'], now=now, replace_paused=replace_paused)
            # Continuation resolves the saved objective inside this transaction.
            # The wire digest only binds the user's command; it cannot stand in
            # for the objective whose acceptance producers were validated.
            if admission is not None:
                validated = admission.get('validation_objective_sha256', admission.get('objective_sha256'))
                if (('validation_objective_sha256' in admission or 'objective_sha256' in admission) and
                        validated != hashlib.sha256(job['request']['objective'].encode()).hexdigest()):
                    raise ValueError('Preflight does not match the resolved accepted objective')
            # An explicit continuation may retire its own paused predecessor in
            # this transaction. Check the resulting occupancy; an unrelated full
            # queue still rolls back the admission and every conversation change.
            if db.execute("SELECT COUNT(*) FROM engineering_jobs WHERE state NOT IN ('COMPLETED','CANCELLED','FAILED')").fetchone()[0] >= 32:
                raise ValueError('Engineering job capacity reached')
            previous = self.get_in_transaction(db, receipt.get('previous_job_id'), principal)
            if previous:
                job.update(continuation_of=previous['id'], continuation_branch=previous['request']['branch'])
                same_target = all(previous['request'].get(key) == request.get(key) for key in ('github_host', 'repository', 'branch', 'base'))
                if same_target and previous.get('conversation_id') == receipt['conversation_id'] and previous.get('data', {}).get('actor_id') is not None:
                    job['pr_owner_job_id'] = previous.get('pr_owner_job_id', previous['id'])
                    job['continuation_actor_id'] = previous.get('data', {}).get('actor_id')
                    job['continuation_pr'] = previous.get('data', {}).get('pr')
                    if previous.get('data', {}).get('adopted_pr'):
                        job['data']['adopted_pr'] = deepcopy(previous['data']['adopted_pr'])
                head = previous.get('data', {}).get('head_sha')
                if isinstance(head, str) and SHA.fullmatch(head):
                    job['continuation_head_sha'] = head
            # A new engineering turn receives only its immediate admitted
            # predecessor.  The display transcript can contain older or
            # unrelated work in the same UI conversation; replaying its tail
            # would silently turn those messages into model instructions.
            # Resumed objectives carry their accepted objective and remaining
            # criteria through resumed_task, so they do not need prose replay.
            predecessor_command = (previous.get('command_id') if previous and
                                   previous.get('conversation_id') == receipt['conversation_id'] else None)
            history = [] if 'resumed_task' in job or predecessor_command is None else db.execute(
                'SELECT role,substr(content,1,8192),revision FROM gateway_messages '
                'WHERE conversation_id=? AND turn_id=? ORDER BY revision,rowid',
                (receipt['conversation_id'], predecessor_command)).fetchall()
            if history:
                job['conversation_context'] = {'messages': [{'role': row[0], 'content': row[1], 'revision': row[2]} for row in history],
                                               'bounded_history': True, 'history_complete': False,
                                               'selection': 'IMMEDIATE_ENGINEERING_PREDECESSOR',
                                               'source_job_id': previous['id']}
            job.update({key: receipt[key] for key in ('conversation_id', 'command_id', 'gateway_id', 'principal_id', 'accepted_at', 'detach_safe')})
            from v14.engineering_intent import compile_intent, admission_problems, contracts, inherit
            if recovery_source is not None:
                job['intent_lineage'] = inherit(recovery_source, job, 'RECOVERY')
            intent = compile_intent(job['request']['objective'])
            job['data']['intent_contract'] = intent
            self._verify_intent_lineage(db, job)
            problems = [problem for contract in contracts(job) for problem in admission_problems(job['request'], contract)]
            if problems:
                raise ExecutionBindingError(problems[0], 'The original task conflicts with this engineering route. Its objectives and restrictions have been retained.', 409)
            job.update(title=short_title(job['request']['objective']), queued_at=now, started_at=None)
            job['intelligence_contract'] = engineering_intelligence.contract(job, request_hash)
            db.execute('INSERT INTO engineering_jobs VALUES(?,?,?,?,?,0,?,NULL,?)',
                       (job['id'], principal, request['request_id'], request_hash, 'PLAN', now, json.dumps(job)))
            self._record_owner(db, job['id'], 'ADMITTED')
            if recovery_of is not None:
                self._record_recovery(db, recovery_of, job, origin=recovery_of['data'].get('post_merge'))
            self.event(db, job, 'PLAN', 0, now)
            return dict(job, state='PLAN', revision=0)
        created = self.tx(insert)
        if recovery_of is not None:
            self.recovery_for(recovery_of)
        return created

    @staticmethod
    def transfer_budget(db, previous, successor, now, deadline):
        request = successor['request']
        accepted = effective_execution_budget(previous['request'])
        requested = effective_execution_budget(request)
        calls, tokens = db.execute(
            'SELECT COUNT(*),COALESCE(SUM(reserved_tokens),0) FROM engineering_model_attempts WHERE job_id=? AND dispatched=1',
            (previous['id'],)).fetchone()
        accepted['model_calls'] -= calls
        accepted['model_tokens'] -= tokens
        remaining = {key: min(value, requested[key]) for key, value in accepted.items()}
        deadline = min(successor['deadline'], previous['deadline'], deadline)
        if not previous.get('recovery_of'):
            for key in ('verification_calls', 'final_calls', 'final_seconds'):
                remaining[key] = max(accepted[key], requested[key])
        if (remaining['model_calls'] <= remaining['verification_calls'] + remaining['final_calls']
                or remaining['model_tokens'] < 1024 or deadline <= now + remaining['final_seconds']):
            raise ConversationConflict('The recovery has insufficient time or model budget for another instruction.')
        successor.pop('execution_session', None)
        successor.update(deadline=deadline, steps=previous['steps'], repairs=deepcopy(previous['repairs']),
                         submitted_execution_budget=request['execution_budget'],
                         submitted_repair_attempts=request['repair_attempts'])
        successor['request'] = dict(request, execution_budget=remaining,
                                    repair_attempts=min(request['repair_attempts'], previous['request']['repair_attempts']))

    def resume_paused_objective(self, db, previous, successor, now):
        resumed = original_task(previous, successor['request'])
        authorize_request(resumed, durable=self.runtime.GATEWAY_DURABLE_JOBS)
        data = previous['data']
        from v14.engineering_operations import EngineeringOperations
        EngineeringOperations.schema(db)
        confirmed = {row['operation_id'] for row in data.get('mutation_reconciliations', [])
                     if row.get('job_id') == previous['id'] and row.get('remote_state_verified') is True}
        unresolved = db.execute("SELECT id FROM engineering_operations WHERE job_id=? AND state IN ('DISPATCHED','UNKNOWN_OUTCOME')",
                                (previous['id'],))
        latest = data.get('latest_operation') or {}
        if (data.get('merge_sha') or any(row[0] not in confirmed for row in unresolved)
                or latest.get('state') in {'DISPATCHED', 'UNKNOWN_OUTCOME'} and latest.get('operation_id') not in confirmed
                or data.get('execution_integrity') in {'CONTRADICTED', 'UNAVAILABLE'}):
            raise ConversationConflict('Reconcile the saved operation and execution identity before continuing.')
        successor['submitted_sampling_policy'] = 'sampling_policy' in successor['request']
        successor['request'] = resumed
        if not previous.get('recovery_of'):
            self.transfer_budget(db, previous, successor, now, previous['deadline'])
        successor['stalls'] = previous['stalls']
        if data.get('substantive_progress'):
            successor['data']['substantive_progress'] = deepcopy(data['substantive_progress'])
        if previous.get('execution_session') and resumed['duration_hours'] == 0 and not previous.get('recovery_of'):
            successor['execution_session'] = deepcopy(previous['execution_session'])
        if data.get('user_instructions'):
            successor['data']['user_instructions'] = deepcopy(data['user_instructions'])
        from v14.workspace_task_plan import continuation_binding, continuation_checkpoint
        head = data.get('head_sha')
        verification = data.get('completion_verification') or {}
        ids = [item['id'] for item in resumed['acceptance']]
        verified = set()
        prior_hint = previous.get('resumed_task', {})
        retained_head = prior_hint.get('head_sha')
        if 'head_sha' not in data and isinstance(retained_head, str) and SHA.fullmatch(retained_head):
            pending = dict(previous, data=dict(data, head_sha=retained_head))
            if prior_hint.get('selection_binding') == continuation_binding(pending):
                # A pre-PLAN pause has made no newer source observation. Keep
                # the old head as a hint, never install it as current job data.
                head = retained_head
        selection_binding = None
        if isinstance(head, str) and SHA.fullmatch(head):
            source_binding = continuation_binding(dict(previous, data=dict(data, head_sha=head)))
            selection_binding = continuation_binding(dict(successor, data=dict(successor['data'], head_sha=head)))
            if source_binding == selection_binding:
                if engineering_team.enabled(previous) and engineering_team.enabled(successor):
                    # Carry forward only advisory observations. No output, lease, claim or proof.
                    successor['data']['engineering_team'] = {
                        key: dict(deepcopy(row), state='PRIOR', handoffs=[], index=0)
                        for key, row in data.get('engineering_team', {}).items()
                        if engineering_team.current(previous, row) or row.get('state') == 'PRIOR'}
                if verification.get('head_sha') == head and verification.get('schema') == 'github.completion.v2':
                    verified = set(verification.get('verified_requirements', []))
                elif (not verification and prior_hint.get('head_sha') == head
                        and prior_hint.get('selection_binding') == source_binding):
                    remaining = prior_hint.get('remaining_requirements')
                    if (isinstance(remaining, list) and all(isinstance(key, str) and key in ids for key in remaining)
                            and len(remaining) == len(set(remaining))):
                        verified = set(ids) - set(remaining)
        # Prior results guide work selection only. The new job must pass the
        # complete acceptance gate with its own receipts on the current head.
        successor['resumed_task'] = {
            'original_job_id': previous.get('resumed_task', {}).get('original_job_id', previous['id']),
            'head_sha': head, 'remaining_requirements': [key for key in ids if key not in verified]}
        if selection_binding is not None:
            successor['resumed_task']['selection_binding'] = selection_binding
        task_plan = continuation_checkpoint(previous)
        if task_plan is not None:
            successor['resumed_task']['task_plan'] = task_plan
        if not previous.get('recovery_of') and resumed.get('execution_mode') == 'full':
            successor['data']['integration_batch'] = new_plan(successor, load_batch_policy())

    def replace_paused_recovery(self, db, previous, successor, now):
        """Transfer a recovery reservation in the conversation admission transaction."""
        principal = previous['principal']
        parent_id = previous['recovery_of']
        row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?',
                         (parent_id, principal)).fetchone()
        parent = self.decode(row)
        previous_data = previous['data']
        request = successor['request']
        if (parent is None or parent['state'] != 'VERIFY' or row[3] is not None
                or parent['data'].get('post_merge_recovery_job_id') != previous['id']
                or previous_data.get('merge_sha') or previous_data.get('post_merge_recovery_job_id')
                or any(previous['request'].get(key) != request.get(key) for key in ('github_host', 'repository', 'branch', 'base'))
                or any(parent['request'][key] != request[key] for key in ('repository', 'base'))
                or previous['execution_binding'] != successor['execution_binding']
                or accepted_scope(request) != 'implement'):
            raise ConversationConflict('Recovery ownership or its safe checkpoint changed. Refresh the original task before sending.')
        retained = self._recovery_in_transaction(db, parent)
        if retained is None or retained['id'] != previous['id']:
            raise ConversationConflict('The retained recovery changed. Refresh the original task before sending.')
        self._verify_intent_lineage(db, previous)
        self.transfer_budget(db, previous, successor, now, parent['deadline'])
        successor.update(recovery_of=parent_id, recovery_depth=previous['recovery_depth'],
                         recovery_objective=previous['recovery_objective'])
        successor['data']['ci'] = deepcopy(parent['data'].get('post_merge_recovery_origin', {}))
        from v14.engineering_intent import inherit
        successor['intent_lineage'] = inherit(previous, successor, 'CONTINUATION')
        if request.get('execution_mode') == 'full':
            successor['data']['integration_batch'] = new_plan(successor, load_batch_policy())
        parent_data = parent['data']
        changed = db.execute(
            'UPDATE engineering_recoveries SET child_job_id=? WHERE parent_job_id=? AND child_job_id=?',
            (successor['id'], parent_id, previous['id'])).rowcount
        if changed != 1:
            raise ConversationConflict('The retained recovery changed. Refresh the original task before sending.')
        parent_data['post_merge_recovery_job_id'] = successor['id']
        parent_data['recovery_budget_reservation'] = deepcopy(successor['request']['execution_budget'])
        post_merge = parent_data['post_merge']
        for key in ('recovery_state', 'recovery_pr', 'recovery_action'):
            post_merge.pop(key, None)
        post_merge.update(status='PENDING', reason='MERGE_RECOVERY_RUNNING', recovery_job_id=successor['id'])
        db.execute('UPDATE engineering_jobs SET data=?,next_at=MIN(next_at,?) WHERE id=?',
                   (json.dumps(parent), now, parent_id))

    def _record_recovery(self, db, parent, child, origin=None):
        """The mapping and failed observation survive a lost parent phase result."""
        db.execute('INSERT OR IGNORE INTO engineering_recoveries VALUES(?,?)', (parent['id'], child['id']))
        mapped = db.execute('SELECT child_job_id FROM engineering_recoveries WHERE parent_job_id=?', (parent['id'],)).fetchone()
        if mapped is None or mapped[0] != child['id']:
            raise ExecutionBindingError('POST_MERGE_RECOVERY_IDENTITY_UNAVAILABLE', 'The recovery binding conflicts with retained ownership.')
        row = db.execute('SELECT data FROM engineering_jobs WHERE id=? AND principal=?',
                         (parent['id'], parent['principal'])).fetchone()
        if row is None:
            raise ExecutionBindingError('POST_MERGE_RECOVERY_IDENTITY_UNAVAILABLE', 'The recovery parent is unavailable.')
        from v14.engineering_cold_history import job_payload
        stored = job_payload(db, row[0])
        retained = deepcopy(stored)
        linked = stored['data'].get('post_merge_recovery_job_id')
        if linked is not None and linked != child['id']:
            raise ExecutionBindingError('POST_MERGE_RECOVERY_IDENTITY_UNAVAILABLE', 'The parent already names another recovery.')
        stored['data']['post_merge_recovery_job_id'] = child['id']
        budget = child['request'].get('execution_budget')
        if isinstance(budget, dict):
            reserved = stored['data'].get('recovery_budget_reservation')
            if reserved is not None and reserved != budget:
                raise ExecutionBindingError('POST_MERGE_RECOVERY_IDENTITY_UNAVAILABLE', 'The retained recovery budget differs from its child.')
            stored['data']['recovery_budget_reservation'] = deepcopy(budget)
        if origin is not None:
            if (origin.get('status') != 'FAILED' or origin.get('reason') != 'MERGE_WORKFLOW_FAILED'
                    or origin.get('merge_sha') != parent['data'].get('merge_sha')):
                raise ExecutionBindingError('POST_MERGE_RECOVERY_IDENTITY_UNAVAILABLE', 'The original merge failure is not bound to this parent.')
            stored['data'].setdefault('post_merge_recovery_origin', deepcopy(origin))
            stored['data']['post_merge'] = dict(
                stored['data']['post_merge_recovery_origin'], status='PENDING', original_status='FAILED',
                reason='MERGE_RECOVERY_RUNNING', recovery_job_id=child['id'])
        if stored != retained:
            db.execute('UPDATE engineering_jobs SET data=? WHERE id=?', (json.dumps(stored), parent['id']))

    def _recovery_in_transaction(self, db, parent):
        # Older cold markers did not retain the queryable parent identity.
        # Authenticate their original payload before filtering; a missing file
        # cannot be mistaken for an absent child and admit a duplicate recovery.
        rows = db.execute("SELECT data,state,revision FROM engineering_jobs WHERE json_extract(data, '$.recovery_of')=? "
                          "OR (principal=? AND json_extract(data,'$.cold_history_ref') IS NOT NULL "
                          "AND json_type(data,'$.recovery_of') IS NULL)", (parent['id'], parent['principal']))
        children = {}
        for row in rows:
            child = self.decode(row, db)
            if child.get('recovery_of') == parent['id']:
                children[child['id']] = child
                if len(children) > 4096:
                    break
        mapped = db.execute('SELECT child_job_id FROM engineering_recoveries WHERE parent_job_id=?', (parent['id'],)).fetchone()
        linked = parent.get('data', {}).get('post_merge_recovery_job_id')
        if not children and not mapped and not linked:
            return None
        child = children.get(mapped[0]) if mapped else next(iter(children.values()), None)
        if len(children) > 1:
            # Explicit paused follow-ups retain their original parent identity.
            # Accept only the complete cancelled predecessor chain ending at
            # the canonical child; unrelated legacy children stay ambiguous.
            seen, current, terminated = set(), child, False
            while current is not None and current['id'] not in seen:
                seen.add(current['id'])
                predecessor = children.get(current.get('continuation_of'))
                if predecessor is None:
                    terminated = current.get('continuation_of') is None
                    break
                if (predecessor['state'] != 'CANCELLED' or predecessor.get('approval') is not None
                        or predecessor.get('superseded_by') != current['id']
                        or predecessor.get('conversation_id') != current.get('conversation_id')
                        or any(predecessor['request'].get(key) != current['request'].get(key)
                               for key in ('github_host', 'repository', 'branch', 'base'))
                        or current.get('continuation_branch') != predecessor['request']['branch']
                        or predecessor['data'].get('merge_sha') or predecessor['data'].get('post_merge_recovery_job_id')
                        or current['deadline'] > predecessor['deadline'] or current['steps'] < predecessor['steps']
                        or any(value > effective_execution_budget(predecessor['request'])[key]
                               for key, value in effective_execution_budget(current['request']).items())):
                    break
                current = predecessor
            if not mapped or not terminated or len(children) > 4096 or seen != set(children):
                raise ExecutionBindingError('POST_MERGE_RECOVERY_AMBIGUOUS', 'Multiple retained recoveries need reconciliation; no new recovery was admitted.')
        if (child is None
                or any(candidate['principal'] != parent['principal']
                       or any(candidate['request'].get(key) != parent['request'].get(key)
                              for key in ('github_host', 'repository', 'base', 'execution_binding_id'))
                       or candidate.get('execution_binding') != parent.get('execution_binding')
                       or candidate.get('recovery_depth') != parent.get('recovery_depth', 0) + 1
                       for candidate in children.values())
                or mapped is not None and mapped[0] != child['id']
                or linked is not None and linked != child['id']):
            raise ExecutionBindingError('POST_MERGE_RECOVERY_IDENTITY_UNAVAILABLE', 'The retained recovery identity does not match its parent.')
        self._verify_intent_lineage(db, child)
        # Also binds a unique child retained by an older version before its
        # parent checkpoint. Never choose arbitrarily among historical children.
        self._record_recovery(db, parent, child)
        return child

    def recovery_for(self, parent):
        def read(db):
            child = self._recovery_in_transaction(db, parent)
            stored = self.get_in_transaction(db, parent['id'], parent['principal'])
            origin = stored.get('data', {}).get('post_merge_recovery_origin') if stored else None
            budget = stored.get('data', {}).get('recovery_budget_reservation') if stored else None
            return child, deepcopy(origin), deepcopy(budget)
        child, origin, budget = self.tx(read)
        if child is not None:
            parent['data']['post_merge_recovery_job_id'] = child['id']
            if budget is not None:
                parent['data']['recovery_budget_reservation'] = budget
            if origin is not None:
                parent['data']['post_merge_recovery_origin'] = origin
            else:
                parent['data'].pop('post_merge_recovery_origin', None)
        return child

    def get_in_transaction(self, db, job_id, principal):
        if not job_id:
            return None
        return self.decode(db.execute('SELECT data,state,revision FROM engineering_jobs WHERE id=? AND principal=?', (job_id, principal)).fetchone(), db)

    def _verify_intent_lineage(self, db, job, seen=None):
        """Resolve restrictive source owners through the authenticated journal.

        No user submission can supply this metadata. The local snapshot alone
        never proves an ancestor's authority or permits a missing source.
        """
        from v14.engineering_intent import retained, local_lineage, inherit, MAX_LINEAGE_DEPTH
        visited = set() if seen is None else set(seen)
        if job['id'] in visited or len(visited) > MAX_LINEAGE_DEPTH:
            raise ExecutionBindingError('TASK_INTENT_LINEAGE_CHANGED', 'The recovery constraint source chain is cyclic or incomplete.', 409)
        visited.add(job['id'])
        retained(job)
        lineage = local_lineage(job)
        if lineage is None:
            # Finished unrelated turns are display history, not constraint
            # owners. Only a cancelled paused predecessor can have been
            # superseded by this job; do not load other cold history here.
            row = db.execute("SELECT data,state,revision FROM engineering_jobs WHERE id=? AND principal=? AND state='CANCELLED'",
                             (job.get('continuation_of'), job['principal'])).fetchone()
            predecessor = self.decode(row, db) if row else None
            if (job.get('resumed_task') is not None
                    or predecessor is not None and predecessor.get('superseded_by') == job['id']):
                raise ExecutionBindingError('TASK_INTENT_LINEAGE_UNAVAILABLE', 'The paused task constraint lineage is unavailable.', 409)
            return
        source = self.get_in_transaction(db, lineage['source_job_id'], job['principal'])
        if source is None:
            raise ExecutionBindingError('TASK_INTENT_LINEAGE_UNAVAILABLE', 'The original accepted constraint owner is unavailable.', 409)
        self._verify_intent_lineage(db, source, visited)
        same_authority = (source['principal'] == job['principal']
                          and source.get('gateway_id') == job.get('gateway_id')
                          and source.get('execution_binding') == job.get('execution_binding')
                          and all(source['request'].get(key) == job['request'].get(key)
                                  for key in ('github_host', 'repository', 'base', 'execution_binding_id')))
        if lineage['relation'] == 'RECOVERY':
            relation = (job.get('recovery_of') == source['id']
                        and job.get('recovery_depth') == source.get('recovery_depth', 0) + 1
                        and job['request']['objective'] == source['request']['objective'])
        else:
            relation = (job.get('recovery_of') == source.get('recovery_of')
                        and job.get('continuation_of') == source['id']
                        and job.get('recovery_depth') == source.get('recovery_depth')
                        and job['request']['branch'] == source['request']['branch']
                        and job.get('conversation_id') == source.get('conversation_id')
                        and source.get('superseded_by') == job['id'] and source['state'] == 'CANCELLED')
        if not same_authority or not relation or lineage != inherit(source, job, lineage['relation']):
            raise ExecutionBindingError('TASK_INTENT_LINEAGE_CHANGED', 'The retained recovery constraints do not match their original owner.', 409)

    def assert_intent(self, job):
        """Validate authority before new inference/mutation, not outcome readback."""
        def check(db):
            saved = self.get_in_transaction(db, job['id'], job['principal'])
            if (saved is None or saved['request'] != job['request']
                    or saved.get('recovery_of') != job.get('recovery_of')
                    or saved.get('intent_lineage') != job.get('intent_lineage')):
                raise ExecutionBindingError('TASK_INTENT_LINEAGE_CHANGED', 'The current invocation changed its retained accepted intent.', 409)
            self._verify_intent_lineage(db, saved)
            from v14.engineering_intent import retained
            retained(job)
        self.read(check)

    def existing_request(self, principal, request):
        """Reconcile a lost create receipt without admitting new work or changing the request identity."""
        validate_request(request)
        def read(db):
            row = db.execute('SELECT data,state,revision,request_digest FROM engineering_jobs WHERE principal=? AND request_id=?',
                             (principal, request['request_id'])).fetchone()
            existing = self.decode(row[:3]) if row else None
            normalized = None
            if existing:
                from v14.engineering_defaults import submitted_defaults
                normalized = validate_request(retained_request_defaults(request, submitted_defaults(existing)))
            if row and row[3] != digest(normalized):
                raise ValueError('Request identity was reused with different settings')
            return existing
        return self.tx(read)

    def get(self, job_id, principal=None):
        def read(db):
            row = db.execute('SELECT data,state,revision FROM engineering_jobs WHERE id=?' + (' AND principal=?' if principal else ''),
                             (job_id, principal) if principal else (job_id,)).fetchone()
            return self.decode(row)
        return self.read(read)

    def list(self, principal):
        return self.read(lambda db: [self.decode(row) for row in db.execute('SELECT data,state,revision FROM engineering_jobs WHERE principal=? ORDER BY next_at DESC LIMIT 100', (principal,))])

    def due(self, *, exclude_branches=(), limit=2):
        from v14.queue_observation import engineering_due
        return self.read(lambda db: engineering_due(db, self.now(), exclude_branches=exclude_branches, limit=limit))

    def recover(self):
        # The composition root holds the process-wide state-directory lock.
        def recover(db):
            leased = db.execute('SELECT id,lease FROM engineering_jobs WHERE lease IS NOT NULL')
            while rows := leased.fetchmany(32):
                for identifier, lease in rows:
                    db.execute('UPDATE engineering_jobs SET lease=NULL WHERE id=? AND lease=?', (identifier, lease))
                    self._record_owner(db, identifier, 'RECOVERED', before=lease)
            self._confirm_cancellation(db, recovering=True)
        self.tx(recover)

    def claim(self, job_id):
        lease = uuid.uuid4().hex
        def claim(db):
            row = db.execute('SELECT data,state,revision,next_at FROM engineering_jobs WHERE id=? AND lease IS NULL', (job_id,)).fetchone()
            job = self.decode(row)
            from v14.workspace_commands import WorkspaceCommands
            maintenance = bool(job and job['state'] in {'NEEDS_INPUT', 'MERGE_READY'} and WorkspaceCommands.maintenance_pending(db, job_id))
            pause = (job or {}).get('_pause') or {}
            observing_pause = pause.get('status') == 'REQUESTED' or job is not None and job['data'].get('pause_unconfirmed_mutation') is not None
            from v14.engineering_validation_resources import blocked as validation_blocked
            observing_validation = job is not None and validation_blocked(db, job)
            observing_only = observing_pause or observing_validation
            if (not job or job['state'] in engineering_pause.TERMINAL or pause.get('status') == 'PAUSED'
                    or job['state'] in PAUSED and not maintenance and not observing_only
                    or not observing_only and job.get('provider_wait') and row[3] > self.now()):
                return None
            claimed_at = self.now()
            job['started_at'] = job.get('started_at') or claimed_at
            if not observing_only:
                self.conversations.consume_instructions(db, job)
                batch_claimed(job)
            checkpoint = {key: value for key, value in job.items() if not key.startswith('_')}
            db.execute('UPDATE engineering_jobs SET lease=?,data=?,next_at=CASE WHEN next_at=? THEN ? ELSE next_at END '
                       'WHERE id=? AND lease IS NULL',
                       (lease, json.dumps(checkpoint), engineering_ci_wake.DURING_INSPECTION, claimed_at, job_id))
            db.execute('INSERT INTO engineering_owner_epochs VALUES(?,1) ON CONFLICT(job_id) DO UPDATE SET epoch=epoch+1', (job_id,))
            epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job_id,)).fetchone()[0]
            self._record_owner(db, job_id, 'CLAIMED', after=lease)
            receipt = db.execute('SELECT status FROM engineering_receipts WHERE job_id=? AND revision=?', (job_id, job['revision'])).fetchone()
            # The physical journal survives an absent phase receipt. A missing
            # summary must not cause another potentially billable or mutating call.
            recovering = receipt is not None
            if job['state'] in MUTATIONS and not recovering:
                EngineeringOperations.schema(db)
                recovering = db.execute("SELECT 1 FROM engineering_operations WHERE job_id=? AND revision=? "
                                        "AND state IN ('DISPATCHED','UNKNOWN_OUTCOME','COMPLETED') LIMIT 1",
                                        (job_id, job['revision'])).fetchone() is not None
            job['_inference_unconfirmed'] = engineering_intelligence.interrupted_inference(db, job)
            db.execute('INSERT OR IGNORE INTO engineering_receipts VALUES(?,?,?, ?,?,NULL)',
                       (job_id, job['revision'], job['state'], 'CLAIMED', digest(job['data'])))
            job['_legacy_dispatch_receipt'] = receipt is not None and receipt[0] == 'DISPATCHING'
            job['_execution_lease'] = lease
            job['_owner_epoch'] = epoch
            job['_pause_observation_only'] = observing_pause
            job['_validation_observation_only'] = observing_validation
            if not maintenance and not observing_only and job['state'] in PHASES:
                # A recovered receipt includes unknown time under the old lease.
                # An immediate wake (zero) has no wall-clock eligibility instant.
                due_at = row[3]
                job['_queue_wait_ms'] = (int((claimed_at - due_at) * 1000)
                                         if not recovering and 0 < due_at <= claimed_at else None)
            return job, lease, recovering
        claimed = self.tx(claim)
        if claimed and '_queue_wait_ms' in claimed[0]:
            claimed[0]['_phase_start_ns'] = time.monotonic_ns()
        return claimed

    def complete(self, job, lease, phase, output, delay=0):
        if '_phase_start_ns' in job:
            # Measure phase work up to checkpoint entry. The checkpoint and any
            # retry fallback commit these observations under the same lease CAS.
            state = job['state']
            timings = dict(job.get('phase_timings', {}))
            totals = dict(timings.get(state, {}))
            totals['executions'] = totals.get('executions', 0) + 1
            elapsed = (time.monotonic_ns() - job['_phase_start_ns']) // 1_000_000
            totals['execution_ms'] = totals.get('execution_ms', 0) + elapsed
            queue_wait = job['_queue_wait_ms']
            if queue_wait is not None:
                totals['queue_observations'] = totals.get('queue_observations', 0) + 1
                totals['queue_wait_ms'] = totals.get('queue_wait_ms', 0) + queue_wait
            timings[state] = totals
            job = dict(job, phase_timings=timings)
        try:
            return self._complete(job, lease, phase, output, delay)
        except ExecutionBindingError as error:
            if error.code not in {'EXECUTION_ARTIFACT_CAPACITY', 'EXECUTION_ARTIFACT_OVERSIZE'}:
                raise
            return self._pause_checkpoint_capacity(job, lease, error.code)

    def _pause_checkpoint_capacity(self, job, lease, code):
        # An unchanged storage ceiling cannot be repaired by executing the stage
        # again. Reload only the last committed checkpoint under the same lease;
        # separately committed physical-operation receipts remain authoritative.
        def retained(db):
            row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?',
                             (job['id'], job['principal'])).fetchone()
            if not row or (row[1], row[2], row[3]) != (job['state'], job['revision'], lease):
                self._confirm_cancellation(db, job['id'], job.get('_owner_epoch'))
                return None
            saved = self.decode(row)
            saved.update(_execution_lease=lease, _owner_epoch=job.get('_owner_epoch'), approval=None)
            if 'phase_timings' in job:
                saved['phase_timings'] = job['phase_timings']
            saved.pop('provider_wait', None)
            previous_operation = saved['data'].get('latest_operation') or {}
            requires_reconciliation = job['state'] in MUTATIONS or previous_operation.get('state') in {'DISPATCHED', 'UNKNOWN_OUTCOME'}
            if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='engineering_operations'").fetchone():
                records = db.execute('SELECT payload FROM engineering_operations WHERE job_id=? AND revision=? ORDER BY rowid',
                                     (job['id'], job['revision'])).fetchall()
                for record in records:
                    operation = json.loads(record[0])
                    saved['data']['latest_operation'] = operation
                    requires_reconciliation |= operation.get('dispatched') is True
            saved['data']['blocked_reason'] = {
                'code': code, 'retryable': False, 'failed_stage': job['state'],
                'requires_reconciliation': requires_reconciliation,
                'recovery_action': 'REVIEW_RETAINED_STORAGE_AND_OPERATION_RECEIPTS',
                'stage_result_retained': False}
            return saved
        saved = self.tx(retained)
        if saved is None:
            return False
        saved['message'] = ('The current stage could not save its result within the retained-evidence capacity. '
                            'Earlier checkpoints and operation receipts are preserved. Review storage capacity before continuing.')
        if saved['data']['blocked_reason']['requires_reconciliation']:
            saved['message'] += ' Reconcile the original operation outcomes before any further write.'
        verification = {'passed': False, 'failures': [code],
                        'requirements': [{'id': requirement['id'], 'status': 'UNAVAILABLE'}
                                         for requirement in saved['request'].get('acceptance', [])]}
        saved['data']['completion_verification'] = verification
        from v14.engineering_report import build_report
        # Do not duplicate large prior report/check lists into this bounded
        # refusal. Their original checkpoint and artifact references stay saved.
        report_data = {key: saved['data'][key] for key in ('head_sha', 'merge_sha', 'latest_operation', 'blocked_reason', 'last_completed_stage')
                       if key in saved['data']}
        saved['data']['final_report'] = build_report(dict(saved, data=report_data), 'NEEDS_INPUT', verification,
                                                   committed_revision=job['revision'] + 1)
        # No recursive capacity fallback: an unavailable database still reaches
        # the existing lease-recovery path without repeating a successful pause.
        return self._complete(saved, lease, 'NEEDS_INPUT', {'error_code': code, 'checkpoint_result_retained': False})

    def _complete(self, job, lease, phase, output, delay=0):
        # The stage graph is a projection of this exact leased job, not a new
        # executor. It is committed with the same journal CAS as phase results.
        batch_transition(job, phase, output)
        job = dict(job, updated_at=self.now(), queued_at=self.now() + delay)
        if phase in {'COMPLETED', 'CANCELLED', 'FAILED'}:
            job['finished_at'] = self.now()
        artifacts = EngineeringArtifacts(self)
        preparing = time.perf_counter_ns()
        phase_result = artifacts.checkpoint(job, output, 'phase-result')
        checkpoint = {key: value for key, value in job.items() if not key.startswith('_')}
        checkpoint['data'] = artifacts.checkpoint(job, job['data'], 'checkpoint')
        prepare_us = (time.perf_counter_ns() - preparing) // 1000
        def save(db):
            nonlocal phase
            from v14.workspace_commands import WorkspaceCommands
            if WorkspaceCommands.retain_pending_at_boundary(db, job, phase):
                phase = job['state'] if job['state'] in {'PLAN', 'READ', 'IMPLEMENT', 'REVIEW'} else 'NEEDS_INPUT'
                job['message'] = 'A workspace command arrived before publication. Its retained outcome must be reviewed first.'
                checkpoint['message'] = job['message']
                job.pop('finished_at', None)
                checkpoint.pop('finished_at', None)
                job['data'].pop('final_report', None)
                checkpoint['data'].pop('final_report', None)
                batch_transition(job, phase, {'workspace_command_pending': True})
                if 'integration_batch' in job['data']:
                    checkpoint['data']['integration_batch'] = deepcopy(job['data']['integration_batch'])
            recovery = db.execute('SELECT child_job_id FROM engineering_recoveries WHERE parent_job_id=?', (job['id'],)).fetchone()
            if recovery is not None:
                retained = self.get_in_transaction(db, job['id'], job['principal'])
                job['data']['post_merge_recovery_job_id'] = recovery[0]
                checkpoint['data']['post_merge_recovery_job_id'] = recovery[0]
                origin = retained['data'].get('post_merge_recovery_origin')
                budget = retained['data'].get('recovery_budget_reservation')
                for data in (job['data'], checkpoint['data']):
                    if budget is not None:
                        data['recovery_budget_reservation'] = deepcopy(budget)
                    if origin is not None:
                        data['post_merge_recovery_origin'] = deepcopy(origin)
                    else:
                        data.pop('post_merge_recovery_origin', None)
            if phase == 'COMPLETED' and job.get('conversation_id') and db.execute("SELECT 1 FROM gateway_pending_instructions WHERE conversation_id=? AND status='pending' LIMIT 1", (job['conversation_id'],)).fetchone():
                # A last-moment instruction was accepted before terminal commit.
                # Preserve it visibly; never silently drop it or replay a write.
                phase = 'NEEDS_INPUT'
                job['message'] = 'The run finished while new instructions were queued. Review the saved result and start a new turn for those instructions.'
                job.pop('finished_at', None)
                # The terminal projection was prepared before opening this
                # transaction. Reclassify it with the effective committed
                # phase so the UI cannot claim Full Batch completion while the
                # durable job is actually waiting for a user continuation.
                batch_transition(job, phase, dict(output, error_code='PENDING_INSTRUCTIONS'))
                from v14.engineering_report import build_report
                prior_report = job['data'].get('final_report') or {}
                verification = dict(job['data'].get('completion_verification') or {},
                                    passed=False, failures=['PENDING_INSTRUCTIONS'])
                report = build_report(job, phase, verification, committed_revision=job['revision'] + 1)
                report.update(summary=job['message'], prior_objective_status=prior_report.get('status'))
                job['data']['completion_verification'] = verification
                checkpoint['data']['completion_verification'] = verification
                job['data']['final_report'] = report
                phase_result['error_code'] = 'PENDING_INSTRUCTIONS'
                checkpoint.update(message=job['message'])
                checkpoint.pop('finished_at', None)
            report = job['data'].get('final_report') if phase in PAUSED else None
            if report:
                owner = db.execute('SELECT revision,lease FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone()
                if not owner or tuple(owner) != (job['revision'], lease):
                    self._confirm_cancellation(db, job['id'], job.get('_owner_epoch'))
                    return False
                db.execute('SAVEPOINT final_report_artifact')
                try:
                    reference = artifacts.put_json(job, report, 'final-report', transaction=db)
                    report = dict(report, artifact=reference)
                except (ExecutionBindingError, OSError, sqlite3.Error) as error:
                    db.execute('ROLLBACK TO final_report_artifact')
                    report = dict(report, artifact_availability='UNAVAILABLE',
                                  artifact_error=getattr(error, 'code', type(error).__name__))
                finally:
                    db.execute('RELEASE final_report_artifact')
                job['data']['final_report'] = checkpoint['data']['final_report'] = report
                phase_result['terminal_receipt'] = report['terminal_receipt']
            next_at = self.now() + delay
            if (job['state'] == phase == 'CI' and delay > 0 and not job.get('provider_wait')
                    and engineering_ci_wake.during_inspection(db, job, lease)):
                next_at = self.now()
                checkpoint['queued_at'] = job['queued_at'] = next_at
            if 'intelligence_contract' in checkpoint and not job.get('_intelligence_invalid'):
                progress = engineering_intelligence.objectives(dict(job, state=phase, revision=job['revision'] + 1))
                checkpoint['intelligence_checkpoint'] = {
                    'schema': progress['schema'], 'revision': progress['revision'], 'outcome': progress['outcome'],
                    'total': progress['total'], 'verified': progress['verified'], 'owner_epoch': job.get('_owner_epoch'),
                    'objectives_sha256': fingerprint(progress['objectives'])}
            serializing = time.perf_counter_ns()
            payload, _ = canonical_json(checkpoint, maximum_bytes=4 * 1024 * 1024)
            output_json, _ = canonical_json(phase_result, maximum_bytes=2 * 1024 * 1024)
            serialize_us = (time.perf_counter_ns() - serializing) // 1000
            # Keep every meaningful update, without thousands of identical CI
            # polls filling Android history during a multi-day job.
            unchanged = False
            if job['state'] == phase == 'CI':
                previous = db.execute('SELECT output_json FROM engineering_receipts WHERE job_id=? AND status=? ORDER BY revision DESC LIMIT 1', (job['id'], 'CONFIRMED')).fetchone()
                unchanged = previous is not None and previous[0] == output_json
            writing = time.perf_counter_ns()
            changed = db.execute('UPDATE engineering_jobs SET state=?,revision=revision+1,next_at=?,lease=NULL,data=? WHERE id=? AND revision=? AND lease=?',
                                 (phase, next_at, payload, job['id'], job['revision'], lease))
            if changed.rowcount != 1:
                # Returning from this exact owner's phase confirms its stop,
                # without publishing the output that lost to cancellation.
                self._confirm_cancellation(db, job['id'], job.get('_owner_epoch'))
                return False  # Cancel/revoke won the race; never resurrect it.
            self._record_owner(db, job['id'], 'RELEASED', before=lease)
            WorkspaceCommands.complete_transaction(db, job, self.now())
            self.conversations.engineering_projection(db, job, phase)
            if job.get('recovery_of') and phase != job['state']:
                db.execute("UPDATE engineering_jobs SET next_at=MIN(next_at,?) WHERE id=? AND principal=? "
                           "AND state='VERIFY' AND json_extract(data, '$.data.post_merge_recovery_job_id')=?",
                           (self.now(), job['recovery_of'], job['principal'], job['id']))
            if not unchanged:
                self.event(db, job, phase, job['revision'] + 1, self.now())
            db.execute("UPDATE engineering_receipts SET status='CONFIRMED',output_json=? WHERE job_id=? AND revision=?", (output_json, job['id'], job['revision']))
            engineering_pause.checkpoint(db, dict(job, state=phase, revision=job['revision'] + 1), self.now())
            # Includes the CAS and dependent journal writes, excludes SQLite COMMIT.
            from v14 import engineering_trace
            engineering_trace.checkpoint(db, job, prepare_us=prepare_us, serialize_us=serialize_us,
                write_us=(time.perf_counter_ns() - writing) // 1000,
                saved_bytes=len(payload.encode()) + len(output_json.encode()))
            return True
        committed = self.tx(save)
        if committed and job['data'].get('terminal_session') and phase in {'COMPLETED', 'CANCELLED', 'FAILED'}:
            from v14.workspace_terminal import dispose
            dispose(job)
        return committed

    def assert_claim(self, job):
        def read(db):
            row = db.execute('SELECT state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?', (job['id'], job['principal'])).fetchone()
            epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
            if not row or tuple(row) != (job['state'], job['revision'], job.get('_execution_lease')) or row[2] is None or not epoch or epoch[0] != job.get('_owner_epoch'):
                raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'The execution lease or job state changed; no new operation was dispatched.')
        self.tx(read)

    def save_adaptive_planning(self, job, value):
        canonical_json(value, maximum_bytes=128 * 1024)
        self._checkpoint_data(job, {'adaptive_planning': value})

    def _checkpoint_data(self, job, fields, *, read_head=None):
        raw, _ = canonical_json(fields, maximum_bytes=256 * 1024)
        payload = json.loads(raw)
        def save(db):
            row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?', (job['id'], job['principal'])).fetchone()
            epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
            if not row or tuple(row[1:]) != (job['state'], job['revision'], job.get('_execution_lease')) or row[3] is None or not epoch or epoch[0] != job.get('_owner_epoch'):
                raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'The checkpoint owner changed.')
            stored = json.loads(row[0])
            if read_head and (row[1] != 'READ' or stored['data'].get('head_sha') != read_head
                    or stored['request'].get('execution_binding_id') != job['request'].get('execution_binding_id')
                    or accepted_scope(stored['request']) != accepted_scope(job['request'])):
                raise ExecutionBindingError('EXECUTION_SOURCE_CHANGED', 'The interrupted source checkpoint changed.')
            stored.setdefault('data', {}).update(payload)
            db.execute('UPDATE engineering_jobs SET data=? WHERE id=? AND lease=?', (json.dumps(stored), job['id'], job['_execution_lease']))
        self.tx(save)
        job['data'].update(payload)

    def checkpoint_read(self, job, report):
        self._checkpoint_data(job, report, read_head=report['partial_read']['head_sha'])

    def record_model_attempt(self, job, record):
        raw, _ = canonical_json(record, maximum_bytes=128 * 1024)
        def save(db):
            row = db.execute('SELECT state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?', (job['id'], job['principal'])).fetchone()
            old = db.execute('SELECT dispatched,job_id,binding_id,reserved_tokens,state FROM engineering_model_attempts WHERE id=?',
                             (record['attempt_id'],)).fetchone()
            # The physical call remains charged. A provider's explicit rate
            # rejection releases only an outstanding generation reservation.
            refused = (old and old[4] == 'DISPATCHED' and record['state'] == 'FAILED'
                       and record.get('dispatched') is True and record.get('reserved_tokens') == 0
                       and record.get('error_code') == 'PROVIDER_RATE_LIMITED'
                       and record.get('http_status') in (403, 429)
                       and record.get('failure_details', {}).get('dispatch_state') == 'backend_rejected')
            if (not row or record['binding_id'] != job['request'].get('execution_binding_id')
                    or type(record.get('reserved_tokens', 0)) is not int or record.get('reserved_tokens', 0) < 0
                    or old and (old[1] != job['id'] or old[2] != record['binding_id']
                                or old[0] and old[3] != record.get('reserved_tokens', 0) and not refused)):
                raise ExecutionBindingError('EXECUTION_ATTEMPT_CHANGED', 'The saved model attempt identity or reservation changed.')
            if record['state'] == 'DISPATCHED':
                epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
                if tuple(row) != (job['state'], job['revision'], job.get('_execution_lease')) or row[2] is None or not epoch or epoch[0] != job.get('_owner_epoch'):
                    raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'The execution owner changed before model dispatch.')
                # A stream update is a receipt for an existing dispatch, not
                # permission to start a new call or refresh its reservation.
                if not old:
                    engineering_intelligence.validate_dispatch(db, job, self)
                elif old[4] != 'DISPATCHED' or not old[0]:
                    raise ExecutionBindingError('EXECUTION_ATTEMPT_CHANGED', 'A finished attempt cannot dispatch again.')
                calls, tokens = db.execute('SELECT COUNT(*),COALESCE(SUM(reserved_tokens),0) FROM engineering_model_attempts WHERE job_id=? AND dispatched=1', (job['id'],)).fetchone()
                accepted = effective_execution_budget(job['request'])
                call_limit = accepted['model_calls']
                call_reserve = accepted['verification_calls'] + accepted['final_calls']
                if record.get('role') in {'final summary', 'final report'}:
                    call_reserve = 0
                elif record.get('role') == 'selected-model reviewer':
                    call_reserve = accepted['final_calls']
                token_limit = accepted['model_tokens']
                token_reserve = 0 if call_reserve == 0 else record.get('budget', {}).get('final_tokens', 0) + record.get('budget', {}).get('verification_tokens', 0)
                if (old is None or not old[0]) and (calls >= max(0, call_limit - call_reserve) or tokens + record.get('reserved_tokens', 0) + token_reserve > token_limit):
                    raise ExecutionBindingError('EXECUTION_RUN_BUDGET_EXHAUSTED', 'The retained job reached its inference budget. Verification and final reporting capacity were preserved.')
            db.execute('INSERT INTO engineering_model_attempts VALUES(?,?,?,?,?,?,?,?) '
                       'ON CONFLICT(id) DO UPDATE SET state=excluded.state,dispatched=MAX(dispatched,excluded.dispatched),reserved_tokens=excluded.reserved_tokens,payload=excluded.payload',
                       (record['attempt_id'], job['id'], record['binding_id'], job['revision'], record['state'], int(record.get('dispatched') is True), record.get('reserved_tokens', 0), raw))
            if not old or old[4] != record['state']:
                from v14 import engineering_trace
                engineering_trace.model(db, job, record)
        self.tx(save)

    def save_specialists(self, job, value):
        raw, _ = canonical_json(value, maximum_bytes=128 * 1024)
        agents = job['data'].get('engineering_team') if engineering_team.enabled(job) else None
        def save(db):
            row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?', (job['id'], job['principal'])).fetchone()
            epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job['id'],)).fetchone()
            if not row or tuple(row[1:]) != (job['state'], job['revision'], job.get('_execution_lease')) or row[3] is None or not epoch or epoch[0] != job.get('_owner_epoch'):
                raise ExecutionBindingError('EXECUTION_OWNER_CHANGED', 'The investigator checkpoint owner changed.')
            stored = json.loads(row[0])
            stored.setdefault('data', {})['specialists'] = json.loads(raw)
            if agents is not None:
                stored['data']['engineering_team'] = agents
            db.execute('UPDATE engineering_jobs SET data=? WHERE id=? AND lease=?', (json.dumps(stored), job['id'], job['_execution_lease']))
        self.tx(save)
        job['data']['specialists'] = json.loads(raw)

    def model_usage(self, job):
        """Summarize retained physical attempts without loading prompts, result bodies or full receipts."""
        from v14.usage import engineering_usage
        def read(db):
            rows = db.execute(
                "SELECT a.reserved_tokens,json_extract(a.payload,'$.identity_status'),"
                "json_extract(a.payload,'$.observed_model_id'),json_extract(a.payload,'$.usage_origin'),"
                "CASE WHEN json_type(a.payload,'$.usage')='object' THEN json_extract(a.payload,'$.usage') END,"
                "json_extract(a.payload,'$.role') "
                "FROM engineering_model_attempts a JOIN engineering_jobs j ON j.id=a.job_id "
                "WHERE a.job_id=? AND a.dispatched=1 AND a.binding_id=? AND j.principal=?",
                (job['id'], job['request'].get('execution_binding_id'), job['principal']))
            return engineering_usage(rows)
        return self.read(read)

    def model_attempts(self, job_id, after=None, limit=100):
        limit = max(1, min(100, limit))
        return self.tx(lambda db: [json.loads(row[0]) for row in db.execute('SELECT payload FROM engineering_model_attempts WHERE job_id=? AND rowid>COALESCE((SELECT rowid FROM engineering_model_attempts WHERE id=? AND job_id=?),0) ORDER BY rowid LIMIT ?', (job_id, after, job_id, limit))])

    def control(self, job_id, principal, action, expected_revision, approval=None):
        stopped_ids = []
        def update(db):
            row = db.execute('SELECT data,state,revision,lease FROM engineering_jobs WHERE id=? AND principal=?' + ('' if action == 'cancel' else ' AND lease IS NULL'), (job_id, principal)).fetchone()
            job = self.decode(row)
            if not job or job['revision'] != expected_revision:
                raise EngineeringControlRejected('Job changed; refresh before confirming')
            if action != 'cancel' and engineering_pause.active(job):
                raise EngineeringControlRejected('Resume the confirmed pause before other execution controls')
            if job['state'] in {'CANCELLED', 'COMPLETED', 'FAILED'}:
                raise EngineeringControlRejected('The job is already finished')
            if job['state'] == 'CANCELLING':
                if action == 'cancel':
                    return job
                raise ValueError('Cancellation is still pending')
            job['updated_at'] = self.now()
            job.pop('provider_wait', None)
            job['data']['operator_controls'] = job['data'].get('operator_controls', 0) + 1
            if action == 'approve':
                if job['state'] != 'MERGE_READY':
                    raise ValueError('The job is not merge-ready')
                job['approval'] = approval
                job['message'] = 'Approval received. Rechecking the exact PR, commit and merge policy.'
                state = 'MERGE'
            elif action == 'cancel':
                job['approval'] = None
                state = 'CANCELLING' if row[3] else 'CANCELLED'
                job['cancellation_requested'] = state == 'CANCELLING'
                job['cancellation_outcome'] = 'pending' if state == 'CANCELLING' else 'confirmed'
                epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job_id,)).fetchone()
                job['cancellation_owner_epoch'] = epoch[0] if epoch else None
                if state == 'CANCELLED':
                    job['finished_at'] = self.now()
                job['message'] = 'Cancellation requested. Waiting for the current worker to stop; dispatched operations retain their original receipts.' if state == 'CANCELLING' else 'Cancelled before further execution. Retained receipts remain available.'
            elif action == 'request_changes':
                job['approval'] = None
                job['message'] = 'Changes requested. Submit the revised objective as a new job; retained evidence remains available.'
                state = 'NEEDS_INPUT'
            else:
                raise ValueError('Unsupported job action')
            batch_control(job, state, action)
            db.execute('UPDATE engineering_jobs SET data=?,state=?,revision=revision+1,next_at=?,lease=NULL WHERE id=?', (json.dumps(job), state, self.now(), job_id))
            if row[3] is not None:
                self._record_owner(db, job_id, 'REVOKED', before=row[3])
            self.event(db, job, state, job['revision'] + 1, self.now())
            self.conversations.engineering_projection(db, job, state)
            if action == 'cancel':
                stopped_ids.append(job_id)
                descendants = {job_id}
                active = db.execute("SELECT data,state,revision,lease FROM engineering_jobs WHERE principal=? AND state NOT IN ('CANCELLED','COMPLETED','FAILED')", (principal,)).fetchall()
                for _ in range(6):
                    found = False
                    for child_row in active:
                        child = self.decode(child_row)
                        if child['id'] in descendants or child.get('recovery_of') not in descendants:
                            continue
                        descendants.add(child['id'])
                        stopped_ids.append(child['id'])
                        found = True
                        child_state = 'CANCELLING' if child_row[3] else 'CANCELLED'
                        epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (child['id'],)).fetchone()
                        child.update(approval=None, cancellation_requested=child_state == 'CANCELLING',
                                     cancellation_outcome='pending' if child_state == 'CANCELLING' else 'confirmed',
                                     cancellation_owner_epoch=epoch[0] if epoch else None, updated_at=self.now(),
                                     message='Recovery cancelled with its original engineering job; dispatched receipts remain retained.')
                        if child_state == 'CANCELLED':
                            child['finished_at'] = self.now()
                        batch_control(child, child_state, 'cancel')
                        db.execute('UPDATE engineering_jobs SET data=?,state=?,revision=revision+1,next_at=?,lease=NULL WHERE id=?',
                                   (json.dumps(child), child_state, self.now(), child['id']))
                        if child_row[3] is not None:
                            self._record_owner(db, child['id'], 'REVOKED', before=child_row[3])
                        self.event(db, child, child_state, child['revision'] + 1, self.now())
                        self.conversations.engineering_projection(db, child, child_state)
                    if not found:
                        break
            return dict(job, state=state, revision=job['revision'] + 1)
        updated = self.tx(update)
        if action == 'cancel' and updated['data'].get('terminal_session'):
            from v14.workspace_terminal import dispose
            dispose(updated)
        cleanup = getattr(self, 'stop_agents', None)
        if callable(cleanup):
            for identifier in stopped_ids:
                cleanup(identifier)
        return updated

    def _confirm_cancellation(self, db, job_id=None, owner_epoch=None, *, recovering=False):
        if not recovering and owner_epoch is None:
            return
        rows = db.execute("SELECT data,state,revision FROM engineering_jobs WHERE state='CANCELLING'" + (' AND id=?' if job_id else ''), (job_id,) if job_id else ()).fetchall()
        for row in rows:
            job = self.decode(row)
            if not recovering and job.get('cancellation_owner_epoch') != owner_epoch:
                continue
            now = self.now()
            job.update(updated_at=now, finished_at=now, cancellation_requested=False, cancellation_outcome='confirmed',
                       message='Gateway work stopped. Operations dispatched before cancellation retain their recorded or uncertain outcomes.')
            batch_control(job, 'CANCELLED', 'cancellation_confirmed')
            changed = db.execute("UPDATE engineering_jobs SET state='CANCELLED',revision=revision+1,lease=NULL,data=? WHERE id=? AND state='CANCELLING' AND revision=?", (json.dumps(job), job['id'], job['revision']))
            if changed.rowcount:
                self._record_owner(db, job['id'], 'STOP_CONFIRMED')
                self.event(db, job, 'CANCELLED', job['revision'] + 1, now)
                self.conversations.engineering_projection(db, job, 'CANCELLED')

    def confirm_cancellation(self, job_id, owner_epoch):
        self.tx(lambda db: self._confirm_cancellation(db, job_id, owner_epoch))

    def invalidate_ready(self, job, evidence):
        """A stale approval prompt is retired durably before reporting rejection."""
        changed_head = evidence.get('head_sha') != job['data'].get('head_sha')
        state = 'NEEDS_INPUT' if changed_head else 'CI'
        job = dict(job, approval=None, updated_at=self.now(), message=(
            'The PR head changed outside this job. Review the new commit before continuing.' if changed_head else
            'Merge readiness changed. Waiting for current checks, reviews and policy.'))
        job['data'] = dict(job['data'], readiness=evidence)
        job['data'].pop('completion_verification', None)
        job['data'].pop('criterion_receipts', None)
        batch_control(job, state, 'readiness_changed')
        def update(db):
            changed = db.execute('UPDATE engineering_jobs SET state=?,revision=revision+1,next_at=?,data=? WHERE id=? AND revision=? AND state=? AND lease IS NULL',
                                 (state, self.now(), json.dumps(job), job['id'], job['revision'], 'MERGE_READY'))
            if changed.rowcount:
                self.event(db, job, state, job['revision'] + 1, self.now())
        self.tx(update)


def approval_evidence(evidence):
    """Bind approval to reviewed inputs, excluding transport and page-cache counters."""
    inventory = evidence.get('check_inventory') or {}
    coverage = evidence.get('changed_file_coverage') or {}
    return digest([evidence.get('pr'), evidence.get('head_sha'), evidence.get('base_sha'), evidence.get('node_id'),
                   inventory.get('completeness'), inventory.get('required_check_policy'), inventory.get('merge_queue'),
                   evidence.get('checks'), coverage.get('inventory_sha256'), evidence.get('changed_files'),
                   coverage.get('renamed')])


class EngineeringSupervisor:
    """Deterministic limits and evidence checks, separate from coding and review prompts."""
    @staticmethod
    def readiness(evidence):
        return (isinstance(evidence, dict) and evidence.get('head_sha') and SHA.fullmatch(evidence['head_sha']) is not None
                and observation_failure(evidence) is None
                and evidence.get('checks_passed') is True and evidence.get('policy_verified') is True
                and evidence.get('mergeable') is True and evidence.get('reviews_satisfied') is True
                and evidence.get('draft') is False and evidence.get('state') == 'OPEN')

    @staticmethod
    def limit(job, now):
        if job['state'] not in {'MERGE', 'VERIFY'} and now >= job['deadline']:
            return 'Job duration limit reached; confirmed work is retained'
        if job['state'] not in {'MERGE', 'VERIFY'} and now >= job['deadline'] - job['request'].get('execution_budget', {}).get('final_seconds', 30):
            return 'The remaining duration is reserved for verification and a durable partial report'
        if job['stalls'] >= 3:
            return 'Three attempts made no verified progress'
        session = job.get('execution_session') or {}
        if job['steps'] - session.get('start_steps', 0) >= SESSION_STEPS and job['state'] not in {'CI', 'MERGE', 'VERIFY'}:
            if not EngineeringSupervisor.renew(job):
                return 'Step budget reached; confirmed work is retained'
        return None

    @staticmethod
    def renew(job):
        session = job.get('execution_session')
        if session is None or session['number'] >= CONTINUOUS_SESSIONS:
            return False
        job['execution_session'] = {'number': session['number'] + 1, 'start_steps': job['steps'],
                                    'start_repairs': sum(job['repairs'].values())}
        return True

    @staticmethod
    def repair(job, fingerprint):
        counts = dict(job['repairs'])
        count = counts.get(fingerprint, 0)
        if count >= job['request']['repair_attempts']:
            return False
        session = job.get('execution_session') or {}
        if sum(counts.values()) - session.get('start_repairs', 0) >= SESSION_REPAIRS:
            if not EngineeringSupervisor.renew(job):
                return False
        counts[fingerprint] = count + 1
        job['repairs'] = counts
        job['message'] = f"Repairing validation failure · attempt {count + 1}/{job['request']['repair_attempts']}"
        return True


class EngineeringService:
    def __init__(self, store, backend, *, public_repository_maps=False):
        self.store, self.backend = store, backend
        self.capabilities = InferenceCapabilities(store.runtime)
        self.bindings = ExecutionBindings(store, store.runtime, self.capabilities)
        store.bindings = self.bindings
        self.scheduler = install_scheduler(store.runtime)
        self.artifacts = EngineeringArtifacts(store)
        self.operations = EngineeringOperations(self)
        self.evidence = EvidenceLedger(store)
        self.memory = EngineeringMemory(store, store.runtime)
        from v14.code_graph.service import GraphService
        graph_reader = getattr(backend, 'graph_reader', None)
        self.graph = GraphService(store, graph_reader() if callable(graph_reader) else backend, self.evidence)
        self.public_graph = None
        if public_repository_maps:
            from v14.code_graph.public_github import PublicGitHubReader, public_login
            self.public_graph = GraphService(store, PublicGitHubReader(public_login()), public=True)
        self.graph.public_service = self.public_graph
        self.graph.cancelled = lambda job: (self.stop.is_set() or
            getattr(backend, 'cancelled', lambda identifier: False)(job['id']) or time.time() >= job.get('deadline', float('inf')))
        from v14.engineering_trace import github_intent
        backend.record_request_start = lambda job, rid, role, op: github_intent(store, job, rid, role, op)
        backend.record_evidence = lambda job, payload: self.evidence.append(job, 'github_api', payload)
        backend.recall_memory = self.memory.recall
        backend.agent_orientation = self.memory.orientation
        backend.team_capacity = lambda job: engineering_team.specialist_capacity(self.store, job)
        backend.task_context_semantic_scores = self.memory.task_scores
        backend.count_context_tokens = self.count_context_tokens
        backend.recall_graph = self.graph.recall
        backend.recall_test_impact = lambda job, paths: self.graph.recall(
            job, '', role='coding agent', paths=paths, include_test_impact=True)
        self.stop = threading.Event()
        self.wake = threading.Event()
        self.thread = None
        self.scheduling_snapshot = (False, frozenset())
        self.queue_resource_id = uuid.uuid4().hex
        self.authorized = lambda job: True
        from v14.copilot_tasks import CopilotTasks
        self.copilot = CopilotTasks(self)
        backend.model_executor = self.execute_model
        backend.save_specialists = self.store.save_specialists
        backend.save_adaptive_planning = self.store.save_adaptive_planning
        backend.before_mutation = self.validate_mutation
        backend.assert_task_intent = self.store.assert_intent
        backend.operations = self.operations
        backend.private_artifacts = self.artifacts
        from v14.workspace_commands import WorkspaceCommands
        self.workspace_commands = WorkspaceCommands(self)
        from v14.agent_runs import AgentRuns
        self.agent_runs = AgentRuns(self)
        backend.agent_runs = self.agent_runs
        self.agent_cleanup_pending = set()
        self.agent_cleanup_lock = threading.Lock()
        store.stop_agents = self.queue_agent_cleanup

    def queue_observations(self, now):
        from v14.queue_observation import observation, revision
        snapshot = self.scheduling_snapshot
        if not snapshot[0] or self.stop.is_set() or getattr(self.store.runtime, 'gateway_draining', False):
            return {}
        ordered = self.store.due(exclude_branches=snapshot[1], limit=None)
        if snapshot != self.scheduling_snapshot:
            return {}  # Worker ownership changed during the read; the next poll will qualify it.
        stamp = revision(self.queue_resource_id, ordered)
        return {job_id: observation(index + 1, 'engineering_workers', self.queue_resource_id, stamp, now, 'engineering')
                for index, job_id in enumerate(ordered)}

    def queue_agent_cleanup(self, job_id):
        job = self.store.get(job_id)
        if job is None or job['state'] not in {'CANCELLING', 'CANCELLED', 'FAILED', 'COMPLETED'}:
            return
        with self.agent_cleanup_lock:
            self.agent_cleanup_pending.add(job_id)
        self.wake.set()

    def stop_agents(self, job_id):
        job = self.store.get(job_id)
        if job is None or job['state'] not in {'CANCELLING', 'CANCELLED', 'FAILED', 'COMPLETED'}:
            return
        try:
            self.agent_runs.stop_parent(job)
        except Exception as error:
            # Cancellation must not be reported as a failed user action because
            # an external runtime needs further observation. Its journal remains.
            logging.getLogger(__name__).warning('Agent cleanup remains unconfirmed: %s', type(error).__name__)

    def recover_stopped_agents(self):
        def read(db):
            self.agent_runs.schema(db)
            return [row[0] for row in db.execute("SELECT DISTINCT j.id FROM engineering_jobs j "
                "JOIN engineering_agent_runs a ON a.job_id=j.id AND a.principal=j.principal "
                "WHERE j.state IN ('CANCELLING','CANCELLED','FAILED','COMPLETED') "
                "AND COALESCE(json_extract(a.payload,'$.cleanup_state'),'')!='STOPPED' LIMIT 32")]
        for identifier in self.store.tx(read):
            self.queue_agent_cleanup(identifier)

    def prepare_binding(self, principal, selection, gateway_endpoint=None):
        return self.bindings.prepare(principal, selection, gateway_endpoint)

    def job_response(self, job):
        result = public_job(job)
        if engineering_team.enabled(job):
            result['engineering_agents'] = engineering_team.live(self.store, job, result['engineering_agents'])
        from v14.engineering_decisions import projection as pending_agent_decisions
        result['pending_agent_decisions'] = pending_agent_decisions(self.store, job)
        result['model_usage'] = self.store.model_usage(job)
        partial = job['data'].get('partial_read')
        if (partial and partial['head_sha'] == job['data'].get('head_sha') and job['state'] in {'READ', 'NEEDS_INPUT'}
                and accepted_scope(job['request']) in {'read', 'plan'}
                and (job['data'].get('scope_verification') or {}).get('delivered') is False):
            result['partial_read'] = partial
        result.update(server_now=self.store.now(), server_time_ms=int(self.store.now() * 1000))
        if job.get('conversation_id'):
            snapshot = self.store.conversations.snapshot(job['principal'], job['conversation_id'])
            if snapshot:
                result.update(conversation_revision=snapshot['revision'], history_complete=snapshot['history_complete'],
                              history_limitation=snapshot['history_limitation'])
        return result

    def binding_capabilities(self, principal, binding_id):
        binding, _, capabilities = self.bindings.validate(principal, binding_id, force=True)
        return {'binding': binding, 'capabilities': capabilities}

    def validate_submission(self, principal, request):
        value = validate_request(request)
        batch_policy = load_batch_policy() if value.get('execution_mode') == 'full' else None
        authorize_request(value, durable=self.store.runtime.GATEWAY_DURABLE_JOBS, policy=batch_policy)
        binding, _, _ = self.bindings.validate(principal, value.get('execution_binding_id'), force=True)
        if value['model'] != binding['requested_model_id'] or value.get('profile_id') != binding['profile_uid']:
            raise ExecutionBindingError('EXECUTION_SELECTION_MISMATCH', 'The submitted model/profile does not match the selected execution binding.')
        return binding

    def preflight_submission(self, principal, request):
        self.store.tx(lambda db: self.store.require_new_jobs(db, principal))
        self.validate_submission(principal, request)
        from v14.engineering_preflight import preflight
        value = validate_request(request)
        if value.get('conversation_id'):
            conversation = self.store.conversations.snapshot(principal, value['conversation_id'])
            previous = self.store.get(conversation.get('active_job_id'), principal) if conversation and conversation.get('active_job_id') else None
            if previous and previous['state'] in {'NEEDS_INPUT', 'MERGE_READY'} and resumes_objective(value):
                value = original_task(previous, value)
            head = previous.get('data', {}).get('head_sha') if previous else None
            if previous and previous['request']['branch'] == value['branch'] and isinstance(head, str) and SHA.fullmatch(head):
                value = dict(value, source_branch=value['branch'], source_sha=head)
        result = preflight(value)
        if ({row['reason_code'] for row in result.get('blockers', [])} == {'VERIFICATION_PR_REQUIRED'}
                and callable(getattr(self.backend, 'verification_pull_request', None))):
            # The selected source and typed contract authorize this bounded read.
            # A prose hint or repair branch never selects an existing PR.
            normalized = dict(value, acceptance=result['acceptance'])
            try:
                selection = self.backend.verification_pull_request(normalized)
                if selection:
                    value = validate_request(dict(normalized, adopt_pr=selection))
                    result['blockers'] = []
                    result['ready'] = True
            except (ValueError, KeyError, TypeError, ExecutionBindingError):
                # Ambiguous, incomplete or changed observations retain the same
                # explicit selection blocker and do not admit a job.
                pass
        if value.get('adopt_pr'):
            result['adopt_pr'] = value['adopt_pr']
        result['validation_objective_sha256'] = hashlib.sha256(value['objective'].encode()).hexdigest()
        result['objective_sha256'] = hashlib.sha256(request['objective'].encode()).hexdigest()
        if value['objective'] != request['objective']:
            result['resolved_intent_contract'] = result.get('intent_contract')
            from v14.engineering_intent import compile_intent
            result['intent_contract'] = compile_intent(request['objective'])
        result['validation_source_sha'] = value.get('source_sha')
        result['source_sha'] = request.get('source_sha')
        result['checks']['selected_model'] = 'ready'
        if result['ready']:
            access = getattr(self.backend, 'preflight_access', None)
            if callable(access):
                access_result = access(value)
                qualification = access_result.pop('github_qualification', None)
                if qualification is not None:
                    result['github_qualification'] = qualification
                result['checks'].update(access_result)
        return result

    def admit(self, principal, request):
        existing = self.store.existing_request(principal, request)
        if existing:
            return existing
        from v14.engineering_preflight import EngineeringPreflightError
        admission = self.preflight_submission(principal, request)
        if not admission['ready']:
            raise EngineeringPreflightError(admission)
        return self.store.create(principal, request, admission=admission)

    def validate_execution(self, job, *, force=False):
        self.store.assert_claim(job)
        self.store.assert_intent(job)
        if not self.authorized(job):
            raise ExecutionBindingError('EXECUTION_AUTHORIZATION_REVOKED', 'The gateway execution authority was revoked.', 403)
        binding, route, capability = self.bindings.validate(job['principal'], job['request'].get('execution_binding_id'), force=force)
        self.assert_execution_binding(job, binding)
        return binding, route, capability

    @staticmethod
    def assert_execution_binding(job, binding):
        if job.get('execution_binding') != binding or job['request']['model'] != binding['requested_model_id'] or job['request'].get('profile_id') != binding['profile_uid']:
            raise ExecutionBindingError('EXECUTION_BINDING_CHANGED', 'The retained job cannot be served under a different selected profile.')

    def validate_mutation(self, job):
        self.store.assert_claim(job)
        self.store.assert_intent(job)
        if accepted_scope(job['request']) != 'implement':
            raise ExecutionBindingError('TASK_SCOPE_READ_ONLY', 'This conversation turn does not authorize repository writes.', 403)
        if job['state'] not in MUTATIONS:
            raise ExecutionBindingError('EXECUTION_OPERATION_PHASE_INVALID', 'This stage has no authority to dispatch a repository mutation.')
        from v14.engineering_intent import require_phase
        require_phase(job)
        if not self.authorized(job) or job['data'].get('execution_integrity') != 'VERIFIED':
            raise ExecutionBindingError('EXECUTION_INTEGRITY_BLOCKED', 'A revoked or contradictory execution receipt blocks dependent writes.')
        binding = self.bindings.read(job['principal'], job['request'].get('execution_binding_id'))
        if job.get('execution_binding') != binding:
            raise ExecutionBindingError('EXECUTION_BINDING_CHANGED', 'The job binding changed before mutation dispatch.')

    def execute_model(self, job, role, payload, cancellation):
        import requests
        from gateway_v13_runtime import GatewayContractError
        from v14.inference_execution import BoundModelInvocation
        try:
            return BoundModelInvocation(self, job, role).execute(payload, cancellation)
        except (ExecutionBindingError, GatewayContractError, requests.RequestException) as error:
            if job['state'] == 'READ' and role in {'repository answerer', 'repository planner'}:
                from v14.engineering_report import interrupted_read
                report = interrupted_read(job, role, error)
                if report and self.authorized(job) and not cancellation.is_set():
                    self.store.checkpoint_read(job, report)
            raise

    def count_context_tokens(self, job, text):
        """Count an export with the selected provider's observed tokenizer.

        The existing endpoint measures a framed user message. Preserve that
        scope instead of calling it a raw-text count or a final prompt budget.
        No generation, alternate model or tokenizer destination is selected.
        """
        if not isinstance(text, str) or len(text.encode()) > 262144:
            raise ValueError('Tokenizer context exceeds the bounded export allowance')
        cancellation = self.backend.cancellation(job)
        source = job['data'].get('head_sha')
        def current():
            if cancellation.is_set() or self.stop.is_set() or time.time() >= job['deadline']:
                raise InterruptedError('Context token count cancelled or expired')
            binding, route, observation = self.validate_execution(job)
            if source != job['data'].get('head_sha'):
                raise ExecutionBindingError('EXECUTION_SOURCE_CHANGED', 'The source revision changed before context measurement.')
            return binding, route, observation
        binding, route, observation = current()
        scope = 'CONTEXT_WITH_USER_MESSAGE_FRAMING'
        endpoint = observation.get('tokenizer_endpoint')
        if not endpoint:
            return None, 'NOT_SUPPORTED', scope
        metadata = self.backend.api(self.backend.root(job), job=job)
        if metadata.get('permissions', {}).get('pull') is not True:
            raise PermissionError('Repository context authorization was revoked')
        payload = {'model': binding['requested_model_id'], 'messages': [{'role': 'user', 'content': text}]}
        payload.update(template_controls(binding))
        def before_send():
            selected, _, actual = current()
            if selected != binding or actual.get('tokenizer_endpoint') != endpoint or actual.get('capability_revision') != observation.get('capability_revision'):
                raise ExecutionBindingError('EXECUTION_CAPABILITY_INVALID', 'The selected tokenizer changed before context measurement.')
        try:
            from v14.retrieval_local import bound_local_scope
            with bound_local_scope(route, binding):
                measured = self.capabilities._json('POST', endpoint, body=payload, maximum=65536,
                    deadline_at=time.monotonic() + min(2, max(0, job['deadline'] - time.time())), on_start=before_send)
        except ExecutionBindingError as error:
            if error.code not in {'EXECUTION_CAPABILITY_UNSUPPORTED', 'EXECUTION_BACKEND_UNAVAILABLE',
                                  'EXECUTION_METADATA_DEADLINE', 'EXECUTION_METADATA_OVERSIZE'}:
                raise
            current()
            return None, 'NOT_MEASURED', scope
        current()
        count = measured.get('input_tokens', measured.get('prompt_tokens'))
        return (count, 'SELECTED_TOKENIZER', scope) if type(count) is int and 0 <= count <= 2097152 else (None, 'NOT_MEASURED', scope)

    def evidence_access(self, principal, job_id):
        job = self.store.get(job_id, principal)
        if job is None or not self.authorized(job):
            raise PermissionError('Evidence scope is unavailable')
        # Saved-result reads have their own lifetime, independent of the model
        # execution deadline. GitHub authorization is refreshed before private
        # source leaves the encrypted journal.
        # Preserve the persisted phase for physical request attribution. A
        # synthetic VERIFY phase fails the execution-owner fence for every
        # active task. Only these two authorization reads get this private,
        # bounded lifetime; the accepted execution deadline stays unchanged.
        inspection = dict(job, deadline=time.time() + 90, _evidence_inspection=True)
        actor = self.backend.identity(inspection, read_only=True)
        metadata = self.backend.api(self.backend.root(inspection), job=inspection,
                                    read_only=True, expected_actor=actor['id'])
        if metadata.get('permissions', {}).get('pull') is not True:
            raise PermissionError('Repository evidence authorization was revoked')
        if not self.authorized(job) or self.backend.stopping.is_set() or self.backend.cancelled(job['id']):
            raise PermissionError('Evidence authorization ended during inspection')
        return job

    def artifact_page(self, principal, job_id, artifact_id, offset=0, length=65536, expected_sha256=None):
        job = self.evidence_access(principal, job_id)
        result = self.artifacts.page(job, artifact_id, offset, length, expected_sha256=expected_sha256)
        self.evidence_access(principal, job_id)
        return result

    def operation_page(self, principal, job_id, after=0):
        if type(after) is not int or after < 0:
            raise ValueError('Invalid operation cursor')
        return self.operations.page(self.evidence_access(principal, job_id), after)

    def completion_verification(self, job, readiness, merged=False):
        from v14.engineering_acceptance import journal_receipts
        self.retain_typed_evidence(job, journal_receipts(self, job))
        if merged:
            self.retain_typed_evidence(job, job['data'].get('post_merge', {}).get('release_checks', {}).get('requirement_evidence', []))
        receipts = []
        for reference in job['data'].get('requirement_evidence_refs', [])[:512]:
            row = self.evidence.read(job['id'], reference)
            if row is not None and row['kind'] == 'requirement_evidence':
                receipts.append(dict(row['payload'], receipt_id=row['receipt_id']))
        result = completion_gate(job, readiness, merged, semantic_receipts=receipts)
        retained = job['data'].setdefault('criterion_receipts', {})
        for requirement in result.get('requirements', []):
            value = dict(requirement, source_sha=job['data'].get('head_sha'),
                         evidence_digest=fingerprint(readiness), merged=merged)
            identity = fingerprint(value)
            previous = retained.get(requirement['id'], {})
            if previous.get('identity') != identity:
                saved = self.evidence.append(job, 'criterion_verdict', value)
                retained[requirement['id']] = {'identity': identity, 'receipt': saved,
                    'source_sha': value['source_sha'], 'status': requirement['status']}
        result['criterion_receipts'] = deepcopy(retained)
        if merged and job['data'].get('post_merge', {}).get('status') != 'PASSED':
            result['passed'] = False
            result['failures'].append('POST_MERGE_EVIDENCE_REQUIRED')
        return result

    def retain_typed_evidence(self, job, observations):
        references = job['data'].setdefault('requirement_evidence_refs', [])
        retained = job['data'].setdefault('typed_evidence_digests', [])
        for observed in observations[:256]:
            payload = dict(observed, repository=job['request']['repository'], branch=job['request']['branch'],
                           head_sha=job['data'].get('head_sha'), binding_id=job['request'].get('execution_binding_id'))
            identity = fingerprint(payload)
            if identity not in retained:
                reference = self.evidence.append(job, 'requirement_evidence', payload)
                references.append(reference['receipt_id'])
                retained.append(identity)
        del retained[:-512]
        del references[:-512]

    def retain_validation_evidence(self, job, validation, head_sha):
        """The supervisor binds actual host reports, never a model-supplied completion object."""
        references = job['data'].setdefault('requirement_evidence_refs', [])
        for evidence in validation.get('requirement_evidence', [])[:256]:
            if evidence.get('kind') != 'behavior_test' or evidence.get('scope') != 'behavior':
                continue
            payload = dict(evidence, repository=job['request']['repository'], branch=job['request']['branch'],
                head_sha=head_sha, binding_id=job['request'].get('execution_binding_id'),
                patch_identity=validation.get('patch_identity'), source='HOST_VALIDATION', trusted=True)
            reference = self.evidence.append(job, 'requirement_evidence', payload)
            if reference['receipt_id'] not in references:
                references.append(reference['receipt_id'])
        del references[:-512]

    def readiness(self, *, public_only=False):
        """Local engineering prerequisites; this never implies model or GitHub API success."""
        from v14.engineering_preflight import configuration_status
        runtime = self.store.runtime
        journal = 'disabled' if not runtime.GATEWAY_DURABLE_JOBS else 'unavailable'
        if runtime.GATEWAY_DURABLE_JOBS and runtime.durable_job_initialized:
            try:
                with runtime.durable_job_lock:
                    db = runtime._durable_connect()
                    try:
                        db.execute('SELECT id FROM engineering_jobs LIMIT 1').fetchone()
                        journal = 'ready' if getattr(runtime, 'durable_write_healthy', True) else 'write_failed'
                    finally:
                        db.close()
            except (sqlite3.Error, OSError, ValueError):
                journal = 'unavailable'
        configured = not public_only and bool(self.backend.available())
        graph_connection = ('configured' if not public_only and self.graph.backend.available()
                            else 'public_only' if self.public_graph is not None else 'missing')
        graph_configured = graph_connection != 'missing'
        worker = not public_only and self.thread is not None and self.thread.is_alive() and not self.stop.is_set()
        draining = bool(getattr(runtime, 'gateway_draining', False))
        graph_ready = journal == 'ready' and graph_configured and not draining
        return {'schema_version': 1, 'ready': journal == 'ready' and configured and worker and not draining, 'graph_ready': graph_ready,
                'saved_results': journal in {'ready', 'write_failed'},
                'github_host': getattr(getattr(self.backend, 'origins', None), 'host', 'github.com'),
                'github_host_protocol': 1,
                'checks': {'journal': journal, 'host_github_connection': 'configured' if configured else 'missing',
                           'graph_host_github_connection': graph_connection,
                           'worker': 'running' if worker else 'unavailable', 'draining': draining,
                           'validation_policy': configuration_status(), 'acceptance': 'requires_objective_preflight'},
                'implementation_ready': None, 'implementation_preflight_required': True,
                'github_reachable': None, 'repository_access': None, 'inference_ready': None,
                'graph_supported': True, 'graph_configured': graph_configured, 'graph_ready': graph_ready,
                'execution_binding': {'schema_version': 1, 'supported': True, 'routing_policy': 'SELECTED_ONLY'},
                'inference_scheduler': self.scheduler.snapshot()}

    def approve(self, job_id, principal, expected_revision, pr, head):
        job = self.store.get(job_id, principal)
        if not job or job['state'] != 'MERGE_READY' or job['revision'] != expected_revision:
            raise ValueError('Refresh the merge approval')
        evidence = self.backend.inspect(job)
        if approval_evidence(job['data'].get('readiness') or {}) != approval_evidence(evidence):
            self.store.invalidate_ready(job, evidence)
            self.wake.set()
            raise ValueError('PR head or merge readiness changed since review. Refresh the merge approval')
        if not EngineeringSupervisor.readiness(evidence) or evidence['pr'] != pr or evidence['head_sha'] != head or job['data'].get('head_sha') != head:
            if evidence.get('head_sha') != job['data'].get('head_sha') or not EngineeringSupervisor.readiness(evidence):
                self.store.invalidate_ready(job, evidence)
                self.wake.set()
            raise ValueError('PR head or merge readiness changed; approval rejected')
        completion = self.completion_verification(job, evidence)
        if not completion['merge_ready']:
            self.store.invalidate_ready(job, dict(evidence, checks_passed=False, message='Configured acceptance evidence is incomplete'))
            raise ValueError('Completion evidence is missing: ' + '; '.join(completion['failures']))
        approval = {'principal': principal, 'repository': job['request']['repository'], 'pr': pr, 'head_sha': head,
                    'base_sha': evidence['base_sha'], 'evidence_digest': approval_evidence(evidence),
                    'expires_at': self.store.now() + 1800}
        result = self.store.control(job_id, principal, 'approve', expected_revision, approval)
        self.wake.set()
        return result

    def tick(self, job_id):
        claimed = self.store.claim(job_id)
        if not claimed:
            return
        job, lease, recovering = claimed
        try:
            from v14.engineering_validation_resources import owner_scope
            with execution_diagnostic_context(job.get('diagnostic_capture'), self.store.runtime, job['principal'],
                                              lambda: self.authorized(job)), owner_scope(self.store, job):
                self._tick_claimed(job, lease, recovering)
        finally:
            self.store.confirm_cancellation(job_id, job['_owner_epoch'])
            self.queue_agent_cleanup(job_id)

    @staticmethod
    def retry_checkpoint(job, retry_at, source, attempts):
        return {'retry_at': retry_at, 'source': source, 'attempts': attempts,
                'stage': job['state'], 'checkpoint_revision': job['revision'] + 1,
                'job_hash': digest(job['id']), 'binding_hash': digest(job['request'].get('execution_binding_id'))}

    def reconcile_mutation(self, job, phase):
        recovered = self.backend.reconcile(job, phase)
        if recovered is None:
            return None
        if getattr(self.backend, 'physical_operation_journal', False) and self.operations.dispatched(job):
            operation = self.operations.reconciliation_operation(job, phase, recovered)
            if operation is None:
                # Remote equivalence cannot establish the original publication
                # when the durable journal has only intermediate or foreign writes.
                return None
            job['data']['latest_operation'] = operation
            if operation['state'] in {'DISPATCHED', 'UNKNOWN_OUTCOME'}:
                result_ref = self.artifacts.put_json(job, recovered, 'operation-reconciliation')
                record_verified_mutation_reconciliation(job, phase, recovered, operation=operation, result_ref=result_ref)
        # Legacy backends can resume from their original remote checks, but
        # without a durable physical intent they cannot mint journal proof.
        return recovered

    def _tick_claimed(self, job, lease, recovering):
        # Validate before workspace commands, repository discovery, model
        # admission or remote readback. An unsupported scope stays inspectable.
        try:
            self.store.read(lambda db: engineering_intelligence.validate_checkpoint(db, job))
        except ExecutionBindingError as error:
            job['_intelligence_invalid'] = True
            job['approval'] = None
            job['message'] = str(error)
            job['data']['blocked_reason'] = {'code': error.code, 'retryable': False, 'dispatched': False}
            self.store.complete(job, lease, 'NEEDS_INPUT', {'error_code': error.code})
            return
        if job.get('_pause_observation_only'):
            return engineering_pause.observe(self, job, lease, recovering)
        from v14 import engineering_validation_resources as validation_resources
        if job.get('_validation_observation_only') or self.store.read(lambda db: validation_resources.blocked(db, job)):
            try:
                validation_resources.observe(self.store, job)
            except (ValueError, OSError):
                pass
            blocked = self.store.read(lambda db: validation_resources.blocked(db, job))
            job['message'] = ('An earlier validation container has no confirmed retirement. Its original outcome is retained; no new work was dispatched.'
                              if blocked else 'The original validation container was observed absent. Existing task decisions still apply.')
            self.store.complete(job, lease, job['state'], {'validation_resource_observation': 'UNCONFIRMED' if blocked else 'RETIRED'}, delay=30 if blocked else 0)
            return
        phase, output, delay = job['state'], {}, 0
        host_verification = phase == 'REVIEW' and verification_only(job['request'])
        reconcile = (recovering and phase in MUTATIONS and (job.get('_legacy_dispatch_receipt')
                     or not getattr(self.backend, 'physical_operation_journal', False) or self.operations.dispatched(job)))
        if job.get('_inference_unconfirmed') and not reconcile:
            # Never repeat an interrupted model POST after a process restart.
            # This owner can record the gap but cannot retire the old charge.
            self.store.complete(job, lease, 'NEEDS_INPUT', engineering_intelligence.hold_inference(job))
            return
        if phase in {'NEEDS_INPUT', 'MERGE_READY'}:
            # An explicit status/readiness/cancel command may inspect a paused
            # job, but cannot implicitly resume its coding or publication phases.
            self.artifacts.restore_stage(job)
            command = self.workspace_commands.process(job, maintenance=True)
            self.store.complete(job, lease, phase, {'workspace_command': command})
            return
        previous_wait = job.pop('provider_wait', None) or {}
        try:
            self.artifacts.restore_stage(job)
            limit = EngineeringSupervisor.limit(job, self.store.now()) if self.authorized(job) else 'Gateway engineering permission was revoked'
            if job['data'].pop('instruction_requires_review', False):
                raise ValueError('New user instructions require review before the next repository write')
            if accepted_scope(job['request']) != 'implement' and phase not in {'PLAN', 'READ'}:
                raise PermissionError('Read and plan tasks cannot dispatch engineering writes')
            if limit:
                output['agent_stop'] = self.agent_runs.cancel_all(job)
                job['message'] = limit
                phase = 'NEEDS_INPUT'
            elif reconcile:
                output = self.reconcile_mutation(job, phase)
                if output is None:
                    output = {}
                    job['message'] = 'An interrupted write has an unknown outcome. Reconciliation is required; the write was not repeated.'
                    job['data']['blocked_reason'] = {'code': 'EXECUTION_OPERATION_UNKNOWN_OUTCOME', 'failed_stage': phase,
                        'retryable': False, 'requires_reconciliation': True, 'request_replay_allowed': False,
                        'resume_allowed': False, 'recovery_action': 'RECONCILE_REMOTE_OUTCOME'}
                    phase = 'NEEDS_INPUT'
                else:
                    job['data'].update(output)
                    phase = {'COMMIT': 'OPEN_PR', 'OPEN_PR': 'CI', 'PROMOTE': 'CI', 'MERGE': 'VERIFY'}[phase]
            elif (workspace_command := self.workspace_commands.process(job)) is not None:
                output = {'workspace_command': workspace_command}
                if workspace_command['requires_attention']:
                    phase = 'NEEDS_INPUT'
                    job['message'] = 'A workspace operation has an unconfirmed outcome. Inspect its retained command before continuing.'
                else:
                    job['message'] = 'Workspace command ' + workspace_command['status'].lower() + '; the accepted task is retained.'
            elif phase in {'PLAN', 'READ', 'IMPLEMENT', 'REVIEW'} and (agent_progress := self.agent_runs.advance(job))['holding']:
                output = {'agent_progress': agent_progress}
                delay = max(1, min(30, agent_progress['next_at'] - self.store.now()))
                job['message'] = 'The delegated agent is running. Its exact run can be observed or steered from this workspace.'
            elif phase == 'MERGE':
                evidence = self.backend.inspect(job)
                approval = job.get('approval') or {}
                valid = (EngineeringSupervisor.readiness(evidence) and self.completion_verification(job, evidence)['merge_ready'] and approval.get('principal') == job['principal']
                         and approval.get('repository') == job['request']['repository'] and approval.get('pr') == evidence.get('pr')
                         and approval.get('head_sha') == evidence.get('head_sha') and approval.get('base_sha') == evidence.get('base_sha')
                         and approval.get('evidence_digest') == approval_evidence(evidence)
                         and self.store.now() < approval.get('expires_at', 0))
                if not valid:
                    job['approval'] = None
                    for key in ('readiness', 'completion_verification', 'criterion_receipts'):
                        job['data'].pop(key, None)
                    job['message'] = 'Merge approval expired or repository state changed. Checking readiness again.'
                    phase = 'CI'
                else:
                    from v14 import engineering_merge_queue
                    if engineering_merge_queue.route(evidence):
                        output = engineering_merge_queue.submit(self.backend, job, evidence)
                        phase, delay = 'CI', 30
                        job['message'] = 'GitHub accepted the queue entry. Waiting for the exact PR merge.'
                    else:
                        output = self.backend.merge(job, evidence)
                        phase = 'VERIFY'
                    job['data'].update(output)
            elif phase == 'CI' and job['data'].get('queue_submission'):
                from v14 import engineering_merge_queue
                output = engineering_merge_queue.observe(self.backend, job)
                job['data'].update(output)
                if output.get('merge_sha'):
                    phase = 'VERIFY'
                else:
                    job['external_observations'] = job.get('external_observations', 0) + 1
                    delay = 30
                    job['message'] = 'GitHub merge queue status ' + output['queue_state']
            elif phase == 'CI':
                output = self.backend.inspect(job)
                data = job['data']
                head = data.get('head_sha')
                from v14.engineering_branch_review import invalidate
                data.pop('completion_verification', None)
                if output.get('head_sha') != head:
                    data.pop('branch_change_review', None)
                    job['approval'] = None
                    data.pop('readiness', None)
                    reconcile = getattr(self.backend, 'reconcile_ci_head', None)
                    pinned = verifies_existing_revision(job['request'])
                    advance = reconcile(job, output) if callable(reconcile) and not pinned else None
                    if data.get('branch_change_review'):
                        self.evidence.append(job, 'branch_change_review', data['branch_change_review'])
                    invalidate(data, adopted=bool(advance))
                    if advance:
                        job['data'].update(head_sha=advance['head_sha'], branch_reconciliation=advance)
                        self.evidence.append(job, 'branch_reconciliation', advance)
                        job['message'] = 'An independent change advanced this PR. Rechecking CI and acceptance at the new head.'
                    else:
                        job['message'] = ('The PR moved away from the revision this job was asked to verify.'
                                          if pinned else 'The working branch changed outside this job. Review the new head before continuing.')
                        phase = 'NEEDS_INPUT'
                elif (output.get('checks_passed') is True and not output.get('checks_blocked')
                        and (output.get('changed_file_coverage') or {}).get('complete') is not False
                        and (reason := observation_failure(output, job))):
                    job['approval'] = None
                    invalidate(data)
                    job['message'] = reason + '. Refresh the PR and revalidate the original acceptance criteria.'
                    phase = 'NEEDS_INPUT'
                elif (output.get('checks_passed') is True
                        and not output.get('checks_blocked')
                        and (output.get('changed_file_coverage') or {}).get('complete') is not False
                        and (data.get('branch_reconciliation') or {}).get('head_sha') == head
                        and data.get('branch_validated_head') != head):
                    from v14.engineering_validation import patch_identity
                    validation = self.backend.validate_reconciled_head(job)
                    data['readiness'] = output
                    data['local_validation'] = validation
                    if (validation.get('status') != 'PASSED' or validation.get('source_sha') != head
                            or validation.get('patch_identity') != patch_identity(head, [])
                            or validation.get('scope') != 'complete'):
                        phase = 'NEEDS_INPUT'
                        job['message'] = 'Adopted PR revision did not pass exact-source host validation. Review the retained result.'
                    else:
                        self.retain_validation_evidence(job, validation, head)
                        data['branch_validated_head'] = head
                        job['message'] = 'Host checks passed on the adopted revision. Rechecking live CI before continuing.'
                elif output.get('checks_blocked') or (output.get('changed_file_coverage') or {}).get('complete') is False:
                    data['readiness'] = output
                    job['data']['ci'] = output
                    job['message'] = output.get('message', 'A completed CI check needs attention')
                    phase = 'NEEDS_INPUT'
                elif output.get('checks_failed'):
                    data['readiness'] = output
                    fingerprint = output['failure_fingerprint']
                    job['data']['ci'] = output
                    phase = 'READ' if EngineeringSupervisor.repair(job, fingerprint) else 'NEEDS_INPUT'
                    if phase == 'READ':
                        job['data']['ci_repair_observation'] = {'job_id': job['id'], 'pr': output.get('pr'),
                            'failed_head': output['head_sha'], 'failure_fingerprint': fingerprint}
                    if phase == 'NEEDS_INPUT':
                        job['message'] = 'CI repair budget exhausted; failure logs and attempted patches are retained'
                elif output.get('checks_passed') and verification_only(job['request']):
                    data['readiness'] = output
                    gate = self.completion_verification(job, output)
                    job['data']['completion_verification'] = gate
                    self.evidence.append(job, 'completion_gate', gate)
                    phase = 'COMPLETED' if gate['passed'] else 'NEEDS_INPUT'
                    job['message'] = ('The requested behavior was verified at the unchanged source revision. No commit or merge was performed.'
                                      if gate['passed'] else 'Verification evidence missing: ' + '; '.join(gate['failures']))
                elif output.get('checks_passed') and output.get('draft') is True:
                    job['data']['readiness'] = output
                    phase = 'PROMOTE'
                elif EngineeringSupervisor.readiness(output):
                    job['data']['readiness'] = output
                    gate = self.completion_verification(job, output)
                    job['data']['completion_verification'] = gate
                    self.evidence.append(job, 'completion_gate', gate)
                    job['approval'] = None
                    if gate['merge_ready']:
                        job['message'] = ('Pre-merge criteria and CI passed. Review the exact commit; device, remote or release criteria remain pending after merge.'
                                          if gate.get('deferred_requirements') else
                                          'CI and configured acceptance evidence passed. Review the feature requirements before exact-commit merge approval.')
                        if (output.get('check_inventory') or {}).get('merge_queue', {}).get('status') == 'REQUIRED':
                            job['message'] = 'Review the exact commit. Approval submits this PR to the configured GitHub merge queue.'
                        phase = 'MERGE_READY'
                    else:
                        job['message'] = 'Completion evidence missing: ' + '; '.join(gate['failures'])
                        phase = 'NEEDS_INPUT'
                else:
                    job['data']['readiness'] = output
                    job['message'] = output.get('message', 'Waiting for checks, required reviews or merge policy')
                    delay = 30
                    job['external_observations'] = job.get('external_observations', 0) + 1
                if (output.get('change_review') and data.get('readiness') is output
                        and output.get('checks_passed') is True and not observation_failure(output, job)):
                    history = record_findings(data, output)
                    if history:
                        self.evidence.append(job, 'pull_review_findings', history)
            else:
                # Legacy jobs remain readable but cannot acquire new model
                # authority from today's settings or a reused display name.
                if host_verification:
                    self.store.assert_claim(job)
                    self.store.assert_intent(job)
                    binding, _ = self.bindings.bound_route(job['principal'], job['request'].get('execution_binding_id'))
                    self.assert_execution_binding(job, binding)
                elif phase in {'PLAN', 'READ', 'IMPLEMENT', 'REVIEW'}:
                    self.validate_execution(job, force=recovering)
                if phase == 'VERIFY':
                    self.store.recovery_for(job)
                if phase == 'VERIFY' and job['data'].get('post_merge_recovery_job_id'):
                    from v14.engineering_post_merge_recovery import inspect as inspect_recovery
                    recovered = inspect_recovery(self, job)
                    output = {'post_merge': recovered, 'result': dict(job['data'].get('result', {}),
                        qualification=recovered['status'], recovery_job_id=recovered.get('recovery_job_id'),
                        recovery_merge_sha=recovered.get('recovery_merge_sha'),
                        qualified_revision=recovered.get('qualified_revision'))}
                else:
                    output = self.backend.step(job, phase)
                job['data'].update(output)
                if phase == 'READ' and output.get('source_read_blocked') is True:
                    phase = 'NEEDS_INPUT'
                    job['message'] = output['source_read_message']
                    job['data']['blocked_reason'] = {'code': 'ENGINEERING_SOURCE_READ_INCOMPLETE', 'retryable': False,
                                                     'failed_stage': 'READ', 'recovery_action': 'REVIEW_RETAINED_SOURCE_READS'}
                elif phase == 'READ' and accepted_scope(job['request']) in {'read', 'plan'}:
                    phase = 'COMPLETED'
                elif phase == 'READ' and verifies_existing_revision(job['request']):
                    if not job['request'].get('adopt_pr') or job['data'].get('pr') != job['request']['adopt_pr']['number']:
                        raise ValueError('Verification-only work requires the exact adopted pull request')
                    job['data']['changes'] = []
                    phase = 'REVIEW'
                elif phase == 'IMPLEMENT' and output.get('workspace_continue'):
                    if record_workspace_progress(job, output):
                        phase = 'NEEDS_INPUT'
                        job['approval'] = None
                        job['message'] = 'Six workspace actions supplied no new observation. The accepted objective and prior evidence are retained; review the next strategy before continuing.'
                        job['data']['blocked_reason'] = {
                            'code': 'ENGINEERING_NO_SUBSTANTIVE_PROGRESS', 'retryable': False,
                            'failed_stage': 'IMPLEMENT', 'recovery_action': 'REVIEW_NEXT_STRATEGY',
                            'progress': progress_summary(job)}
                    else:
                        phase = 'IMPLEMENT'
                elif phase == 'IMPLEMENT':
                    patch = digest(output.get('changes', []))
                    if not output.get('changes') or patch in job['patches']:
                        job['stalls'] += 1
                        phase = 'NEEDS_INPUT'
                        job['message'] = 'The coding agent produced no new patch. Retained work requires review.'
                    else:
                        job['patches'].append(patch)
                        phase = 'REVIEW'
                elif phase == 'REVIEW' and output.get('local_validation', {}).get('status') == 'BLOCKED':
                    phase = 'NEEDS_INPUT'
                    job['message'] = output['local_validation'].get('reason', 'Pre-publication validation configuration is required')
                elif phase == 'REVIEW' and not host_verification and output.get('review', {}).get('approved') is not True:
                    fingerprint = digest(output.get('review', {}))
                    phase = 'IMPLEMENT' if not verifies_existing_revision(job['request']) and EngineeringSupervisor.repair(job, fingerprint) else 'NEEDS_INPUT'
                elif phase == 'REVIEW' and verifies_existing_revision(job['request']):
                    from v14.engineering_validation import patch_identity
                    validation = output.get('local_validation', {})
                    head = job['data']['head_sha']
                    if (job['data'].get('changes') or validation.get('status') != 'PASSED'
                            or validation.get('source_sha') != head or validation.get('patch_identity') != patch_identity(head, [])
                            or validation.get('scope', 'complete') != 'complete'):
                        raise ValueError('Verification needs complete host evidence for the exact unchanged source')
                    self.retain_validation_evidence(job, validation, head)
                    phase = 'CI'
                elif phase == 'VERIFY':
                    gate = self.completion_verification(job, job['data'].get('readiness', {}), merged=True)
                    post_merge = output.get('post_merge', {})
                    if post_merge.get('status') == 'FAILED' and not job['data'].get('post_merge_recovery_job_id'):
                        from v14.engineering_post_merge_recovery import enqueue
                        recovery = enqueue(self, job, post_merge)
                        if recovery is not None:
                            job['data']['post_merge_recovery_job_id'] = recovery['id']
                            post_merge = dict(post_merge, status='PENDING', original_status='FAILED',
                                              reason='MERGE_RECOVERY_RUNNING', recovery_job_id=recovery['id'])
                            job['data']['post_merge'] = post_merge
                    if post_merge.get('status') == 'PENDING' and self.store.now() < job['deadline']:
                        observations = job.get('external_observations', 0)
                        phase, delay = 'VERIFY', min(120, 30 * (1 + observations // 10),
                                                     job['deadline'] - self.store.now())
                        job['message'] = ('The linked recovery needs attention' if post_merge.get('recovery_state') in {'MERGE_READY', 'NEEDS_INPUT'}
                                          else 'Merge confirmed; verifying workflows on the resulting revision')
                    elif post_merge.get('status') != 'PASSED':
                        phase = 'NEEDS_INPUT'
                        gate['passed'] = False
                        gate['failures'].append(post_merge.get('reason', 'POST_MERGE_EVIDENCE_REQUIRED'))
                        job['message'] = 'Merge confirmed; resulting revision is not qualified: ' + post_merge.get('reason', 'POST_MERGE_EVIDENCE_REQUIRED')
                    else:
                        phase = 'COMPLETED' if gate['passed'] else 'NEEDS_INPUT'
                    if not gate['passed'] and post_merge.get('status') == 'PASSED':
                        job['message'] = 'Merge occurred but completion evidence is incomplete: ' + '; '.join(gate['failures'])
                    job['data']['completion_verification'] = gate
                    self.evidence.append(job, 'completion_gate', gate)
                else:
                    phase = 'CI' if phase == 'PROMOTE' else PHASES[PHASES.index(phase) + 1]
                job['stalls'] = 0
                if phase == 'VERIFY' and delay:
                    job['external_observations'] = job.get('external_observations', 0) + 1
                else:
                    job['steps'] += 1
                if phase not in PAUSED and phase != 'VERIFY':
                    job['message'] = {'READ': 'Reading selected repository files in batches', 'IMPLEMENT': 'Preparing coordinated changes',
                                      'REVIEW': 'Selected-model review of proposed changes', 'COMMIT': 'Publishing the reviewed branch changes',
                                      'OPEN_PR': 'Preparing the draft pull request', 'CI': 'Waiting for CI validation',
                                      'COMPLETED': 'Merge verified; engineering result published'}.get(phase, phase)
                elif phase == 'COMPLETED' and accepted_scope(job['request']) != 'implement':
                    job['message'] = 'Repository answer saved' if job['request']['task_scope'] == 'read' else 'Repository plan saved'
                elif phase == 'COMPLETED':
                    job['message'] = 'Approved merge and workflow evidence verified. Feature acceptance is limited to configured paths/checks; unexecuted benchmarks remain Not measured.'
        except Exception as error:
            output = {'error_type': type(error).__name__}
            if isinstance(error, ExecutionBindingError):
                output.update(error_code=error.code, dispatched=getattr(error, 'dispatched', False))
            response = getattr(error, 'response', None)
            http_status = getattr(response, 'status_code', None)
            http_status = http_status if type(http_status) is int else None
            response_headers = getattr(response, 'headers', None) or {}
            rate_limited = is_rate_limit_response(http_status, response_headers)
            mutation = job['state'] in MUTATIONS
            before_dispatch = (mutation and getattr(self.backend, 'physical_operation_journal', False)
                               and not self.operations.dispatched(job))
            model_readiness_wait = (
                isinstance(error, ExecutionBindingError) and
                error.code in {'EXECUTION_MODEL_NOT_LOADED', 'EXECUTION_MODEL_LOADING'}
            )
            backend_readiness_wait = (
                isinstance(error, ExecutionBindingError) and error.retryable and
                error.code in {'EXECUTION_BACKEND_UNAVAILABLE', 'EXECUTION_METADATA_DEADLINE'} and
                not getattr(error, 'dispatched', False)
            )
            readiness_wait = model_readiness_wait or backend_readiness_wait
            host_interrupted = isinstance(error, InterruptedError) and (self.stop.is_set() or getattr(self.store.runtime, 'gateway_draining', False))
            recovery_delay = (None if rate_limited or readiness_wait else
                              retry_delay(error, 0, max_retry_after=None, now=self.store.now))
            if isinstance(error, BatchTransportWait) and recovery_delay is not None:
                # A network timeout has no HTTP response. Its journaled
                # cooldown remains authoritative without inventing a status.
                recovery_delay = max(recovery_delay, error.retry_after_seconds)
            transient = recovery_delay is not None
            classification = classify_failure(error, http_status=http_status, transient=transient,
                rate_limited=rate_limited, model_readiness=model_readiness_wait,
                backend_readiness=backend_readiness_wait, host_interrupted=host_interrupted,
                requires_reconciliation=mutation and not before_dispatch)
            # A live timeout and a process restart must make the same decision
            # before a stage transition advances the attempt's revision.
            unconfirmed_model = not mutation and self.store.read(lambda db: engineering_intelligence.interrupted_inference(db, job))
            if unconfirmed_model:
                classification.update(category='INFERENCE_OUTCOME', condition='UNKNOWN',
                                      recovery_action='REVIEW_RETAINED_EVIDENCE', requires_reconciliation=True)
            job['data']['last_failure'] = dict(classification, stage=job['state'], revision=job['revision'])
            output['failure_classification'] = classification
            # Before-dispatch recovery can retry safely. A dispatched mutation
            # must still reconcile, even when its error looks transient.
            deferred_write = before_dispatch and (rate_limited or transient or readiness_wait or host_interrupted)
            if not host_interrupted:
                job['connection_retries'] = job.get('connection_retries', 0) + 1 if transient else 0
            if not transient and not rate_limited and not readiness_wait and not host_interrupted:
                job['stalls'] += 1
            # Mutations stay uncertain; no automatic replay after a lost response.
            if unconfirmed_model:
                phase = 'NEEDS_INPUT'
                output.update(engineering_intelligence.hold_inference(job))
            elif accepted_scope(job['request']) != 'implement' and job['state'] not in {'PLAN', 'READ'}:
                phase = 'NEEDS_INPUT'
                job['message'] = 'The retained phase is outside this read-only task scope. No repository operation was dispatched.'
                output.update(error_code='TASK_SCOPE_READ_ONLY', dispatched=False)
            elif before_dispatch and not deferred_write:
                phase = 'NEEDS_INPUT'
                output['dispatched'] = False
                job['message'] = 'The write was rejected before dispatch. Confirmed work is retained. ' + str(getattr(error, 'code', type(error).__name__))
                job['data']['blocked_reason'] = {'code': getattr(error, 'code', 'OPERATION_PRECHECK_REJECTED'), 'retryable': False, 'dispatched': False}
            elif mutation and not deferred_write:
                recovered = None
                try:
                    recovered = self.reconcile_mutation(job, job['state'])
                except Exception:
                    pass
                if recovered is not None:
                    job['data'].update(recovered)
                    output = recovered
                    phase = {'COMMIT': 'OPEN_PR', 'OPEN_PR': 'CI', 'PROMOTE': 'CI', 'MERGE': 'VERIFY'}[job['state']]
                else:
                    phase = 'NEEDS_INPUT'
                    job['message'] = 'A write could not be confirmed. Reconcile its remote outcome before continuing.'
                    # Publish the current uncertainty through the job contract
                    # consumed by clients, not only the historical failure or
                    # physical journal. A stale prerequisite cannot hide it.
                    code = 'EXECUTION_OPERATION_UNKNOWN_OUTCOME'
                    job['data']['blocked_reason'] = {
                        'code': code, 'failed_stage': job['state'],
                        'recovery_action': 'RECONCILE_REMOTE_OUTCOME',
                        'requires_reconciliation': True, 'retryable': False,
                        'resume_allowed': False, 'request_replay_allowed': False}
                    output.update(error_code=code, retryable=False, requires_reconciliation=True,
                                  recovery_action='RECONCILE_REMOTE_OUTCOME')
            elif host_interrupted:
                if previous_wait:
                    job['provider_wait'] = previous_wait
                output.update(error_code='ENGINEERING_HOST_INTERRUPTED', retryable=True)
                job['message'] = 'The saved step will resume when the gateway is running.'
            elif rate_limited:
                attempts = previous_wait.get('attempts', 0) + 1
                now = self.store.now()
                wait, source = provider_rate_limit_delay(response_headers, attempts, now)
                retry_at = now + wait
                # A durable job owns provider cooldown recovery until its accepted
                # deadline. An arbitrary retry-count ceiling converted a healthy
                # long-running job into NEEDS_INPUT during extended 429 windows.
                available = retry_at < job['deadline'] - job['request'].get('execution_budget', {}).get('final_seconds', 30)
                resume_limit = (job['request'].get('batch_preferences') or {}).get('resume_after_transient_limits', True)
                can_resume = available and (job['request'].get('execution_mode') != 'full' or resume_limit)
                output.update(error_code='ENGINEERING_RATE_LIMIT_WAIT', http_status=http_status, retryable=can_resume,
                              retry_at=retry_at, retry_source=source, attempts=attempts)
                if deferred_write:
                    output['dispatched'] = False
                if can_resume:
                    job['provider_wait'] = self.retry_checkpoint(job, retry_at, source, attempts)
                    job['message'] = 'Waiting for provider capacity. The saved step will resume automatically.'
                    delay = wait
                else:
                    phase = 'NEEDS_INPUT'
                    job['message'] = ('Automatic recovery is disabled by the accepted batch policy. Confirmed work is saved for review.'
                                      if available else 'The provider wait reached the job budget. Confirmed work is saved for review.')
                    job['data']['blocked_reason'] = dict(output)
            elif readiness_wait:
                attempts = previous_wait.get('attempts', 0) + 1
                now = self.store.now()
                # Transient metadata outages and host-controlled model preparation
                # keep the exact selected binding. Only this non-mutating stage
                # resumes; the mutation reconciliation branches above take priority.
                wait = min(300, 5 * 2 ** min(6, max(0, attempts - 1)))
                retry_at = now + wait
                available = retry_at < job['deadline'] - job['request'].get('execution_budget', {}).get('final_seconds', 30)
                resume_limit = (job['request'].get('batch_preferences') or {}).get('resume_after_transient_limits', True)
                can_resume = available and (job['request'].get('execution_mode') != 'full' or resume_limit)
                source = 'MODEL_READINESS' if model_readiness_wait else 'BACKEND_READINESS'
                output.update(error_code=error.code, retryable=can_resume,
                              retry_at=retry_at, retry_source=source, attempts=attempts)
                if can_resume:
                    job['provider_wait'] = dict(self.retry_checkpoint(job, retry_at, source, attempts), reason_code=error.code)
                    job['message'] = ('Waiting for the exact selected model. The saved step will resume automatically after host preparation completes.'
                                      if model_readiness_wait else
                                      'Waiting for the selected backend to recover. The saved step will resume with the same model and binding.')
                    delay = wait
                else:
                    phase = 'NEEDS_INPUT'
                    job['message'] = ('Automatic recovery is disabled by the accepted batch policy. Confirmed work is saved for review.' if available else
                                      'The selected backend or model remained unavailable through the accepted job deadline. Confirmed work is saved for review.')
                    job['data']['blocked_reason'] = dict(output)
            elif isinstance(error, ExecutionBindingError):
                phase = 'NEEDS_INPUT'
                job['message'] = str(error)
                job['data']['blocked_reason'] = {'code': error.code, 'retryable': False, 'binding_id': job['request'].get('execution_binding_id')}
            elif classification['category'] in {'TLS_VALIDATION', 'PROXY_CONFIGURATION'}:
                phase = 'NEEDS_INPUT'
                code = 'ENGINEERING_NETWORK_PREREQUISITE'
                job['message'] = ('Review endpoint trust and the selected certificate chain before resuming.'
                                  if classification['category'] == 'TLS_VALIDATION' else
                                  'Review the approved proxy and selected route before resuming.')
                job['data']['blocked_reason'] = {'code': code, 'retryable': False,
                                                'recovery_action': classification['recovery_action']}
                output.update(error_code=code, retryable=False)
            elif classification['category'] == 'DURABLE_STORAGE':
                phase = 'NEEDS_INPUT'
                code = 'ENGINEERING_DURABLE_STORAGE_UNAVAILABLE'
                job['message'] = 'Durable storage needs repair before work can continue. Retained operation receipts and the original acceptance criteria remain required.'
                job['data']['blocked_reason'] = {'code': code, 'retryable': False,
                                                'recovery_action': classification['recovery_action']}
                output.update(error_code=code, retryable=False)
            elif (isinstance(error, (PermissionError, ValueError, TypeError, InterruptedError)) or
                  not transient and http_status is not None and 400 <= http_status < 500):
                # Definitive authorization/contract failures cannot be repaired by
                # polling the same stage. Mutation reconciliation above retains
                # precedence: a validation failure never erases a dispatch receipt.
                status = http_status
                if status == 401:
                    code, instruction = 'ENGINEERING_AUTHENTICATION_REQUIRED', 'Restore the host connection authentication'
                elif status == 402:
                    code, instruction = 'ENGINEERING_PROVIDER_CREDITS_REQUIRED', 'Restore provider credits or explicitly select an approved alternative'
                elif status == 413:
                    code, instruction = 'ENGINEERING_VALIDATION_REJECTED', 'Reduce request size while preserving the original acceptance criteria'
                elif status in {409, 412}:
                    code, instruction = 'ENGINEERING_VALIDATION_REJECTED', 'Refresh the target and revalidate the original preconditions'
                elif status == 403 or isinstance(error, PermissionError):
                    code, instruction = 'ENGINEERING_ACCESS_DENIED', 'Review execution authority and repository access'
                elif isinstance(error, InterruptedError):
                    code, instruction = 'ENGINEERING_EXECUTION_INTERRUPTED', 'Review cancellation, privacy and execution limits'
                else:
                    code, instruction = 'ENGINEERING_VALIDATION_REJECTED', 'Review the rejected stage inputs and retained evidence'
                phase = 'NEEDS_INPUT'
                job['message'] = instruction + ' before explicitly resuming. Confirmed work is retained; this failure will not retry automatically.'
                reason = {'code': code, 'retryable': False, 'binding_id': job['request'].get('execution_binding_id')}
                if status is not None:
                    reason['http_status'] = status
                job['data']['blocked_reason'] = reason
                output.update(error_code=code, retryable=False)
                if status is not None:
                    output['http_status'] = status
            elif not transient:
                phase = 'NEEDS_INPUT'
                code = 'ENGINEERING_RECOVERY_REQUIRES_REVIEW'
                job['message'] = 'Recovery is not safely retryable within this request budget. Review transport security, the server cooldown and retained evidence before resuming; confirmed work is retained.'
                job['data']['blocked_reason'] = {'code': code, 'retryable': False}
                output.update(error_code=code, retryable=False)
            else:
                attempts = job['connection_retries']
                wait = max(recovery_delay, min(300, 5 * 2 ** min(6, attempts - 1)))
                retry_at = self.store.now() + wait
                available = retry_at < job['deadline'] - effective_execution_budget(job['request'])['final_seconds']
                resume_limit = (job['request'].get('batch_preferences') or {}).get('resume_after_transient_limits', True)
                can_resume = available and (job['request'].get('execution_mode') != 'full' or resume_limit)
                output.update(error_code='ENGINEERING_TRANSPORT_RETRY_WAIT', retryable=can_resume,
                              retry_after_seconds=wait, retry_at=retry_at, retry_source='TRANSIENT_TRANSPORT', attempts=attempts)
                if can_resume:
                    job['provider_wait'] = self.retry_checkpoint(job, retry_at, 'TRANSIENT_TRANSPORT', attempts)
                    job['message'] = 'Connection unavailable. The saved step will resume automatically.'
                    delay = wait
                else:
                    phase = 'NEEDS_INPUT'
                    job['data']['blocked_reason'] = dict(output)
                    job['message'] = 'Connection recovery reached the accepted limits. Confirmed work is retained.'
            if phase == 'NEEDS_INPUT' and isinstance(job['data'].get('blocked_reason'), dict):
                job['data']['blocked_reason']['failure_classification'] = classification
                job['data']['blocked_reason'].setdefault('recovery_action', classification['recovery_action'])
        if output and 'error_type' not in output:
            job['connection_retries'] = 0
            job['stalls'] = 0
        if job['state'] == 'COMMIT' and output.get('head_sha') and phase == 'OPEN_PR':
            job['data']['changed_paths'] = sorted(set(job['data'].get('changed_paths', [])) | {change['path'] for change in job['data'].get('changes', [])})
            validation = job['data'].get('local_validation', {})
            self.retain_validation_evidence(job, validation, output['head_sha'])
        wait = job.get('provider_wait')
        retry_event = None
        if wait and wait != previous_wait:
            retry_event = dict(wait, outcome='SCHEDULED', http_status=output.get('http_status'),
                               observed_at=self.store.now(), boot_hash=digest(self.bindings.boot_id))
        elif previous_wait and not wait:
            outcome = ('NEEDS_INPUT' if phase == 'NEEDS_INPUT' else
                       'RESUMED' if 'error_type' not in output else 'INTERRUPTED')
            retry_event = dict(previous_wait, outcome=outcome, observed_at=self.store.now(),
                               boot_hash=digest(self.bindings.boot_id))
        if retry_event:
            job['data']['latest_retry'] = retry_event
            history = job['data'].get('retry_history', [])
            job['data']['retry_history'] = (history + [retry_event])[-12:]
        confirmed = output and 'error_type' not in output and phase != 'NEEDS_INPUT' and phase != job['state']
        if job['state'] == 'REVIEW' and not host_verification and output.get('review', {}).get('approved') is not True:
            confirmed = False
        if job['state'] == 'CI' and output.get('checks_passed') is not True:
            confirmed = False
        if confirmed:
            job['milestones'] = sorted(set(job.get('milestones', [])) | {job['state']})
            job['data']['last_completed_stage'] = job['state'].lower()
        try:
            engineering_team.observe(job, job['state'], phase, output)
            self.memory.capture(job, job['state'], output)
        except Exception as error:
            # Memory failure must not lose a confirmed mutation receipt or replay a write.
            job['data']['memory_status'] = 'UNAVAILABLE:' + type(error).__name__
        try:
            self.graph.capture(job, job['state'], output)
        except Exception as error:
            job['data']['graph_status'] = 'UNAVAILABLE:' + type(error).__name__
        if phase in PAUSED:
            from v14.engineering_report import build_report
            report = build_report(job, phase, self.completion_verification(job, job['data'].get('readiness', {}), merged=phase == 'COMPLETED' and not verification_only(job['request'])),
                                  committed_revision=job['revision'] + 1)
            job['data']['final_report'] = report
        self.store.complete(job, lease, phase, output, delay)

    def start(self):
        if not self.store.runtime.GATEWAY_DURABLE_JOBS:
            return
        self.store.recover()
        self.recover_stopped_agents()
        self.stop.clear()
        self.copilot.start()
        for graph in (self.graph, self.public_graph):
            if graph is not None:
                graph.start_jobs()
        def work():
            # Stages on independent branches may proceed while another job validates.
            # Publication for one repository/branch is always serialized.
            recovery_pending = False
            pending = {}
            configured = os.getenv('GATEWAY_ENGINEERING_WORKERS', '2')
            workers = max(1, min(4, int(configured))) if configured.isdigit() else 2
            with ThreadPoolExecutor(max_workers=workers, thread_name_prefix='engineering-stage') as pool:
                while not self.stop.is_set():
                    for graph in (self.graph, self.public_graph):
                        indexer = getattr(graph, '_index_jobs', None)
                        if indexer is not None:
                            try:
                                indexer.supervise()
                            except Exception as error:
                                # Index availability cannot invalidate a live
                                # publication lease or block unrelated stages.
                                logging.getLogger(__name__).warning('Index worker unavailable: %s', type(error).__name__)
                    for job_id, (future, _) in list(pending.items()):
                        if future.done():
                            del pending[job_id]
                            try:
                                future.result()
                            except Exception as error:
                                logging.getLogger(__name__).warning('Engineering checkpoint unavailable: %s', type(error).__name__)
                                recovery_pending = True
                    self.scheduling_snapshot = (not recovery_pending, frozenset(key for _, key in pending.values()))
                    try:
                        # recover() clears leases, so never run it over another
                        # live worker's publication or validation stage.
                        if recovery_pending and not pending:
                            self.store.recover()
                            self.recover_stopped_agents()
                            recovery_pending = False
                        if not recovery_pending and not getattr(self.store.runtime, 'gateway_draining', False):
                            occupied = {key for _, key in pending.values()}
                            # Stopped runtimes use this same bounded pool. Neither
                            # HTTP cancellation nor service startup waits on a
                            # disconnected provider, and no second scheduler owns it.
                            with self.agent_cleanup_lock:
                                cleanup = list(self.agent_cleanup_pending)
                            for job_id in cleanup:
                                if len(pending) >= workers or self.stop.is_set():
                                    break
                                if job_id in pending:
                                    continue
                                job = self.store.get(job_id)
                                if job is None:
                                    with self.agent_cleanup_lock:
                                        self.agent_cleanup_pending.discard(job_id)
                                    continue
                                key = (job['request']['repository'].lower(), job['request']['branch'])
                                if key in occupied:
                                    continue
                                with self.agent_cleanup_lock:
                                    self.agent_cleanup_pending.discard(job_id)
                                pending[job_id] = (pool.submit(self.stop_agents, job_id), key)
                                occupied.add(key)
                                self.scheduling_snapshot = (True, frozenset(occupied))
                            for job_id in self.store.due(exclude_branches=occupied):
                                if len(pending) >= workers or self.stop.is_set():
                                    break
                                if job_id in pending:
                                    continue
                                job = self.store.get(job_id)
                                key = (job['request']['repository'].lower(), job['request']['branch'])
                                if key in occupied:
                                    continue
                                pending[job_id] = (pool.submit(self.tick, job_id), key)
                                occupied.add(key)
                                self.scheduling_snapshot = (True, frozenset(occupied))
                    except Exception as error:
                        logging.getLogger(__name__).warning('Engineering scheduling unavailable: %s', type(error).__name__)
                        recovery_pending = True
                        self.scheduling_snapshot = (False, frozenset(key for _, key in pending.values()))
                    self.wake.wait(.2 if pending else 2)
                    self.wake.clear()
                self.scheduling_snapshot = (False, frozenset())
        self.thread = threading.Thread(target=work, name='engineering-supervisor', daemon=True)
        self.thread.start()

    def lifecycle(self, existing):
        from v14.state_lock import state_to_thread
        state = getattr(self.store.runtime, 'gateway_service', None)
        @asynccontextmanager
        async def lifecycle(app):
            async with existing(app):
                await state_to_thread(state, self.start)
                try:
                    yield
                finally:
                    self.stop.set()
                    self.wake.set()
                    self.backend.cancel()
                    await state_to_thread(state, self.copilot.close)
                    if self.thread:
                        await state_to_thread(state, self.thread.join, 15)
                    for graph in (self.graph, self.public_graph):
                        jobs = getattr(graph, '_index_jobs', None)
                        if jobs is not None:
                            await state_to_thread(state, jobs.close)
                    if self.public_graph is not None:
                        self.public_graph.backend.close()
        return lifecycle


def command_journey_plan(job):
    """Expose only retained topology, never treat a planned package as verified."""
    plan = job['data'].get('workspace_task_plan')
    if not isinstance(plan, dict):
        return None
    from v14.workspace_task_plan import current_plan
    try:
        current = current_plan(job, plan)
        return {'head_sha': plan['head_sha'], 'plan_revision': plan.get('revision', 0),
                'state': 'CURRENT' if current else 'STALE', 'completion_authority': False,
                'items': [{key: item[key] for key in ('id', 'requirement_ids', 'depends_on', 'paths', 'role')}
                          for item in plan['items'][:80]]}
    except (KeyError, TypeError, ValueError):
        return None


def command_journey_worker(job, name, value):
    from v14.workspace_workers import current_assignment, scheduling_state, repair_candidate
    assignment = current_assignment(job, value)
    schedule = scheduling_state(job, name) if name in job['data'].get('workspace_workers', {}) else None
    if not schedule or schedule['state'] in {'STALE', 'STALE_ASSIGNMENT'}:
        assignment = None
    current = schedule and schedule['state'] != 'STALE' and (assignment is not None or not value.get('task_assignment'))
    recommendation = repair_candidate(job) if assignment else None
    return {'id': name, 'role': value['role'], 'state': value['state'], 'calls': value['calls'],
            'budget': value['budget'], 'head_sha': value.get('head_sha'), 'paths': value.get('paths', []),
            **({'agent_record': engineering_team.worker_summary(value)}
               if engineering_team.enabled(job) and current else {}),
            'depends_on': value.get('depends_on', []),
            'task_assignment': assignment,
            'assignment_origin': value.get('task_assignment_origin', 'EXPLICIT') if assignment else None,
            'assignment_state': 'CURRENT' if assignment else 'STALE' if value.get('task_assignment') else 'UNASSIGNED',
            'requirement_ids': assignment['requirement_ids'] if assignment else [],
            'scheduling': schedule,
            'repair_candidate': recommendation if recommendation and recommendation['worker_id'] == name else None}


def public_job(job):
    from v14.engineering_check_inventory import public_inventory_receipt
    data = job['data']
    state = job['state']
    completed = len(job.get('milestones', []))
    wait = job.get('provider_wait') or {}
    active_retry = retry_summary(job, active_only=True) or {}
    readiness = data.get('readiness') or {}
    pr, head = data.get('pr'), data.get('head_sha')
    if (not isinstance(readiness, dict) or type(pr) is not int or pr < 1
            or type(readiness.get('pr')) is not int or readiness['pr'] != pr
            or not isinstance(head, str) or not SHA.fullmatch(head) or readiness.get('head_sha') != head):
        readiness = {}
    stale_readiness = bool(data.get('readiness')) and not readiness
    inventory = public_inventory_receipt(job) if readiness else None
    ci_observation = None
    if readiness.get('checks') or inventory is not None:
        ci_observation = {'revision': readiness.get('head_sha'), 'verdict': readiness.get('ci_verdict'),
                          'pr': readiness.get('pr')}
        if inventory is not None:
            ci_observation['inventory'] = inventory
            # The bounded UI preview is not the full check inventory. Retain
            # exact accepted-name failures from the complete revision receipt.
            if inventory['status'] == 'COMPLETE':
                accepted_names = {name for criterion in job['request'].get('acceptance', [])
                                  for name in criterion.get('checks', []) if isinstance(name, str)}
                for key, field in [('rejected_names', 'failed_requirement_checks'),
                                   ('pending_names', 'pending_requirement_checks')]:
                    names = readiness['check_inventory'].get(key)
                    if isinstance(names, list) and all(isinstance(name, str) for name in names):
                        ci_observation[field] = sorted(accepted_names.intersection(names))[:2048]
            policy = readiness['check_inventory'].get('required_check_policy')
            if isinstance(policy, dict) and policy.get('state') in {
                    'SATISFIED', 'NO_REQUIRED_CHECKS', 'FAILED', 'PENDING', 'UNOBSERVED'}:
                ci_observation['required_check_policy_state'] = policy['state']
    return {'conversation_id': job.get('conversation_id'), 'gateway_id': job.get('gateway_id'), 'principal_id': job['principal'],
            'command_id': job.get('command_id', job['request']['request_id']), 'accepted_at': job.get('accepted_at', job['created_at']),
            'server_now': time.time(), 'detach_safe': bool(job.get('detach_safe')), 'task_scope': accepted_scope(job['request']),
            'started_at': job.get('started_at'), 'queued_at': job.get('queued_at'), 'title': job.get('title'),
            'phase_timings': job.get('phase_timings', {}),
            'intelligence': engineering_intelligence.objectives(job),
            **({'resumed_task': job['resumed_task']} if 'resumed_task' in job else {}),
            'provider_retry_at': wait.get('retry_at'),
            'provider_retry_source': active_retry.get('source'), 'provider_retry_attempts': active_retry.get('attempts'),
            'retry': retry_summary(job), 'continuous_progress': continuous_progress(job),
            'substantive_progress': progress_summary(job),
            'execution_mode': job['request'].get('execution_mode', 'standard'),
            'context_variant': job['request'].get('context_variant', 'TASK'),
            'next_action_policy': job['request'].get('next_action_policy', 'LEGACY'),
            'batch_progress': batch_summary(data.get('integration_batch')),
            'cancellation_requested': bool(job.get('cancellation_requested')), 'cancellation_outcome': job.get('cancellation_outcome'),
            'github_host': job['request'].get('github_host'),
            'id': job['id'], 'job_id': job['id'], 'repository': job['request']['repository'], 'branch': job['request']['branch'],
            'profile_id': job['request'].get('profile_id'), 'profile_name': job['request'].get('profile_name'), 'model': job['request']['model'],
            'source_branch': job['request'].get('source_branch', job['request']['branch']), 'source_sha': job['request'].get('source_sha'),
            'working_branch': job['request']['branch'], 'base': job['request']['base'],
            'duration_hours': job['request'].get('duration_hours', 3), 'execution_budget': effective_execution_budget(job['request']),
            'chat_id': job['request'].get('chat_id', 0), 'state': state, 'revision': job['revision'],
            'created_at': job['created_at'], 'finished_at': job['updated_at'] if state in {'COMPLETED', 'CANCELLED', 'FAILED'} else None, 'deadline': job['deadline'], 'message': job['message'],
            'milestones_completed': completed, 'milestones_total': 2 if accepted_scope(job['request']) != 'implement' else len(PHASES) - 2,
            'repair_attempts': sum(job['repairs'].values()), 'pr': data.get('pr'), 'pr_url': data.get('pr_url'),
            'head_sha': data.get('head_sha'), 'changed_files': readiness.get('changed_files', data.get('changed_paths', [change['path'] for change in data.get('changes', [])])),
            'change_review': current_review(data),
            'branch_change_review': current_branch_review(data),
            **({'changed_file_coverage': readiness['changed_file_coverage']} if 'changed_file_coverage' in readiness else {}),
            'tests': readiness.get('checks', []), 'checks_passed': readiness.get('checks_passed', False),
            'ci_observation': ci_observation,
            'pause_supported': True, 'pause': engineering_pause.public(job),
            'merge_ready': not engineering_pause.active(job) and state == 'MERGE_READY' and bool(EngineeringSupervisor.readiness(readiness)),
            'approval_expires_at': None if stale_readiness or engineering_pause.active(job) else (job.get('approval') or {}).get('expires_at'),
            'merge_sha': data.get('merge_sha'), 'review': data.get('review', {}),
            'post_merge': data.get('post_merge'), 'recovery_of': job.get('recovery_of'),
            'recovery_job_id': data.get('post_merge_recovery_job_id'),
            'qualified_revision': (data.get('post_merge') or {}).get('qualified_revision'),
            'acceptance': job['request'].get('acceptance', []), 'admission': data.get('admission'),
            'intent_contract': data.get('intent_contract'),
            'execution_owner': 'GATEWAY' if job.get('detach_safe') else 'NOT_CONFIRMED',
            'completion_verification': None if stale_readiness else data.get('completion_verification'), 'evidence_policy': 'github.evidence.v1',
            'workspace_plan': str((data.get('plan') or {}).get('plan', ''))[:8000] if isinstance(data.get('plan'), dict) else '',
            'active_instruction_files': data.get('active_instructions', []),
            'workspace_next_action': (data.get('progress_notes') or {}).get('next_action'),
            'workspace_outputs': [dict(item, revision=(data.get('local_validation') or {}).get('source_sha'),
                                       patch_identity=(data.get('local_validation') or {}).get('patch_identity'), command_index=cmd.get('command_index'))
                                  for cmd in (data.get('local_validation') or {}).get('commands', []) for item in cmd.get('build_outputs', [])][:96],
            **({'engineering_agents': engineering_team.public(job)} if engineering_team.enabled(job) else {}),
            'workspace_workers': [command_journey_worker(job, name, value)
                                  for name, value in (data.get('workspace_workers') or {}).items()],
            'workspace_task_plan': command_journey_plan(job),
            'workspace_tests': [{'name': str(value.get('check_id', ''))[:12], 'check_id': value.get('check_id'), 'status': value.get('status'),
                                 'revision': value.get('source_sha'), 'exit_code': value.get('exit_code')} for value in (data.get('workspace_checks') or {}).values()],
            'workspace_steps': [{'name': step, 'done': i < len((data.get('workflow') or {}).get('completed', []))}
                                for i, step in enumerate((data.get('workflow') or {}).get('steps', []))],
            'latest_evidence': data.get('latest_evidence'),
            'execution_binding_id': job['request'].get('execution_binding_id'),
            'execution_binding': job.get('execution_binding'),
            'latest_execution_receipt': data.get('latest_execution_receipt'),
            'execution_budget_receipt': data.get('execution_budget_receipt'),
            'graph_retrieval': public_graph_receipt(data.get('graph_retrieval')),
            'blocked_reason': data.get('blocked_reason'), 'latest_operation': data.get('latest_operation'),
            'last_failure': data.get('last_failure'),
            'final_report': data.get('final_report')}
