"""Qualify one retained agent execution against the parent's independent checks.

Provider completion and account readiness are not test evidence. This projection
uses the original operation journal and authenticated candidate artifacts. It
does not contact a provider, dispatch work, or authorize publication.
"""
import hashlib
import json
import re

from v14.agent_config import digest
from v14.engineering_validation import patch_identity, verify_full_validation


def qualification(job, run, operations, artifacts):
    conditions = dict(original_task=False, current_source=False, confirmed_operations=False,
                      completed_worker=False, attributable_candidate=False, independent_validation=False)
    details = dict(schema='gateway.agent-execution-qualification.v1',
                   scope='SINGLE_RETAINED_AGENT_EXECUTION', run_id=run.get('run_id'),
                   source_sha=run.get('source_sha'), completion_authority=False,
                   publication_authority=False, credential_authority=False)
    data, request = job.get('data', {}), job.get('request', {})
    source = data.get('head_sha')
    conditions['current_source'] = (isinstance(source, str) and re.fullmatch('[a-f0-9]{40}', source) is not None
                                    and run.get('source_sha') == source)
    identity = (run.get('job_id') == job.get('id') and run.get('principal') == job.get('principal')
                and isinstance(request.get('repository'), str)
                and str(run.get('repository', '')).lower() == request['repository'].lower())
    conditions['completed_worker'] = (run.get('state') == 'COMPLETED'
        and run.get('operation_state') == 'CONFIRMED' and not run.get('detached')
        and run.get('candidate_attribution') != 'UNVERIFIED_FOLLOWUP'
        and all(isinstance(run.get(field), str) and re.fullmatch('[A-Za-z0-9_-]{1,256}', run[field])
                for field in ('session_id', 'remote_run_id')))
    if identity and artifacts is not None:
        try:
            original = artifacts.json_value(job, run['objective_ref'])
            conditions['original_task'] = (original == {'objective': request.get('objective')}
                and run.get('task_digest') == digest(request.get('objective')))
            if conditions['original_task'] and conditions['current_source']:
                starts = [op for op in operations if op.get('kind') == 'start']
                confirmed = (1 <= len(operations) <= 64 and len(starts) == 1
                    and len({op.get('operation_id') for op in operations}) == len(operations)
                    and all(op.get('state') == op.get('journal_state')
                            and op.get('state') in {'CONFIRMED', 'NOT_DISPATCHED'}
                            and op.get('source_sha') == source for op in operations)
                    and run.get('last_operation_id') in {op.get('operation_id') for op in operations})
                if confirmed:
                    start = starts[0]
                    intent = artifacts.json_value(job, start['input_ref'])
                    response = artifacts.json_value(job, start['result_ref'])
                    conditions['confirmed_operations'] = (start['state'] == 'CONFIRMED'
                        and start.get('dispatched_at') is not None
                        and isinstance(intent, dict) and intent.get('consent') is True
                        and all(intent.get(field) == expected for field, expected in (
                            ('objective', request.get('objective')), ('head_sha', source),
                            ('backend', run.get('backend')), ('model_id', run.get('model_id'))))
                        and isinstance(response, dict) and response.get('session_id') == run.get('session_id'))
                check_id = run.get('candidate_check_id')
                candidate = data.get('workspace_checks', {}).get(check_id, {})
                if (candidate.get('agent_run_id') == run.get('run_id')
                        and candidate.get('source_sha') == source
                        and candidate.get('policy_sha256') == run.get('policy_sha256')
                        and candidate.get('policy_sha256') == data.get('admission', {}).get('policy_sha256')
                        and candidate.get('attribution', {}).get('source_sha') == source
                        and candidate.get('attribution', {}).get('verified_by') in {
                            'SEALED_CHECKOUT', 'GITHUB_GIT_OBJECTS', 'PROVIDER_BASE_COMMIT_AND_EXACT_BLOB_CONTEXT'}):
                    changes = artifacts.json_value(job, candidate['candidate_ref'])
                    conditions['attributable_candidate'] = (isinstance(changes, list) and bool(changes)
                        and candidate.get('patch_identity') == patch_identity(source, changes))
                    if conditions['attributable_candidate']:
                        proof = verify_full_validation(job, changes, data.get('local_validation') or {})
                        conditions['independent_validation'] = (isinstance(proof, dict)
                            and proof.get('producer') == 'HOST_VALIDATION' and proof.get('case_count', 0) > 0)
                        if conditions['independent_validation']:
                            details['validation'] = proof
                            details['candidate_check_id'] = check_id
        except (AttributeError, KeyError, TypeError, ValueError, OSError):
            # Missing/corrupt/stale receipts leave the corresponding gates open;
            # raw private artifact paths or external errors never enter a report.
            pass
    details.update(status='QUALIFIED' if all(conditions.values()) else 'NOT_QUALIFIED',
                   observations=conditions, outstanding=[key for key, value in conditions.items() if not value])
    details['receipt_sha256'] = hashlib.sha256(json.dumps(details, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    return details
