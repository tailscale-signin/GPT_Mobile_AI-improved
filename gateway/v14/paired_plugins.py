"""Reviewed public integrations. No install or chat request can provide a server, URL or executable."""
import hashlib
import http.client
import ipaddress
import json
import re
import socket
import time
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit

from desktop.configuration import atomic_json
from desktop.control_store import ControlError, retained_device_grant
from desktop.gateway_plugins import acquire_plugin_lock
from v14 import paired_catalog, paired_mcp
from v14.academic import _PinnedHTTPS
from v14.execution_binding import ExecutionBindingError
from v14.state_lock import StateDirectoryAlreadyOwned

PROVIDERS = {**paired_catalog.PROVIDERS, **paired_mcp.PROVIDERS}
PREFIX = 'paired.'
# Reserved v1 owner value for an explicit invitation to link. Older versions
# treat this as a different owner, so they cannot claim it during auto-sync.
# Real management keys are bound to an installation and principal with "|".
_LINK_OFFER = hashlib.sha256(b'gateway-public-link-offer-v1').hexdigest()
# Keep an explicit removal in the same transaction as revocation. Older PCs
# read the marker as a disabled entry managed elsewhere, never an enabled grant.
_MANUAL_REMOVAL = hashlib.sha256(b'gateway-public-manual-removal-v1').hexdigest()
MAX_BYTES = 2_000_000
_ALLOWED_HEADERS = frozenset(('accept', 'user-agent', 'content-type', 'mcp-protocol-version',
                              'mcp-method', 'mcp-name', 'mcp-session-id'))


def owner_key(installation, principal):
    return hashlib.sha256(f'{installation}|{principal}'.encode()).hexdigest()


def operations(provider):
    if provider in paired_catalog.PROVIDERS:
        return frozenset(t['name'] for t in PROVIDERS[provider]['tools'])
    return paired_mcp.OPERATIONS[provider]


def _unique(pairs):
    if len(pairs) != len(dict(pairs)):
        raise ValueError
    return dict(pairs)


def _read(path):
    try:
        with path.open('rb') as source:
            raw = source.read(32769)
    except FileNotFoundError:
        return {}
    if len(raw) > 32768:
        raise ValueError
    rows = json.loads(raw, object_pairs_hook=_unique)
    if not isinstance(rows, dict) or len(rows) > 128:
        raise ValueError
    for key, item in rows.items():
        if (not re.fullmatch('[a-z0-9][a-z0-9_.-]{0,72}', key)
                or not isinstance(item, dict) or set(item) != {'enabled', 'owner', 'revision'}
                or type(item['enabled']) is not bool or not isinstance(item['owner'], str)
                or item['owner'] and not re.fullmatch('[a-f0-9]{64}', item['owner'])
                or item['owner'] == _MANUAL_REMOVAL and item['enabled']
                or not isinstance(item['revision'], str) or not re.fullmatch('[a-f0-9]{32}', item['revision'])):
            raise ValueError
    return rows


