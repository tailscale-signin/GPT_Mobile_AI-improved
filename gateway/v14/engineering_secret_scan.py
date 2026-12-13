"""Shared high-confidence credential rules and generated-publication admission.

Findings expose positions only. These rules complement provider push protection
and the repository's full-history scanner; they do not prove absence of every
possible secret or establish whether a credential is live.
"""
import hashlib
import json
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


# The model boundary also receives structured tool results and excerpts, some
# of which carry short-lived credentials unlike the static publication scan.
_MASK = '[REDACTED_CREDENTIAL]'
_FIELD_NAME = (
    r'(?:cookie|set[-_]?cookie|x[-_]?auth[-_]?token|x[-_]?gateway[-_]?management|'
    r'(?:proxy[-_]?)?authorization|(?:x[-_]?)?api[-_]?key|password|passwd|'
    r'(?:client[-_]?)?secret|private[-_]?key|(?:aws[-_]?)?secret[-_]?access[-_]?key|'
    r'(?:aws[-_]?)?session[-_]?token|(?:oauth|installation|app|user|bearer)[-_]?token|'
    r'(?:openai|anthropic|google|gemini|groq|openrouter|azure[-_]?openai)[-_]?api[-_]?key|'
    r'github[-_]?(?:personal[-_]?access[-_]?token|app[-_]?private[-_]?key)|'
    r'(?:github|gh|access|refresh|id|auth|personal[-_]?access)[-_]?token|token|'
    r'x-amz-(?:credential|signature|security-token)|x-goog-(?:credential|signature)|sig)')
_FIELD = re.compile(_FIELD_NAME, re.I)
# A stream checkpoint may end mid-value, before a closing quote.
_ASSIGNMENT = re.compile(r"(?<![\w-])" + _FIELD_NAME + r"""["']?\s*[:=]\s*(?=\S)""", re.I)
_TOKEN = re.compile(
    r'(?i)gh[pousr]_[a-z0-9._-]+|github_pat_[a-z0-9_]+|'
    r'\bbearer[ \t]+[a-z0-9._~+/=-]+|https?://[^\s/@]+@|'
    r'\bbasic[ \t]+[a-z0-9+/]{12,}={0,2}|'
    r'\bsk-[a-z0-9_-]{32,}')
_PROVIDER = re.compile(b'|'.join(pattern.pattern for pattern in PATTERNS))


def model_projection(value, *, credentials=(), credential_mask=_MASK):
    """Project structured evidence without changing original evidence or action bytes."""
    secrets = sorted({item for item in credentials if isinstance(item, str) and item}, key=len, reverse=True)

    def unique_object(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            # A discarded duplicate could otherwise hide a secret in the serialized text.
            raise ExecutionBindingError('MODEL_CONTENT_AMBIGUOUS', 'Duplicate model content fields cannot be inspected.')
        return result

    def visit(item, level):
        if level > 64:
            raise ExecutionBindingError('MODEL_CONTENT_TOO_DEEP', 'Model content exceeds the credential inspection depth.')
        if isinstance(item, dict):
            out = {}
            # HTTP archives and SDK diagnostics may represent headers as rows.
            sensitive_row = any(isinstance(key, str) and key.casefold() in {'name', 'key', 'header'}
                                and isinstance(name, str) and _FIELD.fullmatch(name.strip())
                                for key, name in item.items())
            for key, child in item.items():
                if isinstance(key, str) and visit(key, level + 1) != key:
                    # Substituting dictionary keys could merge distinct entries.
                    raise ExecutionBindingError('MODEL_CREDENTIAL_KEY', 'Model content has a sensitive field name.')
                if (isinstance(key, str) and (_FIELD.fullmatch(key.strip()) or
                        (sensitive_row and key.casefold() in {'value', 'values'})) and child is not None and child != ''):
                    out[key] = _MASK
                else:
                    out[key] = visit(child, level + 1)
            return out
        if isinstance(item, (list, tuple)):
            if len(item) == 2 and isinstance(item[0], str) and _FIELD.fullmatch(item[0].strip()) and not (
                    isinstance(item[1], str) and _FIELD.fullmatch(item[1])):
                return type(item)((item[0], _MASK))
            return type(item)(visit(child, level + 1) for child in item)
        if not isinstance(item, str) or not item:
            return item
        if item.lstrip().startswith(('{', '[')) and item.rstrip().endswith(('}', ']')):
            try:
                document = json.loads(item, object_pairs_hook=unique_object)
            except json.JSONDecodeError:
                pass  # A partial stream or non-JSON source still needs text inspection.
            except ExecutionBindingError:
                raise
            except (ValueError, RecursionError):
                raise ExecutionBindingError('MODEL_CONTENT_INVALID', 'Model content exceeds JSON inspection limits.') from None
            else:
                projected = visit(document, level + 1)
                if projected != document:
                    return json.dumps(projected, ensure_ascii=False)
                return item
        # Withhold the entire leaf for PEM material and unstructured assignments.
        # A partial match must never leave a password suffix or private key body.
        if 'PRIVATE KEY-----' in item or _ASSIGNMENT.search(item):
            return _MASK
        for secret in secrets:
            item = item.replace(secret, credential_mask)
        text = _TOKEN.sub(_MASK, item)
        return _PROVIDER.sub(_MASK.encode(), text.encode('utf-8', 'surrogatepass')).decode('utf-8', 'surrogatepass')

    return visit(value, 0)


def require_clean_model_content(value):
    """Abort exact-byte operations instead of counting or applying a substitute."""
    if model_projection(value) != value:
        raise ExecutionBindingError('MODEL_CREDENTIAL_DETECTED',
                                    'Potential credential in model content. Sensitive data withheld.', 400)


def connection_credentials(config):
    """Snapshot secrets from the admitted connection before asynchronous I/O."""
    values = set()
    if isinstance(config, dict):
        for mapping in (config, config.get('env'), config.get('headers')):
            if not isinstance(mapping, dict):
                continue
            for name, value in mapping.items():
                if not isinstance(name, str) or not isinstance(value, str) or not value:
                    continue
                if (_FIELD.fullmatch(name.strip()) or
                        re.search(r'(?i)[_-](?:token|api[_-]?key|password|secret|private[_-]?key)$', name)):
                    values.add(value)
                    # An SDK may echo only the opaque part of an auth header.
                    parts = value.split(None, 1)
                    if len(parts) == 2 and parts[0].lower() in {'bearer', 'basic', 'token'}:
                        values.add(parts[1])
    return frozenset(values)


def tool_projection(value, credentials):
    """A projection failure is not evidence that an external mutation failed."""
    try:
        return model_projection(value, credentials=credentials)
    except ExecutionBindingError:
        return {'isError': True, 'error': {'code': 'TOOL_RESULT_WITHHELD',
                'message': 'Response withheld by credential inspection. Verify the original operation before any retry.'}}
