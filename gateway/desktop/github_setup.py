"""GitHub setup and connection checks for the Windows Settings window."""
import json
import queue
import re
import sqlite3
import threading
import time
import uuid
import webbrowser
from pathlib import Path
from urllib.parse import quote

import requests

from desktop.addons import load_addons
from desktop.github_credentials import read_token, remove_token, save_token, token_bytes
from v14.engineering_backend import GitHubEngineeringBackend
from v14.engineering_crypto import EngineeringCipher
from v14.github_api_governor import DurableGitHubCooldowns, GitHubApiGovernor, GitHubApiRateWait

CREATE_TOKEN_URL = 'https://github.com/settings/personal-access-tokens/new'
GITHUB_ADDONS = {'github-official', 'github-codefirst'}
ANONYMOUS_GITHUB_PACING_IDENTITY = 'gateway-desktop-anonymous-api.github.com'


class DesktopGitHubRequestObserver:
    """Encrypted physical-read receipts for one real desktop connection check."""
    LIMIT = 16

    def __init__(self, root, request_id, repository, authenticated):
        try:
            request_id = uuid.UUID(str(request_id)).hex
        except (ValueError, TypeError, AttributeError):
            raise ValueError('GitHub connection checks require a request UUID') from None
        self.path = Path(root) / 'data' / 'jobs.sqlite3'
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.request_id = request_id
        self.repository = repository
        self.authenticated = authenticated
        self.identity = None
        self._begin()

    def _tx(self, action):
        db = sqlite3.connect(self.path, timeout=10)
        try:
            db.execute('PRAGMA busy_timeout=10000')
            db.execute('BEGIN IMMEDIATE')
            result = action(db)
            db.commit()
            return result
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    @staticmethod
    def _schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS desktop_github_request_receipts ('
                   'installation_id TEXT NOT NULL, request_id TEXT NOT NULL, updated REAL NOT NULL, '
                   'receipt TEXT NOT NULL, PRIMARY KEY(installation_id,request_id))')

    def _begin(self):
        def insert(db):
            self._schema(db)
            try:
                row = db.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
            except sqlite3.OperationalError:
                row = None
            if not row or not isinstance(row[0], str) or not row[0]:
                raise ValueError('Start Gateway before checking a GitHub connection')
            installation = row[0]
            identity = 'desktop-github-check:' + installation + ':' + self.request_id
            db.execute('DELETE FROM desktop_github_request_receipts WHERE updated<?',
                       (time.time() - 7 * 86400,))
            if db.execute('SELECT COUNT(*) FROM desktop_github_request_receipts '
                          'WHERE installation_id=?', (installation,)).fetchone()[0] >= 1024:
                raise ValueError('GitHub connection check receipt capacity reached')
            receipt = {
                'schema': 'gateway.desktop-github-requests.v1',
                'owner_kind': 'DESKTOP_INSTALLATION',
                'installation_id': installation,
                'request_id': self.request_id,
                'repository': self.repository,
                'authenticated': self.authenticated,
                'state': 'RUNNING',
                'started_at_ms': int(time.time() * 1000),
                'physical_requests': [],
            }
            if db.execute('SELECT 1 FROM desktop_github_request_receipts WHERE installation_id=? AND request_id=?',
                          (installation, self.request_id)).fetchone():
                raise ValueError('GitHub connection check request was already used')
            db.execute('INSERT INTO desktop_github_request_receipts VALUES(?,?,?,?)',
                       (installation, self.request_id, time.time(),
                        EngineeringCipher.encrypt(db, identity, json.dumps(receipt, separators=(',', ':')))))
            return installation, identity
        self.installation, self.identity = self._tx(insert)

    def _change(self, action):
        def update(db):
            self._schema(db)
            row = db.execute('SELECT receipt FROM desktop_github_request_receipts '
                             'WHERE installation_id=? AND request_id=?',
                             (self.installation, self.request_id)).fetchone()
            if not row:
                raise ValueError('GitHub connection check owner is missing')
            receipt = json.loads(EngineeringCipher.decrypt(db, self.identity, row[0]))
            action(receipt)
            db.execute('UPDATE desktop_github_request_receipts SET updated=?,receipt=? '
                       'WHERE installation_id=? AND request_id=?',
                       (time.time(), EngineeringCipher.encrypt(
                           db, self.identity, json.dumps(receipt, separators=(',', ':'))),
                        self.installation, self.request_id))
            return receipt
        return self._tx(update)

    def started(self, physical_request_id, *, method, path, preparation_ms,
                queue_wait_ms, dispatch_preparation_ms):
        def append(receipt):
            requests = receipt['physical_requests']
            if receipt['state'] != 'RUNNING' or any(
                    item.get('physical_request_id') == physical_request_id for item in requests):
                raise ValueError('GitHub connection physical request identity is not available')
            if len(requests) >= self.LIMIT:
                raise ValueError('GitHub connection request receipt capacity reached')
            requests.append({
                'physical_request_id': physical_request_id,
                'method': method,
                'path': path,
                'preparation_ms': preparation_ms,
                'queue_wait_ms': queue_wait_ms,
                'dispatch_preparation_ms': dispatch_preparation_ms,
                'started_at_ms': int(time.time() * 1000),
                'finished': False,
            })
        self._change(append)

    def finished(self, physical_request_id, *, status, success,
                 response_headers_ms, transport_and_decode_ms):
        def finish(receipt):
            matches = [item for item in receipt['physical_requests']
                       if item.get('physical_request_id') == physical_request_id]
            if len(matches) != 1 or matches[0].get('finished') is not False:
                raise ValueError('GitHub connection physical request start receipt is missing')
            matches[0].update(status=status, success=success,
                              response_headers_ms=response_headers_ms,
                              transport_and_decode_ms=transport_and_decode_ms,
                              finished_at_ms=int(time.time() * 1000), finished=True)
        self._change(finish)

    def completed(self, success):
        def finish(receipt):
            if receipt['state'] != 'RUNNING':
                raise ValueError('GitHub connection check is already complete')
            receipt['state'] = 'SUCCEEDED' if success else 'FAILED'
            receipt['finished_at_ms'] = int(time.time() * 1000)
        self._change(finish)


