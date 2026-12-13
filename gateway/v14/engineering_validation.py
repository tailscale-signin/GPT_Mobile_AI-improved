"""Host-approved, isolated pre-publication validation. No model-selected shell commands."""
from contextlib import contextmanager
from contextvars import ContextVar
import hashlib
import json
import os
from pathlib import Path
import queue
import re
import signal
import shutil
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor, as_completed

from v14 import build_reports
from v14.workspace_resources import GIB, WorkspaceCapacityError, host_pool, lane as resource_lane


_validation_cancel = ContextVar('validation_cancel', default=None)
_validation_deadline = ContextVar('validation_deadline', default=None)
MAX_SOURCE_ARCHIVE_BYTES = 128 * 1024 * 1024
MAX_SOURCE_EXPANDED_BYTES = 256 * 1024 * 1024
MAX_SOURCE_MEMBERS = 100000

# Windows attaches this trusted, blocked supervisor to its Job object before
# releasing the gate. Git cannot create children in the Popen/AssignProcess gap.
NATIVE_CHILD_GATE = (
    'import os,subprocess,sys,time\n'
    'gate=sys.argv[1]; deadline=time.monotonic()+15\n'
    'while not os.path.isfile(gate):\n'
    ' if time.monotonic()>=deadline: raise SystemExit(125)\n'
    ' time.sleep(.01)\n'
    'raise SystemExit(subprocess.call(sys.argv[2:]))\n'
)


@contextmanager
def cancellation_scope(cancel, deadline=None):
    token = _validation_cancel.set(cancel)
    deadline_token = _validation_deadline.set(deadline)
    try:
        yield
    finally:
        _validation_cancel.reset(token)
        _validation_deadline.reset(deadline_token)


def _checkout_relative_parts(relative, *, allow_trailing_separator=False):
    """Parse a portable repository-relative path before joining it to a checkout."""
    separator = chr(92)
    if (not isinstance(relative, str) or not relative or chr(0) in relative
            or relative.startswith(('/', separator)) or separator in relative or ':' in relative):
        return None
    candidate = relative[:-1] if allow_trailing_separator and relative.endswith('/') else relative
    parts = candidate.split('/')
    if not candidate or any(part in {'', '.', '..'} for part in parts):
        return None
    for part in parts:
        normalized = part.rstrip(' .')
        if (not normalized or normalized != part or normalized in {'.', '..'}
                or normalized.casefold() == '.git'):
            return None
    return parts

def _report_path(checkout, relative):
    """A report names one file in the disposable checkout, never a linked target."""
    root = Path(checkout).resolve()
    parts = _checkout_relative_parts(relative)
    if parts is None:
        raise ValueError('Unsafe acceptance report path')
    path = root
    for part in parts:
        path /= part
        # Reject symlink ancestors even when they point back inside the checkout:
        # removing the declared output must never remove another named file.
        if path.is_symlink() or (hasattr(path, 'is_junction') and path.is_junction()):
            raise ValueError('Acceptance report cannot traverse a filesystem link')
    if not path.resolve().is_relative_to(root):
        raise ValueError('Acceptance report escaped the isolated checkout')
    return path

def prepare_behavior_reports(coverage, checkout):
    """Invalidate declared outputs before their command, including tracked reports."""
    for relative in sorted({item['report_path'] for item in coverage}):
        path = _report_path(checkout, relative)
        if path.exists() and not path.is_file():
            raise ValueError('Acceptance report output must be a regular file')
        # Unlink only this declared file; never recursively remove report directories.
        path.unlink(missing_ok=True)


def capture_behavior_reports(coverage, checkout):
    """Snapshot the mapped cases immediately after the command has stopped.

    Later commands may overwrite or reuse a report path. Their output must not
    change the evidence already attributed to an earlier command.
    """
    wanted = {}
    for item in coverage:
        wanted.setdefault(item['report_path'], set()).add(item['case_id'])
    reports = {}
    for relative, names in wanted.items():
        try:
            path = _report_path(checkout, relative)
            if not path.is_file() or path.stat().st_size > build_reports.ACCEPTANCE_BYTES:
                raise ValueError('Report unavailable')
            with path.open('rb') as stream:
                reports[relative] = build_reports.snapshot(stream, names, check_cancellation)
        except (InterruptedError, TimeoutError):
            raise
        except (OSError, ValueError):
            reports[relative] = {'cases': {}, 'sha256': None}
    return reports


def named_test_results(command):
    """Only named cases in freshly captured reports can attest an individual test."""
    cases = []
    for snapshot in command.get('report_snapshots', {}).values():
        report_hash = snapshot.get('sha256')
        if not re.fullmatch(r'[a-f0-9]{64}', str(report_hash)):
            continue
        for case, status in snapshot.get('cases', {}).items():
            if status in {'PASSED', 'FAILED', 'SKIPPED'}:
                cases.append(dict(name=case, status=status, report_sha256=report_hash))
    return dict(case_results=cases[:32], case_results_truncated=len(cases) > 32)


