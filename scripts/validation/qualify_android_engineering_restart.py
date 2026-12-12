"""Observe an accepted engineering task through Android process death on a selected test device.

Open the job's chat and leave the device unlocked. The qualifier reads the paired
Gateway and stops and reopens only the selected app. It never submits a job.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from qualify_connected_chat import digest
from qualify_device_performance import installed_apks


def task_snapshot(client, args, owner):
    command = client.command(args.command)
    if (command.get('command_id') != args.command or command.get('conversation_id') != args.conversation
            or command.get('job_kind') != 'engineering' or command.get('detach_safe') is not True):
        raise ValueError('ORIGINAL_ENGINEERING_COMMAND_UNAVAILABLE')
    job = client.engineering_job(command['job_id'])
    history = client.read(args.conversation)
    conversation = history['conversation']
    originals = [m for m in history['messages'] if m.get('role') == 'user' and m.get('command_id') == args.command]
    if (any(job.get(k) != command.get(k) for k in ('command_id', 'conversation_id', 'job_id'))
            or any(job.get(k) != owner[k] or command.get(k) != owner[k] for k in ('gateway_id', 'principal_id'))
            or job.get('chat_id') != args.room or job.get('model') != args.model or job.get('detach_safe') is not True
            or conversation.get('conversation_id') != args.conversation or conversation.get('history_complete') is not True
            or len(originals) != 1 or type(job.get('revision')) is not int or not job.get('message')):
        raise ValueError('ORIGINAL_TASK_BINDING_MISMATCH')
    original = originals[0]
    objective = original['content'].strip()
    if (not original.get('message_id') or not objective or
            sum(m.get('role') == 'user' and m.get('content', '').strip() == objective for m in history['messages']) != 1):
        raise ValueError('OBJECTIVE_NOT_DISTINCT_IN_CHAT')
    identity = {key: job[key] for key in ('job_id', 'command_id', 'conversation_id', 'gateway_id', 'principal_id',
                                          'chat_id', 'model', 'repository', 'branch', 'base', 'task_scope', 'acceptance')}
    identity.update(objective=digest(objective), original_message=original['message_id'])
    return job, objective, digest(json.dumps(identity, sort_keys=True))


def visible_job(raw, package, objective, job):
    start, end = raw.find('<hierarchy'), raw.rfind('</hierarchy>')
    if start < 0 or end < start or len(raw) > 4_000_000 or '<!DOCTYPE' in raw:
        return False
    try:
        tree = ET.fromstring(raw[start:end + len('</hierarchy>')])
    except ET.ParseError:
        return False
    branch = job['repository'] + ' · ' + job['branch']
    message = job['message'].strip()
    displayed = {message, ' '.join(message.split()).strip(' ·|—-:.')}
    # The card renders one repository heading plus its objective and activity.
    # Collect rows bottom-up so an adjacent card cannot supply the activity.
    def visit(node):
        labels = {node.get(key, '').strip() for key in ('text', 'content-desc')} - {''}
        if (node.get('package') != package or node.get('password') == 'true'
                or node.get('class') == 'android.widget.EditText'):
            labels.clear()
        headings = sum(bool(re.fullmatch(r'[^ /]+/[^ /]+ · .+', label)) for label in labels)
        selected, goal, active = branch in labels, objective in labels, bool(displayed & labels)
        for child in node:
            matched, count, has_branch, has_goal, has_message = visit(child)
            if matched:
                return True, 0, False, False, False
            headings += count
            selected, goal, active = selected or has_branch, goal or has_goal, active or has_message
        return headings == 1 and selected and goal and active, headings, selected, goal, active
    return visit(tree)[0]


def app_processes(adb, package):
    lines = adb('shell', 'ps', '-A').splitlines()
    if not lines or not {'PID', 'NAME'} <= set(lines[0].split()):
        raise ValueError('PROCESS_INVENTORY_UNAVAILABLE')
    header = lines[0].split()
    processes = [row.split() for row in lines[1:] if row.strip()]
    if any(len(row) < len(header) for row in processes):
        raise ValueError('PROCESS_INVENTORY_INCOMPLETE')
    processes_by_name = {}
    for row in processes:
        name, pid = row[header.index('NAME')], row[header.index('PID')]
        if name == package or name.startswith(package + ':'):
            if not pid.isdigit() or name in processes_by_name:
                raise ValueError('PROCESS_IDENTITY_AMBIGUOUS')
            processes_by_name[name] = pid
    return processes_by_name


def qualify(args, client, adb, report):
    if args.room < 1 or not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+', args.package):
        raise ValueError('INVALID_INSTALL_OR_ROOM')
    if adb('get-state') != 'device' or adb('get-serialno') != args.serial:
        raise ValueError('SELECTED_DEVICE_UNAVAILABLE')
    owner = client.identity()
    artifact = installed_apks(adb, args.package)
    gateway_build = 'sha256:' + hashlib.sha256((ROOT / 'gateway/manifest-v14.json').read_bytes()).hexdigest()
    if client.request('GET', '/gateway/engineering/capabilities').get('server_build') != gateway_build:
        raise ValueError('GATEWAY_BUILD_MISMATCH')
    if artifact['apkSetSha256'] != args.expected_apk_set_sha256:
        raise ValueError('CANDIDATE_APK_MISMATCH')
    report['gateway_build'] = gateway_build
    component = args.package + '/dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity'
    report.update(device_sha256=digest(args.serial), apk_set_sha256=artifact['apkSetSha256'],
                  version_code=artifact['versionCode'], os_build_sha256=digest(adb('shell', 'getprop ro.build.fingerprint')))
    initial, objective, binding = task_snapshot(client, args, owner)

    def read_bound():
        job, _, identity = task_snapshot(client, args, owner)
        if identity != binding:
            raise ValueError('ORIGINAL_TASK_CHANGED')
        return job

    def visible(job):
        screen = adb('exec-out', 'uiautomator', 'dump', '/dev/tty')
        return visible_job(screen, args.package, objective, job)

    initial_processes = app_processes(adb, args.package)
    if args.package not in initial_processes or not visible(initial):
        raise ValueError('OPEN_THE_ORIGINAL_JOB_IN_CHAT')
    before = read_bound()
    active_states = {'PLAN', 'READ', 'IMPLEMENT', 'REVIEW', 'COMMIT', 'OPEN_PR', 'CI', 'PROMOTE', 'VERIFY'}
    if before['revision'] != initial['revision'] or before['state'] not in active_states:
        raise ValueError('ACTIVE_CHECKPOINT_NOT_OBSERVED')
    report.update(task_binding_sha256=binding, before_revision=before['revision'], before_state=before['state'])
    try:
        adb('shell', 'am', 'force-stop', args.package)
        if app_processes(adb, args.package):
            raise ValueError('PROCESS_STOP_NOT_OBSERVED')
        stopped = read_bound()
        if stopped['state'] not in active_states or stopped['revision'] < before['revision']:
            raise ValueError('JOB_NOT_ACTIVE_AFTER_STOP')
        report['stopped_revision'] = stopped['revision']
        deadline = time.monotonic() + args.wait_seconds
        while time.monotonic() < deadline:
            advanced = read_bound()
            if app_processes(adb, args.package):
                raise ValueError('APP_RESTARTED_BEFORE_PROGRESS')
            if advanced['state'] in {'FAILED', 'CANCELLED'}:
                raise ValueError('ORIGINAL_JOB_FAILED_WHILE_DETACHED')
            if (advanced['revision'] > stopped['revision'] and advanced['state'] in active_states | {'MERGE_READY', 'COMPLETED'}
                    and advanced['state'] != stopped['state']
                    and advanced['message'] != before['message']):
                break
            time.sleep(1)
        else:
            raise ValueError('NO_PHASE_ADVANCE_WHILE_STOPPED')
    finally:
        adb('shell', 'am', 'start', '-W', '-n', component, '--ei', 'chatRoomId', str(args.room))
    reloaded_processes = app_processes(adb, args.package)
    if args.package not in reloaded_processes or set(initial_processes.values()) & set(reloaded_processes.values()):
        raise ValueError('NEW_APP_PROCESS_UNCONFIRMED')
    report.update(detached_revision=advanced['revision'], detached_state=advanced['state'])
    deadline = time.monotonic() + args.wait_seconds
    while time.monotonic() < deadline:
        reopened = read_bound()
        if (reopened['revision'] >= advanced['revision'] and reopened['message'] != before['message']
                and reopened['state'] not in {'FAILED', 'CANCELLED'}
                and visible(reopened) and read_bound()['revision'] == reopened['revision']):
            if client.request('GET', '/gateway/engineering/capabilities').get('server_build') != gateway_build:
                raise ValueError('GATEWAY_BUILD_MISMATCH')
            if installed_apks(adb, args.package) != artifact:
                raise ValueError('INSTALLED_APP_CHANGED')
            report.update(reopened_revision=reopened['revision'], reopened_state=reopened['state'],
                          end_to_end_status='PASSED')
            return
        time.sleep(1)
    raise ValueError('FRESH_ORIGINAL_JOB_NOT_VISIBLE')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ('serial', 'conversation', 'command', 'model'):
        parser.add_argument('--' + field, required=True)
    parser.add_argument('--expected-apk-set-sha256', required=True, help='APK set digest from the selected candidate artifact')
    parser.add_argument('--package', default='dev.melo.gptmobile.improved')
    parser.add_argument('--room', type=int, required=True)
    parser.add_argument('--gateway-root', type=Path, required=True)
    parser.add_argument('--wait-seconds', type=int, default=120)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r'[a-f0-9]{64}', args.expected_apk_set_sha256):
        parser.error('Supply the SHA-256 digest of the selected APK set.')
    if not 1 <= args.wait_seconds <= 600:
        parser.error('Wait must be between one and 600 seconds.')

    def adb(*parts):
        return subprocess.check_output(['adb', '-s', args.serial, *parts], stderr=subprocess.DEVNULL, text=True,
                                       encoding='utf-8', errors='replace', timeout=45).strip()

    sys.path.insert(0, str(ROOT / 'gateway'))
    from desktop.conversation_client import Client

    result = dict(scenario='Terminate Android during work', environment='Selected Android device and paired Gateway',
                  source_revision=subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
                  qualifier_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(), end_to_end_status='BLOCKED')
    try:
        qualify(args, Client(args.gateway_root), adb, result)
    except Exception as error:
        reason = str(error)
        if reason in {'ORIGINAL_TASK_CHANGED', 'ORIGINAL_JOB_FAILED_WHILE_DETACHED', 'FRESH_ORIGINAL_JOB_NOT_VISIBLE'}:
            result['end_to_end_status'] = 'FAILED'
        result['reason'] = reason if re.fullmatch('[A-Z_]{1,80}', reason) else type(error).__name__
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    sys.exit(0 if result['end_to_end_status'] == 'PASSED' else 1)
