"""Paged search of an owner's active and retained engineering work, including archived payloads."""
from hashlib import sha256
import unicodedata

from v14.conversations import Conversations

SCAN_LIMIT = 100


def folded(text):
    return unicodedata.normalize('NFKC', text).casefold()


def search(service, principal, *, query='', repository='', job_state='', limit=25, cursor=None):
    if (any(not isinstance(value, str) or len(value) > size or any(ord(ch) < 32 for ch in value)
            for value, size in ((query, 256), (repository, 256), (job_state, 48)))
            or type(limit) is not int or not 1 <= limit <= 50):
        raise ValueError('Invalid engineering history filters')
    term, repo, status = folded(query.strip()), repository.strip().lower(), job_state.strip().upper()

    def page(db):
        scope = ['engineering.history.v1', Conversations.identity(db), principal,
                 sha256(term.encode('utf-8')).hexdigest(), repo, status]
        before = None
        if cursor is not None:
            previous = Conversations.decode_cursor(db, cursor)
            before = previous.get('before')
            if previous.get('scope') != scope or type(before) is not int or before < 1:
                raise ValueError('The history cursor or its filters changed')
        # The per-page scan budget also applies to sparse matches. Fetch only
        # row identities for lookahead, and hydrate one owned job at a time.
        sql = 'SELECT rowid FROM engineering_jobs WHERE principal=?'
        args = [principal]
        if before is not None:
            sql += ' AND rowid<?'
            args.append(before)
        if status:
            sql += ' AND state=?'
            args.append(status)
        ids = db.execute(sql + ' ORDER BY rowid DESC LIMIT ?', (*args, SCAN_LIMIT + 1)).fetchall()
        items = []
        examined = 0
        for (row_id,) in ids[:SCAN_LIMIT]:
            examined += 1
            row = db.execute('SELECT data,state,revision FROM engineering_jobs WHERE rowid=? AND principal=?',
                             (row_id, principal)).fetchone()
            job = service.store.decode(row, db)
            if job['principal'] != principal or not service.authorized(job):
                continue
            request = job['request']
            if repo and request['repository'].lower() != repo:
                continue
            fields = [job['id'], job['state'], request['repository'], request['branch'], request['objective'],
                      request['model'], request.get('profile_name'), job['data'].get('head_sha'), job['data'].get('pr')]
            if term and not any(term in folded(str(field)) for field in fields if field is not None):
                continue
            # Return navigation metadata only. Notes, commands, provider text,
            # source and the original objective stay in their protected views.
            items.append({'job_id': job['id'], 'repository': request['repository'], 'branch': request['branch'],
                          'model': request['model'], 'state': job['state'], 'revision': job['revision'],
                          'created_at': job['created_at'], 'head_sha': job['data'].get('head_sha'),
                          'pull_request': job['data'].get('pr')})
            if len(items) == limit:
                break
        more = len(ids) > examined
        after = Conversations.encode_cursor(db, {'scope': scope, 'before': ids[examined - 1][0]}) if more else None
        return {'schema': 'gateway.engineering-history.v1', 'items': items, 'has_more': more, 'next_cursor': after}

    return service.store.read(page)
