"""Bounded UTF-8 commits in fresh bare repositories, followed by one leased push.

No repository file is checked out or executed. Credentials exist only in the
specific Git child's environment and match the fixed provider repository URL.
"""
import base64
import hashlib
import os
from pathlib import Path
import re
import shutil
import tempfile
import time

from desktop.repository_validation import git_prefix, run
from v14.engineering_backend import blob_sha, safe_path
from v14.engineering_secret_scan import require_safe_publication
from v14.repository_provider_access import ProviderAccessError


SHA = re.compile(r'[a-f0-9]{40}')
MAX_CANDIDATE_BYTES = 128 * 1024 * 1024
MAX_TOTAL_BYTES = 256 * 1024 * 1024


def changes(request):
    rows = request.get('changes')
    message = request.get('message')
    if (not isinstance(rows, list) or not 1 <= len(rows) <= 20 or not isinstance(message, str)
            or not message.strip() or len(message.encode()) > 4096 or '\0' in message):
        raise ProviderAccessError('PROVIDER_CHANGES_INVALID', 400)
    seen, total = set(), 0
    for row in rows:
        if not isinstance(row, dict) or set(row) != {'path', 'content', 'expected_blob_sha'}:
            raise ProviderAccessError('PROVIDER_CHANGES_INVALID', 400)
        try:
            path = safe_path(row['path'])
        except ValueError:
            raise ProviderAccessError('PROVIDER_CHANGES_INVALID', 400) from None
        if any(part.casefold() == '.git' for part in path.split('/')) or path in seen:
            raise ProviderAccessError('PROVIDER_CHANGES_INVALID', 400)
        seen.add(path)
        expected = row['expected_blob_sha']
        if expected is not None and (not isinstance(expected, str) or not SHA.fullmatch(expected)):
            raise ProviderAccessError('PROVIDER_CHANGES_INVALID', 400)
        content = row['content']
        if content is None:
            if expected is None:
                raise ProviderAccessError('PROVIDER_CHANGES_INVALID', 400)
        elif not isinstance(content, str) or '\0' in content:
            raise ProviderAccessError('PROVIDER_CHANGES_INVALID', 400)
        else:
            total += len(content.encode())
    if total > 65536:
        raise ProviderAccessError('PROVIDER_CHANGES_TOO_LARGE', 400)
    return require_safe_publication(rows, message)


def remote_url(row):
    host = 'bitbucket.org' if row['provider'] == 'bitbucket' else 'gitlab.com'
    return 'https://' + host + '/' + row['repository'] + '.git'


def git_environment(root, row, token=None):
    # Do not forward ambient providers, proxies, Git overrides or user config.
    env = {name: os.environ[name] for name in ('PATH', 'SYSTEMROOT', 'SYSTEMDRIVE', 'WINDIR', 'TEMP', 'TMP')
           if name in os.environ}
    env.update(HOME=str(root), XDG_CONFIG_HOME=str(root), GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull,
               GIT_TERMINAL_PROMPT='0', GCM_INTERACTIVE='never', GIT_NO_REPLACE_OBJECTS='1', GIT_NO_LAZY_FETCH='1',
               GIT_ATTR_NOSYSTEM='1', GIT_LFS_SKIP_SMUDGE='1', GIT_LITERAL_PATHSPECS='1',
               GIT_AUTHOR_NAME='Gateway provider worker', GIT_AUTHOR_EMAIL='gateway@localhost',
               GIT_COMMITTER_NAME='Gateway provider worker', GIT_COMMITTER_EMAIL='gateway@localhost')
    if token is not None:
        username = 'x-token-auth' if row['provider'] == 'bitbucket' else 'oauth2'
        header = 'Authorization: Basic ' + base64.b64encode((username + ':' + token).encode()).decode()
        env.update(GIT_CONFIG_COUNT='1', GIT_CONFIG_KEY_0='http.' + remote_url(row) + '.extraheader', GIT_CONFIG_VALUE_0=header)
    return env


