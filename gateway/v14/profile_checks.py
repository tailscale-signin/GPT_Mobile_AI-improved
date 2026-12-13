"""Run an Android-selected model's approved check without calling a host-side model."""
from v14.github_origins import GitHubOrigins, PUBLIC_GITHUB, job_token, require_policy_origin

import hashlib
import json
import re
import threading
import time
from urllib.parse import quote

from desktop.repository_validation import repository_name
from v14.engineering_backend import safe_path
from v14.engineering_crypto import EngineeringCipher
from v14.engineering_source import prepare_source
from v14.engineering_validation import load_policy, named_test_results, patch_identity, validate
from v14.execution_binding import fingerprint


class ProfileCheckRequestObserver:
    """Retain physical GitHub reads under the real profile-check owner."""
    LIMIT = 256

    def __init__(self, checks, owner, request_id, key):
        self.checks = checks
        self.owner = owner
        self.request_id = request_id
        self.key = key
        self.pending = {}
        self.bound = False

    def _store_many(self, records, *, insert, db=None):
        def update(db):
            self.checks.schema(db)
            row = db.execute(
                'SELECT receipt FROM engineering_profile_checks WHERE owner=? AND request_id=?',
                (self.owner, self.request_id),
            ).fetchone()
            if not row:
                raise ValueError('Workspace check physical request owner is missing')
            receipt = json.loads(EngineeringCipher.decrypt(db, self.key, row[0]))
            requests = receipt.setdefault('physical_requests', [])
            for record in records:
                position = next((index for index, item in enumerate(requests)
                                 if item.get('physical_request_id') == record['physical_request_id']), None)
                if position is None:
                    if not insert:
                        raise ValueError('Workspace check physical request start receipt is missing')
                    if len(requests) >= self.LIMIT:
                        raise ValueError('Workspace check physical request receipt capacity reached')
                    requests.append(record)
                else:
                    if insert or requests[position].get('finished') is not False:
                        raise ValueError('Workspace check physical request receipt already retained')
                    requests[position] = record
            db.execute(
                'UPDATE engineering_profile_checks SET updated=?,receipt=? WHERE owner=? AND request_id=?',
                (time.time(), EngineeringCipher.encrypt(db, self.key, json.dumps(receipt)),
                 self.owner, self.request_id),
            )
            return receipt
        return update(db) if db is not None else self.checks.store.tx(update)

    def _store(self, record, *, insert):
        return self._store_many((record,), insert=insert)

    def bind(self, *, db=None):
        if self.bound:
            return None
        receipt = self._store_many(tuple(self.pending.values()), insert=True, db=db) if self.pending else None
        self.bound = True
        return receipt

    def started(self, physical_request_id, *, method, path, preparation_ms,
                queue_wait_ms, dispatch_preparation_ms):
        if physical_request_id in self.pending:
            raise ValueError('Workspace check physical request already started')
        if not self.bound and len(self.pending) >= self.LIMIT:
            raise ValueError('Workspace check physical request receipt capacity reached')
        record = {
            'physical_request_id': physical_request_id,
            'owner_kind': 'PROFILE_CHECK',
            'owner': self.owner,
            'request_id': self.request_id,
            'method': method,
            'path': path,
            'preparation_ms': preparation_ms,
            'queue_wait_ms': queue_wait_ms,
            'dispatch_preparation_ms': dispatch_preparation_ms,
            'started_at_ms': int(time.time() * 1000),
            'finished': False,
        }
        if self.bound:
            self._store(record, insert=True)
        self.pending[physical_request_id] = record

    def finished(self, physical_request_id, *, status, success,
                 response_headers_ms, transport_and_decode_ms):
        record = self.pending.get(physical_request_id)
        if record is None:
            raise ValueError('Workspace check physical request start receipt is missing')
        if record.get('finished') is not False:
            raise ValueError('Workspace check physical request already finished')
        record = dict(record)
        record.update(status=status, success=success,
                      response_headers_ms=response_headers_ms,
                      transport_and_decode_ms=transport_and_decode_ms,
                      finished_at_ms=int(time.time() * 1000), finished=True)
        if self.bound:
            self._store(record, insert=False)
        self.pending[physical_request_id] = record


