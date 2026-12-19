#!/usr/bin/env python3
"""Live host GitHub conformance, exposed by github_live_acceptance.py --capabilities.

The source repository is read-only. Fixture writes require a different private
fixture repository, its explicit fixture topic, and an accepted plan. The explicit
fixture flag approves disposable setup/cleanup; CI mutation mode requires the exact
plan digest. This suite tests the host API contract, not Android or device execution.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import time
from urllib.parse import quote, urlsplit
import uuid

import requests

from github_conformance_core import (
    API_VERSION, FIXTURE_TOPIC, REPOSITORY, SHA, SUITE_VERSION, TERMINAL, Journal,
    QualificationError, Transport, accepted, atomic_json, digest, exclusive_journal,
    now, redact, require_fields, traverse,
)


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = '.github/workflows/integration-test.yml'
MATRIX = [
    ('revision_lock', 'read-only', 'Authenticated exact source branch/SHA', 'Selected source ref and PR head match'),
    ('permission_preflight', 'read-only', 'Source and dedicated fixture repository metadata', 'Explicit permissions and unknown constraints'),
    ('rest_pagination', 'read-only', 'Authorized source repository', 'All pages or a retained explicit partial cursor'),
    ('branch_pagination', 'read-only', 'Authorized source repository', 'Complete branch inventory with stable names'),
    ('commit_pagination', 'read-only', 'Exact source SHA', 'Complete commit ancestry at the immutable revision'),
    ('release_pagination', 'read-only', 'Authorized source repository', 'Complete release inventory with stable IDs'),
    ('tag_pagination', 'read-only', 'Authorized source repository', 'Complete tag inventory with stable names'),
    ('pull_pagination', 'read-only', 'Authorized source repository', 'Complete pull-request inventory'),
    ('workflow_inspection', 'read-only', 'Actions read access', 'Workflow definitions inspected; execution remains separate'),
    ('search_issues', 'read-only', 'Repository-scoped issue search', 'Complete search or explicit pagination/source limits'),
    ('graphql_contract', 'read-only', 'Authorized GraphQL repository path', 'Viewer/repository identity, errors and schema checked'),
    ('fixture_branch', 'write', 'Isolated fixture repository and write authorization', 'Unique owned branch at frozen fixture SHA'),
    ('fixture_commit', 'write', 'Owned branch with exact head lease', 'Synthetic content and commit parent verified'),
    ('fixture_label', 'write', 'Isolated issue-write permission', 'Run-owned label verified'),
    ('fixture_issue', 'write', 'Run-owned label and issues enabled', 'Run-owned issue verified'),
    ('fixture_comment', 'write', 'Owned issue with cleanup obligation', 'One matching comment verified'),
    ('fixture_pull_request', 'write', 'Owned changed branch', 'Exact head/base and run marker verified'),
    ('fixture_tag', 'write', 'Owned synthetic commit', 'Run-owned tag at exact commit'),
    ('fixture_release', 'write', 'Owned tag and release deletion permission', 'Draft prerelease attached to owned tag'),
    ('duplicate_mutation', 'write', 'Existing run-owned issue', 'Same resource; zero extra dispatches'),
    ('workflow_revision', 'workflow/CI', 'Reviewed fixture workflow on exact fixture SHA', 'Workflow path, content hash, ID and active state checked'),
    ('workflow_failure', 'workflow/CI', 'Verified fixture workflow and Actions write', 'Exact run and every job fail as intended; failure logs retrieved'),
    ('workflow_rerun', 'workflow/CI', 'Owned completed failed run', 'Next attempt completes successfully with every job inspected'),
    ('workflow_cancel', 'workflow/CI', 'Owned cancellation-window run', 'Cancellation reconciled to terminal run'),
    ('negative_nonexistent_repository', 'read-only', 'Authenticated API', 'Missing synthetic repository returns 404'),
    ('negative_invalid_sha', 'read-only', 'Authorized source repository', 'Invalid revision is rejected'),
    ('negative_missing_workflow', 'read-only', 'Dedicated fixture Actions read', 'Missing workflow returns 404'),
    ('negative_revoked_token', 'read-only', 'GITHUB_ACCEPTANCE_REVOKED_TOKEN supplied', 'Credential is rejected with 401'),
    ('negative_private_access', 'read-only', 'Explicit inaccessible private repository and denied credential', 'Access denial remains distinct from absence'),
    ('negative_permission', 'read-only', 'GITHUB_ACCEPTANCE_RESTRICTED_TOKEN supplied', 'Administrative read is denied without writes'),
    ('negative_protected_branch', 'destructive', 'Controlled protected fixture branch', 'No production branch modification'),
    ('negative_rate_limit', 'destructive', 'Deterministic local transport contract tests', 'No deliberate exhaustion of live rate limits'),
    ('negative_malformed_cursor', 'read-only', 'Deterministic local pagination contract tests', 'Malformed cursor fails closed without dispatch'),
    ('cleanup', 'cleanup-dependent', 'Original ownership journal and same authenticated account', 'Every owned resource removed or issue/PR verified closed'),
    ('negative_already_deleted', 'cleanup-dependent', 'Owned label was created and cleaned', 'Repeated deletion returns 404 without creating work'),
    ('final_revision', 'read-only', 'Initial immutable source context', 'Source and fixture base refs have not moved'),
]

DEPENDENCIES = {
    'permission_preflight': ('revision_lock',),
    'fixture_branch': ('permission_preflight',), 'fixture_commit': ('fixture_branch',),
    'fixture_label': ('permission_preflight',), 'fixture_issue': ('fixture_label',),
    'fixture_comment': ('fixture_issue',), 'fixture_pull_request': ('fixture_commit',),
    'fixture_tag': ('fixture_commit',), 'fixture_release': ('fixture_tag',),
    'duplicate_mutation': ('fixture_issue',), 'workflow_revision': ('fixture_commit',),
    'workflow_failure': ('workflow_revision',), 'workflow_rerun': ('workflow_failure',),
    'workflow_cancel': ('workflow_revision',), 'negative_already_deleted': ('cleanup',),
}
OPTIONAL_INPUTS = {
    'negative_revoked_token': ('GITHUB_ACCEPTANCE_REVOKED_TOKEN',),
    'negative_private_access': ('GITHUB_ACCEPTANCE_RESTRICTED_TOKEN', 'inaccessible_repository'),
    'negative_permission': ('GITHUB_ACCEPTANCE_RESTRICTED_TOKEN',),
}
LOCAL_OR_PROTECTED = {'negative_protected_branch', 'negative_rate_limit', 'negative_malformed_cursor'}
CI_MUTATIONS = {'workflow_failure', 'workflow_rerun', 'workflow_cancel'}


def capability_group(name, classification):
    if name in LOCAL_OR_PROTECTED:
        return 'protected_or_excluded'
    if name in CI_MUTATIONS:
        return 'mutation'
    if classification in ('write', 'workflow/CI', 'cleanup-dependent'):
        return 'fixture_dependent'
    return 'read_only'


def capability_domain(name):
    if name in ('revision_lock', 'permission_preflight') or name in OPTIONAL_INPUTS:
        return 'authentication_authorization'
    if name in ('fixture_branch', 'fixture_commit', 'branch_pagination', 'commit_pagination'):
        return 'branches_commits'
    if name in ('fixture_tag', 'fixture_release', 'release_pagination', 'tag_pagination'):
        return 'releases_tags'
    if name in ('rest_pagination', 'pull_pagination', 'fixture_label', 'fixture_issue', 'fixture_comment', 'fixture_pull_request'):
        return 'issues_pull_requests'
    if name in ('workflow_revision', 'workflow_inspection', 'negative_missing_workflow'):
        return 'ci_inspection'
    if name in CI_MUTATIONS:
        return 'ci_execution'
    if name in ('cleanup', 'negative_already_deleted'):
        return 'cleanup'
    if name in ('graphql_contract', 'search_issues'):
        return 'search'
    return 'repository_reads'


class Suite:
    def __init__(self, args, api=None, sleep=time.sleep, clock=time.monotonic):
        self.args, self.sleep, self.clock = args, sleep, clock
        self.read_journal_path = args.journal.with_suffix('.reads.json')
        self.retained_fixture = json.loads(args.journal.read_text()) if args.journal.exists() else None
        retained_approval = self.retained_fixture.get('approval', {}) if self.retained_fixture else {}
        cleanup_mode = retained_approval.get('mode') if args.cleanup_only and retained_approval.get('approved') else None
        self.mode = getattr(args, 'mode', None) or cleanup_mode or ('fixture' if args.allow_fixture_writes else 'read-only')
        retained_reads = json.loads(self.read_journal_path.read_text()) if self.read_journal_path.exists() else None
        retained = self.retained_fixture or retained_reads
        self.retained = retained
        self.run_id = retained['run_id'] if retained else args.run_id or uuid.uuid4().hex[:24]
        self.marker = 'gptmobile-ci-' + self.run_id
        self.branch = 'codex-self-test/' + self.run_id[:20]
        self.tag = 'codex-self-test/' + self.run_id
        self.label = 'gptmobile-fixture-' + self.run_id
        self.file = 'fixtures/' + self.run_id + '.txt'
        self.content = 'Disposable GitHub conformance fixture\n' + self.marker + '\n'
        self.source = '/repos/' + args.repository
        self.fixture = '/repos/' + args.fixture_repository if args.fixture_repository else None
        self.context = {'repository': args.repository, 'owner': args.repository.split('/')[0],
                        'branch': args.source_branch, 'commit_sha': args.source_sha,
                        'pull_request': args.pr, 'api_version': API_VERSION, 'tool_version': SUITE_VERSION,
                        'suite_source_sha256': digest([digest(Path(__file__).read_bytes()),
                                                      digest((ROOT / 'scripts/github_conformance_core.py').read_bytes())]),
                        'authentication_identity': None}
        if retained:
            self.context['authentication_identity'] = retained['context']['authentication_identity']
        prior_report = json.loads(args.output.read_text()) if retained and args.output.exists() else None
        if prior_report and (prior_report.get('run_id') != self.run_id or prior_report.get('schema') != SUITE_VERSION):
            raise QualificationError('REPORT_CONTEXT_CHANGED', 'Existing output belongs to another suite or run', 'INCONCLUSIVE')
        if prior_report and any(prior_report.get('context', {}).get(key) != value for key, value in self.context.items() if key != 'authentication_identity'):
            raise QualificationError('REPORT_CONTEXT_CHANGED', 'Report revision or implementation differs from the current suite', 'INCONCLUSIVE')
        self.receipts = list(prior_report.get('receipts', [])) if prior_report else []
        self.results = list(prior_report.get('results', [])) if prior_report else []
        self.api = api or Transport(os.getenv('GITHUB_ACCEPTANCE_TOKEN', ''), self.context, self.receipts)
        self.journal = None
        self.read_journal = None
        self.started = retained.get('started_at', now()) if retained else now()
        self.fixture_base, self.fixture_sha = None, None
        self.fixture_ready = False
        self.resource = {}
        self.workflow_id = None
        self.invalidated = False
        self.preflight = {}
        self.approval_plan = None
        self.fixture_approved = False
        self.mutation_approved = False

    def get(self, path, fields=None):
        response = self.api.call('GET', path)
        value = accepted(response)
        return require_fields(value, fields) if fields else value

    def all(self, path, key=None):
        cursor_key = digest({'path': path, 'key': key})
        journal = self.read_journal
        checkpoint = journal.data['pagination'].get(cursor_key) if journal else None
        def save(value):
            if journal:
                journal.data['pagination'][cursor_key] = value
                journal.flush()
        # The resumable inventory needs stable resource identifiers, never issue bodies or private source.
        result = traverse(self.api, path, key, self.args.max_pages, checkpoint, save,
                          project=lambda row: {field: row[field] for field in ('id', 'node_id', 'number', 'sha', 'ref', 'name') if field in row} if isinstance(row, dict) else row)
        if not result['complete']:
            raise QualificationError(result['reason'], 'Traversal remains partial at ' + str(result['count']) + ' items', result.get('error_status', 'PARTIAL'))
        return result['items']

    def fresh_all(self, path, key=None):
        # Live mutation reconciliation cannot use an earlier completed collection.
        result = traverse(self.api, path, key, self.args.max_pages)
        if not result['complete']:
            raise QualificationError(result['reason'], 'Resource reconciliation needs the remaining pages', result.get('error_status', 'PARTIAL'))
        return result['items']

    def revision_lock(self):
        account = self.get('/user', {'id': int, 'login': str})
        identity = {'account_id': account['id'], 'login': account['login']}
        if self.retained and identity != self.context['authentication_identity']:
            self.invalidated = True
            raise QualificationError('AUTHENTICATION_IDENTITY_CHANGED', 'The current account differs from the original run; no mutation or cleanup is authorized by this journal', 'INCONCLUSIVE')
        self.context['authentication_identity'] = identity
        if hasattr(self.api, 'context'):
            self.api.context.update(self.context)
        self.read_journal = Journal(self.read_journal_path, dict(self.context), self.run_id)
        self.check_source_revision()
        if self.args.pr:
            pull = self.get(self.source + '/pulls/' + str(self.args.pr), {'head': dict})
            if pull['head'].get('sha') != self.args.source_sha or pull['head'].get('ref') != self.args.source_branch:
                raise QualificationError('PR_REVISION_MISMATCH', 'PR head differs from the selected source context', 'INCONCLUSIVE')
        return {'context': self.context}

    def check_source_revision(self):
        response = self.get(self.source + '/git/ref/heads/' + quote(self.args.source_branch, safe='/'), {'object': dict})
        if response['object'].get('sha') != self.args.source_sha:
            self.invalidated = True
            raise QualificationError('REVISION_CHANGED', 'The source branch moved; restart under a new immutable context', 'INCONCLUSIVE')

    def permission_preflight(self):
        source = self.get(self.source, {'full_name': str})
        # GitHub's full-repository contract makes permissions optional. A successful
        # source read proves that read only; missing grants do not authorize writes.
        if 'permissions' in source:
            require_fields(source, {'permissions': dict})
        source_branch = self.get(self.source + '/branches/' + quote(self.args.source_branch, safe=''), {'name': str})
        self.preflight['source'] = {'permissions': source.get('permissions', 'UNKNOWN'), 'branch_protected': source_branch.get('protected'),
                                    'organization_restrictions': 'UNKNOWN', 'workflow_write': 'UNKNOWN',
                                    'token_scopes': next((r.get('oauth_scopes') for r in reversed(self.receipts) if r.get('oauth_scopes') is not None), None)}
        rules = self.api.call('GET', self.source + '/rules/branches/' + quote(self.args.source_branch, safe=''))
        self.preflight['source']['branch_rules'] = {'http_status': rules.status,
                                                   'known': rules.status == 200 and isinstance(rules.body, list),
                                                   'rule_count': len(rules.body) if rules.status == 200 and isinstance(rules.body, list) else None}
        if not self.fixture:
            self.preflight['fixture'] = {'status': 'NOT_CONFIGURED', 'required_for_source_reads': False}
            return {'preflight': self.preflight, 'writes_enabled': False,
                    'missing_write_prerequisite': 'Dedicated fixture repository and an approved plan'}
        if self.args.repository.lower() == self.args.fixture_repository.lower():
            raise QualificationError('ISOLATED_FIXTURE_REPOSITORY_REQUIRED', 'A different dedicated private fixture repository is required', 'BLOCKED_PREREQUISITE')
        fixture = self.get(self.fixture, {'full_name': str, 'private': bool, 'default_branch': str, 'permissions': dict})
        isolated = (fixture['full_name'].lower() == self.args.fixture_repository.lower() and fixture['private']
                    and isinstance(fixture.get('topics'), list) and FIXTURE_TOPIC in fixture['topics']
                    and type(fixture.get('id')) is int and fixture['id'] > 0
                    and type(source.get('id')) is int and source['id'] > 0 and source['id'] != fixture['id']
                    and source['full_name'].lower() == self.args.repository.lower())
        self.preflight['fixture'] = {'repository': fixture['full_name'], 'isolated': isolated,
                                     'permissions': fixture['permissions'], 'workflow_write': 'UNKNOWN',
                                     'organization_restrictions': 'UNKNOWN'}
        if not isolated:
            raise QualificationError('ISOLATED_FIXTURE_REPOSITORY_REQUIRED', 'Fixture repository must be private and carry the ' + FIXTURE_TOPIC + ' topic', 'BLOCKED_PREREQUISITE')
        self.fixture_id = fixture['id']
        self.fixture_base = fixture['default_branch']
        if self.retained_fixture:
            self.fixture_base = self.retained_fixture['context']['fixture_branch']
            if self.fixture_base != fixture['default_branch']:
                self.invalidated = True
        ref = self.get(self.fixture + '/git/ref/heads/' + quote(self.fixture_base, safe='/'), {'object': dict})
        self.fixture_sha = ref['object'].get('sha')
        if not isinstance(self.fixture_sha, str) or not SHA.fullmatch(self.fixture_sha):
            raise QualificationError('API_CONTRACT_CHANGED', 'Fixture base SHA is invalid', 'FAILED')
        if self.context['authentication_identity'] is None:
            raise QualificationError('ACCOUNT_IDENTITY_REQUIRED', 'The account must be verified before creating a journal', 'BLOCKED_PREREQUISITE')
        if self.retained_fixture and self.fixture_sha != self.retained_fixture['context']['fixture_base_sha']:
            self.preflight['fixture']['current_base_sha'] = self.fixture_sha
            self.fixture_sha = self.retained_fixture['context']['fixture_base_sha']
            self.invalidated = True
        bound = dict(self.context, fixture_repository=self.args.fixture_repository, fixture_id=self.fixture_id,
                     fixture_branch=self.fixture_base, fixture_base_sha=self.fixture_sha)
        self.journal = Journal(self.args.journal, bound, self.run_id)
        self.prepare_approval()
        self.fixture_ready = fixture['permissions'].get('push') is True and self.fixture_approved
        return {'preflight': self.preflight, 'writes_enabled': self.fixture_ready,
                'missing_write_prerequisite': None if self.fixture_ready else 'Approved fixture plan and observed fixture push permission'}

    def write_ready(self):
        if not self.fixture_ready or not self.journal:
            raise QualificationError('FIXTURE_WRITE_PREREQUISITE', 'Dedicated repository, same-account journal, push permission and an approved fixture plan are required', 'BLOCKED_PREREQUISITE')
        if self.invalidated:
            raise QualificationError('REVISION_CHANGED', 'Run is invalidated; only owned cleanup is allowed', 'INCONCLUSIVE')
        self.check_source_revision()

    def require_fixture_target(self, method, path, operation, body=None, *, cleanup=False):
        """Check the approved route and live identity immediately before each write."""
        plan = self.approval_plan or {}
        authority = {key: value for key, value in plan.items()
                     if key not in {'approved', 'approval_source', 'review_command', 'plan_sha256'}}
        repository = plan.get('repository', '')
        if (not self.fixture_approved or not self.journal or plan.get('approved') is not True
                or not repository or repository.lower() == self.args.repository.lower()
                or self.fixture != '/repos/' + repository
                or self.journal.context.get('fixture_id') != plan.get('fixture_id')
                or plan.get('plan_sha256') != digest(authority)
                or plan.get('source') != self.context or self.mode != plan.get('mode')
                or not path.startswith(self.fixture + '/') or any(c in path for c in '%?#\\')
                or any(part in {'.', '..', ''} for part in path[1:].split('/'))):
            raise QualificationError('FIXTURE_TARGET_CHANGED', 'Write is outside the approved fixture', 'BLOCKED_PREREQUISITE')
        allowed = plan['cleanup_operations'] if cleanup else plan['operations']
        # Every dynamic path segment is an owned positive integer. Ownership
        # itself is established by the corresponding resource probe.
        def matches(row):
            if row['method'] != method or not cleanup and row.get('operation') != operation:
                return False
            pattern = '/'.join('[1-9][0-9]{0,18}' if re.fullmatch(r'[{][a-z_]+[}]', part)
                               else re.escape(part) for part in row['path'].split('/'))
            return re.fullmatch(pattern, path) is not None
        selected = next((row for row in allowed if matches(row)), None)
        if selected is None:
            raise QualificationError('FIXTURE_ROUTE_NOT_APPROVED', 'Operation and route differ from the approved plan', 'BLOCKED_PREREQUISITE')
        expected = selected.get('parameters')
        if operation == 'fixture_commit':
            expected = dict(expected, content=base64.b64encode(self.content.encode()).decode())
            del expected['content_sha256']
            if selected['parameters']['content_sha256'] != digest(self.content.encode()):
                raise QualificationError('FIXTURE_PAYLOAD_CHANGED', 'Commit differs from reviewed fixture bytes', 'BLOCKED_PREREQUISITE')
        elif operation in {'fixture_tag', 'fixture_release'} or operation.startswith('workflow_dispatch_'):
            owned_head = self.fixture_head()
            if not isinstance(owned_head, str) or not SHA.fullmatch(owned_head):
                raise QualificationError('OWNED_COMMIT_REQUIRED', 'The fixture commit identity is invalid', 'BLOCKED_PREREQUISITE')
            expected = json.loads(json.dumps(expected).replace('{owned_commit_sha}', owned_head))
        if digest(body) != digest(expected):
            raise QualificationError('FIXTURE_PAYLOAD_CHANGED', 'Parameters differ from the approved plan', 'BLOCKED_PREREQUISITE')
        if operation == 'fixture_comment' and path != self.fixture + '/issues/' + str(self.issue_number()) + '/comments':
            raise QualificationError('FIXTURE_TARGET_CHANGED', 'Comment requires the owned issue', 'BLOCKED_PREREQUISITE')
        if operation.startswith('workflow_dispatch_') and path != self.fixture + '/actions/workflows/' + str(self.workflow_id) + '/dispatches':
            raise QualificationError('FIXTURE_TARGET_CHANGED', 'Dispatch requires the reviewed workflow', 'BLOCKED_PREREQUISITE')
        account = self.get('/user', {'id': int, 'login': str})
        fixture = self.get(self.fixture, {'id': int, 'full_name': str, 'private': bool, 'permissions': dict})
        if (account['id'] != self.context['authentication_identity']['account_id']
                or fixture['id'] != plan['fixture_id'] or fixture['full_name'].lower() != repository.lower()
                or fixture['private'] is not True or fixture['permissions'].get('push') is not True
                or not isinstance(fixture.get('topics'), list) or FIXTURE_TOPIC not in fixture['topics']):
            raise QualificationError('FIXTURE_AUTHORITY_CHANGED', 'The accepted account and isolated writable repository must still match', 'BLOCKED_PREREQUISITE')

    def cleanup_write(self, method, path, operation, body=None):
        self.require_fixture_target(method, path, operation, body, cleanup=True)
        return self.api.call(method, path, body, operation=operation)

    def prepare_approval(self):
        """Persist the concrete proposal before honoring an explicit or retained approval."""
        operations = [
            {'operation': 'fixture_branch', 'method': 'POST', 'path': self.fixture + '/git/refs',
             'parameters': {'ref': 'refs/heads/' + self.branch, 'sha': self.fixture_sha}},
            {'operation': 'fixture_commit', 'method': 'PUT', 'path': self.fixture + '/contents/' + self.file,
             'parameters': {'branch': self.branch, 'message': self.marker, 'content_sha256': digest(self.content.encode())}},
            {'operation': 'fixture_label', 'method': 'POST', 'path': self.fixture + '/labels',
             'parameters': {'name': self.label, 'description': self.marker, 'color': '808080'}},
            {'operation': 'fixture_issue', 'method': 'POST', 'path': self.fixture + '/issues',
             'parameters': {'title': self.marker, 'body': self.marker, 'labels': [self.label]}},
            {'operation': 'fixture_comment', 'method': 'POST', 'path': self.fixture + '/issues/{owned_issue_number}/comments',
             'parameters': {'body': self.marker}},
            {'operation': 'fixture_pull_request', 'method': 'POST', 'path': self.fixture + '/pulls',
             'parameters': {'head': self.branch, 'base': self.fixture_base, 'draft': True, 'title': self.marker, 'body': self.marker}},
            {'operation': 'fixture_tag', 'method': 'POST', 'path': self.fixture + '/git/refs',
             'parameters': {'ref': 'refs/tags/' + self.tag, 'sha': '{owned_commit_sha}'}},
            {'operation': 'fixture_release', 'method': 'POST', 'path': self.fixture + '/releases',
             'parameters': {'tag_name': self.tag, 'target_commitish': '{owned_commit_sha}', 'draft': True,
                            'prerelease': True, 'name': self.marker, 'body': self.marker}},
        ]
        if self.mode == 'mutation':
            operations += [
                {'operation': 'workflow_dispatch_' + mode, 'method': 'POST',
                 'path': self.fixture + '/actions/workflows/{reviewed_workflow_id}/dispatches',
                 'parameters': {'ref': self.branch, 'return_run_details': True,
                                'inputs': {'fixture_id': self.ci_marker(mode), 'expected_sha': '{owned_commit_sha}',
                                           'confirmation': 'disposable-test-only', 'mode': mode}}}
                for mode in ('fail-first-attempt', 'cancellation-window')
            ]
            operations += [
                {'operation': 'workflow_rerun', 'method': 'POST', 'path': self.fixture + '/actions/runs/{owned_failed_run_id}/rerun-failed-jobs'},
                {'operation': 'workflow_cancel', 'method': 'POST', 'path': self.fixture + '/actions/runs/{owned_cancel_run_id}/cancel'},
            ]
        plan = {'schema': 'github-fixture-approval.v1', 'run_id': self.run_id, 'mode': self.mode,
                'source': dict(self.context), 'repository': self.args.fixture_repository, 'fixture_id': self.fixture_id,
                'branch': self.branch, 'disposable': True, 'base_branch': self.fixture_base,
                'base_sha': self.fixture_sha, 'files': [self.file], 'operations': operations,
                'reviewed_workflow': {'path': WORKFLOW, 'sha256': digest((ROOT / WORKFLOW).read_bytes())},
                'identifier_binding': 'Dependent IDs must be read back from this run and match the owned marker, branch, content and SHA',
                'protected_branches_involved': False,
                'cleanup': ['Cancel and delete owned workflow runs if created', 'Delete owned draft release and tag',
                            'Close owned PR and issue, retaining audit records', 'Delete owned comment and label',
                            'Delete owned disposable branch only after dependent cleanup'],
                'cleanup_operations': [
                    {'method': 'POST', 'path': self.fixture + '/actions/runs/{owned_run_id}/cancel', 'when': 'Owned run still active'},
                    {'method': 'DELETE', 'path': self.fixture + '/actions/runs/{owned_run_id}'},
                    {'method': 'DELETE', 'path': self.fixture + '/releases/{owned_release_id}'},
                    {'method': 'DELETE', 'path': self.fixture + '/git/refs/tags/' + self.tag},
                    {'method': 'PATCH', 'path': self.fixture + '/pulls/{owned_pull_number}', 'parameters': {'state': 'closed'}},
                    {'method': 'DELETE', 'path': self.fixture + '/issues/comments/{owned_comment_id}'},
                    {'method': 'PATCH', 'path': self.fixture + '/issues/{owned_issue_number}', 'parameters': {'state': 'closed'}},
                    {'method': 'DELETE', 'path': self.fixture + '/labels/' + self.label, 'includes_absence_contract_test': True},
                    {'method': 'DELETE', 'path': self.fixture + '/git/refs/heads/' + self.branch,
                     'when': 'All dependent cleanup verified and owned branch head unchanged'},
                ],
                'expected_side_effects': ['One synthetic commit on the disposable branch', 'Repository activity and notifications for fixture resources',
                                          'Closed issue and PR audit records remain'] +
                                         (['Two workflow dispatches, one failed-job rerun and one cancellation; Actions usage may be billed'] if self.mode == 'mutation' else [])}
        plan_digest = digest(plan)
        plans = self.journal.data.setdefault('approval_plans', {})
        legacy = self.journal.data.get('approval')
        if legacy and legacy.get('approved'):
            plans.setdefault(legacy['plan_sha256'], legacy)
        prior = plans.get(plan_digest)
        if prior and any(prior.get(key) != value for key, value in plan.items()):
            raise QualificationError('APPROVAL_PLAN_CHANGED', 'A retained approval does not match its immutable plan', 'INCONCLUSIVE')
        requested = getattr(self.args, 'approve_plan', None)
        approved = bool(prior and prior.get('plan_sha256') == plan_digest and prior.get('approved'))
        explicit_fixture = self.mode == 'fixture' and self.args.allow_fixture_writes and not getattr(self.args, 'plan_only', False)
        explicit_plan = requested == plan_digest and not getattr(self.args, 'plan_only', False)
        approved = approved or explicit_fixture or explicit_plan
        self.approval_plan = dict(plan, plan_sha256=plan_digest, approved=approved,
                                  approval_source='EXACT_PLAN_DIGEST' if explicit_plan else 'EXPLICIT_FIXTURE_FLAG' if explicit_fixture else 'RETAINED_APPROVAL' if approved else None,
                                  review_command='--mode ' + self.mode + ' --approve-plan ' + plan_digest)
        # Approved plans retain their original content and cleanup consent. A new
        # mode can propose a distinct plan, but cannot overwrite or inherit one.
        if approved:
            plans.setdefault(plan_digest, self.approval_plan)
            self.journal.data['approval'] = plans[plan_digest]
            self.journal.data.pop('pending_approval', None)
        else:
            self.journal.data['pending_approval'] = self.approval_plan
        self.journal.flush()
        self.fixture_approved = approved and self.mode in ('fixture', 'mutation') and not getattr(self.args, 'plan_only', False)
        self.mutation_approved = self.fixture_approved and self.mode == 'mutation'

    def readiness(self, name):
        definition = next(row for row in MATRIX if row[0] == name)
        group = capability_group(name, definition[1])
        dependencies = DEPENDENCIES.get(name, () if name in ('revision_lock', 'cleanup') else ('revision_lock',))
        required = {result['operation'] for result in self.results if result['status'] == 'PASSED'}
        if self.context['authentication_identity'] and self.read_journal and not self.invalidated:
            required.add('revision_lock')
        if self.preflight.get('source'):
            required.add('permission_preflight')
        required.update(self.resource)
        missing = [dependency for dependency in dependencies if dependency not in required]
        result = {'operation': name, 'group': group, 'domain': capability_domain(name),
                  'dependencies': list(dependencies), 'missing_dependencies': missing,
                  'required_input': definition[2], 'required_fixture': self.args.fixture_repository if group in ('fixture_dependent', 'mutation') else None,
                  'required_permission': 'Current fixture push and operation-specific API permission' if group in ('fixture_dependent', 'mutation') else 'Current repository read permission',
                  'approval_required': group in ('fixture_dependent', 'mutation'),
                  'cleanup_requirement': 'Journal-owned reverse dependency cleanup' if group in ('fixture_dependent', 'mutation') else None,
                  'selected': True, 'readiness': 'READY_NOW', 'cause': None, 'reason': None}
        if name in LOCAL_OR_PROTECTED or self.mode == 'protected-resource':
            result.update(selected=False, readiness='UNSAFE_OR_EXCLUDED', cause='PROTECTED_OR_LOCAL_ONLY',
                          reason='Protected writes and deliberate rate exhaustion are excluded; malformed cursors use the local contract suite')
        elif self.args.cleanup_only and name == 'negative_already_deleted':
            result.update(selected=False, readiness='EXCLUDED_BY_MODE', cause='CLEANUP_ONLY',
                          reason='Cleanup-only recovery does not initiate a new negative mutation test')
        elif group in ('fixture_dependent', 'mutation') and self.mode == 'read-only' or group == 'mutation' and self.mode != 'mutation':
            result.update(selected=False, readiness='EXCLUDED_BY_MODE', cause='MODE_EXCLUDED',
                          reason='This capability is outside the explicitly selected test mode')
        elif name in OPTIONAL_INPUTS and any(not (getattr(self.args, key, None) if key == 'inaccessible_repository' else os.getenv(key)) for key in OPTIONAL_INPUTS[name]):
            result.update(selected=False, readiness='NOT_APPLICABLE', cause='OPTIONAL_FIXTURE_UNAVAILABLE',
                          reason='The optional negative-test credential or inaccessible repository was not supplied')
        elif getattr(self.args, 'plan_only', False) and group in ('fixture_dependent', 'mutation'):
            result.update(readiness='REQUIRES_APPROVAL', cause='PLAN_REVIEW_REQUIRED', reason='Review the durable exact fixture plan before execution')
        elif group in ('fixture_dependent', 'mutation') and not self.fixture:
            result.update(readiness='REQUIRES_DISPOSABLE_FIXTURE', cause='ISOLATED_FIXTURE_REPOSITORY_REQUIRED',
                          reason='Select an owned dedicated private fixture repository')
        elif group in ('fixture_dependent', 'mutation') and not self.fixture_ready:
            result.update(readiness='REQUIRES_APPROVAL', cause='FIXTURE_WRITE_PREREQUISITE',
                          reason='An exact accepted plan and current fixture permission are required')
        elif group == 'mutation' and not self.mutation_approved:
            result.update(readiness='REQUIRES_APPROVAL', cause='MUTATION_PLAN_APPROVAL_REQUIRED',
                          reason='Approve the current plan digest to authorize the listed CI mutations')
        elif missing:
            result.update(readiness='REQUIRES_READ_ONLY_IDENTIFIER' if group == 'read_only' else 'REQUIRES_DISPOSABLE_FIXTURE',
                          cause='DEPENDENCY_REQUIRED', reason='Complete prerequisites first: ' + ', '.join(missing))
        return result

    def ref_probe(self, ref, expected):
        response = self.api.call('GET', self.fixture + '/git/ref/' + ref)
        if response.status == 404:
            return 'ABSENT', None
        if response.status != 200:
            return 'UNKNOWN', None
        value = require_fields(response.body, {'object': dict})
        if value['object'].get('sha') != expected:
            return 'UNKNOWN', None
        return 'FOUND', {'ref': ref, 'sha': expected}

    def mutate(self, name, body, method, path, reconcile, kind, obligation, settle=None):
        self.write_ready()
        # Persist a locator after verified absence and BEFORE dispatch. A preexisting
        # collision must never become our cleanup obligation.
        value = self.journal.mutate(name, body, lambda: self.api.call(method, path, body, operation=name), reconcile,
                                    cleanup=(kind, obligation), settle=settle,
                                    before_intent=lambda: self.require_fixture_target(method, path, name, body))
        self.resource[name] = value
        return value

    def fixture_branch(self):
        body = {'ref': 'refs/heads/' + self.branch, 'sha': self.fixture_sha}
        def reconcile():
            state, value = self.ref_probe('heads/' + self.branch, self.fixture_sha)
            if state == 'UNKNOWN' and self.commit_probe()[0] == 'FOUND':
                return 'FOUND', {'ref': 'heads/' + self.branch, 'sha': self.fixture_sha}
            return state, value
        return self.mutate('fixture_branch', body, 'POST', self.fixture + '/git/refs',
                           reconcile,
                           'branch', {'branch': self.branch, 'origin_sha': self.fixture_sha})

    def commit_probe(self):
        response = self.api.call('GET', self.fixture + '/contents/' + self.file + '?ref=' + quote(self.branch, safe=''))
        if response.status == 404:
            return 'ABSENT', None
        if response.status != 200 or not isinstance(response.body, dict):
            return 'UNKNOWN', None
        try:
            content = base64.b64decode(response.body.get('content', ''), validate=False).decode()
        except (ValueError, UnicodeError):
            return 'UNKNOWN', None
        if content != self.content:
            return 'UNKNOWN', None
        ref = self.get(self.fixture + '/git/ref/heads/' + self.branch, {'object': dict})
        head = ref['object'].get('sha')
        commit = self.get(self.fixture + '/git/commits/' + str(head), {'message': str, 'parents': list})
        if commit['message'].strip() != self.marker or [p.get('sha') for p in commit['parents']] != [self.fixture_sha]:
            return 'UNKNOWN', None
        return 'FOUND', {'sha': head, 'parent': self.fixture_sha, 'path': self.file, 'blob_sha': response.body.get('sha')}

    def fixture_commit(self):
        if self.ref_probe('heads/' + self.branch, self.fixture_sha)[0] != 'FOUND' and self.commit_probe()[0] != 'FOUND':
            raise QualificationError('FIXTURE_BRANCH_REQUIRED', 'Owned branch at its exact original or reconciled head is required', 'BLOCKED_PREREQUISITE')
        body = {'message': self.marker, 'content': base64.b64encode(self.content.encode()).decode(), 'branch': self.branch}
        return self.mutate('fixture_commit', body, 'PUT', self.fixture + '/contents/' + self.file,
                           self.commit_probe, 'branch', {'branch': self.branch, 'origin_sha': self.fixture_sha})

    def label_probe(self):
        response = self.api.call('GET', self.fixture + '/labels/' + quote(self.label, safe=''))
        if response.status == 404:
            return 'ABSENT', None
        if response.status != 200 or response.body.get('description') != self.marker:
            return 'UNKNOWN', None
        return 'FOUND', {'name': self.label, 'id': response.body.get('id')}

    def fixture_label(self):
        body = {'name': self.label, 'color': '808080', 'description': self.marker}
        return self.mutate('fixture_label', body, 'POST', self.fixture + '/labels', self.label_probe, 'label', {'name': self.label})

    def marker_probe(self, collection, predicate, operation=None):
        recorded = next((item.get('resource') for item in self.journal.data['mutations'].values()
                         if item['operation'] == operation and item['state'] == 'APPLIED'), None) if self.journal else None
        endpoints = {'fixture_issue': ('issues', 'number'), 'fixture_comment': ('issues/comments', 'id'),
                     'fixture_pull_request': ('pulls', 'number'), 'fixture_release': ('releases', 'id')}
        if recorded and operation in endpoints:
            family, key = endpoints[operation]
            response = self.api.call('GET', self.fixture + '/' + family + '/' + str(recorded[key]))
            if response.status == 404:
                return 'ABSENT', None
            if response.status != 200 or not isinstance(response.body, dict) or not predicate(response.body):
                return 'UNKNOWN', None
            rows = [response.body]
        else:
            rows = self.fresh_all(self.fixture + collection)
        matching = [row for row in rows if isinstance(row, dict) and predicate(row)]
        if len(matching) == 1:
            row = matching[0]
            resource = {key: row[key] for key in ('id', 'number', 'state', 'tag_name') if key in row}
            if isinstance(row.get('head'), dict):
                resource['head'] = {key: row['head'][key] for key in ('sha', 'ref') if key in row['head']}
            return 'FOUND', resource
        return ('ABSENT', None) if not matching else ('UNKNOWN', None)

    def issue_probe(self):
        return self.marker_probe('/issues?state=all&per_page=100',
                                 lambda row: not row.get('pull_request') and row.get('body') == self.marker and row.get('title') == self.marker,
                                 'fixture_issue')

    def fixture_issue(self):
        if self.label_probe()[0] != 'FOUND':
            raise QualificationError('OWNED_LABEL_REQUIRED', 'Owned label must be verified', 'BLOCKED_PREREQUISITE')
        body = {'title': self.marker, 'body': self.marker, 'labels': [self.label]}
        return self.mutate('fixture_issue', body, 'POST', self.fixture + '/issues', self.issue_probe, 'issue', {'marker': self.marker})

    def issue_number(self):
        state, issue = self.issue_probe()
        if state != 'FOUND' or type(issue.get('number')) is not int:
            raise QualificationError('OWNED_ISSUE_REQUIRED', 'Run-owned issue is required', 'BLOCKED_PREREQUISITE')
        return issue['number']

    def comment_probe(self):
        recorded = self.journal and any(item['operation'] == 'fixture_comment' and item['state'] == 'APPLIED' for item in self.journal.data['mutations'].values())
        collection = '/issues/comments?per_page=100' if recorded else '/issues/' + str(self.issue_number()) + '/comments?per_page=100'
        return self.marker_probe(collection, lambda row: row.get('body') == self.marker, 'fixture_comment')

    def fixture_comment(self):
        number = self.issue_number()
        return self.mutate('fixture_comment', {'body': self.marker}, 'POST', self.fixture + '/issues/' + str(number) + '/comments',
                           self.comment_probe, 'comment', {'marker': self.marker})

    def pull_probe(self):
        return self.marker_probe('/pulls?state=all&per_page=100&head=' + quote(self.args.fixture_repository.split('/')[0] + ':' + self.branch, safe=''),
                                 lambda row: row.get('body') == self.marker and row.get('head', {}).get('ref') == self.branch and row.get('head', {}).get('sha') == self.fixture_head() and row.get('base', {}).get('ref') == self.fixture_base,
                                 'fixture_pull_request')

    def fixture_pull_request(self):
        if self.commit_probe()[0] != 'FOUND':
            raise QualificationError('OWNED_COMMIT_REQUIRED', 'A verified synthetic fixture commit is required', 'BLOCKED_PREREQUISITE')
        body = {'title': self.marker, 'body': self.marker, 'head': self.branch, 'base': self.fixture_base, 'draft': True}
        return self.mutate('fixture_pull_request', body, 'POST', self.fixture + '/pulls', self.pull_probe, 'pull', {'marker': self.marker})

    def fixture_head(self):
        state, commit = self.commit_probe()
        if state != 'FOUND':
            raise QualificationError('OWNED_COMMIT_REQUIRED', 'The owned synthetic head could not be verified', 'BLOCKED_PREREQUISITE')
        return commit['sha']

    def fixture_tag(self):
        head = self.fixture_head()
        return self.mutate('fixture_tag', {'ref': 'refs/tags/' + self.tag, 'sha': head}, 'POST', self.fixture + '/git/refs',
                           lambda: self.ref_probe('tags/' + self.tag, head), 'tag', {'tag': self.tag, 'sha': head})

    def release_probe(self):
        return self.marker_probe('/releases?per_page=100', lambda row: row.get('body') == self.marker and row.get('tag_name') == self.tag and row.get('draft') is True,
                                 'fixture_release')

    def fixture_release(self):
        head = self.fixture_head()
        if self.ref_probe('tags/' + self.tag, head)[0] != 'FOUND':
            raise QualificationError('OWNED_TAG_REQUIRED', 'Owned tag is required', 'BLOCKED_PREREQUISITE')
        body = {'tag_name': self.tag, 'target_commitish': head, 'name': self.marker, 'body': self.marker, 'draft': True, 'prerelease': True}
        return self.mutate('fixture_release', body, 'POST', self.fixture + '/releases', self.release_probe, 'release', {'marker': self.marker})

    def duplicate_mutation(self):
        original = self.issue_probe()
        if original[0] != 'FOUND':
            raise QualificationError('OWNED_ISSUE_REQUIRED', 'Create an owned issue before duplicate testing', 'BLOCKED_PREREQUISITE')
        before = sum(r.get('method') == 'POST' for r in self.receipts)
        repeated = self.fixture_issue()
        after = sum(r.get('method') == 'POST' for r in self.receipts)
        if repeated['id'] != original[1]['id'] or after != before:
            raise QualificationError('DUPLICATE_MUTATION', 'Repeated intent dispatched another write or changed its resource', 'FAILED')
        return {'resource_id': repeated['id'], 'additional_dispatches': after - before}

    def workflow_revision(self):
        head = self.fixture_head()
        content = self.get(self.fixture + '/contents/' + WORKFLOW + '?ref=' + head, {'content': str, 'sha': str, 'encoding': str})
        raw = base64.b64decode(content['content'])
        expected = (ROOT / WORKFLOW).read_bytes()
        if content['encoding'] != 'base64' or raw != expected:
            raise QualificationError('WORKFLOW_CONTRACT_MISMATCH', 'Fixture workflow must match the reviewed checked-out template byte for byte', 'BLOCKED_PREREQUISITE')
        metadata = self.get(self.fixture + '/actions/workflows/integration-test.yml', {'id': int, 'path': str, 'state': str})
        if metadata['path'] != WORKFLOW or metadata['state'] != 'active':
            raise QualificationError('WORKFLOW_UNAVAILABLE', 'Fixture workflow is missing or inactive', 'BLOCKED_PREREQUISITE')
        self.workflow_id = metadata['id']
        return {'workflow_id': self.workflow_id, 'workflow_path': WORKFLOW, 'commit_sha': head,
                'workflow_blob_sha': content['sha'], 'workflow_sha256': digest(raw)}

    def run_probe(self, mode):
        if self.workflow_id is None:
            raise QualificationError('WORKFLOW_REVISION_REQUIRED', 'Verify the exact workflow before dispatch or reconciliation', 'BLOCKED_PREREQUISITE')
        rows = self.fresh_all(self.fixture + '/actions/workflows/' + str(self.workflow_id) + '/runs?event=workflow_dispatch&branch=' + quote(self.branch, safe='') + '&per_page=100', 'workflow_runs')
        marker = self.ci_marker(mode)
        head = self.fixture_head()
        matches = [run for run in rows if run.get('display_title') == 'Disposable API fixture ' + marker + ' attempt ' + str(run.get('run_attempt'))
                   and run.get('event') == 'workflow_dispatch' and run.get('head_sha') == head
                   and run.get('head_branch') == self.branch and run.get('workflow_id') == self.workflow_id]
        if len(matches) == 1:
            run = matches[0]
            return 'FOUND', {key: run[key] for key in ('id', 'head_sha', 'head_branch', 'workflow_id', 'run_attempt', 'status', 'conclusion')}
        return ('ABSENT', None) if not matches else ('UNKNOWN', None)

    def ci_marker(self, mode):
        return 'gptmobile-ci-' + digest(self.run_id + ':' + mode)[:24]

    def settle(self, probe):
        deadline = self.clock() + min(self.args.poll_seconds, 30)
        while True:
            result = probe()
            if result[0] != 'ABSENT' or self.clock() >= deadline:
                return result
            self.sleep(min(self.args.poll_interval, max(0, deadline - self.clock())))

    def dispatch(self, mode):
        if not self.mutation_approved:
            raise QualificationError('MUTATION_PLAN_APPROVAL_REQUIRED', 'CI execution requires approval of the exact mutation plan', 'BLOCKED_PREREQUISITE')
        self.write_ready()
        self.workflow_revision()
        body = {'ref': self.branch, 'return_run_details': True,
                'inputs': {'fixture_id': self.ci_marker(mode), 'expected_sha': self.fixture_head(),
                           'confirmation': 'disposable-test-only', 'mode': mode}}
        # GitHub may accept a dispatch before it is visible in run listings.
        return self.mutate('workflow_dispatch_' + mode, body, 'POST', self.fixture + '/actions/workflows/' + str(self.workflow_id) + '/dispatches',
                           lambda: self.run_probe(mode), 'run', {'mode': mode, 'workflow_id': self.workflow_id, 'head_sha': self.fixture_head()},
                           settle=lambda: self.settle(lambda: self.run_probe(mode)))

    def poll(self, run_id, expected_attempt=None):
        deadline = self.clock() + self.args.poll_seconds
        while True:
            run = self.get(self.fixture + '/actions/runs/' + str(run_id), {'id': int, 'head_sha': str, 'status': str, 'run_attempt': int})
            if run['id'] != run_id or run['head_sha'] != self.fixture_head() or run.get('head_branch') != self.branch or run.get('workflow_id') != self.workflow_id:
                raise QualificationError('WORKFLOW_REVISION_MISMATCH', 'Observed workflow run does not match the owned revision', 'FAILED')
            if expected_attempt is not None and run['run_attempt'] > expected_attempt:
                raise QualificationError('WORKFLOW_ATTEMPT_CHANGED', 'Another actor advanced the workflow attempt', 'INCONCLUSIVE')
            if run['status'] == 'completed' and (expected_attempt is None or run['run_attempt'] == expected_attempt):
                jobs = self.fresh_all(self.fixture + '/actions/runs/' + str(run_id) + '/attempts/' + str(run['run_attempt']) + '/jobs?per_page=100', 'jobs')
                if not jobs or any(job.get('status') != 'completed' or job.get('run_id') != run_id or job.get('head_sha') != run['head_sha'] or not job.get('conclusion') for job in jobs):
                    raise QualificationError('WORKFLOW_JOBS_INCOMPLETE', 'Every job needs a terminal conclusion at the owned SHA', 'PARTIAL')
                return {'run': run, 'jobs': jobs}
            if self.clock() >= deadline:
                raise QualificationError('WORKFLOW_POLL_LIMIT', 'Run did not reach the required terminal attempt within the polling budget', 'PARTIAL')
            self.sleep(min(self.args.poll_interval, max(0, deadline - self.clock())))

    def failure_log(self, job_id):
        response = self.api.call('GET', self.fixture + '/actions/jobs/' + str(job_id) + '/logs', raw=True, operation='failure_logs')
        if response.status == 200:
            raw = response.body
        elif response.status == 302:
            url = response.headers.get('location', '')
            target = urlsplit(url)
            if target.scheme != 'https' or target.username or target.password or not target.hostname or not target.hostname.endswith(('.blob.core.windows.net', '.actions.githubusercontent.com', '.s3.amazonaws.com')):
                raise QualificationError('UNTRUSTED_LOG_REDIRECT', 'Log redirect has an unrecognized storage origin', 'FAILED')
            # Signed storage URL is transient, never persisted, and receives no GitHub credential.
            with requests.get(url, timeout=30, allow_redirects=False, stream=True) as download:
                if download.status_code != 200:
                    raise QualificationError('LOG_DOWNLOAD_FAILED', 'Failure log download did not succeed', 'PARTIAL')
                data = bytearray()
                for block in download.iter_content(8192):
                    if len(data) + len(block) > 8 * 1024 * 1024:
                        raise QualificationError('LOG_BYTE_LIMIT', 'Failure log exceeds its budget', 'PARTIAL')
                    data.extend(block)
                raw = bytes(data)
        else:
            accepted(response)
            raise AssertionError('Unexpected log response')
        if not raw:
            raise QualificationError('FAILURE_LOG_EMPTY', 'Failure log was empty', 'PARTIAL')
        return {'job_id': job_id, 'bytes': len(raw), 'sha256': digest(raw), 'receipt_id': response.receipt_id}

    def workflow_failure(self):
        run = self.dispatch('fail-first-attempt')
        result = self.poll(run['id'], 1)
        failures = [job for job in result['jobs'] if job['conclusion'] == 'failure']
        if result['run']['conclusion'] != 'failure' or not failures:
            raise QualificationError('EXPECTED_FAILURE_MISSING', 'Controlled first attempt did not fail as intended', 'FAILED')
        logs = [self.failure_log(job['id']) for job in failures]
        return {'run_id': run['id'], 'attempt': 1, 'head_sha': result['run']['head_sha'],
                'jobs': [{key: job.get(key) for key in ('id', 'name', 'conclusion')} for job in result['jobs']], 'failure_logs': logs}

    def workflow_rerun(self):
        if not self.mutation_approved:
            raise QualificationError('MUTATION_PLAN_APPROVAL_REQUIRED', 'CI rerun requires approval of the exact mutation plan', 'BLOCKED_PREREQUISITE')
        state, owned = self.run_probe('fail-first-attempt')
        if state != 'FOUND':
            raise QualificationError('OWNED_FAILED_RUN_REQUIRED', 'An owned failed workflow is required', 'BLOCKED_PREREQUISITE')
        path = self.fixture + '/actions/runs/' + str(owned['id'])
        def reconcile():
            run = self.get(path, {'run_attempt': int, 'head_sha': str, 'status': str})
            if run.get('id') != owned['id'] or run['head_sha'] != self.fixture_head() or run.get('head_branch') != self.branch or run.get('workflow_id') != self.workflow_id or run.get('event') != 'workflow_dispatch':
                return 'UNKNOWN', None
            if run['run_attempt'] == 2:
                return 'FOUND', {'id': owned['id'], 'attempt': 2}
            if run['run_attempt'] == 1 and run['status'] == 'completed' and run.get('conclusion') == 'failure':
                return 'ABSENT', None
            return 'UNKNOWN', None
        self.write_ready()
        self.journal.mutate('workflow_rerun', {'run_id': owned['id'], 'from_attempt': 1},
                            lambda: self.api.call('POST', path + '/rerun-failed-jobs', operation='workflow_rerun'), reconcile,
                            settle=lambda: self.settle(reconcile),
                            before_intent=lambda: self.require_fixture_target('POST', path + '/rerun-failed-jobs', 'workflow_rerun'))
        result = self.poll(owned['id'], 2)
        if result['run']['conclusion'] != 'success' or any(job['conclusion'] != 'success' for job in result['jobs']):
            raise QualificationError('RERUN_FAILED', 'Rerun and every job must finish successfully', 'FAILED')
        return {'run_id': owned['id'], 'attempt': 2, 'head_sha': result['run']['head_sha'], 'job_count': len(result['jobs'])}

    def workflow_cancel(self):
        run = self.dispatch('cancellation-window')
        self.cancel_run(run['id'])
        result = self.poll(run['id'], run['run_attempt'])
        if result['run']['conclusion'] != 'cancelled':
            raise QualificationError('CANCELLATION_WINDOW_MISSED', 'Run completed before cancellation was established', 'INCONCLUSIVE')
        return {'run_id': run['id'], 'head_sha': result['run']['head_sha'], 'conclusion': 'cancelled'}

    def cancel_run(self, run_id):
        if not self.fixture_approved or not self.journal or not any(row['kind'] == 'run' for row in self.journal.data['resources']):
            raise QualificationError('OWNED_RUN_APPROVAL_REQUIRED', 'Cancellation requires an approved plan and a journal-owned workflow run', 'BLOCKED_PREREQUISITE')
        owned = [row['resource'] for row in self.journal.data['resources'] if row['kind'] == 'run']
        if not any(resource.get('workflow_id') == self.workflow_id and
                   (self.run_probe(resource['mode'])[1] or {}).get('id') == run_id
                   for resource in owned):
            raise QualificationError('OWNED_RUN_APPROVAL_REQUIRED', 'Cancellation requires this exact owned run', 'BLOCKED_PREREQUISITE')
        path = self.fixture + '/actions/runs/' + str(run_id)
        def reconcile():
            run = self.get(path, {'status': str, 'head_sha': str})
            if run.get('id') != run_id or run['head_sha'] != self.fixture_head() or run.get('head_branch') != self.branch or run.get('workflow_id') != self.workflow_id or run.get('event') != 'workflow_dispatch':
                return 'UNKNOWN', None
            return ('FOUND', {'run_id': run_id}) if run['status'] == 'completed' else ('ABSENT', None)
        if reconcile()[0] == 'FOUND':
            return
        self.journal.mutate('workflow_cancel_' + str(run_id), {'run_id': run_id},
                            lambda: self.api.call('POST', path + '/cancel', operation='workflow_cancel'), reconcile,
                            settle=lambda: self.settle(reconcile),
                            before_intent=lambda: self.require_fixture_target('POST', path + '/cancel', 'workflow_cancel', cleanup=True))

    def graphql_contract(self):
        owner, repo = self.args.repository.split('/')
        query = 'query($owner:String!,$name:String!){viewer{login} repository(owner:$owner,name:$name){nameWithOwner defaultBranchRef{name}} rateLimit{remaining resetAt}}'
        response = self.api.call('POST', '/graphql', {'query': query, 'variables': {'owner': owner, 'name': repo}}, operation='graphql_read')
        value = accepted(response)
        require_fields(value, {})
        if 'errors' in value:
            errors = value['errors']
            if not isinstance(errors, list) or any(not isinstance(error, dict) or error.get('extensions') is not None and not isinstance(error['extensions'], dict) for error in errors):
                raise QualificationError('API_CONTRACT_CHANGED', 'GraphQL errors must be an array', 'FAILED')
            if errors:
                denied = any(error.get('type') in ('FORBIDDEN', 'UNAUTHORIZED') or (error.get('extensions') or {}).get('code') in ('FORBIDDEN', 'UNAUTHENTICATED') for error in errors)
                raise QualificationError('GRAPHQL_AUTHORIZATION_DENIED' if denied else 'GRAPHQL_ERRORS', 'GraphQL returned partial data or errors', 'NOT_AUTHORIZED' if denied else 'PARTIAL')
        require_fields(value, {'data': dict})
        data = value['data']
        require_fields(data.get('repository'), {'nameWithOwner': str})
        require_fields(data.get('viewer'), {'login': str})
        if data['repository']['nameWithOwner'].lower() != self.args.repository.lower() or data['viewer']['login'] != self.context['authentication_identity']['login']:
            raise QualificationError('GRAPHQL_IDENTITY_MISMATCH', 'GraphQL identity differs from the frozen REST context', 'FAILED')
        return {'repository': data['repository']['nameWithOwner'], 'rate_limit': data.get('rateLimit'), 'receipt_id': response.receipt_id}

    def rest_pagination(self):
        rows = self.all(self.source + '/issues?state=all&per_page=100')
        return {'count': len(rows), 'complete': True, 'empty': not rows}

    def source_inventory(self, operation):
        endpoints = {
            'branch_pagination': ('/branches?per_page=100', None),
            'commit_pagination': ('/commits?sha=' + self.args.source_sha + '&per_page=100', None),
            'release_pagination': ('/releases?per_page=100', None),
            'tag_pagination': ('/tags?per_page=100', None),
            'pull_pagination': ('/pulls?state=all&per_page=100', None),
            'workflow_inspection': ('/actions/workflows?per_page=100', 'workflows'),
        }
        if operation == 'search_issues':
            rows = self.all('/search/issues?q=' + quote('repo:' + self.args.repository + ' is:issue', safe='') + '&per_page=100', 'items')
        else:
            suffix, key = endpoints[operation]
            rows = self.all(self.source + suffix, key)
        return {'count': len(rows), 'complete': True, 'empty': not rows,
                'execution_scope': 'INVENTORY_ONLY', 'workflow_execution_verified': False}

    def expect_http(self, path, statuses, api=None):
        response = (api or self.api).call('GET', path, operation='negative_contract')
        if response.status not in statuses:
            raise QualificationError('NEGATIVE_CONTRACT_FAILED', 'Expected ' + str(statuses) + ', received ' + str(response.status), 'FAILED')
        return {'response_status': response.status, 'receipt_id': response.receipt_id}

    def other_credential(self, variable):
        credential = os.getenv(variable)
        if not credential:
            raise QualificationError(variable + '_REQUIRED', variable + ' is absent', 'BLOCKED_PREREQUISITE')
        return Transport(credential, dict(self.context, authentication_identity={'role': variable}), self.receipts)

    def negative_private_access(self):
        if not self.args.inaccessible_repository:
            raise QualificationError('PRIVATE_DENIAL_FIXTURE_REQUIRED', 'An explicitly supplied inaccessible private repository is required', 'BLOCKED_PREREQUISITE')
        return self.expect_http('/repos/' + self.args.inaccessible_repository, (403, 404), self.other_credential('GITHUB_ACCEPTANCE_RESTRICTED_TOKEN'))

    def cleanup_resource(self, kind, resource):
        def missing():
            if not self.journal.absence_final(kind, resource):
                raise QualificationError('MUTATION_VISIBILITY_UNKNOWN', 'Uncertain creation may appear later; retain the original cleanup obligation', 'CLEANUP_FAILED')
            return 'CLEANED'
        if kind == 'branch':
            if any(row['kind'] != 'branch' and row['cleanup_status'] not in ('CLEANED', 'CLOSED_RETAINED') for row in self.journal.data['resources']):
                raise QualificationError('FIXTURE_DEPENDENCY_REMAINS', 'Dependent fixture cleanup must finish before branch deletion', 'CLEANUP_FAILED')
            path = self.fixture + '/git/refs/heads/' + self.branch
            response = self.api.call('GET', self.fixture + '/git/ref/heads/' + self.branch)
            if response.status == 404:
                return missing()
            ref = accepted(response)
            head = ref.get('object', {}).get('sha')
            state, commit = self.commit_probe() if head != self.fixture_sha else ('ABSENT', None)
            owned = head == self.fixture_sha or state == 'FOUND' and commit['sha'] == head
            if not owned:
                raise QualificationError('FIXTURE_HEAD_CHANGED', 'Owned branch changed; deletion is blocked', 'CLEANUP_FAILED')
            pulls = self.fresh_all(self.fixture + '/pulls?state=open&per_page=100&head=' + quote(self.args.fixture_repository.split('/')[0] + ':' + self.branch, safe=''))
            if pulls:
                raise QualificationError('FIXTURE_DEPENDENCY_REMAINS', 'An open PR still depends on this branch', 'CLEANUP_FAILED')
            get_path = self.fixture + '/git/ref/heads/' + self.branch
        elif kind == 'tag':
            if any(row['kind'] == 'release' and row['cleanup_status'] not in ('CLEANED', 'CLOSED_RETAINED') for row in self.journal.data['resources']):
                raise QualificationError('FIXTURE_DEPENDENCY_REMAINS', 'Release cleanup must finish before tag deletion', 'CLEANUP_FAILED')
            probe = self.ref_probe('tags/' + resource['tag'], resource['sha'])
            if probe[0] == 'ABSENT':
                return missing()
            if probe[0] != 'FOUND':
                raise QualificationError('FIXTURE_TAG_CHANGED', 'Tag no longer matches the owned SHA', 'CLEANUP_FAILED')
            path, get_path = self.fixture + '/git/refs/tags/' + resource['tag'], self.fixture + '/git/ref/tags/' + resource['tag']
        elif kind == 'run':
            self.workflow_id = resource['workflow_id']
            state, run = self.run_probe(resource['mode'])
            if state == 'ABSENT':
                return missing()
            if state != 'FOUND':
                raise QualificationError('WORKFLOW_OWNERSHIP_UNKNOWN', 'Cannot establish owned workflow run', 'CLEANUP_FAILED')
            if run['status'] != 'completed':
                self.cancel_run(run['id'])
                self.poll(run['id'])
            path = get_path = self.fixture + '/actions/runs/' + str(run['id'])
        else:
            probes = {'label': self.label_probe, 'issue': self.issue_probe, 'comment': self.comment_probe,
                      'pull': self.pull_probe, 'release': self.release_probe}
            state, found = probes[kind]()
            if state == 'ABSENT':
                return missing()
            if state != 'FOUND':
                raise QualificationError('FIXTURE_OWNERSHIP_UNKNOWN', 'Owned resource cannot be uniquely identified', 'CLEANUP_FAILED')
            if kind in ('issue', 'pull'):
                family = 'issues' if kind == 'issue' else 'pulls'
                path = self.fixture + '/' + family + '/' + str(found['number'])
                if found.get('state') != 'closed':
                    accepted(self.cleanup_write('PATCH', path, 'cleanup_' + kind, {'state': 'closed'}))
                if self.get(path).get('state') != 'closed':
                    raise QualificationError('FIXTURE_CLOSE_UNVERIFIED', 'Issue or PR is not verified closed', 'CLEANUP_FAILED')
                return 'CLOSED_RETAINED'
            path = get_path = self.fixture + ({'label': '/labels/' + quote(self.label, safe=''),
                                               'comment': '/issues/comments/' + str(found['id']),
                                               'release': '/releases/' + str(found['id'])}[kind])
        response = self.cleanup_write('DELETE', path, 'cleanup_' + kind)
        accepted(response, (200, 204, 404))
        if self.api.call('GET', get_path, operation='cleanup_verify').status != 404:
            raise QualificationError('CLEANUP_ABSENCE_UNVERIFIED', 'Deleted resource remains visible or inaccessible state is unknown', 'CLEANUP_FAILED')
        return 'CLEANED'

    def cleanup(self):
        if not self.journal:
            raise QualificationError('NO_FIXTURE_JOURNAL', 'No fixture resources were created; cleanup was not exercised', 'BLOCKED_PREREQUISITE')
        if not self.journal.data['resources']:
            raise QualificationError('NO_OWNED_RESOURCES', 'No cleanup obligation exists; fixture cleanup was not exercised', 'BLOCKED_PREREQUISITE')
        if not self.fixture_approved:
            raise QualificationError('CLEANUP_AUTHORIZATION_REQUIRED', 'The accepted fixture plan must include owned cleanup', 'BLOCKED_PREREQUISITE')
        account = self.get('/user', {'id': int, 'login': str})
        fixture = self.get(self.fixture, {'full_name': str, 'private': bool})
        if account['id'] != self.context['authentication_identity']['account_id'] or fixture['full_name'].lower() != self.args.fixture_repository.lower() or not fixture['private']:
            raise QualificationError('CLEANUP_AUTHORITY_CHANGED', 'Original account and private fixture repository must remain verifiable', 'CLEANUP_FAILED')
        clean = self.journal.cleanup({kind: lambda resource, kind=kind: self.cleanup_resource(kind, resource)
                                      for kind in ('run', 'release', 'tag', 'pull', 'comment', 'issue', 'label', 'branch')})
        if not clean:
            raise QualificationError('OWNED_CLEANUP_PENDING', 'Some resources retain durable cleanup obligations', 'CLEANUP_FAILED')
        return {'resources': self.journal.data['resources'], 'issues_and_prs': 'Closed audit records remain in the dedicated fixture repository'}

    def final_revision(self):
        self.check_source_revision()
        if self.fixture_sha:
            ref = self.get(self.fixture + '/git/ref/heads/' + quote(self.fixture_base, safe='/'), {'object': dict})
            if ref['object'].get('sha') != self.fixture_sha:
                self.invalidated = True
                raise QualificationError('FIXTURE_BASE_CHANGED', 'The fixture base branch moved during qualification', 'INCONCLUSIVE')
        return {'source_sha': self.args.source_sha, 'fixture_base_sha': self.fixture_sha, 'revision_valid': True}

    def negative_already_deleted(self):
        if not self.fixture_approved:
            raise QualificationError('CLEANUP_AUTHORIZATION_REQUIRED', 'The fixture plan must authorize this cleanup contract test', 'BLOCKED_PREREQUISITE')
        if not self.journal or not any(row['kind'] == 'label' and row['cleanup_status'] == 'CLEANED' for row in self.journal.data['resources']):
            raise QualificationError('DELETED_FIXTURE_REQUIRED', 'Owned label cleanup must be verified first', 'BLOCKED_PREREQUISITE')
        response = self.cleanup_write('DELETE', self.fixture + '/labels/' + quote(self.label, safe=''), 'negative_already_deleted')
        if response.status != 404:
            raise QualificationError('DELETED_RESOURCE_CONTRACT_FAILED', 'Repeated deletion did not return 404', 'FAILED')
        return {'response_status': 404, 'receipt_id': response.receipt_id}

    def case(self, name, function, enforce_readiness=False):
        definition = next(row for row in MATRIX if row[0] == name)
        start = self.clock()
        first = len(self.receipts)
        row = {'operation': name, 'classification': definition[1], 'prerequisite': definition[2],
               'expected_response': definition[3], 'evidence_scope': 'LIVE_HOST_GITHUB_API',
               'created_resource': None, 'cleanup_action': 'Journal-owned reverse-order cleanup' if definition[1] in ('write', 'workflow/CI') else None}
        plan = self.readiness(name)
        row.update(group=plan['group'], domain=plan['domain'], selected=plan['selected'], readiness=plan)
        try:
            if enforce_readiness and plan['readiness'] != 'READY_NOW':
                raise QualificationError(plan['cause'], plan['reason'], 'BLOCKED_PREREQUISITE' if plan['selected'] else 'SKIPPED_UNSAFE')
            if definition[1] in ('write', 'workflow/CI'):
                self.write_ready()
            row['evidence'] = redact(function())
            if name in self.resource:
                row['created_resource'] = redact(self.resource[name])
            row['status'] = 'PASSED'
        except QualificationError as error:
            row.update(status=error.status, cause=error.code, reason=str(error),
                       next_transition='Resume the retained cursor or reconcile the original journal after satisfying this prerequisite')
        except (requests.RequestException, OSError, ValueError, KeyError, TypeError) as error:
            row.update(status='INCONCLUSIVE', cause=type(error).__name__, reason='Execution stopped without a qualifying result; inspect the retained receipts')
        row['receipt_ids'] = [r['receipt_id'] for r in self.receipts[first:]]
        row['executed'] = bool(row['receipt_ids']) and row['status'] not in ('BLOCKED_PREREQUISITE', 'SKIPPED_UNSAFE')
        row['outcome'] = 'BLOCKED' if row['status'] == 'BLOCKED_PREREQUISITE' else 'EXCLUDED' if row['status'] == 'SKIPPED_UNSAFE' else row['status']
        row['elapsed_ms'] = round((self.clock() - start) * 1000)
        previous = next((result for result in self.results if result['operation'] == name), None)
        if previous:
            row['prior_receipt_ids'] = list(dict.fromkeys(previous.get('prior_receipt_ids', []) + previous.get('receipt_ids', [])))
            row['previous_status'] = previous['status']
            self.results.remove(previous)
        self.results.append(row)
        self.report()

    def report(self):
        counts = {state: sum(row['status'] == state for row in self.results) for state in sorted(TERMINAL)}
        pending = [row[0] for row in MATRIX if not any(result['operation'] == row[0] for result in self.results)]
        all_terminal = not pending and all(row['status'] in TERMINAL for row in self.results)
        readiness = [self.readiness(name) for name, *_ in MATRIX]
        by_name = {row['operation']: row for row in readiness}
        selected = [row for row in self.results if by_name[row['operation']]['selected']]
        mode_passed = all_terminal and bool(selected) and not self.invalidated and all(row['status'] == 'PASSED' and row.get('executed') for row in selected)
        all_passed = all_terminal and not self.invalidated and all(row['status'] == 'PASSED' and row.get('executed') for row in self.results)
        reported_rows = self.results + [{'operation': name, 'status': 'PENDING', 'executed': False} for name in pending]
        mutations = list(self.journal.data['mutations'].values()) if self.journal else []
        observed_fixture_change = any(item['state'] == 'APPLIED' for item in mutations)
        unknown_fixture_change = any(item['state'] == 'POSSIBLY_APPLIED' for item in mutations)
        def population(rows):
            chosen = [row for row in rows if by_name[row['operation']]['selected']]
            return {'catalog': len(rows), 'selected': len(chosen), 'executed': sum(bool(row.get('executed')) for row in chosen),
                    'passed': sum(row['status'] == 'PASSED' for row in chosen),
                    'failed': sum(row['status'] in ('FAILED', 'CLEANUP_FAILED') for row in chosen),
                    'blocked': sum(row['status'] == 'BLOCKED_PREREQUISITE' for row in chosen),
                    'not_authorized': sum(row['status'] == 'NOT_AUTHORIZED' for row in chosen),
                    'partial': sum(row['status'] == 'PARTIAL' for row in chosen),
                    'inconclusive': sum(row['status'] == 'INCONCLUSIVE' for row in chosen),
                    'pending': sum(row['status'] == 'PENDING' for row in chosen), 'excluded': len(rows) - len(chosen)}
        def dimension(rows):
            totals = population(rows)
            if self.invalidated and totals['selected']:
                state = 'INCONCLUSIVE'
            elif totals['failed']:
                state = 'FAILED'
            elif totals['not_authorized']:
                state = 'NOT_AUTHORIZED'
            elif totals['partial']:
                state = 'PARTIAL'
            elif totals['inconclusive']:
                state = 'INCONCLUSIVE'
            elif totals['selected'] and totals['passed'] == totals['selected'] and totals['executed'] == totals['selected']:
                state = 'VERIFIED'
            elif totals['executed'] or totals['passed']:
                state = 'PARTIALLY_VERIFIED'
            elif totals['blocked']:
                state = 'BLOCKED'
            else:
                state = 'NOT_MEASURED'
            return dict(totals, status=state, operations=[row['operation'] for row in rows])
        mode_counts = {group: population([row for row in reported_rows if by_name[row['operation']]['group'] == group])
                       for group in ('read_only', 'fixture_dependent', 'mutation', 'protected_or_excluded')}
        health = {domain: dimension([row for row in reported_rows if by_name[row['operation']]['domain'] == domain])
                  for domain in ('authentication_authorization', 'repository_reads', 'search', 'issues_pull_requests',
                                 'branches_commits', 'releases_tags', 'ci_inspection', 'ci_execution', 'cleanup')}
        page_names = {'rest_pagination', 'branch_pagination', 'commit_pagination', 'release_pagination', 'tag_pagination',
                      'pull_pagination', 'workflow_inspection', 'search_issues'}
        health['pagination'] = dimension([row for row in reported_rows if row['operation'] in page_names])
        health['safe_mutations'] = dimension([row for row in reported_rows if by_name[row['operation']]['group'] in ('fixture_dependent', 'mutation')])
        health['gateway_source_map'] = {'status': 'NOT_MEASURED', 'operations': [], 'executed': 0,
                                        'reason': 'This host API suite does not execute Gateway or source-map operations'}
        read_health = dimension([row for row in reported_rows if by_name[row['operation']]['group'] == 'read_only'])
        denied = any(row['status'] == 'NOT_AUTHORIZED' and not row['operation'].startswith('negative_') for row in self.results)
        read_pages = self.read_journal.data['pagination'] if self.read_journal else {}
        report = {'schema': SUITE_VERSION, 'scope': 'LIVE_HOST_GITHUB_API', 'run_id': self.run_id,
                  'mode': self.mode, 'qualification_scope': 'Selected applicable capabilities in this mode',
                  'counts_scope': 'ALL_MATRIX_OPERATIONS_INCLUDING_EXPLICIT_EXCLUSIONS',
                  'selected_mode_counts_scope': 'SELECTED_APPLICABLE_OPERATIONS_ONLY',
                  'complete_scope': 'EVERY_DECLARED_MATRIX_OPERATION_EXECUTED_AND_PASSED',
                  'mode_counts': mode_counts, 'health_dimensions': health, 'overall_integration_health': 'NOT_MEASURED',
                  'readiness_plan': readiness, 'approval_plan': self.approval_plan,
                  'pagination_progress': [{key: value for key, value in state.items() if key not in ('items', 'visited')}
                                          for state in read_pages.values()],
                  'status_summary': {'read_only_integration': read_health['status'], 'pagination': health['pagination']['status'],
                                     'writes': 'ATTEMPTED' if mutations else 'NOT_ATTEMPTED', 'ci_execution': health['ci_execution']['status'],
                                     'repository_authorization': 'DENIAL_OBSERVED' if denied else 'NO_AUTHORIZATION_FAILURE_OBSERVED',
                                     'fixture_dependent_tests': 'EXCLUDED_BY_MODE' if self.mode == 'read-only' else health['safe_mutations']['status']},
                  'context': self.context, 'fixture_repository': self.args.fixture_repository,
                  'fixture_base_sha': self.fixture_sha, 'suite_version': SUITE_VERSION,
                  'started_at': self.started, 'ended_at': now() if all_terminal else None,
                  'counts': counts, 'results': self.results, 'receipts': self.receipts,
                  'permission_preflight': self.preflight, 'pending_capabilities': pending,
                  'untested_capabilities': [row['operation'] for row in self.results if not row.get('executed')],
                  'not_run_prerequisites': [row['operation'] for row in self.results if row['status'] == 'BLOCKED_PREREQUISITE'],
                  'intentionally_excluded': [row['operation'] for row in self.results if not by_name[row['operation']]['selected']],
                  'tested_successfully': [row['operation'] for row in self.results if row['status'] == 'PASSED' and row.get('executed')],
                  'tested_and_failed': [row['operation'] for row in self.results if row['status'] in ('FAILED', 'CLEANUP_FAILED') and row.get('executed')],
                  'all_requested_terminal': all_terminal, 'complete': all_passed, 'revision_invalidated': self.invalidated,
                  'selected_mode_complete': mode_passed,
                  'source_changes_made': False,
                  'fixture_mutations_attempted': bool(mutations),
                  'fixture_changes_made': True if observed_fixture_change else None if unknown_fixture_change else False,
                  'fixture_change_state': 'OBSERVED' if observed_fixture_change else 'POSSIBLY_APPLIED' if unknown_fixture_change else 'NOT_OBSERVED',
                  'cleanup': self.journal.data['resources'] if self.journal else [],
                  'android_execution_verified': False, 'catalog_scope': 'Declared host cases only; native Android catalog has its own authoritative matrix',
                  'journal': str(self.args.journal)}
        atomic_json(self.args.output, report)
        return report

    def run(self):
        def blocked(code, reason, status='BLOCKED_PREREQUISITE'):
            def action():
                raise QualificationError(code, reason, status)
            return action
        functions = {
            'negative_nonexistent_repository': lambda: self.expect_http('/repos/' + self.args.repository.split('/')[0] + '/missing-' + self.run_id, (404,)),
            'negative_invalid_sha': lambda: self.expect_http(self.source + '/commits/invalid-' + self.run_id, (404, 422)),
            'negative_missing_workflow': lambda: self.expect_http((self.fixture or self.source) + '/actions/workflows/missing-' + self.run_id + '.yml', (404,)),
            'negative_revoked_token': lambda: self.expect_http('/user', (401,), self.other_credential('GITHUB_ACCEPTANCE_REVOKED_TOKEN')),
            'negative_permission': lambda: self.expect_http((self.fixture or self.source) + '/branches/' + quote(self.fixture_base or self.args.source_branch, safe='') + '/protection', (403,), self.other_credential('GITHUB_ACCEPTANCE_RESTRICTED_TOKEN')),
            'negative_protected_branch': blocked('PROTECTED_FIXTURE_REQUIRED', 'No controlled protected fixture branch was configured; production branch writes are forbidden'),
            'negative_rate_limit': blocked('LIVE_RATE_EXHAUSTION_UNSAFE', 'Rate-limit responses are exercised by deterministic transport tests; the live suite does not exhaust a real account', 'SKIPPED_UNSAFE'),
            'negative_malformed_cursor': blocked('LOCAL_NEGATIVE_CONTRACT', 'Malformed cursor rejection is exercised by the deterministic pagination tests, separately from live evidence'),
        }
        for operation in ('branch_pagination', 'commit_pagination', 'release_pagination', 'tag_pagination',
                          'pull_pagination', 'workflow_inspection', 'search_issues'):
            functions[operation] = lambda operation=operation: self.source_inventory(operation)
        try:
            for name, *_ in MATRIX:
                if name in ('cleanup', 'negative_already_deleted', 'final_revision'):
                    continue
                previous = next((result for result in self.results if result['operation'] == name), None)
                if previous and name not in ('revision_lock', 'permission_preflight', 'workflow_revision') and (self.args.cleanup_only or previous['status'] == 'PASSED'):
                    continue
                if self.args.cleanup_only and name not in ('revision_lock', 'permission_preflight'):
                    self.case(name, blocked('CLEANUP_ONLY', 'Resume requested owned cleanup only', 'SKIPPED_UNSAFE'))
                elif getattr(self.args, 'plan_only', False) and name not in ('revision_lock', 'permission_preflight'):
                    self.case(name, blocked('PLAN_REVIEW_REQUIRED', 'Review the persisted readiness and approval plan before execution'))
                elif self.invalidated and name not in ('permission_preflight',):
                    self.case(name, blocked('REVISION_CHANGED', 'Source revision changed; new work is invalidated', 'INCONCLUSIVE'))
                else:
                    self.case(name, functions.get(name) or getattr(self, name), enforce_readiness=True)
        finally:
            self.case('cleanup', self.cleanup, enforce_readiness=True)
            self.case('negative_already_deleted', self.negative_already_deleted, enforce_readiness=True)
            self.case('final_revision', self.final_revision, enforce_readiness=True)
            # Interrupted runs still emit a terminal result for every requested operation.
            for name, *_ in MATRIX:
                if not any(row['operation'] == name for row in self.results):
                    self.case(name, blocked('INTERRUPTED', 'Run interrupted before this operation reached a result', 'INCONCLUSIVE'))
        return 0 if self.report()['selected_mode_complete'] else 2


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repository', required=True, help='Read-only repository under qualification')
    parser.add_argument('--source-branch', required=True)
    parser.add_argument('--source-sha', required=True)
    parser.add_argument('--pr', type=int)
    parser.add_argument('--fixture-repository', help='Different dedicated private repository with the fixture topic')
    parser.add_argument('--mode', choices=('read-only', 'fixture', 'mutation', 'protected-resource'),
                        help='Default read-only; the legacy explicit fixture flag selects fixture mode. Protected writes remain excluded')
    parser.add_argument('--allow-fixture-writes', action='store_true',
                        help='Approve this run\'s declared disposable fixture creation and owned cleanup; does not approve CI execution')
    parser.add_argument('--plan-only', action='store_true', help='Persist source preflight and the exact proposed approval plan without writes')
    parser.add_argument('--approve-plan', help='Exact plan_sha256 from a prior --plan-only report; required for mutation mode')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--journal', type=Path)
    parser.add_argument('--run-id')
    parser.add_argument('--cleanup-only', action='store_true')
    parser.add_argument('--max-pages', type=int, default=100,
                        help='Page batch per inventory in this invocation; an explicit resume continues the retained cursor with a new batch')
    parser.add_argument('--poll-seconds', type=float, default=180)
    parser.add_argument('--poll-interval', type=float, default=3)
    parser.add_argument('--inaccessible-repository')
    args = parser.parse_args(argv)
    for repository in (args.repository, args.fixture_repository, args.inaccessible_repository):
        if repository and not REPOSITORY.fullmatch(repository):
            parser.error('Repository must have exact owner/name form')
    if not SHA.fullmatch(args.source_sha) or not args.source_branch or args.source_branch.startswith('-'):
        parser.error('Supply an exact branch and 40-character source SHA')
    if not 1 <= args.max_pages <= 1000 or not 1 <= args.poll_seconds <= 600 or not 0.1 <= args.poll_interval <= 30:
        parser.error('Page and polling budgets exceed supported bounds')
    if args.run_id and not re.fullmatch('[a-f0-9]{24}', args.run_id):
        parser.error('Run ID must contain 24 lowercase hex characters')
    if args.approve_plan and not re.fullmatch('[a-f0-9]{64}', args.approve_plan):
        parser.error('Plan approval must contain the exact 64-character plan SHA-256')
    if args.mode == 'read-only' and (args.allow_fixture_writes or args.approve_plan):
        parser.error('Read-only mode cannot accept write approval; select the intended fixture or mutation mode')
    args.journal = args.journal or args.output.with_suffix('.journal.json')
    if args.cleanup_only and not args.journal.exists():
        parser.error('Cleanup requires the existing ownership journal')
    try:
        with exclusive_journal(args.journal):
            return Suite(args).run()
    except (QualificationError, OSError, ValueError, KeyError) as error:
        print('Qualification could not start: ' + getattr(error, 'code', type(error).__name__), file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
