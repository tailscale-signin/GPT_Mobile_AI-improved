"""Installation ledger and dispatch for the bundled, data-only Gateway plugins.

Only stable IDs and enabled flags are written. There are no dynamic imports,
URLs, interpreters, model calls or executable paths in the installation format.
Desktop processes and both phone transports share the same transaction lock.
"""
from pathlib import Path
import json
import re
from time import sleep

from desktop.configuration import atomic_json
from desktop.control_store import ControlError
from desktop.plugin_catalog import CATALOG, PACKS
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock

MAX_INPUT = 16_384
MAX_OUTPUT = 65_536


def acquire_plugin_lock(path):
    """Wait briefly for a simultaneous PC or phone action, before reading any state."""
    folder = path.parent
    # Only retry acquiring ownership. Never replay authorization, a write or a tool call.
    # The 315 ms budget also covers a brief Windows rename conflict in another writer.
    for delay in (0, .005, .01, .02, .04, .08, .16):
        if delay:
            sleep(delay)
        # Recheck after waiting. A path may have changed since the previous attempt.
        if any(entry.is_symlink() for entry in (folder.parent, folder, path, folder / '.gateway-v14.lock')):
            raise ValueError
        lock = StateDirectoryLock(path)
        try:
            lock.acquire()
            return lock
        except StateDirectoryAlreadyOwned:
            continue
    raise StateDirectoryAlreadyOwned('Plugin state is in use')


def _read(path):
    if path.is_symlink() or path.exists() and not path.is_file():
        raise ValueError
    try:
        with path.open('rb') as stream:
            raw = stream.read(65537)
    except FileNotFoundError:
        return {}
    if len(raw) > 65536:
        raise ValueError
    def unique(pairs):
        if len(dict(pairs)) != len(pairs):
            raise ValueError
        return dict(pairs)

    data = json.loads(raw, object_pairs_hook=unique)
    if (not isinstance(data, dict) or set(data) != {'version', 'installed'}
            or type(data['version']) is not int or data['version'] != 1
            or not isinstance(data['installed'], dict)
            or len(data['installed']) > 512
            or any(not re.fullmatch('[a-z0-9][a-z0-9_.-]{0,79}', key) or type(flag) is not bool
                   for key, flag in data['installed'].items())):
        raise ValueError
    # Keep IDs unknown to this release on disk when rolling back. Only
    # the current in-package catalogue can grant executable operations.
    return data['installed']


def _listing(installed, root, *, paired_rows=None, offline_only=False):
    from v14.paired_plugins import listings
    return {
        'version': 1,
        'plugins': [
            dict(id=key, title=tool.title, description=tool.description,
                 category=tool.category, example=tool.example,
                 state='available' if key not in installed else 'enabled' if installed[key] else 'disabled')
            for key, tool in CATALOG.items()
        ] + ([] if offline_only else list(listings(root, rows=paired_rows))),
        'packs': list(PACKS.values())
    }


def _run(key, text):
    if not isinstance(text, str):
        raise ControlError('invalid_plugin_input', 400, 'Enter text to run this plugin.')
    try:
        if len(text.encode('utf-8')) > MAX_INPUT:
            raise ControlError('plugin_input_too_large', 413, 'Shorten the input to 16 KiB or less.')
        if not text.strip() or '\0' in text:
            raise ValueError
        output = CATALOG[key].run(text)
        if len(output.encode('utf-8')) > MAX_OUTPUT:
            raise ControlError('plugin_output_too_large', 413, 'The result exceeds 64 KiB. Try a smaller input.')
        if '\0' in output:
            raise ValueError
    except (ValueError, ArithmeticError, LookupError, RecursionError, TypeError, OSError):
        # Parser messages can echo the caller's input, including secrets.
        raise ControlError('invalid_plugin_input', 422, 'Check the input format. Use the example as a guide.') from None
    return {'version': 1, 'id': key, 'output': output}