class ProfileChecks:
    def __init__(self, service):
        self.service = service
        self.store = service.store
        self.boot = service.bindings.boot_id

    def admitted(self, owner, repository, github_host=None):
        if not self.store.tx(lambda db: self.store.admission_settings(db, owner)['enabled']):
            raise PermissionError('Enable engineering for this paired owner')
        policy, _, image, commands, _ = load_policy(repository)
        require_policy_origin(policy, {"github_host": github_host})
        if policy.get('remote_profile_checks') is not True:
            raise PermissionError('Enable model-requested offline checks for this repository on the host')
        return hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest(), image, commands, (policy.get('prepared_environment') or {}).get('profile', 'Custom repository')

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS engineering_profile_checks (owner TEXT, request_id TEXT, fingerprint TEXT, boot TEXT, state TEXT, updated REAL, receipt TEXT, PRIMARY KEY(owner,request_id))')

    @staticmethod
    def verify_identity(db, key, row, common, signature):
        receipt = json.loads(EngineeringCipher.decrypt(db, key, row[3]))
        if any(receipt.get(k) != v for k,v in common.items()) or signature and signature != row[0]:
            raise ValueError('Workspace check identity changed')
        return receipt

    def preflight(self, owner, name, key, common, signature, action):
        def verify(db):
            self.schema(db)
            row = db.execute(
                'SELECT fingerprint,boot,state,receipt FROM engineering_profile_checks '
                'WHERE owner=? AND request_id=? AND updated>=?',
                (owner, name, time.time()-7*86400),
            ).fetchone()
            if row:
                self.verify_identity(db, key, row, common, signature)
            elif action == 'status':
                raise ValueError('Unknown workspace check')
        self.store.tx(verify)

    def execute(self, owner, args):
        if set(args) - {'action','github_host','repository','branch','head_sha','profile_binding','request_id','check_index','changes'}:
            raise ValueError('Unsupported profile workspace arguments')
        origins = getattr(self.service.backend, 'origins', PUBLIC_GITHUB)
        origins.require_request(args)
        repo = repository_name(args.get('repository'), **({'origins': origins} if origins.enterprise else {}))
        branch, head, binding = (args.get(k) for k in ('branch','head_sha','profile_binding'))
        if (not isinstance(branch, str) or not 1 <= len(branch) <= 240 or any(ord(c)<32 for c in branch)
                or not isinstance(head, str) or not re.fullmatch('[0-9a-f]{40}', head)
                or not isinstance(binding, str) or not re.fullmatch('[0-9a-f]{64}', binding))):
            raise ValueError('Specify the bound repository, branch, revision and profile')
        policy, image, commands, environment = self.admitted(owner, repo, args.get("github_host"))
        common = dict(repository=repo, branch=branch, head_sha=head, profile_binding=binding, executor='gateway', image=image, policy_sha256=policy)
        if origins.enterprise:
            common["github_host"] = origins.host
        backend = self.service.backend
        api = '/repos/' + repo
        action = args.get('action')
        if action == 'catalog':
            if origins.enterprise:
                backend.qualify_origin(args)
            ref = backend.api(api + '/git/ref/heads/' + quote(branch, safe=''), read_only=True)
            if ref.get('object', {}).get('sha') != head:
                raise ValueError('The selected working branch advanced. Refresh before running workspace tools.')
            return dict(common, checks=[dict(index=i, argv=cmd) for i, cmd in enumerate(commands)], network='none')
        name = args.get('request_id')
        if action not in {'run', 'status'} or not isinstance(name, str) or not re.fullmatch('[A-Za-z0-9_-]{1,64}', name):
            raise ValueError('Use catalog, or run/status with a stable request_id')
        key = fingerprint([owner, name])
        if action == 'run':
            index, edits = args.get('check_index'), args.get('changes', [])
            if type(index) is not int or not 0 <= index < len(commands) or not isinstance(edits, list) or len(edits)>20:
                raise ValueError('Select one approved check and up to twenty candidate edits')
            paths = set()
            for edit in edits:
                if not isinstance(edit, dict) or set(edit) != {'path','expected_blob_sha','content'}:
                    raise ValueError('Changes require a path, exact expected blob and text or deletion')
                path = safe_path(edit['path'])
                sha, content = edit['expected_blob_sha'], edit['content']
                if (path in paths or sha is not None and (not isinstance(sha, str) or not re.fullmatch('[0-9a-f]{40}', sha))
                        or content is None and sha is None or content is not None and (not isinstance(content,str) or '\x00' in content)):
                    raise ValueError('Invalid candidate change')
                paths.add(path)
            signature = fingerprint([common,index,edits])
        else:
            signature = None
        # Reject invalid or foreign retained requests before any physical read.
        # The claim transaction still revalidates identity after the live read;
        # this preflight is not an admission or a replacement for that fence.
        self.preflight(owner, name, key, common, signature, action)
        if origins.enterprise:
            backend.qualify_origin(args)
        observer = ProfileCheckRequestObserver(self, owner, name, key)
        ref = backend.api(api + '/git/ref/heads/' + quote(branch, safe=''), read_only=True,
                          physical_observer=observer)
        if ref.get('object', {}).get('sha') != head:
            raise ValueError('The selected working branch advanced. Refresh before running workspace tools.')
        def claim(db):
            self.schema(db)
            db.execute("DELETE FROM engineering_profile_checks WHERE updated<?", (time.time()-7*86400,))
            row = db.execute('SELECT fingerprint,boot,state,receipt FROM engineering_profile_checks WHERE owner=? AND request_id=?', (owner,name)).fetchone()
            if row:
                receipt = self.verify_identity(db, key, row, common, signature)
                observed = observer.bind(db=db)
                if observed is not None:
                    receipt = observed
                if row[2] == 'RUNNING' and row[1] != self.boot:
                    receipt.update(state='INTERRUPTED', error_type='GatewayRestart', finished_at=time.time())
                    db.execute(
                        'UPDATE engineering_profile_checks SET state=?,updated=?,receipt=? WHERE owner=? AND request_id=? AND boot=? AND state=?',
                        ('INTERRUPTED', time.time(), EngineeringCipher.encrypt(db, key, json.dumps(receipt)),
                         owner, name, row[1], 'RUNNING'),
                    )
                return False,receipt
            if action != 'run':
                raise ValueError('Unknown workspace check')
            if db.execute("SELECT COUNT(*) FROM engineering_profile_checks WHERE state='RUNNING' AND boot=? AND updated>?", (self.boot,time.time()-2000)).fetchone()[0] >= 2:
                raise ValueError('Two host checks are active. Resume after one finishes.')
            if db.execute('SELECT COUNT(*) FROM engineering_profile_checks WHERE owner=?', (owner,)).fetchone()[0] >= 512:
                raise ValueError('Workspace check retention allowance reached')
            receipt = dict(common, environment_profile=environment, state='RUNNING', request_id=name, check_index=index, started_at=time.time())
            db.execute('INSERT INTO engineering_profile_checks VALUES(?,?,?,?,?,?,?)',(owner,name,signature,self.boot,'RUNNING',time.time(),EngineeringCipher.encrypt(db,key,json.dumps(receipt))))
            # Admit the check and its already-observed reads in one durable
            # transaction; a failed bind must not strand a RUNNING admission.
            observed = observer.bind(db=db)
            return True, observed if observed is not None else receipt
        start,receipt = self.store.tx(claim)
        if start:
            try:
                threading.Thread(target=self.run, args=(owner, name, key, receipt.copy(), edits), daemon=True).start()
            except (RuntimeError, OSError) as error:
                # Preserve the admitted identity and any concurrent observations;
                # an unsuccessful thread launch is not a running check or a pass.
                def interrupt(db):
                    row = db.execute(
                        'SELECT boot,state,receipt FROM engineering_profile_checks WHERE owner=? AND request_id=?',
                        (owner, name),
                    ).fetchone()
                    if row is None or row[0] != self.boot:
                        raise ValueError('Workspace check dispatch owner is missing')
                    current = json.loads(EngineeringCipher.decrypt(db, key, row[2]))
                    if row[1] == 'RUNNING':
                        current.update(state='INTERRUPTED', error_type=type(error).__name__,
                                       dispatch_failed=True, finished_at=time.time())
                        db.execute(
                            'UPDATE engineering_profile_checks SET state=?,updated=?,receipt=? WHERE owner=? AND request_id=? AND boot=? AND state=?',
                            ('INTERRUPTED', time.time(), EngineeringCipher.encrypt(db, key, json.dumps(current)),
                             owner, name, self.boot, 'RUNNING'),
                        )
                    return current
                return self.store.tx(interrupt)
        return receipt

    def run(self, owner, name, key, receipt, edits):
        def active(db):
            row = db.execute('SELECT boot,state FROM engineering_profile_checks WHERE owner=? AND request_id=?',
                             (owner, name)).fetchone()
            return row is not None and tuple(row) == (self.boot, 'RUNNING')
        if not self.store.tx(active):
            return
        backend = self.service.backend
        repo, head = receipt['repository'], receipt['head_sha']
        root = '/repos/' + repo
        deadline = time.time()+1800
        job = dict(id='profile_'+key[:32], principal=owner, state='IMPLEMENT', deadline=deadline,
                   request={'repository':repo, 'branch':receipt['branch'], 'task_scope':'implement',
                            **({'github_host': receipt['github_host']} if receipt.get('github_host') else {})},
                   data={'head_sha':head, 'admission':{'policy_sha256':receipt['policy_sha256']}})
        service = self
        class Cancel:
            observed = 0
            denied = False
            def is_set(self):
                if time.monotonic()-self.observed > 2:
                    self.observed = time.monotonic()
                    try:
                        self.denied = service.admitted(owner, repo, receipt.get('github_host'))[0] != receipt['policy_sha256']
                    except (ValueError, OSError, PermissionError):
                        self.denied = True
                return self.denied or backend.stopping.is_set() or time.time() >= deadline
            def wait(self, seconds):
                backend.stopping.wait(seconds)
                return self.is_set()
        cancel = Cancel()
        observer = ProfileCheckRequestObserver(self, owner, name, key)
        observer.bind()
        try:
            commit = backend.api(root+'/git/commits/'+head, read_only=True, physical_observer=observer)
            tree = commit['tree']['sha']
            prepare_source(job, job_token(backend, job, read_only=True), tree, cancel)
            changes = []
            if edits:
                observed = backend.api(root+'/git/trees/'+tree+'?recursive=1', read_only=True,
                                       physical_observer=observer)
                if observed.get('truncated') is not False:
                    raise ValueError('Repository tree is incomplete')
                entries = {e['path']:e for e in observed['tree']}
                for edit in edits:
                    entry = entries.get(edit['path'], {})
                    if entry.get('sha') != edit['expected_blob_sha'] or entry.get('mode', '100644') not in {'100644','100755'}:
                        raise ValueError('Candidate source changed')
                    changes.append(dict(edit, mode=entry.get('mode','100644')))
            result = validate(job, changes, cancel=cancel, command_index=receipt['check_index'])
            cmd = next(iter(result.get('commands', [])), {})
            receipt.update(**named_test_results(cmd), changed_path_count=len(changes), state=result['status'], patch_identity=patch_identity(head, changes),
                           exit_code=cmd.get('exit_code'), output_sha256=cmd.get('output_sha256'),
                           output=cmd.get('output_tail','')[-6000:], scope='exploratory')
        except Exception as error:
            receipt.update(state='INTERRUPTED' if cancel.is_set() else 'FAILED', error_type=type(error).__name__)
        receipt['finished_at'] = time.time()
        def finish(db):
            row = db.execute('SELECT boot,state,receipt FROM engineering_profile_checks WHERE owner=? AND request_id=?',
                             (owner, name)).fetchone()
            if row is None or row[:2] != (self.boot, 'RUNNING'):
                return
            retained = json.loads(EngineeringCipher.decrypt(db, key, row[2]))
            receipt['physical_requests'] = retained.get('physical_requests', [])
            db.execute('UPDATE engineering_profile_checks SET state=?,updated=?,receipt=? WHERE owner=? AND request_id=? AND boot=? AND state=?',
                (receipt['state'],time.time(),EngineeringCipher.encrypt(db,key,json.dumps(receipt)),owner,name,self.boot,'RUNNING'))
        self.store.tx(finish)