def durable_github_governor(root):
    """Use the Gateway job journal for desktop and worker GitHub pacing."""
    path = Path(root) / 'data' / 'jobs.sqlite3'

    def transaction(action):
        path.parent.mkdir(parents=True, exist_ok=True)
        db = sqlite3.connect(path, timeout=10)
        try:
            db.execute('PRAGMA busy_timeout=10000')
            db.execute('BEGIN IMMEDIATE')
            result = action(db)
            db.commit()
            return result
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    return GitHubApiGovernor(cooldowns=DurableGitHubCooldowns(transaction))


def configured_connection(root, config):
    from desktop.control_store import require_github_credential_use
    require_github_credential_use(root)
    saved = read_token(root)
    if saved is not None:
        return 'Windows Credential Manager', saved

    def addons():
        path = Path(config['mcp_config']) if config['mcp_config'] else Path(root) / 'data' / 'mcp.json'
        try:
            settings, _ = load_addons(path)
        except FileNotFoundError:
            return {}
        except (OSError, ValueError):
            raise ValueError('Check the MCP configuration file in Add-ons.') from None
        return {name: value for name, value in settings['mcpServers'].items() if name in GITHUB_ADDONS and not value.get('disabled')}

    return GitHubEngineeringBackend.configured_credential(addons, read_only=True)


