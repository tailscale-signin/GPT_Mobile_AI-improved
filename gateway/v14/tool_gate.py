"""One admission decision for every Gateway tool call: who asks, and can it write?

The key-free network listener identifies nobody, so its shared principal may only
use tools with reviewed read semantics. A paired phone, a trusted account and a
localhost-only Gateway keep their existing access. GATEWAY_CONFIRM_WRITES=1 additionally asks
those callers to approve each write with a single-use code from their own message.
"""
from contextlib import contextmanager
from contextvars import ContextVar
import hashlib
import json
import logging
import os
import re
import secrets
import threading
import time

from v14.operations import MUTATION, operation_class

SHARED_PRINCIPAL = 'network:shared'
UNOWNED_PRINCIPAL = 'unowned'
APPROVAL_TTL_SECONDS = 600
MAX_PENDING_PER_PRINCIPAL = 16
MAX_SHARED_TOOLS = 64
_APPROVE = re.compile(r'(?i)^\s*(?:\[local\]\s*)?approve\s+([0-9A-F]{8})\b')
# Engineering jobs carry their own reviewed scope, lease and approval checks.
_engineering_admitted = ContextVar('gateway_engineering_admitted', default=False)
logger = logging.getLogger('gateway.tool_gate')


class ToolGateRejected(ValueError):
    """The call never left the Gateway, so no external outcome is unknown."""
    code = 'tool_write_not_permitted'


class ToolApprovalRequired(ToolGateRejected):
    code = 'tool_write_approval_required'


def anonymous(principal):
    """A lost identity on the key-free listener is never promoted to an owner."""
    return principal == SHARED_PRINCIPAL or (
        principal in (None, '', UNOWNED_PRINCIPAL) and os.getenv('GATEWAY_AUTH_MODE') == 'open_network')