def behavior_receipts(coverage, results, source_sha, image):
    """Only a mapped command's fresh report snapshot can verify its behavior cases."""
    evidence = []
    indexed = {item.get('command_index', index): item for index, item in enumerate(results)}
    for item in coverage:
        if item['command_index'] not in indexed:
            continue
        observed = indexed[item['command_index']]
        key = item['report_path']
        report = observed.get('report_snapshots', {}).get(key, {})
        status = report.get('cases', {}).get(item['case_id'], 'UNAVAILABLE')
        if observed['exit_code'] != 0 and status == 'PASSED':
            status = 'FAILED'
        evidence.append({'requirement_id': item['requirement_id'], 'kind': 'behavior_test', 'name': item['case_id'],
            'scope': 'behavior', 'status': status, 'observed_at_ms': int(time.time() * 1000), 'image': image,
            'report_sha256': report.get('sha256'), 'test_case': item['case_id'], 'report_path': key,
            'command_sha256': hashlib.sha256(json.dumps(observed['command']).encode()).hexdigest(),
            'output_sha256': observed['output_sha256'], 'exit_code': observed['exit_code'], 'source_sha': source_sha})
    return evidence


def patch_identity(head, changes):
    return hashlib.sha256(json.dumps([head, changes], sort_keys=True, separators=(',', ':')).encode()).hexdigest()


class CheckoutBudget:
    """Observe the entire disposable bind mount, including files not retained as outputs.

    Sampling stops oversized commands through normal container cleanup. This
    is a watchdog, not a filesystem quota against instantaneous writes.
    """
    def __init__(self, path, limit):
        self.path = path
        self.limit = limit
        self.next_sample = 0
        self.peak = 0
        self.samples = 0

    def check(self, *, force=False):
        if not force and time.monotonic() < self.next_sample:
            return
        pending, total, entries = [self.path], 0, 0
        try:
            if shutil.disk_usage(self.path).free < 256 * 1024 * 1024:
                raise WorkspaceCapacityError('VALIDATION_VOLUME_LOW')
            while pending:
                directory = pending.pop()
                if directory.is_symlink() or getattr(directory, 'is_junction', lambda: False)():
                    continue
                try:
                    with os.scandir(directory) as children:
                        for item in children:
                            entries += 1
                            if entries > 500000:
                                raise WorkspaceCapacityError('VALIDATION_CHECKOUT_ENTRIES', retryable=False)
                            try:
                                info = item.stat(follow_symlinks=False)
                            except FileNotFoundError:
                                continue
                            total += max(info.st_size, getattr(info, 'st_blocks', 0) * 512)
                            if total > self.limit:
                                raise WorkspaceCapacityError('VALIDATION_CHECKOUT_BYTES', retryable=False)
                            if item.is_dir(follow_symlinks=False):
                                pending.append(Path(item.path))
                except FileNotFoundError:
                    if directory == self.path:
                        raise
            self.peak = max(total, self.peak)
            self.samples += 1
            self.next_sample = time.monotonic() + 2
        except OSError:
            raise WorkspaceCapacityError('VALIDATION_VOLUME_UNOBSERVED') from None

    @contextmanager
    def monitor(self):
        self.check(force=True)
        token = _checkout_budget.set(self)
        try:
            yield
            self.check(force=True)
        finally:
            _checkout_budget.reset(token)


_checkout_budget = ContextVar('validation_checkout_budget', default=None)


def check_cancellation():
    cancel, deadline = _validation_cancel.get(), _validation_deadline.get()
    if cancel is not None and cancel.is_set():
        raise InterruptedError('Approved validation command cancelled')
    if deadline is not None and time.time() >= deadline:
        raise TimeoutError('Engineering job deadline exhausted before validation launch')
    if budget := _checkout_budget.get():
        budget.check()


def run_bounded(argv, cwd, timeout, maximum=4 * 1024 * 1024, destination=None, *, stdin=subprocess.DEVNULL,
                isolate_git_config=False):
    check_cancellation()
    from v14.validation_host import command
    with command(argv) as approved:
        return _run_bounded(approved, cwd, timeout, maximum, destination, stdin=stdin,
                            isolate_git_config=isolate_git_config)


