"""Bounded compiler/language-server sessions in the isolated live checkout."""
import base64
import hashlib
import json
import os
from pathlib import Path
import selectors
import signal
import stat
import subprocess
import sys
import threading
import time
from urllib.parse import unquote, urlsplit

PUSH_DIAGNOSTICS_TIMEOUT = 12
SERVERS = {'kotlin': ['kotlin-lsp', '--stdio'], 'python': ['pylsp'], 'typescript': ['typescript-language-server', '--stdio']}
KINDS = {'definition': ('definitionProvider', 'textDocument/definition'),
         'references': ('referencesProvider', 'textDocument/references'),
         'implementations': ('implementationProvider', 'textDocument/implementation'),
         'diagnostics': ('diagnosticProvider', 'textDocument/diagnostic'),
         'rename_preview': ('renameProvider', 'textDocument/rename'),
         'callers': ('callHierarchyProvider', 'textDocument/prepareCallHierarchy'),
         'supertypes': ('typeHierarchyProvider', 'textDocument/prepareTypeHierarchy'),
         'subtypes': ('typeHierarchyProvider', 'textDocument/prepareTypeHierarchy'),
         'callees': ('callHierarchyProvider', 'textDocument/prepareCallHierarchy')}
HIERARCHIES = {'callers': 'callHierarchy/incomingCalls', 'callees': 'callHierarchy/outgoingCalls',
               'supertypes': 'typeHierarchy/supertypes', 'subtypes': 'typeHierarchy/subtypes'}
MAX_HIERARCHY_BYTES = 2 * 1024 * 1024