def test_connection(token, repository, *, governor=None, root=None, request_id=None):
    from desktop.control_store import require_github_credential_use
    from v14.github_credential_use import require_managed_github_credential_use
    def require_current():
        if root is None:
            require_managed_github_credential_use()
        else:
            require_github_credential_use(root)
    require_current()
    if repository and (not re.fullmatch(r'[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}', repository) or
                       {'.', '..'} & set(repository.split('/'))):
        raise ValueError('Enter a repository as owner/name.')
    if token is None and not repository:
        raise ValueError('Enter a repository to test public access.')
    if root is not None:
        governor = governor or durable_github_governor(root)
        observer = DesktopGitHubRequestObserver(
            root, request_id or uuid.uuid4(), repository, token is not None)
    else:
        observer = None
        governor = governor or GitHubApiGovernor()
    headers = {'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28'}
    if token is not None:
        token_bytes(token)
        headers['Authorization'] = 'Bearer ' + token
        governor = governor or GitHubApiGovernor()

    def get(path):
        started = time.monotonic()
        physical_request_id = None
        dispatched = None
        response_headers_ms = None
        recorded = False
        try:
            queued = time.monotonic()
            pacing_identity = token if token is not None else ANONYMOUS_GITHUB_PACING_IDENTITY
            with governor.lease(pacing_identity):
                admitted = time.monotonic()
                require_current()
                physical_request_id = 'ghd_' + uuid.uuid4().hex
                if observer is not None:
                    observer.started(
                        physical_request_id, method='GET', path=path,
                        preparation_ms=max(0, int((queued - started) * 1000)),
                        queue_wait_ms=max(0, int((admitted - queued) * 1000)),
                        dispatch_preparation_ms=max(0, int((time.monotonic() - admitted) * 1000)),
                    )
                dispatched = time.monotonic()
                with requests.get('https://api.github.com' + path, headers=headers, auth=lambda request: request,
                                  allow_redirects=False, stream=True, timeout=(5, 10)) as response:
                    status = response.status_code
                    response_headers_ms = max(0, int((time.monotonic() - dispatched) * 1000))
                    governor.observe(pacing_identity, status, response.headers)
                    if status == 401:
                        raise ValueError('GitHub rejected the token. Check whether it has expired.')
                    if status == 429 or (status == 403 and (response.headers.get('X-RateLimit-Remaining') == '0' or 'Retry-After' in response.headers)):
                        raise ValueError('GitHub limited these requests. Try again later.')
                    if status in {403, 404}:
                        raise ValueError('GitHub did not grant access. Check the repository name, token access and Contents permission.')
                    if status != 200:
                        raise ValueError(f'GitHub returned HTTP {status}.')
                    value = GitHubEngineeringBackend.read_response(response, False)
                    if observer is not None:
                        observer.finished(
                            physical_request_id, status=status, success=True,
                            response_headers_ms=response_headers_ms,
                            transport_and_decode_ms=max(0, int((time.monotonic() - dispatched) * 1000)),
                        )
                        recorded = True
                    return value
        except GitHubApiRateWait:
            raise ValueError('GitHub limited these requests. Try again later.') from None
        except PermissionError:
            raise
        except (requests.RequestException, OSError):
            raise ValueError('Could not reach GitHub from this PC.') from None
        finally:
            if observer is not None and physical_request_id is not None and dispatched is not None and not recorded:
                try:
                    observer.finished(
                        physical_request_id, status=locals().get('status'), success=False,
                        response_headers_ms=response_headers_ms,
                        transport_and_decode_ms=max(0, int((time.monotonic() - dispatched) * 1000)),
                    )
                except Exception:
                    # Preserve the original connection failure. The encrypted
                    # unfinished start remains evidence that receipt completion failed.
                    pass

    try:
        identity = get('/user') if token is not None else None
        account = identity.get('login') if identity is not None else None
        actor_id = identity.get('id') if identity is not None else None
        if token is not None and (not isinstance(account, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,100}', account)
                                  or type(actor_id) is not int or actor_id <= 0):
            raise ValueError('GitHub did not confirm an account for this token.')
        if token is not None:
            governor.bind_account(token, actor_id)
        if not repository:
            result = f'GitHub confirmed {account}.'
        else:
            path = '/repos/' + repository
            metadata = get(path)
            if metadata.get('full_name', '').lower() != repository.lower() or (token is None and metadata.get('private') is not False):
                raise ValueError('GitHub did not confirm access to this repository.')
            branch = metadata.get('default_branch')
            if not isinstance(branch, str) or not branch:
                raise ValueError('GitHub did not report a default branch for this repository.')
            get(path + '/git/ref/heads/' + quote(branch, safe=''))
            result = f'{account} can read {repository}.' if account else f'Public access to {repository} confirmed.'
        if observer is not None:
            observer.completed(True)
        return result
    except BaseException:
        if observer is not None:
            try:
                observer.completed(False)
            except Exception:
                pass
        raise


