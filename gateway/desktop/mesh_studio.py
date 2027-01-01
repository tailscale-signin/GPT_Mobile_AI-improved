"""3D Studio desktop bridge. The UI never receives a supervisor credential."""
import base64
import hashlib
import os
from pathlib import Path
import re
import uuid

from desktop.configuration import authority, control_host
from v14.mesh_catalog import BUNDLES, PACKS
from v14.mesh_comfy import FILENAME, MAX_INPUT, MAX_OUTPUT, UUID, valid_mesh_model

_EXTENSIONS = {'.glb', '.png', '.zip', '.fbx', '.blend', '.stl', '.3mf', '.usdz'}
_SUBMIT = {'model', 'operation', 'options', 'faces', 'seed', 'texture_size'}


def check(valid, message='Invalid 3D Studio command.'):
    if not valid:
        raise ValueError(message)


def _read(path, limit):
    check(not path.is_symlink() and path.is_file() and 0 < path.stat().st_size <= limit,
          'Choose a local, regular file within the 3D Studio file limit.')
    with path.open('rb') as stream:
        data = stream.read(limit + 1)
    check(0 < len(data) <= limit, '3D Studio file exceeds its size limit.')
    return data


def _handoff(root, transfer):
    check(isinstance(transfer, str) and re.fullmatch('[0-9a-f]{32}', transfer))
    return Path(root) / ('studio-3d-' + transfer + '.bin')


def _write_new(path, data):
    # A user-approved destination can never replace an existing file.
    with path.open('xb') as stream:
        try:
            stream.write(data)
            stream.flush()
        except OSError:
            stream.close()
            path.unlink(missing_ok=True)
            raise


def _verified(data, receipt):
    check(isinstance(receipt, dict) and receipt.get('bytes') == len(data)
          and hashlib.sha256(data).hexdigest() == receipt.get('sha256'),
          '3D file verification failed. Retry the transfer.')
    return data


def _valid_name(name):
    check(isinstance(name, str) and re.fullmatch(FILENAME, name) and '..' not in name
          and Path(name).suffix in _EXTENSIONS, 'The requested export is unavailable.')
    return name


def _package_path(args):
    if args.get('action') == 'bundles':
        check(set(args) == {'action'})
        return 'bundles'
    if args.get('action') in ('setup', 'pause-setup'):
        check(set(args) == {'action', 'model'} and isinstance(args['model'], str) and
              (args['model'] in BUNDLES or (args['model'] == 'all' and args['action'] == 'setup')))
        return 'bundles/' + args['model'] + ('/install' if args['action'] == 'setup' else '/pause')
    if args.get('action') == 'marketplace':
        check(set(args) == {'action'})
        return 'marketplace'
    if args.get('action') in ('install', 'pause'):
        check(set(args) == {'action', 'model'} and isinstance(args['model'], str) and args['model'] in PACKS)
        return 'marketplace/' + args['model'] + '/' + args['action']
    return None


