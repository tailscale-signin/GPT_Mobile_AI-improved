"""Validated local launcher settings; automatic ownership requires workstation opt-in."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import urlsplit


DEFAULT_SLEEP_IDLE_SECONDS = 300

_INT_MAX = 2**31 - 1
_CHOICES = {
    'reasoning': ('auto', 'on', 'off'),
    'reasoning_effort': ('default', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'),
    'flash_attn': ('auto', 'on', 'off'),
}
_SWITCHES = ('reasoning_preserve', 'models_autoload', 'jinja')
_INTEGERS = {
    'reasoning_budget': (-1, _INT_MAX),
    'kv_unified_per_slot': (1, _INT_MAX),
    'parallel': (-1, 64),
    'ctx_size': (0, _INT_MAX),
    'models_max': (1, 64),
    'sleep_idle_seconds': (0, _INT_MAX),
}
_PATHS = ('executable', 'model', 'models_dir', 'models_preset')
_KEYS = {*_CHOICES, *_SWITCHES, *_INTEGERS, *_PATHS, 'gpu_layers', 'fit_target', 'reasoning_budget_message',
         'use_gateway_startup', 'supervise_backend'}
_RESOURCES = {'gpu_layers', 'fit_target', 'parallel', 'kv_unified_per_slot'}


def _integer(key, value, low=0, high=_INT_MAX):
    if type(value) is not int or not low <= value <= high:
        raise ValueError(f'{key} must be an integer between {low} and {high}.')
    return value


def _local_path(key, value):
    if not isinstance(value, str) or not value.isprintable() or not Path(value).is_absolute():
        raise ValueError(f'{key} must be an absolute local path.')
    path = Path(value)
    if path.anchor.startswith(('\\\\', '//')) or not (path.is_dir() if key == 'models_dir' else path.is_file()):
        raise ValueError(f'{key} must point to an existing local {"directory" if key == "models_dir" else "file"}.')
    if key == 'executable' and path.name.lower() != ('llama-server.exe' if os.name == 'nt' else 'llama-server'):
        raise ValueError('Select the native llama-server executable.')
    return str(path)


def server_arguments(profile, backend):
    """Produce argv only from typed local settings and the desktop's validated origin."""
    origin = urlsplit(backend)
    if origin.scheme != 'http' or origin.hostname not in ('localhost', '127.0.0.1', '::1') or not origin.port:
        raise ValueError('Set the Gateway backend to a loopback HTTP address with an explicit port.')
    if not isinstance(profile, dict) or profile.keys() - _KEYS:
        raise ValueError('Unknown settings in data/llama-server.json.')
    if type(profile.get('use_gateway_startup', False)) is not bool:
        raise ValueError('use_gateway_startup must be boolean.')
    if type(profile.get('supervise_backend', False)) is not bool:
        raise ValueError('supervise_backend must be boolean.')
    if ('model' in profile) == ('models_dir' in profile or 'models_preset' in profile):
        raise ValueError('Choose a model file or router mode (models_dir and/or models_preset).')
    if 'model' in profile and ('models_max' in profile or 'models_autoload' in profile):
        raise ValueError('models_max and models_autoload require router mode.')
    # Keep idle memory reclamation enabled for managed launches. An explicit
    # workstation setting still takes precedence.
    profile = {'sleep_idle_seconds': DEFAULT_SLEEP_IDLE_SECONDS, **profile}
    host = '127.0.0.1' if origin.hostname == 'localhost' else origin.hostname
    args = [_local_path('executable', profile.get('executable')), '--host', host, '--port', str(origin.port)]
    for key in _PATHS[1:]:
        if key in profile:
            args.extend(['--' + key.replace('_', '-'), _local_path(key, profile[key])])
    for key, choices in _CHOICES.items():
        if key in profile:
            if profile[key] not in choices:
                raise ValueError(f'{key} must be one of {", ".join(choices)}.')
            args.extend(['--' + key.replace('_', '-'), profile[key]])
    for key in _SWITCHES:
        if key in profile:
            if type(profile[key]) is not bool:
                raise ValueError(f'{key} must be boolean.')
            args.append(('--' if profile[key] else '--no-') + key.replace('_', '-'))
    return args + _tuning_arguments(profile)