def _run_bounded(argv, cwd, timeout, maximum=4 * 1024 * 1024, destination=None, *, stdin=subprocess.DEVNULL,
                 isolate_git_config=False):
    started = time.monotonic()
    output = bytearray()
    total = 0
    digest = hashlib.sha256()
    environment = {'PATH': os.defpath, 'HOME': str(cwd), 'LANG': 'C.UTF-8'}
    if isolate_git_config:
        # A source checkout can contain .gitconfig. It must not become a global
        # configuration just because this credential-free child uses it as HOME.
        # Only this fixed environment is available, never caller-supplied values.
        environment.update(GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull,
                           GIT_ATTR_NOSYSTEM='1', GIT_NO_REPLACE_OBJECTS='1',
                           GIT_NO_LAZY_FETCH='1', GIT_TERMINAL_PROMPT='0', GCM_INTERACTIVE='never')
    # Windows needs SystemRoot to initialize runtime DLLs, including Winsock.
    # Keep the environment otherwise isolated from host credentials and hooks.
    if os.name == 'nt' and os.environ.get('SystemRoot'):
        environment['SystemRoot'] = os.environ['SystemRoot']
    check_cancellation()
    from desktop import windows_job
    from v14.workspace_git_retention import current_owner
    physical_owner = current_owner() if isolate_git_config else None
    physical_receipt = physical_owner.process_started() if physical_owner else None
    process_job = None
    process = None
    gate_directory = None
    try:
        process_job = windows_job.create() if isolate_git_config else None
        command = argv
        if isolate_git_config and os.name == 'nt':
            gate_directory = tempfile.TemporaryDirectory(prefix='gateway-native-child-')
            gate = Path(gate_directory.name) / 'attached'
            command = [sys.executable, '-I', '-c', NATIVE_CHILD_GATE, str(gate), *argv]
        process = subprocess.Popen(command, cwd=cwd, stdin=stdin, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   env=environment, start_new_session=isolate_git_config and os.name != 'nt',
                                   creationflags=subprocess.CREATE_NO_WINDOW if isolate_git_config and os.name == 'nt' else 0)
        if isolate_git_config:
            windows_job.attach(process_job, process)
            if gate_directory is not None:
                gate.write_bytes(b'ATTACHED')
    except BaseException:
        windows_job.close(process_job)
        if process is not None:
            if isolate_git_config and os.name != 'nt':
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            elif process.poll() is None:
                process.kill()
            process.wait(timeout=10)
        if gate_directory is not None:
            gate_directory.cleanup()
        if physical_owner:
            physical_owner.process_retired(physical_receipt)
        raise
    # Windows selectors accept sockets, not subprocess pipes. A bounded reader
    # also lets the deadline run while the child is silent or emits no newline.
    blocks = queue.Queue(maxsize=2)
    stopped = threading.Event()

    def send(value):
        while not stopped.is_set():
            try:
                blocks.put(value, timeout=.05)
                return
            except queue.Full:
                pass

    def read_output():
        try:
            while not stopped.is_set():
                block = process.stdout.read1(8192)
                send(block)
                if not block:
                    break
        except Exception as failure:
            send(failure)
        finally:
            process.stdout.close()

    reader = threading.Thread(target=read_output, name='validation-output', daemon=True)
    reader.start()
    try:
        while True:
            check_cancellation()
            remaining = timeout - (time.monotonic() - started)
            if remaining <= 0:
                raise TimeoutError('Approved validation command exceeded its deadline')
            try:
                block = blocks.get(timeout=min(.25, remaining))
            except queue.Empty:
                continue
            if isinstance(block, Exception):
                raise block
            if not block:
                break
            if total + len(block) > maximum:
                raise ValueError('Validation output exceeded its byte budget')
            total += len(block)
            digest.update(block)
            if destination is not None:
                destination.write(block)
            output.extend(block)
            del output[:-16000]
        # EOF does not mean the child exited. Keep observing the job's stop
        # and deadline while a command that closed its output is still alive.
        while True:
            check_cancellation()
            remaining = max(0, timeout - (time.monotonic() - started))
            try:
                code = process.wait(timeout=min(.25, remaining))
                break
            except subprocess.TimeoutExpired as failure:
                check_cancellation()
                if time.monotonic() - started >= timeout:
                    raise TimeoutError('Approved validation command exceeded its deadline') from failure
        return {'exit_code': code, 'elapsed_ms': round((time.monotonic() - started) * 1000),
                'output_sha256': digest.hexdigest(), 'output_bytes': total,
                'output_tail': output[-16000:].decode('utf-8', 'replace')}
    finally:
        stopped.set()
        if isolate_git_config:
            # Git can spawn a merge or rebase child. Its physical workspace
            # owner outlives every descendant, not just the initiating process.
            windows_job.close(process_job)
            if os.name != 'nt':
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
        if process.poll() is None:
            process.kill()
            process.wait(timeout=10)
        # The reader owns the pipe. Do not close it under a blocked read: an
        # inherited pipe may stay open until container cleanup kills descendants.
        reader.join(timeout=10 if isolate_git_config else .25)
        if gate_directory is not None:
            gate_directory.cleanup()
        if isolate_git_config and reader.is_alive():
            raise RuntimeError('The native Git process tree did not retire its output owner')
        if physical_owner:
            physical_owner.process_retired(physical_receipt)


class ValidationPolicyError(ValueError):
    """Closed admission category; never includes the configured host path or policy content."""
    def __init__(self, state, message):
        super().__init__(message)
        self.state = state