def state(root, command=None, *, owner=None, authorize=None):
    """A separate atomic ledger keeps offline utilities and existing installs rollback-compatible."""
    import uuid
    folder = Path(root) / 'data' / 'paired-plugins'
    path = folder / 'public-v1.json'
    lock = None
    try:
        if not command:
            if any(f.is_symlink() for f in (folder.parent, folder, path, folder / '.gateway-v14.lock')):
                raise ValueError
            return _read(path)
        action = command.get('action')
        provider = command['id'][len(PREFIX):]
        if (action not in ('install', 'install_enable', 'enable', 'disable', 'remove') or provider not in PROVIDERS or
                set(command) - {'id', 'action', 'managed_by'}):
            raise ControlError('invalid_plugin_command')
        managed = _manager(command, owner)
        lock = acquire_plugin_lock(path)
        rows = _read(path)
        if authorize:
            authorize()
        before = rows.get(provider)
        if before and before['owner'] == _MANUAL_REMOVAL:
            if action == 'remove':
                return rows
            if managed or action not in ('install', 'install_enable'):
                raise ControlError('plugin_manually_removed', 409,
                                   'This connection was removed. Install it again in Gateway Marketplace to restore it.')
            # Explicit Install or Install & enable replaces the marker in one write.
            before = None
        if action == 'install_enable':
            # One transaction, including the first authorized phone's claim.
            # A delayed install must never reverse a disable, transfer an
            # existing phone's grant, or adopt legacy PC-only connections.
            target = managed or _LINK_OFFER
            if before:
                if not before['enabled']:
                    raise ControlError('plugin_disabled', 409, 'Refresh and choose Enable to use this connection.')
                if before['owner'] == target:
                    return rows
                if before['owner'] != _LINK_OFFER:
                    raise ControlError('plugin_managed_elsewhere', 409, 'This connection changed. Refresh its status.')
            rows[provider] = dict(enabled=True, owner=target, revision=uuid.uuid4().hex)
        elif before and managed and managed != before['owner']:
            raise ControlError('plugin_managed_elsewhere', 409, 'Another owner manages this connection.')
        elif action == 'remove':
            if managed:
                if not before:
                    return rows
                del rows[provider]
            else:
                rows[provider] = dict(enabled=False, owner=_MANUAL_REMOVAL, revision=uuid.uuid4().hex)
        elif action == 'install' and before:
            return rows
        else:
            if not before and action != 'install':
                raise ControlError('plugin_not_installed', 409, 'Install this connection before using it.')
            if before and before['enabled'] == (action == 'enable') and before['owner'] == managed:
                return rows
            rows[provider] = dict(enabled=action == 'enable', owner=managed, revision=uuid.uuid4().hex)
        if len(rows) > 128:
            raise ValueError
        atomic_json(path, rows, retry_windows_sharing=True)
        if _read(path) != rows:
            raise ValueError
        return rows
    except StateDirectoryAlreadyOwned:
        raise ControlError('plugins_busy', 409, 'Another plugin action is running. Refresh in a moment.') from None
    except (OSError, ValueError, RecursionError):
        raise ControlError('plugin_storage_unavailable', 503,
                           'Check Gateway storage and refresh the installed list before retrying.') from None
    finally:
        if lock is not None:
            lock.release()


def _manager(command, owner):
    if 'managed_by' not in command:
        return ''
    if (not isinstance(owner, str) or not re.fullmatch('[a-f0-9]{64}', owner)
            or owner in (_LINK_OFFER, _MANUAL_REMOVAL) or command['managed_by'] != owner):
        raise ControlError('plugin_owner_changed', 409)
    return owner


def listings(root, *, rows=None):
    if rows is None:
        rows = state(root)
    for provider, entry in PROVIDERS.items():
        saved = rows.get(provider)
        row = dict(id=PREFIX + provider, title=entry['title'], category='Public connections',
                   description=entry['description'] + ' Public requests run on this Gateway. Use only public inputs.',
                   example='{"action":"list"}',
                   state='available' if not saved else ('enabled' if saved['enabled'] else 'disabled'))
        if saved and saved['owner'] == _MANUAL_REMOVAL:
            row.update(state='available', skip_auto_install=True)
        elif saved and saved['owner'] == _LINK_OFFER:
            row['can_link'] = saved['enabled']
        elif saved and saved['owner']:
            row['managed_by'] = saved['owner']
            row['reviewed'] = sorted(operations(provider))
        # This hint comes only from bundled, reviewed schemas. Never derive a
        # form (or an operation to run) from a remote provider's response.
        if row['state'] == 'enabled' and provider in paired_catalog.PROVIDERS:
            tool, = paired_catalog.PROVIDERS[provider]['tools']
            fields = tool['inputSchema']['properties']
            if fields.keys() == {'query'}:
                row['quick_search'] = dict(operation=tool['name'], mode='query', limit=fields['query']['maxLength'])
            elif fields.keys() == {'latitude', 'longitude'}:
                row['quick_search'] = dict(operation=tool['name'], mode='coordinates', limit=0)
        yield row