def _tuning_arguments(profile):
    args = []
    for key, bounds in _INTEGERS.items():
        if key in profile:
            value = _integer(key, profile[key], *bounds)
            if key == 'parallel' and value == 0:
                raise ValueError('parallel must be -1 (auto) or 1 through 64.')
            args.extend(['--' + key.replace('_', '-'), str(value)])
    # Auto parallelism is resolved by the binary. Never guess the actual model capacity here.
    pool = profile.get('kv_unified_per_slot', 0) * max(profile.get('parallel', -1), 1)
    if pool > (profile.get('ctx_size') or _INT_MAX):
        raise ValueError('kv_unified_per_slot times parallel exceeds ctx_size or the 32-bit pool limit.')
    if 'reasoning_budget_message' in profile:
        message = profile['reasoning_budget_message']
        if (not isinstance(message, str) or not message.strip() or len(message) > 512
                or not message.isprintable() or message.lstrip().startswith('--')):
            raise ValueError('Use a single printable reasoning_budget_message of 1 to 512 characters.')
        args.extend(['--reasoning-budget-message', message])
    if 'gpu_layers' in profile:
        layers = profile['gpu_layers']
        if layers not in ('auto', 'all'):
            _integer('gpu_layers', layers)
        args.extend(['--gpu-layers', str(layers)])
    if 'fit_target' in profile:
        targets = profile['fit_target']
        if not isinstance(targets, list):
            targets = [targets]
        if not 1 <= len(targets) <= 16:
            raise ValueError('fit_target takes one MiB margin or an array of up to 16 margins.')
        args.extend(['--fit', 'on', '--fit-target', ','.join(str(_integer('fit_target', n)) for n in targets)])
    return args


def validate_startup(value, ctx_size=0):
    """A phone can replace only the four resource settings, or clear the override."""
    if not isinstance(value, dict) or (value and set(value) not in (_RESOURCES, _RESOURCES - {'kv_unified_per_slot'})):
        raise ValueError('Provide gpu_layers, fit_target and parallel, optionally kv_unified_per_slot, or {}.')
    _tuning_arguments(dict(value, ctx_size=ctx_size))


def check_support(args, help_text):
    # Match the option declarations, not examples or substrings such as --reasoning-format.
    sections = {}
    for block in re.split(r'(?m)(?=^[ \t]{0,8}-[\w-])', help_text):
        names = re.match(r'[ \t]*(-[\w-]+(?:,[ \t]*-[\w-]+)*)', block)
        if names:
            for name in re.findall(r'--[\w-]+', names[1]):
                sections[name] = block
    missing = {token for token in args[1:] if token.startswith('--') and token not in sections}
    if '--gpu-layers' in args:
        value = args[args.index('--gpu-layers') + 1]
        if value in ('auto', 'all') and not re.search(r'\b' + value + r'\b', sections.get('--gpu-layers', '')):
            missing.add('--gpu-layers ' + value)
    if missing:
        raise ValueError('Installed llama-server does not advertise ' + ', '.join(sorted(missing)) +
                         '. Upgrade llama.cpp or remove those options.')


def _unique_keys(items):
    result = dict(items)
    if len(result) != len(items):
        raise ValueError('Duplicate settings in data/llama-server.json.')
    return result


def _read_profile(root):
    with (root / 'data' / 'llama-server.json').open('rb') as stream:
        raw = stream.read(65537)
    if len(raw) > 65536:
        raise ValueError('data/llama-server.json exceeds 64 KiB.')
    return json.loads(raw.decode('utf-8-sig'), object_pairs_hook=_unique_keys)


