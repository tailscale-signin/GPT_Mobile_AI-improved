"""Working hypotheses and observed no-progress hints inside the existing loop.

Support and refutation are model inferences linked to real observations. Neither
their labels nor a strategy suggestion grants source, test or completion proof.
"""
from v14.workspace_checkpoint import save
from v14.workspace_process import identifier
from v14.execution_binding import canonical


def act(backend, job, action):
    fields = {key: action.get(key, '') for key in ('hypothesis', 'next_action', 'tried')}
    if any(not isinstance(value, str) or len(value) > 1000 for value in fields.values()) or not fields['next_action'].strip():
        raise ValueError('Record a next action and up to 1000 characters per working note')
    fields['head_sha'] = job['data']['head_sha']
    if 'hypothesis_id' in action:
        name = identifier(action['hypothesis_id'])
        expected = action.get('expected_observation')
        if not fields['hypothesis'].strip() or not isinstance(expected, str) or not 1 <= len(expected.strip()) <= 1000:
            raise ValueError('A named hypothesis needs its claim and an expected next observation')
        supports, refutes = action.get('supports', []), action.get('refutes', [])
        for references in (supports, refutes):
            if (not isinstance(references, list) or len(references) > 8 or
                    any(not isinstance(ref, str) or not 1 <= len(ref) <= 128 for ref in references) or
                    len(set(references)) != len(references)):
                raise ValueError('Link up to eight distinct retained receipts per support or refutation')
        if set(supports).intersection(refutes):
            raise ValueError('A receipt cannot simultaneously support and refute the same working hypothesis')
        from v14.workspace_evidence import lookup_receipts
        references = set(supports + refutes)
        observed = lookup_receipts(backend, job, sorted(references))
        if references - observed.keys():
            raise ValueError('Hypothesis evidence must be retained at this source; page evidence_query to recover older observations')
        hypotheses = job['data'].setdefault('workspace_hypotheses', {})
        previous = hypotheses.get(name)
        if previous is None and len(hypotheses) >= 16:
            raise ValueError('The job retains at most sixteen named working hypotheses')
        if previous is not None and (previous['head_sha'] != fields['head_sha'] or previous['hypothesis'] != fields['hypothesis']):
            raise ValueError('A hypothesis identity cannot be reused for a different claim or source revision')
        row = dict(fields, id=name, expected_observation=expected, supports=list(supports), refutes=list(refutes),
                   state='CONFLICTING_OBSERVATIONS' if supports and refutes else
                         'SUPPORTED_INFERENCE' if supports else 'REFUTED_INFERENCE' if refutes else 'OPEN',
                   completion_authority=False, proof_status='WORKING_INFERENCE_ONLY')
        if len(canonical(dict(hypotheses, **{name: row})).encode()) > 96 * 1024:
            raise ValueError('Retained working hypotheses exceed their 96 KiB allowance')
        hypotheses[name] = row
        save(backend, job, 'workspace_hypotheses', hypotheses)
        fields['working_hypothesis'] = row
    elif any(key in action for key in ('expected_observation', 'supports', 'refutes')):
        raise ValueError('Expected observations and evidence links require a named hypothesis_id')
    job['data']['progress_notes'] = fields
    return fields


def projection(data):
    result = []
    for row in data.get('workspace_hypotheses', {}).values():
        result.append({**{key: row[key] for key in ('id', 'head_sha', 'supports', 'refutes', 'proof_status', 'completion_authority')},
                       **{key: row[key][:300] for key in ('hypothesis', 'next_action', 'expected_observation')},
                       'state': row['state'] if row['head_sha'] == data['head_sha'] else 'STALE',
                       'text_complete': all(len(row[key]) <= 300 for key in ('hypothesis', 'next_action', 'expected_observation'))})
    return result


def strategy(data, next_package=None):
    progress = data.get('substantive_progress') or {}
    if (progress.get('source_sha') == data['head_sha']
            and progress.get('last_outcome') == 'NO_NEW_OBSERVATION'
            and progress.get('without_progress', 0) >= 3):
        if next_package and next_package.get('head_sha') == data['head_sha']:
            # A ready package was selected from the current accepted graph.
            # This hint cannot authorize dispatch or declare completion.
            return {'reason': 'NO_NEW_OBSERVATION', 'observed_repetitions': progress['without_progress'],
                    'remaining_attempts': max(0, progress['limit'] - progress['without_progress']),
                    'recommended_package': next_package, 'completion_authority': False,
                    'basis': 'Use the ready accepted package to change strategy; recheck dispatch authority'}
        return {'reason': 'NO_NEW_OBSERVATION', 'observed_repetitions': progress['without_progress'],
                'remaining_attempts': max(0, progress['limit'] - progress['without_progress']),
                'recommended_action': {'action': 'task_context_bundle', 'head_sha': data['head_sha'], 'variant': 'TASK'},
                'completion_authority': False,
                'basis': 'Repeated observations or working notes added no source, test or execution evidence'}
    rows = data.get('workspace_receipts', [])[-3:]
    if len(rows) != 3 or any(row.get('action') != 'read' or row.get('head_sha') != data['head_sha'] for row in rows):
        return None
    fields = ('path', 'blob_sha', 'start_line', 'end_line', 'content_sha256')
    if any(not rows[0].get(key) or any(row.get(key) != rows[0][key] for row in rows[1:]) for key in fields):
        return None
    last = rows[-1]
    if type(last.get('next_line')) is int and last['next_line'] > last['end_line']:
        suggested = {'action': 'read', 'head_sha': data['head_sha'], 'path': last['path'],
                     'start_line': last['next_line'], 'line_count': 80}
    else:
        suggested = {'action': 'task_context_bundle', 'head_sha': data['head_sha'], 'variant': 'TASK'}
    return {'reason': 'REPEATED_IMMUTABLE_RANGE', 'observed_repetitions': 3,
            'recommended_action': suggested, 'completion_authority': False,
            'basis': 'Identical pinned blob, line range and content digest in the last three observations'}