def exchange(method, url, headers=None, body=None, *, check, provider):
    """Pin public DNS, preserve TLS verification and never forward ambient cookies or credentials."""
    parsed = urlsplit(url)
    headers = headers or {}
    allowed = (method == 'GET' and provider in paired_catalog.PROVIDERS and parsed.hostname in paired_catalog.HOSTS
               or method == 'POST' and provider in paired_mcp.PROVIDERS and url == PROVIDERS[provider]['url'])
    if (not allowed or parsed.scheme != 'https' or parsed.port not in (None, 443)
            or parsed.username is not None or parsed.password is not None or parsed.fragment
            or any(key.lower() not in _ALLOWED_HEADERS for key in headers)
            or body is not None and (not isinstance(body, bytes) or len(body) > 131072)):
        raise ValueError('Unsupported public request')
    check()
    addresses = {info[4][0] for info in socket.getaddrinfo(parsed.hostname, 443, type=socket.SOCK_STREAM)}
    if not addresses or any(not ipaddress.ip_address(a).is_global or ipaddress.ip_address(a).is_multicast
                            for a in addresses):
        raise OSError('Public address required')
    connection = _PinnedHTTPS(parsed.hostname, sorted(addresses, key=lambda a: (':' in a, a))[0])
    try:
        target = urlunsplit(('', '', parsed.path or '/', parsed.query, ''))
        check()
        connection.request(method, target, body=body, headers=headers)
        response = connection.getresponse()
        if 300 <= response.status < 400:
            raise OSError('Redirects are not allowed')
        metadata = {key.lower(): value for key, value in response.getheaders()
                    if key.lower() in ('content-type', 'mcp-session-id', 'retry-after')}
        data = bytearray()
        deadline = time.monotonic() + 20
        while len(data) <= MAX_BYTES and time.monotonic() < deadline:
            chunk = response.read1(min(65536, MAX_BYTES + 1 - len(data)))
            if not chunk:
                check()
                return response.status, metadata, bytes(data)
            start = max(0, len(data) - 3)
            data.extend(chunk)
            if (body and len(data) <= MAX_BYTES and metadata.get('content-type', '').lower().startswith('text/event-stream')
                    and any(sep in data[start:] for sep in (b'\n\n', b'\r\n\r\n', b'\r\r'))
                    and paired_mcp.sse_response_complete(body, bytes(data))):
                check()
                return response.status, metadata, bytes(data)
        raise OSError('Public response exceeded limits')
    except http.client.HTTPException:
        raise OSError('Invalid public response') from None
    finally:
        connection.close()


def _invoke(provider, name, arguments, check, *, describe=False, expected=None, quota=None):
    def send(*args, **kwargs):
        if quota:
            _reserve(quota[0], provider, quota[1], check)
        return exchange(*args, **kwargs, provider=provider, check=check)
    check()
    try:
        if name not in operations(provider):
            raise ValueError
        if describe:
            tools = (paired_catalog.PROVIDERS[provider]['tools'] if provider in paired_catalog.PROVIDERS
                     else paired_mcp.discover(provider, send))
            tool = next((t for t in tools if t['name'] == name), None)
            if not tool:
                raise ValueError
            result = {'content': [{'type': 'text', 'text': json.dumps(tool['inputSchema'])}], 'isError': False}
        elif provider in paired_catalog.PROVIDERS:
            result = paired_catalog.call(provider, name, arguments, send)
        else:
            result = paired_mcp.call(provider, name, arguments, send, expected_tool=expected)
    except (ExecutionBindingError, InterruptedError):
        raise
    except (OSError, ValueError, RecursionError):
        result = {'isError': True, 'content': [{'type': 'text', 'text':
                  'Gateway could not complete this public lookup. Check the operation and connection.'}]}
    check()
    return result


