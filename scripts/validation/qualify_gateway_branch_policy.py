"""Exercise the production draft publication gate with a restricted GitHub installation."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[2]

REPOSITORY = 'tailscale-signin/GPT_Mobile_AI-improved'
BRANCH = 'feature/windows-native-benchmark-kit'
PULL = 2651


def subject(pull):
    if (pull.get('number') != PULL or pull.get('draft') is not True or pull.get('state') != 'open'
            or any(pull[k]['repo']['full_name'] != REPOSITORY for k in ('head', 'base'))
            or pull['head']['ref'] != BRANCH or pull['base']['ref'] != 'main'
            or not all(re.fullmatch('[a-f0-9]{40}', pull[k]['sha']) for k in ('head', 'base'))
            or not pull.get('node_id')):
        raise ValueError('The live draft identity is unavailable')
    return {'node_id': pull['node_id'], 'head_sha': pull['head']['sha'], 'base_sha': pull['base']['sha']}


def observe_stable_draft(backend, job, require_draft, policy_unavailable, max_attempts=3):
    """Retry only independently observed revision churn; never combine attempts."""
    root = backend.root(job)
    path = root + '/pulls/' + str(PULL)
    observations = []
    original_node = None

    def observe(_, row):
        observations.append((row['method'], row['path'].split('?')[0], row['status']))
        if row['path'] == '/graphql' and row.get('result', {}).get('errors'):
            for error in row['result']['errors'][:4]:
                print('GraphQL diagnostic:', str(error.get('type'))[:60], str(error.get('path'))[:140],
                      str(error.get('message'))[:160])

    backend.record_evidence = observe
    for attempt in range(1, max_attempts + 1):
        if time.time() >= job['deadline']:
            break
        observations.clear()
        before = subject(backend.api(path, job=job, read_only=True))
        if original_node is None:
            original_node = before['node_id']
        if before['node_id'] != original_node:
            raise ValueError('The live draft identity changed between attempts')
        if time.time() >= job['deadline']:
            break
        job['data']['head_sha'] = before['head_sha']
        revision_error = None
        try:
            require_draft(backend, job, before)
        except policy_unavailable:
            withheld = True
        except ValueError as error:
            if str(error) not in {
                    'Draft promotion requires the same open draft and exact revisions',
                    'PR changed during inspection',
                    'CI evidence belongs to another head'}:
                raise
            revision_error = error
            withheld = False
        else:
            raise ValueError('The publication decision did not withhold the draft')
        if not all(method == 'GET' or (method == 'POST' and url == '/graphql')
                   for method, url, _ in observations):
            raise ValueError('Branch policy qualification dispatched a non-observation')
        if time.time() >= job['deadline']:
            break
        after = subject(backend.api(path, job=job, read_only=True))
        if after['node_id'] != original_node:
            raise ValueError('The live draft identity changed during inspection')
        if not all(method == 'GET' or (method == 'POST' and url == '/graphql')
                   for method, url, _ in observations):
            raise ValueError('Branch policy qualification dispatched a non-observation')
        if time.time() >= job['deadline']:
            break
        if before != after:
            print(f'Live draft revision changed during policy observation (attempt {attempt}/{max_attempts}); discarding that attempt')
            continue
        if revision_error is not None:
            raise revision_error
        classic = [code for _, url, code in observations if url == root + '/branches/main/protection']
        active = [code for _, url, code in observations if url == root + '/rules/branches/main']
        graphql = [code for _, url, code in observations if url == '/graphql']
        checks = {
            'same_live_draft_before_and_after': before == after,
            'observed_graphql': bool(graphql) and all(code == 200 for code in graphql),
            'observed_active_rules': bool(active) and all(code == 200 for code in active),
            'classic_access_denied': bool(classic) and all(code in (403, 404) for code in classic),
            'publication_withheld_for_policy': withheld,
            'only_observations': True,
        }
        if not all(checks.values()):
            raise ValueError(f'Incomplete policy qualification: {checks}, classic={classic}, active={active}')
        return before, checks, classic, active, graphql
    raise ValueError('No stable live draft revision observed within the qualification allowance')


def qualify():
    sys.path.insert(0, str(ROOT / 'gateway'))
    from v14.engineering_backend import GitHubEngineeringBackend
    from v14.engineering_check_inventory import PublicationPolicyUnavailable, require_current_draft
    from v14.package import validate_package

    if not os.environ.get('GATEWAY_ENGINEERING_GITHUB_TOKEN'):
        raise ValueError('A read-only installation is required')
    subprocess.run(['git', 'diff', '--quiet', 'HEAD', '--', 'gateway', str(Path(__file__).relative_to(ROOT))], cwd=ROOT, check=True)
    revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    validate_package(ROOT / 'gateway')
    backend = GitHubEngineeringBackend(SimpleNamespace())
    # The read-only installation has no mutation permission. This job also has
    # no operation journal, mutation binding or admitted implementation scope.
    job = {'id': 'branch-policy-observation', 'revision': 1, 'state': 'CI', 'deadline': time.time() + 150,
           'request': {'repository': REPOSITORY, 'base': 'main', 'branch': BRANCH, 'scope': 'read'},
           'data': {'pr': PULL}}
    before, checks, classic, active, graphql = observe_stable_draft(backend, job, require_current_draft, PublicationPolicyUnavailable)
    return {'scenario': 'Withhold publication when protection is unavailable', 'end_to_end_status': 'PASSED',
            'source_revision': revision, 'repository': REPOSITORY, 'pull': PULL, 'base': 'main', 'branch': BRANCH,
            'head_sha': before['head_sha'], 'base_sha': before['base_sha'], 'checks': checks,
            'environment': 'Linux packaged Gateway publication gate with authenticated read-only GitHub GraphQL and REST',
            'scope': 'Live PR selection through the production pre-dispatch decision and re-observation of the same draft.',
            'qualifier_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
            'gateway_manifest_sha256': hashlib.sha256((ROOT / 'gateway/manifest-v14.json').read_bytes()).hexdigest(),
            'classic_http': classic, 'active_rules_http': active, 'graphql_http': graphql, 'promotion_dispatched': False}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(qualify(), indent=2) + '\n', encoding='utf-8')