def load_policy(repository, *, policy_path=None):
    """One parser shared by admission and execution; host policy is never model-selected."""
    if policy_path is None:
        policy_path = os.getenv('GATEWAY_ENGINEERING_VALIDATION_POLICY', '')
    if not policy_path:
        raise ValidationPolicyError('NOT_CONFIGURED', 'Configure an approved repository mirror, immutable container image and command list before admission')
    policy_file = Path(policy_path)
    if not policy_file.is_file() or policy_file.stat().st_size > 65536:
        raise ValidationPolicyError('MISSING_OR_OVERSIZED', 'Validation policy is missing or oversized')
    document = json.loads(policy_file.read_text(encoding='utf-8-sig'))
    if not isinstance(document, dict):
        raise ValidationPolicyError('INVALID_DOCUMENT', 'Validation policy must be a repository mapping')
    policy = document.get(repository.lower())
    if not isinstance(policy, dict):
        raise ValidationPolicyError('REPOSITORY_UNCONFIGURED', 'Repository has no host-approved validation policy')
    return validate_policy_entry(policy)


def validate_policy_entry(policy, *, allow_unprepared_image=False):
    from v14.github_origins import GitHubOrigins
    GitHubOrigins.from_endpoint(policy.get('github_host'))
    if type(policy.get('compound_acceptance', False)) is not bool:
        raise ValueError('Compound acceptance requires an explicit boolean host setting')
    if type(policy.get('remote_profile_checks', False)) is not bool:
        raise ValueError('The host must explicitly enable checks requested by paired profiles')
    mirror = Path(policy['mirror']).resolve()
    image = policy.get('image', '')
    commands = policy.get('commands')
    if not (allow_unprepared_image is True and image == '') and not re.fullmatch(r'[A-Za-z0-9./:_-]+@sha256:[a-f0-9]{64}', image):
        raise ValueError('Validation image must be pinned by digest')
    if not isinstance(commands, list) or not 1 <= len(commands) <= 10 or any(not isinstance(command, list) or not command or len(command) > 32 or any(not isinstance(arg, str) or not arg or len(arg) > 1024 or '\0' in arg for arg in command) for command in commands):
        raise ValueError('Validation commands must be a bounded host-approved argv list')
    from v14.workspace_hooks import settings as hook_settings
    hook_settings(policy, commands)
    groups = policy.get('parallel_command_groups', [])
    if not isinstance(groups, list) or len(groups) > 5:
        raise ValueError('Parallel validation groups exceed their host-approved bound')
    occupied = set()
    for group in groups:
        if (not isinstance(group, list) or not 2 <= len(group) <= len(commands) or
                any(type(index) is not int or not 0 <= index < len(commands) for index in group) or
                group != list(range(group[0], group[0] + len(group))) or occupied.intersection(group)):
            raise ValueError('Parallel validation groups must contain distinct contiguous command indexes')
        occupied.update(group)
    from v14.dependency_update_policy import settings as dependency_settings
    dependency_settings(policy, commands)
    coverage = policy.get('acceptance_map', [])
    if not isinstance(coverage, list) or len(coverage) > 256:
        raise ValueError('Host acceptance coverage exceeds its bound')
    for item in coverage:
        if not isinstance(item, dict) or set(item) != {'requirement_id', 'case_id', 'command_index', 'scope', 'report_path'} or item['scope'] != 'behavior' or type(item['command_index']) is not int or not 0 <= item['command_index'] < len(commands) or any(not isinstance(item[key], str) or not 1 <= len(item[key]) <= 200 for key in ('requirement_id', 'case_id', 'report_path')):
            raise ValueError('Host acceptance coverage must identify an exact behavior case and approved command')
        if _checkout_relative_parts(item['report_path']) is None:
            raise ValueError('Acceptance report must be a bounded checkout-relative path')
    from v14.engineering_release_checks import contract
    contract(policy.get('post_merge'), len(commands))
    from v14.engineering_acceptance import producers
    producers(policy)
    from v14 import workspace_environment
    setup_commands, public_env, _ = workspace_environment.read(policy)
    prepared = policy.get('prepared_environment')
    if setup_commands and not prepared and not allow_unprepared_image:
        raise ValueError('Prepare the custom setup commands before activating validation')
    if prepared is not None:
        if (not isinstance(prepared, dict) or prepared.get('base_image') != image or
                not re.fullmatch(r'sha256:[a-f0-9]{64}', str(prepared.get('image_id'))) or
                not re.fullmatch(r'[a-f0-9]{40}', str(prepared.get('source_sha')))):
            raise ValueError('Prepared environment does not match its approved source and base image')
        if (setup_commands or prepared.get('recipe_sha256')) and workspace_environment.recipe_id(setup_commands, public_env) != prepared.get('recipe_sha256'):
            raise ValueError('Prepare the changed custom setup before validation')
        image = prepared['image_id']
    return policy, mirror, image, commands, coverage


def _validation_workers(job):
    if job.get('request', {}).get('execution_mode') != 'full':
        return 1
    plan = job.get('data', {}).get('integration_batch')
    controls = plan.get('controls', {}) if isinstance(plan, dict) else {}
    workers = controls.get('local_validation_workers', 1) if isinstance(controls, dict) else 1
    if type(workers) is not int or not 1 <= workers <= 4:
        raise ValueError('The retained Full Batch validation worker limit is invalid')
    return workers