class Client:
    def __init__(self, process):
        self.process = process
        self.next_id = 0
        self.session_identity = os.urandom(16).hex()
        self.diagnostics = {}
        self.document_versions = {}
        self.interrupted = None
        self.fd_io = False
        self.pending = bytearray()

    def enable_cancellable_io(self):
        # Pooled servers use raw pipes. Only the query owner reads/writes them;
        # a helper retaining a pipe must not make cancellation wait for EOF.
        os.set_blocking(self.process.stdin.fileno(), False)
        os.set_blocking(self.process.stdout.fileno(), False)
        self.fd_io = True

    def _wait(self, stream, event):
        with selectors.DefaultSelector() as selector:
            selector.register(stream, event)
            while True:
                if self.interrupted is not None and self.interrupted():
                    raise InterruptedError('Language-server IO cancelled or expired')
                if selector.select(.05):
                    return
                if self.process.poll() is not None:
                    raise ValueError('Language server closed its connection')

    def _read(self, size):
        while True:
            self._wait(self.process.stdout, selectors.EVENT_READ)
            try:
                raw = os.read(self.process.stdout.fileno(), size)
            except BlockingIOError:
                continue
            if not raw:
                raise ValueError('Language server closed its connection')
            return raw

    def _take(self, size):
        raw = bytes(self.pending[:size])
        del self.pending[:size]
        return raw

    def _line(self, limit):
        if not self.fd_io:
            return self.process.stdout.readline(limit)
        while True:
            newline = self.pending.find(b'\n', 0, limit)
            if newline >= 0:
                return self._take(newline + 1)
            if len(self.pending) >= limit:
                return self._take(limit)
            self.pending.extend(self._read(4096))

    def _body(self, size):
        if not self.fd_io:
            return self.process.stdout.read(size)
        while len(self.pending) < size:
            self.pending.extend(self._read(min(65536, size - len(self.pending))))
        return self._take(size)

    def send(self, message):
        if message.get('method') in {'textDocument/didOpen', 'textDocument/didChange'}:
            doc = message.get('params', {}).get('textDocument', {})
            if isinstance(doc.get('uri'), str) and type(doc.get('version')) is int:
                self.document_versions[doc['uri']] = doc['version']
        raw = json.dumps(dict(jsonrpc='2.0', **message), separators=(',', ':')).encode()
        raw = b'Content-Length: ' + str(len(raw)).encode() + b'\r\n\r\n' + raw
        if not self.fd_io:
            self.process.stdin.write(raw)
            self.process.stdin.flush()
            return
        pending = memoryview(raw)
        while pending:
            self._wait(self.process.stdin, selectors.EVENT_WRITE)
            try:
                written = os.write(self.process.stdin.fileno(), pending[:65536])
            except BlockingIOError:
                continue
            if not written:
                raise ValueError('Language server closed its connection')
            pending = pending[written:]

    def receive(self):
        size = None
        for _ in range(16):
            header = self._line(1024)
            if not header:
                raise ValueError('Language server closed its connection')
            if header in (b'\r\n', b'\n'):
                break
            key, _, value = header.partition(b':')
            if key.strip().lower() == b'content-length':
                size = int(value)
        if size is None or not 1 <= size <= 4 * 1024 * 1024:
            raise ValueError('Invalid language-server frame')
        message = json.loads(self._body(size))
        if 'method' in message:
            if 'id' in message:
                if message['method'] == 'workspace/configuration':
                    self.send(dict(id=message['id'], result=[None] * len(message.get('params', {}).get('items', []))))
                elif message['method'] in {'client/registerCapability', 'client/unregisterCapability', 'window/workDoneProgress/create'}:
                    self.send(dict(id=message['id'], result=None))
                else:
                    self.send(dict(id=message['id'], error={'code': -32601, 'message': 'Unsupported client request'}))
            elif message['method'] == 'textDocument/publishDiagnostics':
                p = message['params']
                expected, reported = self.document_versions.get(p['uri']), p.get('version')
                # Warm sessions can receive delayed notifications from an older
                # document. Unversioned diagnostics are usable for the initial
                # snapshot only; after changes their freshness is unproven.
                if (expected is None or reported == expected or reported is None and expected == 1):
                    self.diagnostics[p['uri']] = p.get('diagnostics', [])
        return message

    def request(self, method, params):
        self.next_id += 1
        ident = self.next_id
        self.send(dict(id=ident, method=method, params=params))
        while True:
            message = self.receive()
            if 'method' not in message and message.get('id') == ident:
                if 'error' in message:
                    raise ValueError('Language server rejected the query: ' + str(message['error'].get('code')))
                return message.get('result')

    def pushed_diagnostics(self, uri):
        # A push-only server may publish after didOpen and documentSymbol have returned.
        # A server that never publishes is killed; a warm pool discards it.
        expired = threading.Event()

        def stop_waiting():
            expired.set()
            self.process.kill()

        deadline = threading.Timer(PUSH_DIAGNOSTICS_TIMEOUT, stop_waiting)
        deadline.start()
        try:
            while uri not in self.diagnostics:
                self.receive()
        except (OSError, ValueError):
            if not expired.is_set():
                raise
        finally:
            deadline.cancel()
            deadline.join()
        return self.diagnostics.get(uri)


def _location(root, action, servers):
    language, kind = action['language'], action['operation']
    if language not in servers or kind not in KINDS:
        raise ValueError('Choose a supported language and code-intelligence operation')
    if any(key in action for key in ('hierarchy_cursor', 'hierarchy_limit')) and kind not in HIERARCHIES:
        raise ValueError('Hierarchy paging applies only to caller, callee and type hierarchy queries')
    if (type(action.get('hierarchy_limit', 8)) is not int or not 1 <= action.get('hierarchy_limit', 8) <= 8 or
            'hierarchy_cursor' in action and (not isinstance(action['hierarchy_cursor'], str) or
                                             not 1 <= len(action['hierarchy_cursor']) <= 512)):
        raise ValueError('Invalid language-server hierarchy page')
    file = (root / action['path']).resolve(strict=True)
    if not file.is_relative_to(root) or not file.is_file() or file.stat().st_size > 2 * 1024 * 1024:
        raise ValueError('Select a bounded file in the live checkout')
    line, character = action.get('line', 1), action.get('column', 1)
    if type(line) is not int or type(character) is not int or min(line, character) < 1:
        raise ValueError('Positions begin at line 1, UTF-16 column 1')
    text = file.read_text(encoding='utf-8')
    uri = file.as_uri()
    return language, kind, text, uri, line, character