class NativeProviderCandidate:
    def __init__(self, root, row, token, guard, *, runner=None):
        self.root, self.row, self._token, self.guard = Path(root), row, token, guard
        self.runner, self.git = runner or run, shutil.which('git')
        if not self.git:
            raise ProviderAccessError('PROVIDER_GIT_REQUIRED', 412)
        self.until = time.monotonic() + 120
        self.last_disk_check = 0
        self.temporary = None

    def __enter__(self):
        for path in (self.root, *self.root.parents):
            if path.is_symlink() or hasattr(path, 'is_junction') and path.is_junction():
                raise ProviderAccessError('PROVIDER_WORKSPACE_UNAVAILABLE', 503)
        self.root.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.temporary = tempfile.TemporaryDirectory(prefix='provider-', dir=self.root)
        self.work = Path(self.temporary.name)
        self.repository = self.work / 'candidate.git'
        self.empty_tree = self.work / 'empty-work-tree'
        self.empty_tree.mkdir()
        self.prefix = git_prefix(self.git) + ['-c', 'http.proxy=', '-c', 'http.sslVerify=true',
                      '-c', 'fetch.recurseSubmodules=false', '-c', 'pack.windowMemory=16m',
                      '--no-replace-objects', '--git-dir=' + str(self.repository)]
        try:
            self.is_set()
            self.call(['init', '--bare', '--quiet', str(self.repository)])
        except BaseException:
            self.temporary.cleanup()
            raise
        return self

    def __exit__(self, *_args):
        self.temporary.cleanup()

    def is_set(self):
        self.guard()
        if time.monotonic() >= self.until:
            raise ProviderAccessError('PROVIDER_GIT_DEADLINE', 503)
        if time.monotonic() - self.last_disk_check > .2:
            self.last_disk_check = time.monotonic()
            total, current = 0, 0
            for directory, _, files in os.walk(self.root, followlinks=False):
                parent = Path(directory)
                for name in files:
                    path = parent / name
                    try:
                        size = path.lstat().st_size
                    except FileNotFoundError:
                        continue  # A disjoint finished candidate can retire concurrently.
                    total += size
                    if path.is_relative_to(self.work):
                        current += size
                    if total > MAX_TOTAL_BYTES or current > MAX_CANDIDATE_BYTES:
                        raise ProviderAccessError('PROVIDER_GIT_STORAGE_LIMIT', 503)
            if shutil.disk_usage(self.root).free < MAX_CANDIDATE_BYTES:
                raise ProviderAccessError('PROVIDER_GIT_STORAGE_LIMIT', 503)
        return False

    def call(self, args, *, network=False, raw=False, maximum=1024 * 1024):
        self.is_set()
        result = self.runner(self.prefix + args, env=git_environment(self.work, self.row, self._token if network else None),
                             timeout=max(.1, self.until - time.monotonic()), cancel=self,
                             credential_admission=self.guard if network else None,
                             label='Provider Git operation', raw_output=raw, maximum=maximum)
        self.is_set()
        return result

    def build(self, request):
        changes(request)
        if self._token in request['message'] or any(self._token in row['path'] or self._token in (row['content'] or '')
                                                   for row in request['changes']):
            raise ProviderAccessError('PROVIDER_GENERATED_CREDENTIAL', 400)
        parent = request['commit_sha']
        self.call(['fetch', '--quiet', '--depth=1', '--no-tags', '--no-recurse-submodules', remote_url(self.row), parent], network=True)
        if self.call(['rev-parse', '--verify', parent + '^{commit}']) != parent:
            raise ProviderAccessError('PROVIDER_COMMIT_CHANGED', 409)
        original_tree = self.call(['rev-parse', '--verify', parent + '^{tree}'])
        self.call(['read-tree', parent])
        for index, change in enumerate(request['changes']):
            path = change['path']
            raw = self.call(['ls-tree', '-z', '--full-tree', parent, '--', path], raw=True)
            mode, observed = '100644', None
            if raw:
                if not raw.endswith(b'\0') or raw.count(b'\0') != 1:
                    raise ProviderAccessError('PROVIDER_SOURCE_IDENTITY_CHANGED', 409)
                metadata, name = raw[:-1].split(b'\t', 1)
                mode, kind, observed = metadata.decode('ascii').split(' ')
                if name.decode() != path or kind != 'blob' or mode not in {'100644', '100755'}:
                    raise ProviderAccessError('PROVIDER_SOURCE_IDENTITY_CHANGED', 409)
            if observed != change['expected_blob_sha']:
                raise ProviderAccessError('PROVIDER_SOURCE_IDENTITY_CHANGED', 409)
            if change['content'] is None:
                # Git requires a work-tree declaration for this index-only
                # removal even though no repository file is checked out.
                self.call(['--work-tree=' + str(self.empty_tree), 'update-index', '--force-remove', '--', path])
            else:
                file = self.work / ('blob-' + str(index))
                file.write_text(change['content'], encoding='utf-8', newline='')
                blob = self.call(['hash-object', '-w', '--no-filters', str(file)])
                if blob != blob_sha(change['content']):
                    raise ProviderAccessError('PROVIDER_SOURCE_IDENTITY_CHANGED', 409)
                self.call(['update-index', '--add', '--cacheinfo', mode + ',' + blob + ',' + path])
        tree = self.call(['write-tree'])
        if tree == original_tree or not SHA.fullmatch(tree):
            raise ProviderAccessError('PROVIDER_EMPTY_CHANGE', 409)
        message = self.work / 'commit-message'
        message.write_text(request['message'], encoding='utf-8', newline='')
        candidate = self.call(['commit-tree', tree, '-p', parent, '-F', str(message)])
        if not SHA.fullmatch(candidate) or self.call(['rev-parse', candidate + '^']) != parent:
            raise ProviderAccessError('PROVIDER_CANDIDATE_INVALID', 409)
        return {'candidate_sha': candidate, 'candidate_tree_sha': tree,
                'changes_sha256': hashlib.sha256(json_changes(request).encode()).hexdigest()}

    def push(self, branch, expected, candidate, before_dispatch):
        self.guard()
        before_dispatch()
        self.guard()
        ref = 'refs/heads/' + branch
        self.call(['push', '--atomic', '--porcelain', '--force-with-lease=' + ref + ':' + expected,
                   remote_url(self.row), candidate + ':' + ref], network=True)


def json_changes(request):
    import json
    return json.dumps(request['changes'], sort_keys=True, separators=(',', ':'), ensure_ascii=True)