def checkout_container_user():
    # Linux bind mounts retain numeric owners. The host must be able to read
    # reports and remove private build-cache directories after the run.
    uid = os.geteuid() if sys.platform.startswith('linux') else 65534
    return f'{uid or 65534}:65534'


def materialize_checkout(job, mirror, changes, root, cancel):
    """Materialize a pinned Git archive with deterministic Linux EOL defaults.

    Explicit versioned .gitattributes export/EOL rules remain honored. Host or
    mirror defaults must not rewrite ordinary source or explicit raw/binary bytes.
    """
    # Compression reduces tar header/padding overhead within the transport allowance without
    # excluding tracked source or increasing any transport/expanded-content bound.
    # Pin Git's internal compressor: a mirror's tar filter must not select a shell command.
    head = job['data']['head_sha']
    archive = root / 'source.tar.gz'
    with archive.open('wb') as output, cancellation_scope(cancel, job.get('deadline')):
        archive_result = run_bounded(['git', '-c', 'tar.tar.gz.command=git archive gzip',
                                     '-c', 'core.autocrlf=false', '-c', 'core.eol=lf',
                                     '--git-dir=' + str(mirror), 'archive', '--format=tar.gz', head],
                                    root, 60, MAX_SOURCE_ARCHIVE_BYTES, output)
    if archive_result['exit_code'] != 0:
        raise ValueError('Pinned revision is not available in the approved repository mirror')
    checkout = root / 'checkout'
    checkout.mkdir()
    with cancellation_scope(cancel, job.get('deadline')), tarfile.open(archive, mode='r:gz') as source:
        members = []
        expanded_bytes = 0
        for member in source:
            check_cancellation()
            expanded_bytes += member.size
            # Check each header before decoding the next payload. A small compressed
            # archive cannot defer expansion/member admission until getmembers ends.
            if len(members) >= MAX_SOURCE_MEMBERS or expanded_bytes > MAX_SOURCE_EXPANDED_BYTES:
                raise ValueError('Expanded repository exceeds the validation budget')
            is_directory = member.isdir()
            parts = _checkout_relative_parts(member.name, allow_trailing_separator=is_directory)
            if parts is None or not (member.isfile() or is_directory):
                raise ValueError('Validation archive contains an unsafe path or link')
            members.append(member)
        def admitted_members():
            for member in members:
                check_cancellation()
                yield member
        source.extractall(checkout, members=admitted_members(), filter='data')
    for change in changes:
        parts = _checkout_relative_parts(change['path'])
        if parts is None:
            raise ValueError('Unsafe patch path')
        target = checkout.joinpath(*parts)
        if change['content'] is None:
            target.unlink()
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(change['content'].encode('utf-8'))
            if change.get('mode') in {'100755', '100644'}:
                target.chmod(int(change['mode'][-3:], 8))
    return checkout


def validate(job, changes, cancel=None, *, command_index=None, artifacts=None, retain_output=None, retain_build_output=None,
             dependency_update_id=None):
    from v14.engineering_validation_resources import current_owner
    resource_owner = job.get('_validation_resource_owner') or current_owner()
    if resource_owner is not None and callable(getattr(resource_owner, 'for_validation', None)):
        resource_owner = resource_owner.for_validation(job)
    if resource_owner is not None:
        job = dict(job, _validation_resource_owner=resource_owner)
    try:
        return _validate(job, changes, cancel, command_index=command_index, artifacts=artifacts,
                         retain_output=retain_output, retain_build_output=retain_build_output,
                         dependency_update_id=dependency_update_id)
    except WorkspaceCapacityError as error:
        return {'status': 'BLOCKED', 'patch_identity': patch_identity(job['data']['head_sha'], changes),
                'source_sha': job['data']['head_sha'], 'reason': str(error),
                'resource_admission': {'reason_code': error.reason, 'retryable': error.retryable,
                                       'resource_ids': resource_owner.resource_ids() if callable(getattr(resource_owner, 'resource_ids', None)) else []},
                'complete_validation': False}


def remove_validation_container(name, identity):
    """Retire only the private container labeled for this physical lease.

    A zero-byte successful inventory proves absence even when a previous create
    or remove reply was lost. Missing cidfiles and transport errors never do.
    """
    from v14.validation_host import command as host_command, environment as host_environment
    if name != 'gpt-validation-' + identity or not re.fullmatch('[0-9a-f]{32}', identity):
        return False
    try:
        with tempfile.TemporaryDirectory(prefix='validation-retirement-') as root:
            def execute(argv):
                with host_command(['docker', *argv]) as approved:
                    return subprocess.run(approved, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                          stderr=subprocess.DEVNULL, timeout=10, check=False, env=host_environment(root))
            # Names are generated locally and matched exactly. Labels protect
            # against accidental name reuse; cleanup cannot adopt another job.
            rows = execute(['ps', '-aq', '--no-trunc', '--filter', 'name=^/' + name + '$'])
            if rows.returncode != 0 or len(rows.stdout) > 4096:
                return False
            value = rows.stdout.strip().decode('ascii')
            if not value:
                return True
            if not re.fullmatch('[a-f0-9]{64}', value):
                return False
            label = execute(['inspect', '--format', '{{index .Config.Labels "gpt.validation"}}', value])
            if label.returncode != 0 or label.stdout.strip().decode('ascii') != identity:
                return False
            return execute(['rm', '-f', value]).returncode == 0
    except (OSError, ValueError, UnicodeError, subprocess.SubprocessError):
        return False


