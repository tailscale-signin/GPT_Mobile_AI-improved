"""Concrete worker deliverables and evidence references inside the parent job.

Claims remain advisory. Source and check receipts retain their original authority;
neither another worker's prose nor this contract can complete the parent task.
"""
import re

from v14.workspace_evidence import FIELDS, lookup_receipts


def contract(action):
    schema = action.get('output_schema', 'FINDINGS_V1')
    stopping = action.get('stopping_condition', 'FINDINGS_OR_BUDGET')
    references = action.get('evidence_inputs', [])
    if (schema not in {'FINDINGS_V1', 'CLAIMS_V1'} or
            stopping not in {'FINDINGS_OR_BUDGET', 'CITED_FINDINGS_OR_BUDGET'} or
            stopping == 'CITED_FINDINGS_OR_BUDGET' and schema != 'CLAIMS_V1'):
        raise ValueError('Choose a supported worker output schema and stopping condition')
    if (not isinstance(references, list) or len(references) > 16 or
            any(not isinstance(ref, str) or not re.fullmatch('[a-f0-9]{64}', ref) for ref in references) or
            len(set(references)) != len(references)):
        raise ValueError('Worker evidence inputs require up to sixteen distinct retained receipt hashes')
    return dict(output_schema=schema, stopping_condition=stopping, evidence_inputs=list(references))


def inputs(backend, job, local, saved):
    references = saved.get('evidence_inputs', [])
    observed = lookup_receipts(backend, job, references)
    if set(references) - observed.keys():
        raise ValueError('Worker evidence inputs are unavailable at the admitted source revision')
    result = []
    for ref in references:
        row = observed[ref]
        if saved.get('paths'):
            scoped = row.get('path') in saved['paths'] or row.get('check_id') in local['data'].get('workspace_checks', {})
            if not scoped:
                raise ValueError('Worker evidence inputs extend beyond the admitted file scope')
        result.append({key: row[key] for key in FIELDS if key in row})
    return result


def finish(backend, job, saved, result, dependency_references):
    findings = result.get('findings')
    if not isinstance(findings, str) or not 1 <= len(findings.strip()) <= 3000:
        raise ValueError('Worker findings must contain 1–3000 characters')
    if saved.get('output_schema', 'FINDINGS_V1') == 'FINDINGS_V1':
        if 'claims' in result:
            raise ValueError('Structured claims require the admitted CLAIMS_V1 output schema')
        return dict(findings=findings)
    claims = result.get('claims')
    if not isinstance(claims, list) or not 1 <= len(claims) <= 8:
        raise ValueError('The worker deliverable requires one to eight explicit claims')
    allowed = set(saved.get('evidence_inputs', []) + saved.get('evidence_refs', []) + dependency_references)
    observed = lookup_receipts(backend, job, sorted(allowed))
    # Worker-private observations are immutable artifacts. Resolve the exact
    # receipt instead of promoting the worker's assertions into evidence.
    private_references = list(saved.get('observation_refs', []))
    for dependency in saved.get('depends_on', []):
        private_references.extend(job['data']['workspace_workers'][dependency].get('observation_refs', []))
    for reference in private_references:
        receipt = backend.private_artifacts.json_value(job, reference)
        if receipt.get('head_sha') == saved['head_sha'] and receipt.get('receipt_sha256') in allowed:
            observed[receipt['receipt_sha256']] = receipt
    rows, identities = [], set()
    for row in claims:
        if (not isinstance(row, dict) or set(row) - {'id', 'claim', 'supports', 'refutes'} or
                not isinstance(row.get('id'), str) or not re.fullmatch('[A-Za-z0-9_-]{1,64}', row['id']) or
                row['id'] in identities or not isinstance(row.get('claim'), str) or not 1 <= len(row['claim'].strip()) <= 1000):
            raise ValueError('A worker claim needs a distinct identity and bounded assertion')
        supports, refutes = row.get('supports', []), row.get('refutes', [])
        for references in (supports, refutes):
            if (not isinstance(references, list) or len(references) > 8 or
                    any(not isinstance(ref, str) or ref not in allowed or ref not in observed for ref in references) or
                    len(set(references)) != len(references)):
                raise ValueError('Worker claims may cite only admitted, dependency or observed receipts')
        if set(supports).intersection(refutes):
            raise ValueError('One receipt cannot both support and refute the same worker claim')
        if saved.get('stopping_condition') == 'CITED_FINDINGS_OR_BUDGET' and not (supports or refutes):
            raise ValueError('Cited findings require observed evidence for every claim')
        for worker in job['data'].get('workspace_workers', {}).values():
            if worker.get('head_sha') == saved['head_sha'] and any(old['id'] == row['id'] and old['claim'] != row['claim'] for old in worker.get('claims', [])):
                raise ValueError('Use a new claim identity for a different assertion')
        identities.add(row['id'])
        rows.append(dict(id=row['id'], claim=row['claim'], supports=list(supports), refutes=list(refutes),
                         state='CONTESTED' if refutes else 'SUPPORT_REPORTED' if supports else 'UNVERIFIED',
                         completion_authority=False))
    return dict(findings=findings, claims=rows)


def disagreements(data):
    grouped = {}
    for worker_id, worker in data.get('workspace_workers', {}).items():
        if worker.get('state') != 'COMPLETED' or worker.get('head_sha') != data.get('head_sha'):
            continue
        for claim in worker.get('claims', []):
            row = grouped.setdefault((claim['id'], claim['claim']), dict(id=claim['id'], claim=claim['claim'], support=[], opposition=[]))
            for kind, field in (('support', 'supports'), ('opposition', 'refutes')):
                row[kind].extend(dict(worker_id=worker_id, receipt_sha256=ref) for ref in claim[field])
    conflicts = {identity for identity, _ in grouped if sum(key[0] == identity for key in grouped) > 1}
    return [dict(row, state='CLAIM_IDENTITY_CONFLICT' if row['id'] in conflicts else 'CONTESTED',
                 resolution='UNRESOLVED', completion_authority=False)
            for row in grouped.values() if row['opposition'] or row['id'] in conflicts]
