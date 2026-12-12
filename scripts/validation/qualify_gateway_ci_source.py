"""Corroborate a live Actions diagnostic with its independently pinned source blob and line."""
import argparse
import hashlib
import json
from pathlib import Path
import tempfile

from qualify_gateway_ci_attempt import qualify
from qualify_gateway_output_paging import gateway


def verify(case):
    result = qualify(case)
    with tempfile.TemporaryDirectory() as work, gateway(Path(work)) as (client, graph):
        request = dict(result['selection'], verify_source=True)
        with client.post(graph.rsplit('/', 1)[0] + '/ci/diagnosis', json=request, timeout=(5, 120)) as response:
            response.raise_for_status()
            rows = response.json()['failure_jobs']
    row = next(r for r in rows if r['job_id'] == case['job_id'])
    if row['diagnosis'] != result['observed_job']['diagnosis'] or row.get('source_location') != case['location']:
        raise ValueError('The observed log location did not match the independently pinned Git blob and line')
    result.update(observed_job=row, attempt_qualifier_sha256=result['qualifier_sha256'],
                  qualifier_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest())
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--case', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(verify(json.loads(args.case.read_bytes())), indent=2) + '\n', encoding='utf-8')