def _validate(job, changes, cancel=None, *, command_index=None, artifacts=None, retain_output=None, retain_build_output=None,
              dependency_update_id=None):
    identity = patch_identity(job['data']['head_sha'], changes)
    try:
        policy, mirror, image, commands, coverage = load_policy(job['request']['repository'])
        from v14.github_origins import require_policy_origin
        require_policy_origin(policy, job['request'])
    except (OSError, ValueError, KeyError, TypeError):
        return {'status': 'BLOCKED', 'patch_identity': identity, 'reason': 'Repository validation policy is unavailable or invalid; repair the host policy before continuing'}
    admitted_policy = job['data'].get('admission', {}).get('policy_sha256')
    if admitted_policy and admitted_policy != hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest():
        return {'status': 'BLOCKED', 'patch_identity': identity, 'reason': 'The host validation contract changed after admission; review the new policy before a new job'}
    if command_index is not None and (type(command_index) is not int or not 0 <= command_index < len(commands)):
        raise ValueError('Select an existing approved validation command')
    from v14 import dependency_update_policy
    dependency_recipes = dependency_update_policy.settings(policy, commands)
    if dependency_update_id is not None and (dependency_update_id not in dependency_recipes or
            command_index != dependency_recipes[dependency_update_id]['resolver_index']):
        raise ValueError('Dependency generation requires one exact host-approved resolver')
    dependency_by_index = {recipe['resolver_index']: recipe for recipe in dependency_recipes.values()}
    generated_dependencies = []
    selected = list(range(len(commands))) if command_index is None else [command_index]
    selected_coverage = [item for item in coverage if item['command_index'] in selected]
    head = job['data']['head_sha']
    if not re.fullmatch('[a-f0-9]{40}', head):
        raise ValueError('Validation needs an exact source revision')
    timeout = min(1800, max(1, int(policy.get('timeout_seconds', 600))), max(1, job.get('deadline', time.time() + 1800) - time.time()))
    results = []
    workers = _validation_workers(job)
    parallel_groups = policy.get('parallel_command_groups', []) if workers > 1 and command_index is None else []
    groups_by_start = {group[0]: group for group in parallel_groups}
    resource_owner = job.get('_validation_resource_owner')
    if resource_owner is not None and (not callable(getattr(resource_owner, 'container_started', None)) or
                                       not callable(getattr(resource_owner, 'container_finished', None))):
        raise ValueError('Validation needs the original host resource owner.')
    if resource_owner is None and '_execution_lease' in job:
        raise WorkspaceCapacityError('VALIDATION_RESOURCE_OWNER_UNAVAILABLE', retryable=False)
    with tempfile.TemporaryDirectory(prefix='engineering-validation-') as directory:
        root = Path(directory)
        checkout = materialize_checkout(job, mirror, changes, root, cancel)
        dependency_baseline = {name: dependency_update_policy.snapshot(checkout, recipe)
                               for name, recipe in dependency_recipes.items()}
        generated_lockfiles = dependency_recipes[dependency_update_id]['lockfiles'] if dependency_update_id else ()
        if artifacts:
            if (not isinstance(artifacts, dict) or len(artifacts) > 8
                    or any(not isinstance(name, str) or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,103}', name)
                           or not isinstance(raw, bytes) or len(raw) > 128 * 1024 * 1024 for name, raw in artifacts.items())
                    or sum(map(len, artifacts.values())) > 256 * 1024 * 1024):
                raise ValueError('Invalid bounded release artifact inputs')
            artifact_root = checkout / '.gateway-artifacts'
            artifact_root.mkdir()  # A source path cannot impersonate downloaded artifacts.
            for name, raw in artifacts.items():
                (artifact_root / name).write_bytes(raw)
        # The unprivileged container can modify this disposable checkout only.
        root.chmod(0o755)
        for path in [checkout, *checkout.rglob('*')]:
            path.chmod(0o777 if path.is_dir() or path.stat().st_mode & 0o111 else 0o666)
        from v14.workspace_environment import read as read_environment
        _, public_env, limits = read_environment(policy)
        def run_command(index, command, command_checkout):
            budget = CheckoutBudget(command_checkout, limits['checkout_gib'] * GIB)
            command_coverage = [item for item in coverage if item['command_index'] == index]
            from v14 import workspace_outputs
            output_patterns = workspace_outputs.patterns(policy) if retain_build_output else ()
            baseline = workspace_outputs.files(command_checkout, output_patterns)
            dependency_recipe = dependency_by_index.get(index)
            dependency_before = dependency_update_policy.snapshot(command_checkout, dependency_recipe) if dependency_recipe else None
            prepare_behavior_reports(command_coverage, command_checkout)
            with cancellation_scope(cancel, job.get('deadline')):
                check_cancellation()
            memory_gib = limits['memory_gib'] if policy.get('workspace_environment') or policy.get('prepared_environment') else 2
            reservation = host_pool.acquire(memory_bytes=memory_gib * GIB, cpus=limits['cpus'], lane=resource_lane(job),
                                            timeout=min(30, max(.001, job.get('deadline', time.time() + timeout) - time.time())),
                                            cancelled=lambda: cancel is not None and cancel.is_set())
            container_name = 'gpt-validation-' + reservation.id
            cidfile = root / ('container-' + str(index))
            argv = ['docker', 'run', '--rm', '--pull=never', '--cidfile=' + str(cidfile),
                    '--name=' + container_name, '--label=gpt.validation=' + reservation.id, '--network=none', '--cap-drop=ALL',
                    '--security-opt=no-new-privileges', '--read-only', '--pids-limit=256' if policy.get('prepared_environment') else '--pids-limit=128',
                    '--memory=' + str(memory_gib) + 'g', '--cpus=' + format(reservation.cpu_millis / 1000, '.3f'),
                    '--cpu-shares=' + str(256 if reservation.lane == 'background' else 1024), '--user=' + checkout_container_user(),
                    '--tmpfs=/tmp:rw,nosuid,nodev,size=2g' if policy.get('prepared_environment') else '--tmpfs=/tmp:rw,nosuid,nodev,size=512m', '--mount=type=bind,source=' + str(command_checkout) + ',target=/workspace',
                    '--workdir=/workspace', '--env=HOME=/tmp', *['--env=' + k + '=' + v for k, v in (public_env | {'GITHUB_SHA': head}).items()], image, *command]
            registered, dispatched = False, False
            try:
                budget.check(force=True)
                budget.limit = host_pool.reserve_checkout(reservation, command_checkout, budget.peak, budget.limit)
                if resource_owner is not None:
                    # The shared host callback records the exact identity before
                    # Docker may see it; schedules and leased jobs use one hook.
                    resource_owner.container_started(reservation.id, container_name)
                    registered = True
                with cancellation_scope(cancel, job.get('deadline')), budget.monitor():
                    check_cancellation()
                    seconds = min(timeout, max(1, job.get('deadline', time.time() + timeout) - time.time()))
                    dispatched = True
                    if retain_output is None:
                        result = run_bounded(argv, root, seconds)
                    else:
                        with tempfile.TemporaryFile() as log:
                            result = run_bounded(argv, root, seconds, destination=log)
                            log.seek(0)
                            result['output_ref'] = retain_output(log)
            finally:
                retired = remove_validation_container(container_name, reservation.id) if dispatched else True
                if retired:
                    host_pool.release(reservation)
                else:
                    host_pool.defer_release(reservation, lambda: remove_validation_container(container_name, reservation.id))
                if registered:
                    resource_owner.container_finished(reservation.id, container_name, retired=retired, dispatched=dispatched)
            if not retired:
                raise WorkspaceCapacityError('VALIDATION_CLEANUP_UNCONFIRMED')
            result['resource_admission'] = dict(reservation.receipt(), checkout_requested_bytes=limits['checkout_gib'] * GIB,
                checkout_limit_bytes=budget.limit, checkout_enforcement='SAMPLED',
                checkout_peak_observed_bytes=budget.peak, checkout_samples=budget.samples)
            with cancellation_scope(cancel, job.get('deadline')):
                check_cancellation()
                if output_patterns:
                    result['build_outputs'] = workspace_outputs.capture(
                        command_checkout, output_patterns, baseline, retain_build_output, check=check_cancellation)
                if dependency_recipe and result['exit_code'] == 0:
                    dependency_after = dependency_update_policy.snapshot(command_checkout, dependency_recipe, require_locks=True)
                    resolution, generated = dependency_update_policy.observe(job, dependency_recipe, dependency_before,
                        dependency_after, generate=dependency_update_id == dependency_recipe['id'])
                    result['dependency_resolution'] = dict(resolution, patch_identity=identity)
                    generated_dependencies.extend(generated)
                if dependency_recipes:
                    result['dependency_candidate_integrity'] = [dependency_update_policy.candidate_integrity(
                        recipe, dependency_baseline[name], dependency_update_policy.snapshot(command_checkout, recipe),
                        source_sha=head, patch_identity=identity, allowed_lockfiles=generated_lockfiles)
                        for name, recipe in dependency_recipes.items()]
                snapshots = capture_behavior_reports(command_coverage, command_checkout)
                check_cancellation()
            return dict(result, command=command, command_index=index, report_snapshots=snapshots)

        index = 0
        while index < len(commands):
            if index not in selected:
                index += 1
                continue
            group = groups_by_start.get(index)
            if group and workers > 1:
                sandboxes = {}
                for group_index in group:
                    sandbox = root / ('parallel-checkout-' + str(group_index))
                    shutil.copytree(checkout, sandbox)
                    sandboxes[group_index] = sandbox
                group_results = {}
                with ThreadPoolExecutor(max_workers=min(workers, len(group)), thread_name_prefix='validation-suite') as pool:
                    pending = {pool.submit(run_command, group_index, commands[group_index], sandboxes[group_index]): group_index
                               for group_index in group}
                    for future in as_completed(pending):
                        group_index = pending[future]
                        group_results[group_index] = future.result()
                results.extend(group_results[group_index] for group_index in group)
                index += len(group)
                if any(item['exit_code'] != 0 for item in group_results.values()):
                    break
                continue
            result = run_command(index, commands[index], checkout)
            results.append(result)
            index += 1
            if result['exit_code'] != 0:
                break
        evidence = behavior_receipts(selected_coverage, results, head, image)
    passed = (len(results) == len(selected) and all(item['exit_code'] == 0 for item in results)
              and all(item.get('dependency_resolution', {}).get('status') != 'LOCKFILE_DRIFT' for item in results)
              and all(record['status'] != 'DEPENDENCY_INPUT_DRIFT' for item in results
                      for record in item.get('dependency_candidate_integrity', []))
              and len(evidence) == len(selected_coverage) and all(item['status'] == 'PASSED' for item in evidence))
    outcome = {'status': 'PASSED' if passed else 'FAILED',
            'scope': 'complete' if command_index is None else 'exploratory', 'complete_validation': command_index is None,
            'patch_identity': identity, 'source_sha': head, 'image': image, 'commands': results, 'network': 'disabled', 'device_tested': False,
            'validation_workers': workers, 'requirement_evidence': evidence}
    if dependency_update_id is not None:
        outcome['generated_dependency_changes'] = generated_dependencies if passed else []
    return outcome