def startup_limit(root, backend):
    """Return the local pool constraint, or None when PC control is unavailable."""
    if not isinstance(backend, str):
        return None
    try:
        profile = _read_profile(root)
        if isinstance(profile, dict) and profile.get('use_gateway_startup') is True:
            server_arguments(profile, backend)
            return profile.get('ctx_size', 0)
    except (ValueError, OSError, RecursionError):
        pass
    return None


def supervised_profile(root, backend):
    """Only a regular, explicitly opted-in local launcher profile grants ownership."""
    path = root / 'data' / 'llama-server.json'
    if path.is_symlink():
        raise ValueError('Managed backend requires a regular local launcher profile.')
    if not path.exists():
        return None
    profile = _read_profile(root)
    if not isinstance(profile, dict) or type(profile.get('supervise_backend', False)) is not bool:
        raise ValueError('Invalid managed backend profile.')
    if profile.get('supervise_backend') is not True:
        return None
    server_arguments(profile, backend)
    return profile


def supervision_status(root, backend):
    """Safe local UI capability; never expose executable or model paths."""
    path = root / 'data' / 'llama-server.json'
    if path.is_symlink() or not path.is_file():
        return {'configured': False, 'enabled': False}
    try:
        profile = _read_profile(root)
        server_arguments(profile, backend)
        return {'configured': True, 'enabled': profile.get('supervise_backend') is True}
    except (OSError, ValueError, RecursionError):
        return {'configured': False, 'enabled': False}


def set_supervision(root, backend, enabled):
    """A local workstation action only; never exposed through phone settings."""
    from desktop.configuration import atomic_json, settings_write_lock
    with settings_write_lock(root):
        path = root / 'data' / 'llama-server.json'
        if path.is_symlink() or not path.is_file():
            raise ValueError('Create a valid local llama-server.json before enabling supervision.')
        profile = _read_profile(root)
        if not isinstance(profile, dict):
            raise ValueError('Invalid local launcher profile.')
        profile['supervise_backend'] = enabled
        if enabled:
            server_arguments(profile, backend)
        atomic_json(path, profile)


def launch(root, backend, *, check_only, supervised=False):
    """Check the binary, then run it only under the selected local ownership policy."""
    profile = supervised_profile(root, backend) if supervised else _read_profile(root)
    if profile is None:
        raise ValueError('Automatic backend supervision is not enabled on this workstation.')
    original_profile = dict(profile) if supervised else None
    if isinstance(profile, dict) and profile.get('use_gateway_startup') is True:
        from desktop.control_store import startup_preference
        override = startup_preference(root)
        if override:
            profile = {k: v for k, v in profile.items() if k not in _RESOURCES}
            profile.update(override)
    args = server_arguments(profile, backend)
    # Keep the worker separate from Gateway credentials and inherited llama arguments.
    env = {key: value for key, value in os.environ.items()
           if not key.upper().startswith(('GATEWAY_', 'LLAMA_ARG_'))}
    if os.name == 'nt' and getattr(sys, 'frozen', False):
        # Do not let the external application resolve DLLs from PyInstaller's private bundle.
        import ctypes
        if not ctypes.windll.kernel32.SetDllDirectoryW(None):
            raise OSError('Unable to restore the Windows DLL search path for llama-server.')
    probe = subprocess.run([args[0], '--help'], env=env, shell=False, timeout=15,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if probe.returncode:
        raise ValueError('Could not read llama-server --help. Check the local binary and its dependencies.')
    check_support(args, probe.stdout.decode('utf-8', errors='replace'))
    if check_only:
        print('llama-server advertises the selected options. No model was loaded.')
        return 0
    if supervised:
        # The owner checked before dispatch; recheck authorization and port after
        # the potentially slow help probe. Never replace a different listener.
        from desktop.configuration import load
        from desktop.managed_backend import port_available
        if (load(root)['backend'] != backend or supervised_profile(root, backend) != original_profile
                or not port_available(backend)):
            return 1
    return subprocess.run(args, env=env, shell=False).returncode
