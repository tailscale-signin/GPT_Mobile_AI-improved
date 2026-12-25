"""Resolve approved lockfiles and validate one exact retained dependency patch."""
import hashlib
import json
import re

from v14.execution_binding import fingerprint
from v14.engineering_validation import load_policy, patch_identity, validate
from v14.workspace_checkpoint import save


def configuration(job):
    from v14.dependency_update_policy import settings
    policy, _, _, commands, _ = load_policy(job['request']['repository'])
    digest = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    if job['data'].get('admission', {}).get('policy_sha256') != digest:
        raise ValueError('Dependency updates require the unchanged admitted host policy')
    return digest, settings(policy, commands)


def live(backend, job):
    if backend.cancellation(job).is_set():
        raise InterruptedError('Dependency update cancelled')
    artifacts = backend.private_artifacts
    if artifacts is None:
        raise ValueError('Dependency updates require the private execution artifact store')
    if '_execution_lease' in job:
        artifacts.store.assert_claim(job)
    return artifacts


def projection(stage):
    return {key: value for key, value in stage.items() if key not in {'binding', 'resolver_receipt_ref'}}


def act(backend, job, action):
    if set(action) - {'action', 'head_sha', 'operation', 'update_id', 'candidate_check_id', 'attempt_id'}:
        raise ValueError('Dependency updates accept only named host recipes and retained candidate identities')
    if job.get('_workspace_scoped_worker'):
        raise PermissionError('The parent owns dependency resolution across manifest and lockfile scopes')
    policy_sha, recipes = configuration(job)
    artifacts = live(backend, job)
    operation = action.get('operation', 'list')
    if operation == 'list':
        if set(action) - {'action', 'head_sha', 'operation'}:
            raise ValueError('Dependency recipe discovery takes no execution arguments')
        return {'recipes': list(recipes.values()), 'policy_sha256': policy_sha, 'network': 'disabled',
                'mode': 'HOST_APPROVED_RECIPES', 'publication_authority': False}
    if operation not in {'resolve', 'reconcile'}:
        raise ValueError('Select dependency update list, resolve or reconcile')
    recipe = recipes.get(action.get('update_id'))
    attempt = action.get('attempt_id')
    if recipe is None or not isinstance(attempt, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,64}', attempt):
        raise ValueError('Resolve one observed recipe using a stable attempt_id')
    from v14.engineering_workspace_checks import retained_candidate, act as check
    from v14.engineering_source import prepare_source
    from v14.workspace_workers import binding
    changes = retained_candidate(backend, job, action.get('candidate_check_id'))
    changed = {row['path'] for row in changes}
    if not changed.intersection(recipe['manifests']):
        raise ValueError('The selected candidate must contain a required manifest change')
    if any(row['content'] is None for row in changes if row['path'] in recipe['manifests']):
        raise ValueError('A dependency update cannot delete an admitted manifest')
    data = job['data']
    identity = fingerprint([binding(job), policy_sha, recipe['id'], action['candidate_check_id'], attempt])
    stages = data.setdefault('workspace_dependency_updates', {})
    stage = stages.get(identity)
    if operation == 'reconcile':
        if stage is None or stage['binding'] != binding(job):
            raise ValueError('Select an original dependency attempt to reconcile')
        if stage['state'] in {'RESOLVING', 'RECONCILIATION_REQUIRED'}:
            if '_execution_lease' not in job:
                raise ValueError('Resolver retirement requires the original durable execution owner')
            from v14.engineering_validation_resources import pending
            if artifacts.store.read(lambda db: pending(db, job)):
                return dict(projection(stage), next_action='Wait for the original validation resource retirement')
            # The validation journal is written before physical dispatch. Only
            # its confirmed retirement permits another isolated local attempt;
            # absence of a result never becomes a successful resolution.
            stage.update(state='RETIRED_UNVERIFIED', retirement='NO_UNRETIRED_VALIDATION_RESOURCES',
                         next_action='Use a new attempt_id to rerun the isolated resolver')
            save(backend, job, 'workspace_dependency_updates', stage, member=identity)
        return projection(stage)
    if stage is None:
        if len(stages) >= 8:
            raise ValueError('The task reached its dependency update allowance')
        if any(row['state'] in {'RESOLVING', 'RECONCILIATION_REQUIRED'} for row in stages.values()):
            raise ValueError('Reconcile the previous resolver outcome before starting another attempt')
        executions = data.get('workspace_check_executions', len(data.get('workspace_checks', {})))
        if executions + 1 + len(recipe['compatibility_indices']) > 24:
            raise ValueError('The remaining approved check allowance cannot cover dependency resolution and compatibility')
        stage = {'update_id': recipe['id'], 'attempt_id': attempt, 'state': 'RESOLVING',
                 'binding': binding(job), 'source_sha': data['head_sha'], 'policy_sha256': policy_sha,
                 'base_candidate_check_id': action['candidate_check_id'],
                 'base_patch_identity': patch_identity(data['head_sha'], changes),
                 'manifest_paths': list(recipe['manifests']), 'lockfile_paths': list(recipe['lockfiles']),
                 'compatibility_checks': [], 'full_validation_required': True, 'publication_authority': False}
        stages[identity] = stage
        save(backend, job, 'workspace_dependency_updates', stage, member=identity)
        data['workspace_check_executions'] = executions + 1
        save(backend, job, 'workspace_check_executions', data['workspace_check_executions'])
        try:
            parent = backend.api(backend.root(job) + '/git/commits/' + data['head_sha'], job=job)
            prepare_source(job, backend.token(), parent['tree']['sha'], backend.cancellation(job))
            result = validate(job, changes, cancel=backend.cancellation(job),
                              command_index=recipe['resolver_index'], dependency_update_id=recipe['id'])
            live(backend, job)
            generated = result.pop('generated_dependency_changes', [])
            stage['resolver_receipt_ref'] = artifacts.put_json(job, result, 'dependency-resolver-receipt')
            if result.get('status') != 'PASSED':
                stage.update(state='FAILED', failure='APPROVED_RESOLVER_FAILED', resolver_status=result.get('status'))
                save(backend, job, 'workspace_dependency_updates', stage, member=identity)
                return projection(stage)
            combined = sorted([row for row in changes if row['path'] not in recipe['lockfiles']] + generated,
                              key=lambda row: row['path'])
            if len(combined) > 20:
                raise ValueError('Resolved dependency changes exceed the twenty-file candidate bound')
            from v14.engineering_secret_scan import require_safe_publication
            require_safe_publication(combined)
            candidate_id = fingerprint(['dependency-candidate', identity, combined])
            candidate = {'check_id': candidate_id, 'source_sha': data['head_sha'],
                         'patch_identity': patch_identity(data['head_sha'], combined), 'policy_sha256': policy_sha,
                         'check_index': recipe['resolver_index'], 'status': 'GENERATED_UNVERIFIED',
                         'scope': 'dependency_generation', 'complete_validation': False,
                         'candidate_ref': artifacts.put_json(job, combined, 'dependency-update-candidate'),
                         'dependency_update_id': recipe['id'], 'resolver_patch_identity': stage['base_patch_identity']}
            data.setdefault('workspace_checks', {})[candidate_id] = candidate
            save(backend, job, 'workspace_checks', candidate, member=candidate_id)
            stage.update(state='GENERATED', generated_candidate_check_id=candidate_id,
                         candidate_patch_identity=candidate['patch_identity'], lockfile_paths=list(recipe['lockfiles']),
                         generated_lockfile_changes=[row['path'] for row in generated])
            save(backend, job, 'workspace_dependency_updates', stage, member=identity)
        except BaseException:
            if stage['state'] == 'RESOLVING':
                stage['state'] = 'RECONCILIATION_REQUIRED'
                save(backend, job, 'workspace_dependency_updates', stage, member=identity)
            raise
    if stage['binding'] != binding(job):
        raise ValueError('The dependency attempt no longer belongs to the admitted task')
    if stage['state'] in {'RESOLVING', 'RECONCILIATION_REQUIRED'}:
        return dict(projection(stage), next_action='Reconcile the original resolver process before any new attempt')
    if stage['state'] in {'READY_FOR_REVIEW', 'FAILED', 'RETIRED_UNVERIFIED'}:
        return projection(stage)
    for index in recipe['compatibility_indices']:
        live(backend, job)
        if any(row['check_index'] == index for row in stage['compatibility_checks']):
            continue
        result = check(backend, job, {'action': 'check', 'head_sha': data['head_sha'], 'check_index': index,
                                     'candidate_check_id': stage['generated_candidate_check_id']})
        saved = data['workspace_checks'][result['check_id']]
        save(backend, job, 'workspace_checks', saved, member=result['check_id'])
        stage['compatibility_checks'].append({'check_index': index, 'check_id': result['check_id'],
                                              'status': result['status'], 'patch_identity': result['patch_identity']})
        if result['status'] != 'PASSED':
            stage.update(state='FAILED', failure='COMPATIBILITY_CHECK_FAILED')
            save(backend, job, 'workspace_dependency_updates', stage, member=identity)
            return projection(stage)
        stage['candidate_check_id'] = result['check_id']
        save(backend, job, 'workspace_dependency_updates', stage, member=identity)
    stage['state'] = 'READY_FOR_REVIEW'
    save(backend, job, 'workspace_dependency_updates', stage, member=identity)
    return projection(stage)