def build_github_settings(frame, root, config, public_maps, network_engineering, copilot_jobs=None, *, managed_maps=False):
    # The headless server imports this module for its connection checks only.
    import tkinter as tk
    from tkinter import ttk
    pacing = durable_github_governor(root)
    ttk.Checkbutton(frame, text='Enable public repository maps', variable=public_maps,
                    state='disabled' if managed_maps else 'normal').grid(row=2, column=0, columnspan=3, sticky='w')
    ttk.Label(frame, text=('Edit public repository maps in Gateway → Settings. This utility displays the current applied value.' if managed_maps else
                          'Public maps work without a token. Save settings and restart to apply this option.'),
              style='Muted.TLabel', wraplength=570).grid(row=3, column=0, columnspan=3, sticky='w', pady=(3, 18))
    ttk.Checkbutton(frame, text='Allow retained shared-network engineering work to continue',
                    variable=network_engineering).grid(row=4, column=0, columnspan=3, sticky='w')
    ttk.Label(frame, text='New phone engineering jobs require an approved paired owner in Gateway → Android controls. This legacy permission preserves previously accepted shared-network work.',
              style='Muted.TLabel', wraplength=570).grid(row=5, column=0, columnspan=3, sticky='w', pady=(3, 18))

    status = tk.StringVar()
    ttk.Label(frame, textvariable=status, style='Muted.TLabel', wraplength=570).grid(row=6, column=0, columnspan=3, sticky='w', pady=(0, 7))
    ttk.Label(frame, text='Personal access token').grid(row=7, column=0, sticky='w', padx=(0, 16))
    secret = ttk.Entry(frame, show='*')
    secret.grid(row=7, column=1, columnspan=2, sticky='ew', pady=5)
    ttk.Label(frame, text='Repository to test (optional)').grid(row=8, column=0, sticky='w', padx=(0, 16))
    repository = ttk.Entry(frame)
    repository.grid(row=8, column=1, columnspan=2, sticky='ew', pady=5)
    ttk.Label(frame, text='For maps, grant Contents read access to your selected repositories. Saved tokens go in Windows Credential Manager.',
              style='Muted.TLabel', wraplength=570).grid(row=9, column=0, columnspan=3, sticky='w', pady=(5, 10))

    actions = ttk.Frame(frame)
    actions.grid(row=10, column=0, columnspan=3, sticky='w')
    result_text = tk.StringVar()
    ttk.Label(frame, textvariable=result_text, style='Muted.TLabel', wraplength=570).grid(row=11, column=0, columnspan=3, sticky='w', pady=(9, 0))
    if copilot_jobs is not None:
        ttk.Checkbutton(frame, text='Allow Gateway to supervise Copilot cloud tasks',
                        variable=copilot_jobs).grid(row=12, column=0, columnspan=3, sticky='w', pady=(18, 3))
        ttk.Label(frame, text='On by default. A GitHub conversation must allow Copilot and select this Gateway to delegate a task. Connect an eligible Copilot account with Agent tasks access. Progress distinguishes a saved request from an accepted or running cloud task. Accepted tasks continue while your phone is disconnected. Turning this off blocks new tasks; it does not cancel work already accepted by GitHub. Save settings and restart to apply.',
                  style='Muted.TLabel', wraplength=570).grid(row=13, column=0, columnspan=3, sticky='w', pady=(3, 12))
    results = queue.Queue()
    pending_token = None
    busy = False

    def refresh_status():
        try:
            from desktop.control_store import github_credentials_suspended
            if github_credentials_suspended(root):
                status.set('GitHub connections are suspended by this host. Resume in Gateway GitHub settings.')
                return
            source, _ = configured_connection(root, config)
            status.set('GitHub connection configured · ' + source)
        except PermissionError:
            status.set('The host GitHub credential policy is unavailable. Restore it before using a connection.')
        except ValueError:
            status.set('Connect an account for private repositories or saved jobs.')

    def set_busy(value):
        nonlocal busy
        busy = value
        for widget in (secret, repository, connect, check, remove):
            widget.configure(state='disabled' if value else 'normal')

    def start(connecting):
        nonlocal pending_token
        if busy:
            return
        target = repository.get().strip()
        token = secret.get().strip()
        try:
            if connecting:
                token_bytes(token)
            elif not token:
                try:
                    _, token = configured_connection(root, config)
                except ValueError:
                    token = None
        except (ValueError, PermissionError) as error:
            result_text.set(str(error))
            return
        pending_token = token if connecting else None
        set_busy(True)
        result_text.set('Checking GitHub…')

        def work():
            try:
                results.put((True, test_connection(
                    token, target, governor=pacing, root=root, request_id=uuid.uuid4())))
            except (ValueError, PermissionError) as error:
                results.put((False, str(error)))
            except Exception:
                results.put((False, 'GitHub returned an unreadable response.'))

        threading.Thread(target=work, daemon=True).start()

    def disconnect():
        try:
            remove_token(root)
            refresh_status()
            result_text.set('Saved Windows token removed.')
        except ValueError as error:
            result_text.set(str(error))

    connect = ttk.Button(actions, text='Connect', command=lambda: start(True))
    check = ttk.Button(actions, text='Test connection', command=lambda: start(False))
    remove = ttk.Button(actions, text='Remove saved token', command=disconnect)
    create = ttk.Button(actions, text='Create GitHub token', command=lambda: webbrowser.open(CREATE_TOKEN_URL))
    for widget in (connect, check, remove, create):
        widget.pack(side='left', padx=(0, 7))
    refresh_status()

    def refresh():
        nonlocal pending_token
        try:
            success, message = results.get_nowait()
        except queue.Empty:
            return
        set_busy(False)
        if success and pending_token is not None:
            try:
                save_token(root, pending_token)
                secret.delete(0, tk.END)
                refresh_status()
                message += ' The token is saved.'
            except ValueError as error:
                message = str(error)
        pending_token = None
        result_text.set(message)

    frame.bind('<Map>', lambda _: refresh_status())
    return refresh