def run_owner(root, command, owner, authorize):
    """An explicit Run on the owner dashboard. The example lists operations offline."""
    provider = command['id'][len(PREFIX):]
    if provider not in PROVIDERS or set(command) - {'action', 'id', 'input', 'managed_by'}:
        raise ControlError('invalid_plugin_command')
    managed = _manager(command, owner)
    initial = state(root).get(provider)

    def check():
        if authorize:
            authorize()
        if (not initial or not initial['enabled'] or managed and initial['owner'] != managed
                or state(root).get(provider) != initial):
            raise ControlError('plugin_disabled_or_changed', 409, 'Refresh and check that this connection is enabled.')

    check()
    try:
        text = command['input']
        if not isinstance(text, str):
            raise ControlError('invalid_plugin_input', 400, 'Enter text to run this plugin.')
        if len(text.encode()) > 16384:
            raise ControlError('plugin_input_too_large', 413, 'Shorten the input to 16 KiB or less.')
        data = json.loads(text, object_pairs_hook=_unique)
        if data == {'action': 'list'}:
            result = {'operations': sorted(operations(provider)), 'example': {
                'name': sorted(operations(provider))[0], 'arguments': {'query': 'Toronto'}}}
            if provider in paired_catalog.PROVIDERS:
                result['tools'] = PROVIDERS[provider]['tools']
                if provider == 'usgs':
                    result['example']['arguments'] = {'latitude': 43.65, 'longitude': -79.38}
            else:
                result['example'] = {'name': sorted(operations(provider))[0]}
                result['help'] = 'Enter a name to inspect its fields. Add an arguments object to run the lookup.'
        elif (isinstance(data, dict) and set(data) == {'action', 'names'} and data['action'] == 'discover'
              and provider in paired_mcp.PROVIDERS and isinstance(data['names'], list)
              and 1 <= len(data['names']) <= 128 and all(isinstance(n, str) for n in data['names'])):
            names = operations(provider).intersection(data['names'])
            if not names:
                raise ValueError
            def send(*args, **kwargs):
                return exchange(*args, **kwargs, provider=provider, check=check)
            result = [dict(tool, pairedContract=paired_mcp.contract_id(tool))
                      for tool in paired_mcp.discover(provider, send) if tool['name'] in names]
        elif (isinstance(data, dict) and set(data) == {'name', 'arguments', 'maxResults', 'dailyLimit'}
              and provider in paired_catalog.PROVIDERS and isinstance(data['name'], str)
              and data['name'] in operations(provider) and isinstance(data['arguments'], dict)
              and type(data['maxResults']) is int and 1 <= data['maxResults'] <= 10
              and type(data['dailyLimit']) is int and 1 <= data['dailyLimit'] <= 1000):
            result = _limit(_invoke(provider, data['name'], data['arguments'], check,
                                    quota=(root, data['dailyLimit'])), data['maxResults'])
        elif (isinstance(data, dict) and set(data) <= {'name', 'arguments', 'expected'}
              and isinstance(data.get('name'), str) and data['name'] in operations(provider)
              and isinstance(data.get('arguments', {}), dict)):
            result = _invoke(provider, data['name'], data.get('arguments'), check,
                             describe='arguments' not in data, expected=data.get('expected'))
        else:
            raise ValueError
        check()
        output = json.dumps(result, ensure_ascii=False, allow_nan=False, separators=(',', ':'))
        if len(output.encode()) > 65536:
            raise ControlError('plugin_output_too_large', 413, 'The result exceeds 64 KiB. Try a smaller request.')
        return {'version': 1, 'id': command['id'], 'output': output}
    except ExecutionBindingError as exc:
        raise ControlError(exc.code.lower(), exc.status) from None
    except (OSError, paired_mcp.PairedMcpError):
        raise ControlError('plugin_provider_unavailable', 502, 'The provider could not be reached from this PC.') from None
    except (ValueError, KeyError, RecursionError, TypeError):
        raise ControlError('invalid_plugin_input', 422, 'Check the input format. Use the example as a guide.') from None


def _denied():
    raise ExecutionBindingError('EXCLUSIVE_PLUGIN_UNAVAILABLE',
                                'Reconnect the original Gateway and check Marketplace installation and profile access.', 409)


def _selection(runtime, principal, installation, grants):
    root = getattr(runtime, 'gateway_marketplace_root', None)
    if (not root or not isinstance(grants, dict) or not 1 <= len(grants) <= len(PROVIDERS)
            or not isinstance(principal, str) or not installation):
        _denied()
    if principal.startswith('paired:'):
        grant = retained_device_grant(Path(root) / 'data' / 'jobs.sqlite3', principal)
        if not grant or grant['role'] != 'owner' or 'update_mode' not in json.loads(grant['fields']):
            _denied()
    try:
        saved = state(root)
    except ControlError:
        _denied()
    chosen = {}
    for provider, grant in grants.items():
        row = saved.get(provider)
        if (provider not in PROVIDERS or not row or not row['enabled'] or row['owner'] == _LINK_OFFER
                or row['owner'] != owner_key(installation, principal) or not isinstance(grant, dict)):
            _denied()
        tools = grant.get('tools')
        if (not isinstance(tools, list) or not 1 <= len(tools) <= len(operations(provider))
                or any(not isinstance(t, str) or t not in operations(provider) for t in tools)
                or len(set(tools)) != len(tools)):
            _denied()
        if provider in paired_catalog.PROVIDERS:
            if (set(grant) != {'tools', 'maxResults', 'dailyLimit'} or
                    type(grant['maxResults']) is not int or not 1 <= grant['maxResults'] <= 10 or
                    type(grant['dailyLimit']) is not int or not 1 <= grant['dailyLimit'] <= 1000):
                _denied()
        elif set(grant) != {'tools'}:
            _denied()
        chosen[provider] = row['revision']
    return chosen


