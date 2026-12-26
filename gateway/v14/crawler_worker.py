"""Host-managed disposable readers. Only verified local images may process captured bytes."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import threading
import time
import uuid

from v14.validation_host import command, environment


RECIPES = Path(__file__).resolve().parent.parent / 'crawler_worker'
FILES = ('Dockerfile', 'worker.py', 'article.cjs', 'package.json',
         'core.in', 'browser.in', 'documents.in', 'NOTICE.md',
         'core.lock', 'browser.lock', 'documents.lock', 'package-lock.json', 'build_pillow.py', 'pillow-build.lock')
PROFILES = {
    'core': ('scrapy', 'trafilatura', 'scrapling', 'readability', 'crawl4ai'),
    'browser': ('crawlee', 'playwright'),
    'documents': ('pdftotext', 'docling-parse', 'tesseract'),
}
IMAGE = re.compile(r'sha256:[0-9a-f]{64}')
_BODY_LIMIT = 2 * 1024 * 1024
_WORKERS = threading.BoundedSemaphore(2)
_HEAVY = threading.BoundedSemaphore(1)
_BUILD = threading.Lock()
_GUARD = threading.Lock()
_observations = {}


def _directory(root=None):
    home = root or os.environ.get('GATEWAY_DESKTOP_ROOT') or Path.home() / '.gptmobile'
    return Path(home) / 'data' / 'crawler-worker'


def _selection(directory, profile):
    try:
        path = directory / (profile + '.json')
        if not path.is_file() or path.is_symlink() or path.stat().st_size > 4096:
            return None
        saved = json.loads(path.read_bytes())
        if (isinstance(saved, dict) and saved.get('version') == 1 and saved.get('profile') == profile
                and isinstance(saved.get('imageId'), str) and IMAGE.fullmatch(saved['imageId'])):
            return saved['imageId']
    except (OSError, ValueError):
        pass
    return None


def _save(directory, profile, image):
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=directory, delete=False, mode='w', encoding='utf-8') as record:
        candidate = Path(record.name)
        json.dump({'version': 1, 'profile': profile, 'imageId': image}, record)
        record.flush()
        os.fsync(record.fileno())
    try:
        os.replace(candidate, directory / (profile + '.json'))
    finally:
        candidate.unlink(missing_ok=True)


def _report(profile, state, image=None):
    answer = {'ok': state == 'ready', 'profile': profile, 'state': state, 'engines': []}
    if image:
        answer['imageId'] = image
    if answer['ok']:
        answer['engines'] = list(PROFILES[profile])
    return answer


def _observe(profile, image, success):
    with _GUARD:
        _observations[profile] = (image, time.monotonic(), success)


def _recent(profile, image):
    with _GUARD:
        seen, when, success = _observations.get(profile, (None, 0, False))
    if image == seen and time.monotonic() - when < (120 if success else 15):
        return success
    return None


def readiness(root=None):
    """Never block capability reads on Docker. Installed and recently tested are distinct."""
    values = {}
    for profile in PROFILES:
        image = _selection(_directory(root), profile)
        recent = _recent(profile, image) if image else None
        state = ('not_prepared' if not image else 'installed' if recent is None else
                 'ready' if recent else 'unavailable')
        values[profile] = _report(profile, state, image)
    return {'ready': values['core']['ok'], 'profiles': values, 'browserReady': False,
            'offlineBrowserReady': values['browser']['ok'], 'network': 'none'}


def _args(profile, image, name, token):
    if profile not in PROFILES or not IMAGE.fullmatch(image):
        raise ValueError('Invalid worker identity')
    memory = '1g' if profile == 'core' else '2g'
    return ['docker', 'run', '--rm', '-i', '--name', name, '--label=gpt.crawler=' + token,
            '--pull=never', '--network=none', '--read-only', '--user=65534:65534',
            '--cap-drop=ALL', '--security-opt=no-new-privileges', '--pids-limit=128',
            '--cpus=1', '--memory=' + memory, '--memory-swap=' + memory,
            '--tmpfs=/tmp:rw,nosuid,nodev,noexec,size=256m,mode=1777',
            '--shm-size=128m', '--log-driver=none', '--init', image, profile]


def _invoke(profile, image, payload, deadline, cancelled):
    if cancelled() or time.monotonic() >= deadline:
        return None
    token = uuid.uuid4().hex
    name = 'gpt-crawler-' + token
    with command(_args(profile, image, name, token)) as argv, tempfile.TemporaryDirectory() as home:
        env = environment(home)
        proc = subprocess.Popen(argv, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                env=env, cwd=home, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        done = threading.Event()
        limit = 1024 * 1024
        captured = []

        def exchange():
            try:
                with proc.stdin:
                    proc.stdin.write(payload)
                with proc.stdout:
                    captured.append(proc.stdout.read(limit + 1))
            except (OSError, ValueError):
                pass
            finally:
                done.set()

        thread = threading.Thread(target=exchange, daemon=True)
        thread.start()
        clean = False
        try:
            while not done.wait(.05):
                if cancelled() or time.monotonic() >= deadline:
                    return None
            if not captured or len(captured[0]) > limit or cancelled() or time.monotonic() >= deadline:
                return None
            if proc.wait(timeout=max(.05, min(2, deadline - time.monotonic()))) != 0:
                return None
            clean = True
            return json.loads(captured[0])
        finally:
            if not clean:
                if proc.poll() is None:
                    proc.kill()
                proc.wait(timeout=2)
                # Stopping a Docker CLI can leave a daemon-owned container alive.
                with command(['docker', 'rm', '--force', name]) as remove:
                    subprocess.run(remove, cwd=home, env=env, timeout=3, stdin=subprocess.DEVNULL,
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            thread.join(timeout=.5)
            if not thread.is_alive():
                proc.stdin.close()
                proc.stdout.close()


def _verify(profile, image):
    challenge = uuid.uuid4().hex
    payload = json.dumps({'operation': 'probe', 'challenge': challenge}).encode()
    try:
        reply = _invoke(profile, image, payload, time.monotonic() + 40, lambda: False)
        ok = (isinstance(reply, dict) and reply.get('challenge') == challenge
              and reply.get('profile') == profile and reply.get('engines') == list(PROFILES[profile]))
    except (OSError, ValueError, subprocess.SubprocessError, RecursionError):
        ok = False
    _observe(profile, image, ok)
    return ok


def test_selected(profile, root=None):
    """Check only the selected, immutable image. A check never starts a build."""
    if profile not in PROFILES:
        return _report('unknown', 'unsupported_profile')
    image = _selection(_directory(root), profile)
    if not image:
        return _report(profile, 'not_prepared')
    return _report(profile, 'ready' if _verify(profile, image) else 'unavailable', image)


def probe(root=None):
    """Explicit desktop diagnostic for each installed image, including offline rendering."""
    for profile in PROFILES:
        test_selected(profile, root)
    return readiness(root)


def prepare(*, confirmed=False, profile='core', root=None, before_activate=None, on_testing=None):
    """Activate only after fixture checks and a fresh permission check for phone installs."""
    if profile not in PROFILES:
        return _report('unknown', 'unsupported_profile')
    if confirmed is not True:
        return _report(profile, 'approval_required')
    if not _BUILD.acquire(blocking=False):
        return _report(profile, 'busy')
    try:
        with tempfile.TemporaryDirectory(prefix='gateway-crawler-build-') as work:
            folder = Path(work)
            context = folder / 'recipe'
            context.mkdir()
            for name in FILES:
                source = RECIPES / name
                if not source.is_file() or source.is_symlink() or source.stat().st_size > 1024 * 1024:
                    return _report(profile, 'unavailable')
                (context / name).write_bytes(source.read_bytes())
            iid = folder / 'image.id'
            with command(['docker', 'build', '--platform=linux/amd64', '--target', profile,
                          '--iidfile', str(iid), str(context)]) as args:
                built = subprocess.run(args, env=environment(work), cwd=work, timeout=1800,
                                       stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                       stderr=subprocess.DEVNULL,
                                       creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            if built.returncode or not iid.exists() or iid.stat().st_size > 128:
                return _report(profile, 'build_failed')
            image = iid.read_text(encoding='ascii').strip()
            if on_testing is not None:
                on_testing()
            if not IMAGE.fullmatch(image) or not _verify(profile, image):
                return _report(profile, 'verification_failed')
            if before_activate is not None:
                before_activate()
            _save(_directory(root), profile, image)
            return _report(profile, 'ready', image)
    except (OSError, ValueError, subprocess.SubprocessError):
        return _report(profile, 'unavailable')
    finally:
        _BUILD.release()


def _validate(result, profile, image, digest):
    if not isinstance(result, dict) or result.get('artifactHash') != digest:
        return None
    text = result.get('text')
    engines = result.get('engines')
    links = result.get('links')
    title = result.get('title')
    backend = result.get('backend')
    if (not isinstance(text, str) or not text.strip() or len(text) > 60000 or not isinstance(title, str)
            or len(title) > 512 or not isinstance(links, list) or len(links) > 100
            or any(not isinstance(s, str) or len(s) > 2048 for s in links)
            or not isinstance(engines, list) or len(engines) > len(PROFILES[profile])
            or any(a not in PROFILES[profile] for a in engines) or backend not in engines
            or type(result.get('partial')) is not bool):
        return None
    return {'text': text, 'title': title, 'links': links, 'backend': 'docker.' + backend, 'engines': engines,
            'imageId': image, 'partial': result['partial'] or profile == 'browser',
            'artifactHash': digest, 'contentHash': hashlib.sha256(text.encode()).hexdigest()}


def extract(body: bytes, *, mime='text/html', url='', deadline=None, cancelled=lambda: False, render=False):
    """Only captured bytes cross stdin. Request metadata, credentials and state remain on the host."""
    if (os.environ.get('GATEWAY_AUTOMATIC', '1').lower() in ('0', 'false', 'off')
            or not isinstance(body, bytes) or not 0 < len(body) <= _BODY_LIMIT
            or mime not in ('text/html', 'application/xhtml+xml', 'application/pdf') or cancelled()):
        return None
    profile = 'documents' if mime == 'application/pdf' else 'browser' if render else 'core'
    image = _selection(_directory(), profile)
    if not image or _recent(profile, image) is False:
        return None
    stop = time.monotonic() + (25 if profile != 'core' else 12)
    if deadline is not None:
        stop = min(stop, deadline)
    if stop - time.monotonic() < .3:
        return None
    slot = _HEAVY if profile != 'core' else _WORKERS
    if not slot.acquire(blocking=False):
        return None
    try:
        payload = json.dumps({'operation': 'extract', 'data': base64.b64encode(body).decode('ascii')}).encode()
        digest = hashlib.sha256(body).hexdigest()
        result = _invoke(profile, image, payload, stop, cancelled)
        if cancelled() or time.monotonic() >= stop:
            return None
        if result is None:
            _observe(profile, image, False)
            return None
        validated = _validate(result, profile, image, digest)
        if validated:
            _observe(profile, image, True)
        return validated
    except (OSError, ValueError, subprocess.SubprocessError, RecursionError):
        _observe(profile, image, False)
        return None
    finally:
        slot.release()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description='Install or verify private Gateway crawler workers.')
    parser.add_argument('action', choices=['probe', 'prepare'])
    parser.add_argument('profile', nargs='?', default='core', choices=sorted(PROFILES))
    parser.add_argument('--confirm', action='store_true', help='Approve local image build and downloads')
    options = parser.parse_args()
    output = probe() if options.action == 'probe' else prepare(confirmed=options.confirm, profile=options.profile)
    print(json.dumps(output, indent=2))
    raise SystemExit(0 if output.get('ok', output.get('ready')) else 1)
