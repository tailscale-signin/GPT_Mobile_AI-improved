"""Shared high-confidence credential rules and generated-publication admission.

Findings expose positions only. These rules complement provider push protection
and the repository's full-history scanner; they do not prove absence of every
possible secret or establish whether a credential is live.
"""
import hashlib
from pathlib import PurePosixPath
import re

from v14.execution_binding import ExecutionBindingError


PATTERNS = [
    re.compile(rb'ghs_[A-Za-z0-9._-]{36,}'),
    re.compile(rb'gh[pousr]_[A-Za-z0-9]{36,}'),
    re.compile(rb'github_pat_[A-Za-z0-9_]{60,}'),
    re.compile(rb'-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----'),
    re.compile(rb'(?:sk-(?:proj-|svcacct-|ant-api[0-9]+-|or-v1-)|gsk_|nvapi-)[A-Za-z0-9_-]{32,}'),
    re.compile(rb'AIza[0-9A-Za-z_-]{35}'),
    re.compile(rb'GOCSPX-[A-Za-z0-9_-]{20,}'),
    re.compile(rb'AKIA[0-9A-Z]{16}'),
]


def findings(data):
    positions = sorted({match.start() for pattern in PATTERNS for match in pattern.finditer(data)})
    lines, previous, line = set(), 0, 1
    for position in positions:
        line += data.count(b'\n', previous, position)
        lines.add(line)
        previous = position
    return sorted(lines)


def first_finding(data):
    positions = [match.start() for pattern in PATTERNS if (match := pattern.search(data)) is not None]
    return data.count(b'\n', 0, min(positions)) + 1 if positions else None


def private_path(path):
    # Generated repository paths may be published from a Windows workspace.
    # Match protected basenames using the same case-insensitive rule as suffixes.
    name = path.name.lower()
    return (path.suffix.lower() in {'.jks', '.keystore', '.p12', '.pfx', '.key'} or
            name in {'google-services.json', 'local.properties', '.env'} or
            name.startswith('.env.') and name not in {'.env.example', '.env.sample'})


def require_safe_publication(changes, summary=None):
    """Check exact outgoing file contents, names and commit prose before a Git write."""
    if not isinstance(changes, list) or len(changes) > 20:
        raise ValueError('Generated publication needs a bounded change list')
    files, total = 0, 0
    identities = hashlib.sha256()
    for index, change in enumerate(changes):
        if not isinstance(change, dict) or not isinstance(change.get('path'), str):
            raise ValueError('Generated publication needs exact file identities')
        path, content = change['path'], change.get('content')
        raw_path = path.encode('utf-8')
        if len(raw_path) > 1600 or first_finding(raw_path):
            raise ExecutionBindingError('GENERATED_SECRET_DETECTED',
                                        f'Generated change {index + 1} has a potential credential in its filename; value withheld.', 400)
        identities.update(len(raw_path).to_bytes(8, 'big') + raw_path)
        if content is None:
            # Removing an existing credential file is permitted; no old bytes
            # are sent as a new blob. Existing history still needs remediation.
            identities.update(b'D')
            continue
        if not isinstance(content, str):
            raise ValueError('Generated publication only accepts UTF-8 text')
        raw = content.encode('utf-8')
        if len(raw) > 4 * 1024 * 1024:
            raise ValueError('Generated file exceeds the credential scanning bound')
        if private_path(PurePosixPath(path)):
            raise ExecutionBindingError('GENERATED_PRIVATE_FILE',
                                        f'Generated change {index + 1} targets private configuration or key material; publication stopped.', 400)
        line = first_finding(raw)
        if line:
            raise ExecutionBindingError('GENERATED_SECRET_DETECTED',
                                        f'Generated change {index + 1} contains a potential credential on line {line}; value withheld.', 400)
        identities.update(b'W' + len(raw).to_bytes(8, 'big') + raw)
        files += 1
        total += len(raw)
    if summary is not None:
        if not isinstance(summary, str) or len(summary.encode('utf-8')) > 16 * 1024:
            raise ValueError('Generated commit message exceeds its scanning bound')
        if first_finding(summary.encode('utf-8')):
            raise ExecutionBindingError('GENERATED_SECRET_DETECTED',
                                        'Generated commit message contains a potential credential; value withheld.', 400)
    return {'schema': 'gateway.generated-secret-scan.v1', 'status': 'PASSED',
            'scope': 'HIGH_CONFIDENCE_GENERATED_TEXT_AND_PRIVATE_FILENAMES',
            'scanned_files': files, 'scanned_bytes': total, 'changes_sha256': identities.hexdigest(),
            'message_sha256': hashlib.sha256(summary.encode('utf-8')).hexdigest() if summary is not None else None,
            'credential_liveness_checked': False, 'full_history_scanned': False}