def plugins(root, command, *, owner=None, authorize=None, offline_scope=None):
    """Owner installs and private-network offline tools have separate installation records."""
    if not isinstance(command, dict):
        raise ControlError('invalid_plugin_command')
    action, key = command.get('action'), command.get('id')
    paired = isinstance(key, str) and key.startswith('paired.')
    offline = offline_scope is not None
    if offline and (paired or not re.fullmatch('[0-9a-f]{64}', offline_scope) or owner is not None):
        raise ControlError('invalid_plugin_command')
    if paired and action == 'run':
        # Never hold an installation lock during a provider request.
        from v14.paired_plugins import run_owner
        return run_owner(root, command, owner, authorize)
    if command and not paired and (
            action not in ('install_pack', 'install', 'remove', 'enable', 'disable', 'run')
            or not isinstance(key, str) or key not in (PACKS if action == 'install_pack' else CATALOG)
            or set(command) != ({'action', 'id', 'input'} if action == 'run' else {'action', 'id'})):
        raise ControlError('invalid_plugin_command', 400, 'Select a plugin or pack from this Gateway.')

    folder = Path(root) / 'data' / ('offline-tools-' + offline_scope if offline else 'plugins')
    path = folder / 'installed.json'
    lock = None
    try:
        lock = acquire_plugin_lock(path)
        installed = _read(path)
        if paired:
            # Acquire the catalog lock before committing, so contention
            # cannot turn a completed install into a "busy" response.
            from v14.paired_plugins import state
            # state() already verified the committed ledger. A further read
            # could report an error after a successful change.
            rows = state(root, command, owner=owner, authorize=authorize)
            return _listing(installed, root, paired_rows=rows)
        if authorize:
            authorize()
        if not command:
            return _listing(installed, root, offline_only=offline)
        original = installed.copy()
        if action in ('install', 'install_pack'):
            # Installing a collection never overrides a manual disable.
            for item in PACKS[key]['plugins'] if action == 'install_pack' else (key,):
                installed.setdefault(item, True)
        elif action == 'remove':
            installed.pop(key, None)
        elif key not in installed:
            raise ControlError('plugin_not_installed', 409, 'Install this plugin before using it.')
        elif action == 'run':
            if not installed[key]:
                raise ControlError('plugin_disabled', 409, 'Enable this plugin before using it.')
            return _run(key, command['input'])
        else:
            installed[key] = action == 'enable'
        if len(installed) > 512:
            raise ValueError
        # Validate the other half of the catalog under this same lock. A
        # damaged public ledger must not turn a completed install into a 503.
        listing = _listing(installed, root, offline_only=offline)
        if original != installed:
            atomic_json(path, {'version': 1, 'installed': installed}, retry_windows_sharing=True)
            if _read(path) != installed:
                raise ValueError
        return listing
    except StateDirectoryAlreadyOwned:
        raise ControlError('plugins_busy', 409, 'Another plugin action is running. Refresh in a moment.') from None
    except (OSError, ValueError, RecursionError):
        raise ControlError('plugin_storage_unavailable', 503,
                           'Check Gateway storage and refresh the installed list before retrying.') from None
    finally:
        if lock is not None:
            lock.release()


def install_offline_tools(app, config, root, gateway_id):
    """Private Open Network peers can select bundled pure functions for their address only."""
    import asyncio
    import hashlib
    from fastapi import Request
    from fastapi.responses import JSONResponse
    from v14.identity import private_tool_peer

    if config.mode != 'open_network' or not root:
        return

    def execute(peer, raw):
        identity = gateway_id()
        if not identity:
            raise ControlError('gateway_unavailable', 503)
        scope = hashlib.sha256(f'offline-tools-v1|{identity}|{peer}'.encode()).hexdigest()
        command = {}
        if raw is not None:
            def unique(pairs):
                if len(pairs) != len(dict(pairs)):
                    raise ValueError
                return dict(pairs)
            body = json.loads(raw, object_pairs_hook=unique)
            if not isinstance(body, dict) or set(body) != {'scope', 'command'} or not body['command']:
                raise ValueError
            if body['scope'] != scope:
                raise ControlError('plugin_target_changed', 409)
            command = body['command']
        result = plugins(root, command, offline_scope=scope)
        return {'scope': scope, 'result': result}

    async def handle(request: Request):
        peer = private_tool_peer(request.scope)
        principal = request.state.principal
        if (not peer or principal.id != 'network:shared' or 'tools' not in principal.scopes or
                request.url.query or 'authorization' in request.headers):
            return JSONResponse({'error': 'private_peer_required'}, status_code=403)
        try:
            raw = bytearray()
            async for part in request.stream():
                if len(raw) + len(part) > 128 * 1024:
                    raise ControlError('plugin_input_too_large', 413)
                raw.extend(part)
            if request.method == 'GET' and raw:
                raise ValueError
            return await asyncio.to_thread(execute, peer, raw if request.method == 'POST' else None)
        except ControlError as error:
            return JSONResponse({'error': error.code}, status_code=error.status)
        except (ValueError, TypeError, RecursionError):
            return JSONResponse({'error': 'invalid_plugin_command'}, status_code=400)

    for prefix in ('', '/v1'):
        app.add_api_route(prefix + '/gateway/tools/offline-plugins', handle, methods=['GET', 'POST'])