def shared_tool_names():
    """Exact catalog names the PC owner opened to the network. Bad input opens none."""
    try:
        names = json.loads(os.getenv('GATEWAY_SHARED_TOOLS') or '[]')
    except ValueError:
        names = None
    if (not isinstance(names, list) or len(names) > MAX_SHARED_TOOLS
            or any(not isinstance(name, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,128}', name) for name in names)):
        logger.warning('GATEWAY_SHARED_TOOLS is not a JSON list of tool names; no extra tools are shared')
        return frozenset()
    return frozenset(names)


def shared_read(name, tool, arguments, definition):
    """Reviewed reads, public web search, and tools the owner named explicitly."""
    from gateway_multisearch import search_shape
    return (operation_class(tool, arguments) != MUTATION
            or bool(search_shape(definition or {}))
            or name in shared_tool_names())


def visible_tools(definitions, metadata, principal):
    """Do not offer a model tools that its caller is not allowed to run."""
    if principal != SHARED_PRINCIPAL:
        return definitions
    return [item for item in definitions
            if shared_read(item['function']['name'], (metadata.get(item['function']['name']) or {}).get('tool'), {}, item)]


def _digest(server, tool, arguments):
    return hashlib.sha256(json.dumps([server, tool, arguments], sort_keys=True, separators=(',', ':'), default=str).encode()).hexdigest()


class WriteApprovals:
    """Pending writes stay in memory: a restart asks again and never replays one."""

    def __init__(self, clock=time.monotonic):
        self._clock, self._lock, self._pending = clock, threading.Lock(), {}

    def _prune(self, principal):
        now = self._clock()
        live = {digest: item for digest, item in self._pending.get(principal, {}).items() if item['expires'] > now}
        if live:
            self._pending[principal] = live
        else:
            self._pending.pop(principal, None)
        return live

    def confirm(self, principal, message):
        """Approve only from the caller's own newest message, never from model or tool text."""
        match = _APPROVE.match(message) if isinstance(message, str) else None
        if not match or anonymous(principal):
            return False
        with self._lock:
            for item in self._prune(principal).values():
                if secrets.compare_digest(item['code'], match[1].upper()):
                    item['approved'] = True
                    return True
        return False

    def consume(self, principal, server, tool, arguments):
        digest = _digest(server, tool, arguments)
        with self._lock:
            pending = self._prune(principal)
            item = pending.get(digest)
            if item and item['approved']:
                del pending[digest]
                return
            if not item:
                if len(pending) >= MAX_PENDING_PER_PRINCIPAL:
                    pending.pop(min(pending, key=lambda key: pending[key]['expires']))
                item = {'code': secrets.token_hex(4).upper(), 'approved': False, 'expires': self._clock() + APPROVAL_TTL_SECONDS}
                pending[digest] = item
                self._pending[principal] = pending
        raise ToolApprovalRequired(
            f'{tool} on {server} changes something outside this chat and has not run. '
            f'Tell the user what it will do, then ask them to reply "approve {item["code"]}" within 10 minutes.')


approvals = WriteApprovals()


def confirm_writes():
    return os.getenv('GATEWAY_CONFIRM_WRITES', '').strip().lower() in {'1', 'true', 'yes', 'on'}


def confirm_from_request(principal, payload):
    """Called at chat admission with the request exactly as the client sent it."""
    messages = payload.get('messages') if isinstance(payload, dict) else None
    last = messages[-1] if isinstance(messages, list) and messages else None
    if not isinstance(last, dict) or last.get('role') != 'user':
        return False
    content = last.get('content')
    if isinstance(content, list):
        content = next((part.get('text') for part in content if isinstance(part, dict) and part.get('type') == 'text'), None)
    return approvals.confirm(principal, content)


@contextmanager
def engineering_admission():
    token = _engineering_admitted.set(True)
    try:
        yield
    finally:
        _engineering_admitted.reset(token)


def require_admission(principal, name, meta, arguments, definition):
    """Fence the physical dispatcher; catalog filtering alone is only presentation."""
    if _engineering_admitted.get():
        return
    if anonymous(principal):
        if not shared_read(name, meta['tool'], arguments, definition):
            raise ToolGateRejected('This connection is read-only because it has not proved who is using it. Pair the phone in the Gateway app to allow changes.')
        return
    if confirm_writes() and operation_class(meta['tool'], arguments) == MUTATION and not shared_read(name, meta['tool'], arguments, definition):
        approvals.consume(principal, meta['server'], meta['tool'], arguments)


# Values a child process needs to start on Windows, macOS and Linux. Gateway
# credentials and unrelated provider keys must be named in the server's own env.
_CHILD_NAMES = frozenset({
    'PATH', 'PATHEXT', 'HOME', 'USERPROFILE', 'HOMEDRIVE', 'HOMEPATH', 'USERNAME', 'USER', 'LOGNAME',
    'APPDATA', 'LOCALAPPDATA', 'PROGRAMDATA', 'PROGRAMFILES', 'PROGRAMFILES(X86)', 'PROGRAMW6432',
    'COMMONPROGRAMFILES', 'COMMONPROGRAMFILES(X86)', 'COMMONPROGRAMW6432',
    'SYSTEMROOT', 'SYSTEMDRIVE', 'WINDIR', 'COMSPEC', 'TEMP', 'TMP', 'TMPDIR',
    'LANG', 'LANGUAGE', 'TZ', 'SHELL', 'TERM', 'OS', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE',
    'XDG_CONFIG_HOME', 'XDG_CACHE_HOME', 'XDG_DATA_HOME', 'XDG_RUNTIME_DIR',
    'DOCKER_HOST', 'DOCKER_CONFIG', 'DOCKER_CONTEXT', 'DOCKER_CERT_PATH', 'DOCKER_TLS_VERIFY',
    'HTTP_PROXY', 'HTTPS_PROXY', 'NO_PROXY', 'ALL_PROXY',
    'SSL_CERT_FILE', 'SSL_CERT_DIR', 'REQUESTS_CA_BUNDLE', 'CURL_CA_BUNDLE', 'NODE_EXTRA_CA_CERTS',
    'NVM_DIR', 'NVM_HOME', 'NVM_SYMLINK', 'NODE_PATH', 'NPM_CONFIG_CACHE', 'NPM_CONFIG_PREFIX', 'NPM_CONFIG_USERCONFIG',
    'UV_CACHE_DIR', 'PYTHONUTF8', 'PYTHONIOENCODING', 'VIRTUAL_ENV'})


def inherited_names():
    """Extra variable names an owner chose to pass on, for older server setups."""
    names = {name.strip().upper() for name in os.getenv('GATEWAY_MCP_INHERIT_ENV', '').split(',') if name.strip()}
    return {name for name in names if not name.startswith('GATEWAY_')}


def _argument_names(arguments):
    """Docker-style "-e NAME" is the owner naming that one variable for this server."""
    if not isinstance(arguments, list):
        return set()
    return {str(value).upper() for flag, value in zip(arguments, arguments[1:])
            if flag in ('-e', '--env') and re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]*', str(value))
            and not str(value).upper().startswith('GATEWAY_')}


def child_environment(arguments=None, source=None):
    """Start an MCP server without the Gateway's own tokens or unrelated keys."""
    source = os.environ if source is None else source
    allowed = _CHILD_NAMES | inherited_names() | _argument_names(arguments)
    return {name: value for name, value in source.items() if name.upper() in allowed or name.upper().startswith('LC_')}