def verify_full_validation(job, changes, result):
    """Recheck admitted commands and exact behavior case snapshots independently of the reviewer."""
    admitted = job['data'].get('admission', {}).get('policy_sha256')
    if not admitted:
        # No host contract exists on pre-admission records. Never manufacture
        # a qualification receipt for those records.
        if job['data'].get('admission', {}).get('ready'):
            raise ValueError('The admitted validation policy is missing')
        return None
    policy, _, image, commands, coverage = load_policy(job['request']['repository'])
    from v14.github_origins import require_policy_origin
    require_policy_origin(policy, job['request'])
    digest = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    head = job['data']['head_sha']
    if (admitted != digest or result.get('source_sha') != head or result.get('image') != image
            or result.get('network') != 'disabled' or result.get('scope') != 'complete'
            or result.get('status') != 'PASSED' or result.get('complete_validation') is not True
            or result.get('patch_identity') != patch_identity(head, changes)):
        raise ValueError('Complete validation does not match the admitted policy and exact candidate')
    rows = result.get('commands')
    if not isinstance(rows, list) or len(rows) != len(commands):
        raise ValueError('Incomplete approved validation command inventory')
    for index, row in enumerate(rows):
        if (not isinstance(row, dict) or type(row.get('command_index')) is not int or row['command_index'] != index
                or row.get('command') != commands[index] or type(row.get('exit_code')) is not int or row['exit_code'] != 0
                or not re.fullmatch('[a-f0-9]{64}', str(row.get('output_sha256')))):
            raise ValueError('Approved command completion evidence changed')
    from v14.dependency_update_policy import verify_result as verify_dependencies
    verify_dependencies(policy, commands, rows, source_sha=head, patch_identity=result['patch_identity'])
    observed = behavior_receipts(coverage, rows, head, image)
    claimed = result.get('requirement_evidence')
    if not isinstance(claimed, list) or len(claimed) != len(observed):
        raise ValueError('Incomplete validation case inventory')
    verified = set()
    for actual, saved in zip(observed, claimed):
        if (actual['status'] != 'PASSED' or not re.fullmatch('[a-f0-9]{64}', str(actual['report_sha256']))
                or not isinstance(saved, dict)
                or any(saved.get(key) != value for key, value in actual.items() if key != 'observed_at_ms')):
            raise ValueError('Named test did not pass against its approved report snapshot')
        verified.add((actual['requirement_id'], actual['name']))
    for requirement in job['request'].get('acceptance', []):
        if requirement.get('type', 'SOURCE_CHANGE') in ('SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION'):
            expected = requirement.get('evidence') or [{'kind': 'behavior_test', 'name': requirement['id']}]
            if any(item.get('kind') != 'behavior_test' or (requirement['id'], item.get('name')) not in verified for item in expected):
                raise ValueError('Original acceptance test is missing from the approved validation results')
    return {'schema': 'gateway.full-validation.v1', 'policy_sha256': digest, 'source_sha': head,
            'patch_identity': result['patch_identity'], 'command_count': len(rows), 'case_count': len(observed),
            'command_outputs_sha256': hashlib.sha256(json.dumps([r['output_sha256'] for r in rows]).encode()).hexdigest(),
            'report_sha256': hashlib.sha256(json.dumps([r['report_sha256'] for r in observed]).encode()).hexdigest(),
            'producer': 'HOST_VALIDATION', 'completion_authority': False}