def _hierarchy_result(client, action, uri, line, character, prepared):
    # A server can return multiple seeds at the selected position. Preserve its
    # actual null/empty distinction and page every seed in the same source/session.
    kind = action['operation']
    if prepared is not None and (not isinstance(prepared, list) or any(not isinstance(item, dict) for item in prepared)):
        raise ValueError('Language server returned an invalid hierarchy preparation')
    items = [] if prepared is None else prepared
    payload = [client.session_identity, action.get('workspace_identity'), action.get('source_sha'),
               action.get('_input_sha256'), kind, uri, line, character, prepared]
    binding = hashlib.sha256(json.dumps(payload, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    offset = 0
    if action.get('hierarchy_cursor'):
        try:
            token = action['hierarchy_cursor']
            old_binding, offset = json.loads(base64.b64decode(token + '=' * (-len(token) % 4), altchars=b'-_', validate=True))
            if old_binding != binding or type(offset) is not int or not 0 < offset < len(items):
                raise ValueError()
        except (ValueError, TypeError, json.JSONDecodeError):
            raise ValueError('Hierarchy continuation changed; restart the selected source query') from None
    rows, required_bytes = [], 0
    for item in items[offset:offset + action.get('hierarchy_limit', 8)]:
        relationships = client.request(HIERARCHIES[kind], {'item': item})
        if relationships is not None and (not isinstance(relationships, list) or
                                          any(not isinstance(value, dict) for value in relationships)):
            raise ValueError('Language server returned invalid hierarchy relationships')
        row = {'item': item, 'relationships': relationships,
               'relationship_status': 'NO_SERVER_RESULT' if relationships is None else 'OBSERVED' if relationships else 'OBSERVED_EMPTY'}
        required = len(json.dumps(row, separators=(',', ':')).encode())
        if required_bytes + required > MAX_HIERARCHY_BYTES:
            if not rows:
                return {'resolution': 'unavailable', 'operation': kind, 'result': [], 'applied': False,
                        'error': 'HIERARCHY_ITEM_EXCEEDS_BUDGET', 'hierarchy_items_total': len(items),
                        'hierarchy_collection_id': binding, 'hierarchy_item_offset': offset,
                        'hierarchy_items_returned': 0, 'hierarchy_items_remaining': len(items) - offset,
                        'hierarchy_page_complete': False, 'hierarchy_complete': False}
            break
        rows.append(row)
        required_bytes += required
    following = offset + len(rows)
    more = following < len(items)
    cursor = base64.urlsafe_b64encode(json.dumps([binding, following], separators=(',', ':')).encode()).decode().rstrip('=') if more else None
    return {'resolution': 'language_server', 'operation': kind, 'result': rows, 'applied': False,
            'hierarchy_status': 'NO_VALID_ITEM' if prepared is None else 'OBSERVED' if items else 'OBSERVED_EMPTY',
            'hierarchy_collection_id': binding,
            'hierarchy_items_total': len(items), 'hierarchy_item_offset': offset, 'hierarchy_items_returned': len(rows),
            'hierarchy_items_remaining': len(items) - following, 'hierarchy_has_more': more, 'hierarchy_next_cursor': cursor,
            'hierarchy_page_complete': prepared is not None and all(row['relationships'] is not None for row in rows),
            # This response alone covers the collection only when it starts at
            # zero and has no omissions. Consumers may assemble matching pages.
            'hierarchy_complete': prepared is not None and offset == 0 and not more and
                                  all(row['relationships'] is not None for row in rows)}


def _operation(client, capabilities, action, uri, line, character):
    kind = action['operation']
    provider, method = KINDS[kind]
    supported = capabilities.get(provider)
    if supported is None or supported is False:
        if kind == 'diagnostics' and capabilities.get('documentSymbolProvider'):
            client.request('textDocument/documentSymbol', {'textDocument': {'uri': uri}})
        if kind == 'diagnostics':
            diagnostics = client.pushed_diagnostics(uri)
            if diagnostics is not None:
                return {'resolution': 'language_server', 'operation': kind, 'result': diagnostics}
        return {'resolution': 'unavailable', 'operation': kind, 'next_action': 'Use lexical exploration or run the project compiler'}
    params = {'textDocument': {'uri': uri}}
    if kind != 'diagnostics':
        params['position'] = {'line': line - 1, 'character': character - 1}
    if kind == 'references':
        params['context'] = {'includeDeclaration': True}
    if kind == 'rename_preview':
        name = action.get('new_name')
        if not isinstance(name, str) or not 1 <= len(name) <= 200:
            raise ValueError('Supply a bounded proposed name')
        params['newName'] = name
    result = client.request(method, params)
    if kind in HIERARCHIES:
        return _hierarchy_result(client, action, uri, line, character, result)
    return {'resolution': 'language_server', 'operation': kind, 'result': result, 'applied': False}


def _target_bytes(root, relative, maximum):
    """Open each component below the checkout without following server-provided links."""
    if os.name != 'posix' or not hasattr(os, 'O_NOFOLLOW'):
        raise ValueError('Checkout-bound targets need descriptor-relative file access')
    parts = relative.parts
    if (not parts or len(parts) > 64 or any(part in {'.', '..'} or part.startswith('.') for part in parts)
            or relative.suffix.lower() not in {'.py', '.pyi', '.kt', '.kts', '.java', '.js', '.jsx', '.ts', '.tsx', '.mts', '.cts'}):
        raise ValueError('Not a supported checkout source')
    folder = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for part in parts[:-1]:
            child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=folder)
            os.close(folder)
            folder = child
        fd = os.open(parts[-1], os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=folder)
        with os.fdopen(fd, 'rb') as stream:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > maximum:
                raise ValueError('Not a bounded checkout source')
            raw = stream.read(maximum + 1)
            if len(raw) != info.st_size or b'\x00' in raw:
                raise ValueError('Source changed or is not text')
            return raw
    finally:
        os.close(folder)


def _position(lines, point):
    line, column = point['line'], point['character']
    if type(line) is not int or type(column) is not int or not 0 <= line < len(lines) or column < 0:
        raise ValueError('Invalid source position')
    if len(lines[line]) > 65536:
        raise ValueError('Oversized source line')
    encoded = lines[line].encode('utf-16-le')
    if column > len(encoded) // 2:
        raise ValueError('Column exceeds the observed line')
    encoded[:column * 2].decode('utf-16-le')  # Reject a split surrogate pair.
    return (line, column)


def _location_evidence(root, result, uri, digest):
    """Bind server locations to the bytes present at observation, without inferring runtime behavior."""
    kind = result.get('operation')
    if kind not in {'definition', 'references', 'implementations'} or result.get('resolution') != 'language_server':
        return result
    raw = result.get('result')
    targets = raw if isinstance(raw, list) else [] if raw is None else [raw]
    sources, observed = {}, []
    remaining = 4 * 1024 * 1024
    lines_left = 200000
    for row in targets[:128]:
        try:
            link = 'targetUri' in row
            value = row['targetUri' if link else 'uri']
            if not isinstance(value, str) or len(value) > 4096 or not value.startswith('file:///'):
                continue
            parsed = urlsplit(value)
            if parsed.netloc or parsed.query or parsed.fragment:
                continue
            file = Path(unquote(parsed.path, errors='strict'))
            relative = file.relative_to(root)
            path = relative.as_posix()
            if len(path) > 512 or file.as_uri() != value:
                continue
            if path not in sources:
                if len(sources) >= 32:
                    continue
                # Count failed targets too, including repeated invalid paths.
                sources[path] = None
                text = _target_bytes(root, relative, min(remaining, 2 * 1024 * 1024))
                remaining -= len(text)
                normalized = text.decode('utf-8').replace('\r\n', '\n').replace('\r', '\n')
                if value == uri and hashlib.sha256(normalized.encode()).hexdigest() != digest:
                    continue
                line_count = normalized.count('\n') + 1
                if line_count > lines_left:
                    continue
                lines_left -= line_count
                sources[path] = (hashlib.sha256(text).hexdigest(), normalized.split('\n'))
            if sources[path] is None:
                continue
            target_sha, lines = sources[path]
            span = row['targetSelectionRange' if link else 'range']
            start, end = _position(lines, span['start']), _position(lines, span['end'])
            if end < start:
                continue
            if link:
                outer = row['targetRange']
                if _position(lines, outer['start']) > start or _position(lines, outer['end']) < end:
                    continue
            observed.append({'path': path, 'file_sha256': target_sha,
                             'start': list(start), 'end': list(end), 'cross_file': value != uri})
        except (ValueError, TypeError, KeyError, OSError, OverflowError):
            continue
    status = ('NO_SERVER_RESULT' if raw is None else 'OBSERVED_EMPTY' if not targets else
              'PARTIAL' if len(observed) < len(targets) else 'OBSERVED')
    return dict(result, location_evidence={'schema': 'gateway.lsp-locations.v1', 'status': status,
        'input_sha256': digest, 'positions': 'ZERO_BASED_UTF16_END_EXCLUSIVE',
        'reported': len(targets), 'omitted': len(targets) - len(observed), 'locations': observed,
        'scope': 'OBSERVED_CHECKOUT_BYTES', 'runtime_verified': False, 'completion_authority': False})


def _initialize(client, root):
    capabilities = client.request('initialize', {
        'processId': None, 'rootUri': root.as_uri(), 'workspaceFolders': [{'name': root.name, 'uri': root.as_uri()}],
        'capabilities': {'workspace': {'configuration': True}, 'general': {'positionEncodings': ['utf-16']},
                         'textDocument': {'diagnostic': {}, 'publishDiagnostics': {}, 'callHierarchy': {}, 'typeHierarchy': {}, 'implementation': {}}}})['capabilities']
    client.send({'method': 'initialized', 'params': {}})
    return capabilities


def query(root, action, servers=None):
    """Compatibility one-shot API; production terminal uses the scoped pool."""
    root = root.resolve(strict=True)
    servers = SERVERS if servers is None else servers
    language, kind, text, uri, line, character = _location(root, action, servers)
    proc = subprocess.Popen(servers[language], cwd=root, env=_environment(root), stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    client = Client(proc)
    try:
        capabilities = _initialize(client, root)
        client.send({'method': 'textDocument/didOpen', 'params': {'textDocument': {
            'uri': uri, 'version': 1, 'languageId': language, 'text': text}}})
        digest = hashlib.sha256(text.encode()).hexdigest()
        result = _operation(client, capabilities, dict(action, _input_sha256=digest), uri, line, character)
        return _location_evidence(root, result, uri, digest)
    finally:
        proc.kill()
        proc.wait(timeout=5)
        proc.stdin.close()
        proc.stdout.close()


def _environment(root):
    """Both launch paths expose runtime locations and an isolated home only."""
    environment = {k: v for k, v in os.environ.items()
                   if k in {'PATH', 'JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'LANG'}}
    environment['HOME'] = str(root.parent / 'home')
    return environment


class SessionPool:
    """At most two warm servers inside one authorized isolated checkout.

    PID 1 owns this pool. Every terminal command invalidates it, and the host
    rechecks the session/policy/source before each request. Cancellation kills
    the affected process group; expiry/close reaps the owned server. The workspace
    container bounds descendant lifetime, including helpers in other groups.
    Servers never run as the root control user or access its private control socket.
    """
    def idle_processes(self):
        """Only the exact idle server is exempt; its children may still be busy."""
        with self.lock:
            identities = {}
            for row in self.rows.values():
                process = row['proc']
                if row['busy'] or process.poll() is not None:
                    continue
                try:
                    started = Path('/proc', str(process.pid), 'stat').read_text().rsplit(')', 1)[1].split()[19]
                    # A reaped/replaced PID cannot inherit this owner's exemption.
                    if process.poll() is None:
                        identities[process.pid] = started
                except (OSError, ValueError, IndexError):
                    pass
            return identities

    def __init__(self, root, identity, source_sha, deadline, *, servers=None, user=None, idle_seconds=60, maximum=2, query_seconds=30):
        self.root = root.resolve(strict=True)
        self.identity, self.source_sha, self.deadline = identity, source_sha, deadline
        self.root_identity = (self.root.stat().st_dev, self.root.stat().st_ino)
        self.servers = {key: tuple(value) for key, value in (SERVERS if servers is None else servers).items()}
        self.user, self.idle_seconds, self.maximum, self.query_seconds = user, min(120, max(.05, idle_seconds)), min(3, max(1, maximum)), min(60, max(.1, query_seconds))
        self.lock, self.rows, self.closed = threading.RLock(), {}, threading.Event()
        self.reaper = threading.Thread(target=self._reap, daemon=True)
        self.reaper.start()

    def _close_streams(self, row):
        for stream in (row['proc'].stdin, row['proc'].stdout):
            try:
                stream.close()
            except (OSError, ValueError):
                pass

    def _terminate(self, row):
        proc = row['proc']
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            pass
        # The query owns active descriptors until its cancellable IO has
        # stopped. Do not close or reuse a descriptor under a pending read.
        if not row['busy']:
            self._close_streams(row)

    def _remove(self, key):
        row = self.rows.get(key)
        if row:
            self._terminate(row)
            self.rows.pop(key, None)
        return row

    def _reap(self):
        while not self.closed.wait(.1):
            with self.lock:
                now = time.monotonic()
                for key, row in list(self.rows.items()):
                    if time.time() >= self.deadline or not row['busy'] and now - row['last_used'] >= self.idle_seconds:
                        self._remove(key)

    def invalidate(self):
        with self.lock:
            for key in list(self.rows):
                self._remove(key)

    def close(self):
        self.closed.set()
        self.invalidate()
        self.reaper.join(timeout=2)

    def query(self, action, cancel=None):
        cancel = cancel or threading.Event()
        if cancel.is_set() or self.closed.is_set() or time.time() >= self.deadline:
            raise InterruptedError('Language-server request stopped before source access')
        if (action.get('workspace_identity') != self.identity or action.get('source_sha') != self.source_sha or
                self.root_identity != (self.root.stat().st_dev, self.root.stat().st_ino)):
            raise PermissionError('Language-server workspace identity changed')
        language, kind, text, uri, line, character = _location(self.root, action, self.servers)
        key = hashlib.sha256(json.dumps([self.identity, self.source_sha, self.root_identity, language, self.servers[language]]).encode()).hexdigest()
        finished, stopped = threading.Event(), threading.Event()
        query_deadline = min(self.deadline, time.time() + self.query_seconds)
        watcher = None
        with self.lock:
            if cancel.is_set() or self.closed.is_set() or time.time() >= query_deadline:
                raise InterruptedError('Language-server request stopped before dispatch')
            row = self.rows.get(key)
            if row and (row['proc'].poll() is not None or row['queries'] >= 64 or time.monotonic() - row['last_used'] >= self.idle_seconds):
                self._remove(key)
                row = None
            if row and row['busy']:
                raise ValueError('A language-server query already owns this checkout session')
            reused = row is not None
            if row is None:
                if len(self.rows) >= self.maximum:
                    idle = sorted((row['last_used'], key) for key, row in self.rows.items() if not row['busy'])
                    if not idle:
                        raise ValueError('Language-server session allowance reached')
                    self._remove(idle[0][1])
                environment = _environment(self.root)
                privilege = {'user': self.user, 'group': self.user, 'extra_groups': []} if self.user is not None else {}
                proc = subprocess.Popen(self.servers[language], cwd=self.root, env=environment, stdin=subprocess.PIPE,
                                        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, bufsize=0, start_new_session=True, **privilege)
                row = {'proc': proc, 'client': None, 'capabilities': None, 'documents': {},
                       'queries': 0, 'last_used': time.monotonic(), 'busy': False}
                self.rows[key] = row
                try:
                    row['client'] = Client(proc)
                    row['client'].enable_cancellable_io()
                except BaseException:
                    self._remove(key)
                    raise
            row['busy'] = True
        def watch():
            while not finished.wait(.05):
                if cancel.is_set() or self.closed.is_set() or time.time() >= min(self.deadline, query_deadline):
                    stopped.set()
                    self._terminate(row)
                    return
        try:
            client = row['client']
            client.interrupted = lambda: (cancel.is_set() or stopped.is_set() or self.closed.is_set() or
                                          time.time() >= min(self.deadline, query_deadline))
            watcher = threading.Thread(target=watch, daemon=True)
            watcher.start()
            with self.lock:
                if (cancel.is_set() or stopped.is_set() or self.closed.is_set() or
                        time.time() >= min(self.deadline, query_deadline) or self.rows.get(key) is not row):
                    raise InterruptedError('Language-server request stopped before initialization')
            if row['capabilities'] is None:
                row['capabilities'] = _initialize(client, self.root)
            previous = row['documents'].get(uri)
            digest = hashlib.sha256(text.encode()).hexdigest()
            if previous is None:
                client.send({'method': 'textDocument/didOpen', 'params': {'textDocument': {
                    'uri': uri, 'version': 1, 'languageId': language, 'text': text}}})
                row['documents'][uri] = (digest, 1)
            elif previous[0] != digest:
                version = previous[1] + 1
                client.diagnostics.pop(uri, None)
                client.send({'method': 'textDocument/didChange', 'params': {'textDocument': {'uri': uri, 'version': version},
                                                                         'contentChanges': [{'text': text}]}})
                row['documents'][uri] = (digest, version)
            result = _operation(client, row['capabilities'], dict(action, _input_sha256=digest), uri, line, character)
            result = _location_evidence(self.root, result, uri, digest)
            # Watcher scheduling is not an admission witness. Serialize result
            # publication with pool invalidation and recheck the owned row.
            with self.lock:
                if (cancel.is_set() or stopped.is_set() or self.closed.is_set() or
                        time.time() >= min(self.deadline, query_deadline) or self.rows.get(key) is not row):
                    raise InterruptedError('Language-server query cancelled, expired or invalidated')
                row['queries'] += 1
                return dict(result, cache_hit=reused, session_queries=row['queries'], source_sha=self.source_sha,
                            workspace_identity=self.identity, input_sha256=digest, runtime_verified=False)
        except BaseException as failure:
            with self.lock:
                invalidated = self.rows.get(key) is not row
                if not invalidated:
                    self._remove(key)
            if (cancel.is_set() or stopped.is_set() or self.closed.is_set() or invalidated or
                    time.time() >= min(self.deadline, query_deadline)):
                raise InterruptedError('Language-server query cancelled or expired') from failure
            raise
        finally:
            finished.set()
            row['client'].interrupted = None
            if watcher is not None and watcher.ident is not None:
                watcher.join(timeout=2)
            with self.lock:
                row['last_used'], row['busy'] = time.monotonic(), False
                if row['proc'].poll() is not None:
                    if self.rows.get(key) is row:
                        self._remove(key)
                    else:
                        self._close_streams(row)


if __name__ == '__main__':
    try:
        print(json.dumps(query(Path.cwd().resolve(), json.loads(sys.argv[1]))))
    except (OSError, ValueError, KeyError) as error:
        print(json.dumps({'resolution': 'unavailable', 'error': str(error)[:300], 'next_action': 'Inspect lexical coverage or run the compiler'}))
        sys.exit(1)