def paired_definitions(runtime, principal, installation, grants):
    """Keep admission network-free. Restrict each provider to the intersection of reviewed and granted reads."""
    from v14.exclusive_contract import digest
    selected = _selection(runtime, principal, installation, grants)
    definitions, bindings = {}, {}
    for provider, revision in selected.items():
        row = PROVIDERS[provider]
        grant = grants[provider]
        name = 'paired_' + provider.replace('-', '_')
        if provider in paired_catalog.PROVIDERS:
            spec = row['tools'][0]
            schema = spec['inputSchema']
            description = spec['description']
        else:
            # Do not inject all 103 vendor schemas into each prompt. The model can inspect one
            # approved operation at a time. The actual invocation validates its full live schema.
            description = (row['title'] + '. ' + row['description'] +
                           ' Supply operation alone for its input schema. Include arguments ({} for none) to run it.')
            schema = {'type': 'object', 'properties': {
                'operation': {'type': 'string', 'enum': sorted(grant['tools'])},
                'arguments': {'type': 'object', 'additionalProperties': True}
            }, 'required': ['operation'], 'additionalProperties': False}
        definition = {'type': 'function', 'function': {'name': name, 'description': description,
                                                      'parameters': schema}}
        definitions[name] = definition
        bindings[name] = digest(['paired-public-v1', installation, principal, provider, revision, grant,
                                 definition, row.get('url')])
    return definitions, bindings


def _reserve(root, provider, limit, check):
    """Each PC keeps a local daily ceiling. No prompts, result content or credentials go on disk."""
    from datetime import datetime, timezone
    folder = Path(root) / 'data' / 'paired-plugins'
    path = folder / 'usage.json'
    lock = None
    try:
        lock = acquire_plugin_lock(path)
        # A removal or revocation could have landed while waiting for this ledger.
        check()
        used = {}
        if path.exists():
            if path.stat().st_size > 16384:
                _denied()
            used = json.loads(path.read_bytes(), object_pairs_hook=_unique)
            if not isinstance(used, dict):
                _denied()
        today = datetime.now(timezone.utc).date().isoformat()
        old = used.get(provider, [today, 0])
        if not isinstance(old, list) or len(old) != 2 or type(old[1]) is not int or old[1] < 0:
            _denied()
        count = old[1] if old[0] == today else 0
        if count >= limit:
            raise ExecutionBindingError('PLUGIN_DAILY_LIMIT', 'This Gateway plugin has reached its daily limit.', 429)
        used[provider] = [today, count + 1]
        atomic_json(path, used, retry_windows_sharing=True)
    except (ExecutionBindingError, InterruptedError):
        raise
    except (OSError, StateDirectoryAlreadyOwned, ValueError, RecursionError):
        _denied()
    finally:
        if lock is not None:
            lock.release()


def _limit(result, maximum):
    if not result.get('isError'):
        data = json.loads(result['content'][0]['text'])
        records = data['data']['results']
        data['truncated'] = data['truncated'] or len(records) > maximum
        data['data']['results'] = records[:maximum]
        data['maxResults'] = maximum
        result['content'][0]['text'] = json.dumps(data, ensure_ascii=False, separators=(',', ':'))
    return result


def execute(runtime, contract, name, arguments, authorized):
    grants = contract['marketplace']
    provider = next((p for p in grants if name == 'paired_' + p.replace('-', '_')), None)
    if not provider:
        _denied()

    def check():
        if not authorized():
            _denied()
        _, bindings = paired_definitions(runtime, contract['principal'], contract['installation'], grants)
        if contract['permissions']['tools'].get(name) != bindings.get(name):
            _denied()

    check()
    grant = grants[provider]
    if provider in paired_catalog.PROVIDERS:
        return _limit(_invoke(provider, grant['tools'][0], arguments, check,
                              quota=(runtime.gateway_marketplace_root, grant['dailyLimit'])), grant['maxResults'])
    op = arguments.get('operation')
    if op not in grant['tools']:
        _denied()
    return _invoke(provider, op, arguments.get('arguments'), check, describe='arguments' not in arguments)
