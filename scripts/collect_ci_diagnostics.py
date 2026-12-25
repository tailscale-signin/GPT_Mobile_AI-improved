#!/usr/bin/env python3
"""Produce bounded, redacted diagnostics. Never upload raw environment variables."""
import argparse
import json
import os
import re
from collections import Counter
from pathlib import Path

ANSI = re.compile(r'\x1b\[[0-9;]*[A-Za-z]')
ERROR = re.compile(
    r'(?:^e: |error:|fatal:|FAILURE:|Caused by:|Execution failed for task|OutOfMemoryError|'
    r'licenses? not accepted|Could not resolve|'
    r'#\s*(?:SIG(?:SEGV|BUS|ABRT|ILL|FPE)\b|EXCEPTION_ACCESS_VIOLATION\b|C\s+\[[^]]+\])|'
    r"Process '[^']+' finished with non-zero exit value \d+|"
    r'(?:^|\s)[A-Za-z_$][\w.$]*\s+>\s+.{1,400}\s+FAILED\s*$|'
    r'\b\d+ tests? completed, [1-9]\d* failed\b)', re.I)
TOKEN = re.compile(r'(?:ghs_[A-Za-z0-9._-]+|gh[pousr]_[A-Za-z0-9]+|github_pat_[A-Za-z0-9_]+|Bearer\s+\S+|(?:token|password|secret|authorization)\s*[:=]\s*\S+)', re.I)
MAX_LOG_BYTES = 8 * 1024 * 1024


def summarize(text):
    errors = []
    for line in text.splitlines():
        clean = re.sub(r'Authorization\s*:\s*(?:Bearer|Basic)\s+\S+', '[REDACTED]', ANSI.sub('', line), flags=re.I)
        clean = TOKEN.sub('[REDACTED]', clean).strip()
        if ERROR.search(clean):
            errors.append(clean[:500])
    grouped = Counter(errors)
    return {'first_actionable_failure': errors[0] if errors else None,
            'groups': [{'message': message, 'count': count} for message, count in list(grouped.items())[:30]]}


def capture_log(path, max_bytes=MAX_LOG_BYTES):
    """Read complete small logs or bounded, non-overlapping whole-line head/tail samples."""
    if max_bytes < 2:
        raise ValueError('Log capture requires at least two bytes')
    with path.open('rb') as stream:
        size = os.fstat(stream.fileno()).st_size
        if size <= max_bytes:
            chunks = [stream.read(size)]
        else:
            head_bytes = max_bytes // 2
            tail_bytes = max_bytes - head_bytes
            head = stream.read(head_bytes)
            # A cut line could manufacture a failure or split a credential.
            head = head[:head.rfind(b'\n') + 1]
            stream.seek(size - tail_bytes - 1)
            boundary = stream.read(1)
            tail = stream.read(tail_bytes)
            if boundary != b'\n':
                first_newline = tail.find(b'\n')
                tail = tail[first_newline + 1:] if first_newline >= 0 else b''
            chunks = [head, tail]
    captured = sum(map(len, chunks))
    return {'file': path.name, 'truncated': captured < size,
            'capture_scope': 'FULL' if captured == size else 'HEAD_AND_TAIL',
            'captured_bytes': captured, 'omitted_bytes': max(0, size - captured),
            **summarize('\n'.join(chunk.decode('utf-8', errors='replace') for chunk in chunks))}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('logs', nargs='*')
    parser.add_argument('--output', default='ci-diagnostics.json')
    args = parser.parse_args()
    reports = []
    for name in args.logs:
        path = Path(name)
        if not path.is_file():
            continue
        reports.append(capture_log(path))
    result = {'schema_version': 1, 'head_sha': os.getenv('GITHUB_SHA'), 'run_id': os.getenv('GITHUB_RUN_ID'), 'reports': reports}
    Path(args.output).write_text(json.dumps(result, indent=2) + '\n')
    if os.getenv('GITHUB_STEP_SUMMARY'):
        with Path(os.environ['GITHUB_STEP_SUMMARY']).open('a') as stream:
            stream.write('\n### First actionable failures\n\n')
            for report in reports:
                # Escape markdown so remote output cannot inject summary links or HTML.
                message = (report['first_actionable_failure'] or 'No recognized failure in captured log data').replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;').replace('`', "'")
                stream.write(f"- {report['file']}: `{message}`\n")


if __name__ == '__main__':
    main()
