"""Two Android instrumentation processes per model. No repository data or provider keys."""
import hashlib
import json
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / 'gateway'), str(ROOT / 'scripts')]
from check_native_memory_smoke import check_instrumentation
from v14 import engineering_team as team
from v14.inference_budget import fit_engineering_payload
del sys.path[:2]

TEST = 'dev.chungjungsoo.gptmobile.data.github.UltraAgentLiveTest'
METHOD = 'everyNotebookReachesNativeInference'
RUNNER = 'dev.melo.gptmobile.improved.nativesmoke.test/androidx.test.runner.AndroidJUnitRunner'
REMOTE = '/data/local/tmp/ultra-agents'
MODELS = {
    'smol': ('Mungert/SmolLM2-135M-Instruct-GGUF/resolve/main/SmolLM2-135M-Instruct-q4_0.gguf',
             'a1dfdc8bc860f56fa6b55de2b5406990ee7e7611f25b8a349d220dce6ad7b269'),
    'qwen': ('Mungert/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/Qwen2.5-0.5B-Instruct-q4_0.gguf',
             '32f6f7ec659438377387f380b4d7709a5972dafa25363710fa01dfda1e5cb83c'),
}
INSTANCES = {**team.SPECIALISTS, **{key: key for key in ('lead', 'builder', 'reviewer', 'verifier')}}


def checkpoint(head, model, nonce):
    return dict(id=nonce, principal='android-test',
                request=dict(engineering_team_protocol=1, repository='test/isolated', branch='fixture',
                             model=model, memory_mode='SESSION_ONLY', acceptance=[{'id': 'one'}]),
                data=dict(head_sha=head, base_sha='0' * 40, permission_revision='test'))


def constrained_assignment(assignment, resumed):
    """Exercise production budget admission before either Android inference round."""
    evidence = dict(diff=['x' * 20000] * 5, engineering_assignment=assignment)
    if resumed:
        evidence['workspace_receipts'] = [dict(status='FAILED')]
    body = json.dumps(dict(objective='Inspect changes', evidence=evidence))
    request = dict(messages=[dict(role='user', content=body)], max_tokens=512)
    caps = dict(context_tokens=8192, max_output_tokens=2048, limits_verified=True)
    fitted, budget, report = fit_engineering_payload(request, caps, lambda p: (
        len(p['messages'][-1]['content'].encode()), 'CONSERVATIVE_UTF8_BOUND'))
    actual = json.loads(fitted['messages'][-1]['content'])['evidence'].get('engineering_assignment')
    if not report or not report['omissions'] or budget['output_tokens'] != 512 or actual != assignment:
        raise ValueError('Constrained request lost an agent assignment or completion reserve')
    return actual


def wave(job, previous=None):
    """Feed host-owned, per-instance receipt identities back after a simulated failed check."""
    if len(INSTANCES) != 12 or set(INSTANCES.values()) != set(team.ROLES) or len(team.ROLES) != 10:
        raise ValueError('Update the Android role matrix')
    if previous is not None and set(previous) != set(INSTANCES):
        raise ValueError('Partial or foreign checkpoint')
    assignments = {}
    for name, role in INSTANCES.items():
        if previous is None:
            team.record(job, name, role, 'WORKING')
        else:
            receipt = previous[name]['receipt']
            team.record(job, name, role, 'FAILED', event=receipt, refs=[receipt], index=1)
        assignments[name] = constrained_assignment(team.brief(job, name, role), previous is not None)
    return dict(head=job['data']['head_sha'], model=job['request']['model'], nonce=job['id'],
                phase=0 if previous is None else 1, assignments=assignments, rows=team.public(job))


def receipts(path, packet, previous=None):
    check_instrumentation(path, TEST, METHOD)
    result = {}
    rendered = set()
    for line in path.read_text().splitlines():
        prefix = 'INSTRUMENTATION_STATUS: ultra='
        if not line.startswith(prefix):
            continue
        nonce, model, phase, name, prompt, output, used, recall = line[len(prefix):].split('|')
        if ((nonce, model, phase) != (packet['nonce'], packet['model'], str(packet['phase']))
                or name not in INSTANCES or name in result or prompt in rendered
                or not re.fullmatch('fnv1a64:[0-9a-f]{16}', prompt)
                or not re.fullmatch('[0-9a-f]{64}', output) or not 1 <= int(used) <= 16):
            raise ValueError('Invalid, repeated or misplaced Android generation receipt')
        if recall != ('empty' if previous is None else previous[name]['receipt']):
            raise ValueError('Another agent or revision supplied this memory')
        if previous and prompt == previous[name]['prompt']:
            raise ValueError('Resumed native prompt did not change')
        rendered.add(prompt)
        result[name] = dict(prompt=prompt, tokens=int(used), receipt=hashlib.sha256(line.encode()).hexdigest())
    if set(result) != set(INSTANCES):
        raise ValueError('Missing per-instance Android inference receipts')
    return result


def adb(*args, timeout=90):
    return subprocess.run(['adb', *args], check=True, timeout=timeout, stdout=subprocess.PIPE, text=True).stdout


def exercise(model, root, evidence, head):
    location, sha = MODELS[model]
    weights = root / 'model.gguf'
    subprocess.run(['curl', '--fail', '--location', '--silent', '--show-error', '--retry', '3',
                    '--max-time', '150', '--proto', '=https', '-o', str(weights),
                    'https://huggingface.co/' + location], check=True, timeout=320)
    with weights.open('rb') as source:
        if hashlib.file_digest(source, 'sha256').hexdigest() != sha:
            raise ValueError('Unexpected test weights')
    adb('push', str(weights), REMOTE + '.gguf')
    job = checkpoint(head, model, secrets.token_hex(12))
    results = []
    previous = None
    for phase in range(2):
        packet = wave(job, previous)
        source = root / 'packet.json'
        source.write_text(json.dumps(packet))
        adb('push', str(source), REMOTE + '.json')
        log = evidence / f'ultra-{model}-{phase}.txt'
        log.write_text(adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', TEST + '#' + METHOD,
                           RUNNER, timeout=420))
        previous = receipts(log, packet, previous)
        results.append(previous)
        # Round-trip the actual host checkpoint and restart Android instrumentation.
        job = json.loads(json.dumps(job))
    return dict(model_sha256=sha, rounds=results)


def main():
    head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    evidence = ROOT / 'app/build/native-memory-smoke'
    evidence.mkdir(parents=True, exist_ok=True)
    summary = evidence / 'ultra-live.json'
    summary.unlink(missing_ok=True)
    observed = {}
    for model in MODELS:
        with tempfile.TemporaryDirectory() as root:
            try:
                observed[model] = exercise(model, Path(root), evidence, head)
            finally:
                adb('shell', 'rm', '-f', REMOTE + '.gguf', REMOTE + '.json')
    summary.write_text(json.dumps(dict(revision=head, observations=observed), indent=2))
    print(f'Ultra Android inference passed for {len(INSTANCES)} instances, 2 rounds, {len(observed)} models')


if __name__ == '__main__':
    main()