def native_request(root, args, request):
    """Stage only user-selected bytes across the existing 32 KiB supervisor queue."""
    action = args.get('action')
    if action in ('save-dino', 'forget-dino'):
        from desktop import image_access
        if action == 'save-dino':
            check(set(args) == {'action', 'token'})
            image_access.save(root, args['token'], dino=True)
        else:
            check(set(args) == {'action'})
            image_access.forget(root, dino=True)
        return dict(saved=action == 'save-dino')
    if _package_path(args):
        return request(root, 'gateway-3d-studio', payload=dict(args))['result']
    if action in ('unreal-settings', 'unreal-save', 'unreal-test'):
        # These commands originate only in the native Windows UI. A phone never
        # chooses a port, enables the adapter or enters a host address.
        from desktop.configuration import atomic_json
        from v14.unreal_jobs import SETTINGS, settings
        from v14.image_comfy import ImageError
        directory = Path(root) / 'data'
        if action == 'unreal-save':
            check(set(args) == {'action', 'enabled', 'port'} and type(args['enabled']) is bool
                  and type(args['port']) is int and 1024 <= args['port'] <= 65535)
            atomic_json(directory / SETTINGS, dict(enabled=args['enabled'], port=args['port']),
                        retry_windows_sharing=True)
        else:
            check(set(args) == {'action'})
        if action == 'unreal-test':
            return request(root, 'gateway-3d-studio', payload=dict(args))['result']
        try:
            return settings(directory)
        except ImageError:
            raise ValueError('Check the Nexus Link settings in 3D Studio.') from None
    check(action in ('models', 'jobs', 'submit', 'read', 'save', 'cancel', 'forget'))
    fields = {'action'} if action in ('models', 'jobs') else {'action', 'id'}
    if action == 'submit':
        fields = fields | _SUBMIT | {'path'}
    check(set(args) <= fields)
    if 'id' in fields:
        check(isinstance(args.get('id'), str) and re.fullmatch(UUID, args['id']))
    if action == 'submit' and 'model' in args:
        check(args.get('operation') in ('smoke', 'generate') and valid_mesh_model(args['model']))
    if action == 'submit' and args.get('operation') == 'smoke':
        check(set(args) - {'model'} == {'action', 'operation', 'id'})
        return request(root, 'gateway-3d-studio', payload=dict(args))['result']
    payload = dict(args)
    transfer = uuid.uuid4().hex
    staged = _handoff(root, transfer)
    if action in ('submit', 'save'):
        payload['transfer'] = transfer
    try:
        if action == 'submit':
            path = payload.pop('path', None)
            check(isinstance(path, str) and 0 < len(path) <= 4096 and not path.startswith(('\\\\', '//'))
                  and '\x00' not in path, 'Select a local PNG or GLB file.')
            source = Path(path)
            extension = '.png' if args.get('operation') == 'generate' else '.glb'
            check(source.is_absolute() and source.suffix.lower() == extension and ':' not in path[2:],
                  'Choose a local ' + extension + ' file for this operation.')
            data = _read(source, MAX_INPUT)
            payload.update(bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
            _write_new(staged, data)
        result = request(root, 'gateway-3d-studio', payload=payload)['result']
        if action != 'save':
            return result
        name = _valid_name(result.get('name'))
        data = _verified(_read(staged, MAX_OUTPUT), result)
        folder = Path.home() / 'Documents' / 'NexusAI-3D'
        folder.mkdir(parents=True, exist_ok=True)
        check(not folder.is_symlink() and not getattr(folder, 'is_junction', lambda: False)(),
              'Use a regular NexusAI-3D folder in Documents.')
        target = folder / (args['id'][:8] + '-' + transfer[:8] + '-' + name)
        _write_new(target, data)
        return dict(path=str(target))
    finally:
        if action in ('submit', 'save'):
            staged.unlink(missing_ok=True)


def manager_request(supervisor, payload):
    """Forward fixed actions to the admitted runtime. No raw path or URL crosses the IPC boundary."""
    action = payload.get('action')
    package = _package_path(payload)
    check(package or action in ('models', 'jobs', 'read', 'submit', 'cancel', 'forget', 'save', 'unreal-test'))
    base = 'http://' + authority(control_host(supervisor.cfg), supervisor.cfg['port']) + '/gateway/3d/'
    kwargs = dict(headers={'X-Gateway-Management': supervisor.token, 'Accept-Encoding': 'identity'},
                  timeout=(2, 25), allow_redirects=False)
    if action == 'unreal-test':
        check(set(payload) == {'action'})
        response = supervisor.http.request('GET', base + 'unreal/status', **kwargs)
        if response.status_code == 200:
            status = response.json()
            return {key: status[key] for key in ('online', 'project', 'level', 'engine', 'selection')}
        return dict(online=False, reason={429: 'busy', 409: 'settings'}.get(response.status_code, 'offline'))
    path = 'models' if action == 'models' else 'jobs'
    body = None
    if package:
        path = package
        if action not in ('marketplace', 'bundles'):
            body = {}
    elif action not in ('models', 'jobs'):
        uid = payload.get('id')
        check(isinstance(uid, str) and re.fullmatch(UUID, uid))
        if action == 'submit' and payload.get('operation') == 'smoke':
            check(set(payload) - {'model'} == {'action', 'operation', 'id'})
            body = dict(id=uid, operation='smoke')
            if 'model' in payload:
                check(valid_mesh_model(payload['model']))
                body['model'] = payload['model']
        elif action == 'submit':
            staged = _handoff(supervisor.root, payload.get('transfer'))
            check(not staged.is_symlink() and staged.stat().st_nlink == 1)
            source = _verified(_read(staged, MAX_INPUT), payload)
            body = {k: v for k, v in payload.items() if k in _SUBMIT}
            body.update(id=uid, input=base64.b64encode(source).decode('ascii'))
        else:
            path += '/' + uid
            if action in ('cancel', 'forget'):
                path += '/' + action
                body = {}
    response = supervisor.http.request('GET' if body is None else 'POST', base + path, json=body, **kwargs)
    if package and response.status_code == 409:
        raise ValueError('Check for another model download on the PC and refresh 3D Studio.')
    check(response.status_code == 200, 'Gateway refused the 3D request. Check the file type, size and job settings.')
    value = response.json()
    if action != 'save':
        return value
    check(value.get('id') == uid and value.get('status') == 'completed' and len(value.get('artifacts', [])) == 1,
          'Wait for the selected 3D job to finish before saving.')
    receipt = value['artifacts'][0]
    name = _valid_name(receipt.get('name'))
    check(type(receipt.get('bytes')) is int and 0 < receipt['bytes'] <= MAX_OUTPUT)
    with supervisor.http.get(base + path + '/artifacts/' + name, stream=True, **kwargs) as download:
        check(download.status_code == 200)
        data = bytearray()
        for chunk in download.iter_content(65536):
            check(len(data) + len(chunk) <= receipt['bytes'])
            data.extend(chunk)
    _write_new(_handoff(supervisor.root, payload.get('transfer')), _verified(data, receipt))
    return receipt
