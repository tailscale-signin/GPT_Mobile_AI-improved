#!/usr/bin/env python3
"""Inspect phone publication holds on a stopped Gateway. This is never an agent tool.

Only the local operator can record an independent review. A terminal decision
retires the exact hold. It cannot clear a GitHub execution journal or retry a write.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'gateway'))
from v14.engineering_operations import publication_scope
from v14.github_origins import GitHubOrigins


def inspect(db, scope):
    row = db.execute('SELECT attempt,started_ms FROM engineering_phone_publications '
                     'WHERE scope=? AND outcome IS NULL', (scope,)).fetchone()
    return {'attempt': row[0], 'started_ms': row[1]} if row else None


def close_reviewed(db, scope, expected, evidence, decision):
    if (not re.fullmatch('[0-9a-f]{64}', expected['attempt']) or not re.fullmatch('[0-9a-f]{64}', evidence)
            or decision not in ('applied', 'absent')):
        raise ValueError('The original attempt, receipt digest and observed decision are required.')
    with db:
        db.execute('BEGIN IMMEDIATE')
        if inspect(db, scope) != expected:
            raise ValueError('The pending publication changed. Inspect its current state.')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_phone_reviews (attempt TEXT PRIMARY KEY, '
                   'scope TEXT NOT NULL, receipt TEXT NOT NULL, decision TEXT NOT NULL, reviewed_ms INTEGER NOT NULL)')
        db.execute('INSERT INTO engineering_phone_reviews VALUES(?,?,?,?,?)',
                   (expected['attempt'], scope, evidence, decision, int(time.time() * 1000)))
        if db.execute('UPDATE engineering_phone_publications SET outcome=-1 WHERE scope=? '
                      'AND attempt=? AND started_ms=? AND outcome IS NULL',
                      (scope, expected['attempt'], expected['started_ms'])).rowcount != 1:
            raise ValueError('Could not retire the exact reviewed publication.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('database', type=Path, help='Local Gateway data/jobs.sqlite3')
    parser.add_argument('repository', help='owner/repo')
    parser.add_argument('--host', default='github.com')
    parser.add_argument('--attempt')
    parser.add_argument('--receipt', type=Path, help='Local record of independent provider readback')
    parser.add_argument('--observed', choices=['applied', 'absent'])
    args = parser.parse_args()
    origin = GitHubOrigins.from_endpoint(args.host)
    origin.repository_url(args.repository)
    scope = publication_scope(origin.host, args.repository)
    update = any((args.attempt, args.receipt, args.observed))
    url = args.database.resolve(strict=True).as_uri() + ('?mode=rw' if update else '?mode=ro')
    db = sqlite3.connect(url, uri=True, timeout=3)
    try:
        row = inspect(db, scope)
        print(json.dumps({'host': origin.host, 'repository': args.repository, 'pending': row}))
        if not update:
            return
        if not (sys.stdin.isatty() and row and row['attempt'] == args.attempt and args.receipt and args.observed):
            parser.error('Review needs a terminal, the exact held attempt, a receipt and the observed outcome.')
        if not args.receipt.is_file() or not 0 < args.receipt.stat().st_size <= 2_000_000:
            parser.error('Choose a nonempty review receipt of at most 2 MB.')
        digest = hashlib.sha256(args.receipt.read_bytes()).hexdigest()
        print('Stop the original phone task and Gateway. Verify the exact effect using GitHub history before proceeding.')
        print('Missing or hidden objects, timeouts and expired sessions alone cannot establish absence.')
        phrase = f'reviewed {origin.host}/{args.repository} {args.attempt} {args.observed}'
        if input(f'Type "{phrase}" to record your decision\n') != phrase:
            parser.error('Review cancelled.')
        close_reviewed(db, scope, row, digest, args.observed)
        print('Recorded the local review. No remote request was sent.')
    finally:
        db.close()


if __name__ == '__main__':
    main()
