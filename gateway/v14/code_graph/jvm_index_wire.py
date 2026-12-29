"""Lossless, bounded wire representation for compiler call-index identities.

Generated Kotlin classes and JVM descriptors are long and repeat at many call
sites. Schema 3 shares their owners, signatures and symbols without omitting any
source, method, call or provenance record. Expanded symbols are created once and
shared by every referring row; the input cannot amplify the unique symbol bytes
beyond the existing decoded-artifact budget.
"""
import base64
import re

from .jvm_hierarchy import MAX_CLASSES, MAX_INVOCATIONS, MAX_PARENTS, method_key, numbered, type_name
from .jvm_index_limits import JSON_LIMIT

# PR 4296 produced 453,356 methods and 817,408 invocations. Compact indexes
# may use spare invocation capacity for methods. Keep the original combined
# row, symbol, decoded byte and archive budgets, including during repacking.
LEGACY_MAX_METHODS = 350_000
MAX_METHODS = 500_000
MAX_SOURCE_ROWS = LEGACY_MAX_METHODS + MAX_INVOCATIONS
MAX_SYMBOLS = MAX_SOURCE_ROWS
SHARE_CALLS_AT = 350_000
FINGERPRINT_ENCODING = 'method_fingerprint_encoding'
TABLES = {'symbol_owners', 'symbol_signatures', 'symbols', FINGERPRINT_ENCODING}


def _pack_fingerprint(value):
    if not isinstance(value, str) or not re.fullmatch('[0-9a-f]{64}', value):
        raise ValueError('Invalid JVM method fingerprint')
    return base64.b64encode(bytes.fromhex(value)).decode('ascii')


def _unpack_fingerprint(value):
    if not isinstance(value, str) or len(value) != 44:
        raise ValueError('Invalid compact JVM method fingerprint')
    raw = base64.b64decode(value, validate=True)
    if len(raw) != 32 or base64.b64encode(raw).decode('ascii') != value:
        raise ValueError('Noncanonical JVM method fingerprint')
    return raw.hex()


class IndexBoundsError(ValueError):
    """Bounded counts only: symbol and source text never enter diagnostics."""

    def __init__(self, phase, tables):
        self.phase, self.tables = phase, tables
        self.failing_tables = [name for name, row in tables.items() if row['status'] in {'EXCEEDED', 'NOT_LIST'}]
        failures = '; '.join(f"{name} count={tables[name]['count']} bound={tables[name]['bound']}"
                             for name in self.failing_tables)
        super().__init__('Invalid compact JVM bounds: ' + failures)


def _table_bounds(data, phase):
    invocations = data.get('invocations')
    method_limit = MAX_METHODS
    if isinstance(invocations, list) and len(invocations) <= MAX_INVOCATIONS:
        method_limit = min(method_limit, MAX_SOURCE_ROWS - len(invocations))
    limits = {'symbol_owners': MAX_CLASSES + MAX_PARENTS, 'symbol_signatures': MAX_SYMBOLS,
              'symbols': MAX_SYMBOLS, 'methods': method_limit,
              'invocations': MAX_INVOCATIONS, 'classes': MAX_CLASSES}
    tables = {}
    for name, maximum in limits.items():
        if phase == 'SOURCE_ROWS' and name in TABLES:
            tables[name] = {'count': None, 'bound': maximum, 'status': 'NOT_BUILT'}
            continue
        value = data.get(name)
        count = len(value) if isinstance(value, list) else None
        tables[name] = {'count': count, 'bound': maximum,
                        'status': 'NOT_LIST' if count is None else 'EXCEEDED' if count > maximum else 'WITHIN_BOUND'}
    if any(row['status'] in {'EXCEEDED', 'NOT_LIST'} for row in tables.values()):
        raise IndexBoundsError(phase, tables)


def _local_calls(methods, invocations):
    """Replay the producer's ordered local edges, including repeated source lines."""
    ids = {row[0]: index for index, row in enumerate(methods)}
    if len(ids) != len(methods):
        raise ValueError('Ambiguous compact JVM method')
    for caller, symbol, _, line in invocations:
        if symbol in ids:
            if not numbered(line, 2 ** 31):
                raise ValueError('Invalid compact JVM call line')
            yield [caller, ids[symbol], line]


def _share_calls(packed):
    # Keep explicit rows on small, partial or independently ordered indexes.
    # Large Android graphs repeat the same local calls in the invocation table.
    calls = packed.get('calls')
    if not isinstance(calls, list) or not SHARE_CALLS_AT <= len(calls) <= len(packed['invocations']):
        return
    count = 0
    for expected in _local_calls(packed['methods'], packed['invocations']):
        if count == len(calls) or calls[count] != expected or any(type(x) is not int for x in calls[count]):
            return
        count += 1
    if count == len(calls):
        packed['calls'] = {'from_invocations': count}


def encode_index(data):
    if type(data.get('schema')) is not int or data['schema'] not in {1, 2, 3}:
        raise ValueError('Invalid JVM wire schema')
    if data['schema'] == 3:
        _compact_tables(data)
        return data
    if isinstance(data.get('calls'), dict):
        raise ValueError('Conflicting JVM call encoding')
    if data['schema'] == 1:
        if TABLES.intersection(data):
            raise ValueError('Conflicting JVM wire identities')
        return data
    if TABLES.intersection(data):
        raise ValueError('Conflicting JVM wire identities')
    # These row counts are invariant under lossless packing. Refuse them before
    # allocating unique-key maps; derived table counts remain explicitly unknown.
    _table_bounds(data, 'SOURCE_ROWS')
    keys = {row[0] for row in data['methods']}
    keys.update(row[1] for row in data['invocations'])
    parts = {key: method_key(key) for key in keys}
    owners = {owner for owner, _ in parts.values()}
    for owner, _, _, parent, interfaces in data['classes']:
        owners.add(owner)
        owners.update(name for name in (parent, *interfaces) if name)
    owner_names = sorted(owners)
    signatures = sorted({signature for _, signature in parts.values()})
    owner_ids = {name: i for i, name in enumerate(owner_names)}
    signature_ids = {name: i for i, name in enumerate(signatures)}
    symbol_names = sorted(parts)
    symbol_ids = {name: i for i, name in enumerate(symbol_names)}
    packed = dict(data, schema=3, symbol_owners=owner_names, symbol_signatures=signatures,
                  symbols=[[owner_ids[parts[key][0]], signature_ids[parts[key][1]]] for key in symbol_names])
    # At Android CI scale, reserving 64 hex characters per fingerprint can
    # crowd out the JaCoCo lines added after compilation. Carry all 32 bytes
    # in 44 characters on large graphs, keeping the existing smaller wire form.
    if len(data['methods']) > LEGACY_MAX_METHODS:
        packed[FINGERPRINT_ENCODING] = 'base64'
        packed['methods'] = [[symbol_ids[key], file, line, _pack_fingerprint(digest)]
                             for key, file, line, digest in data['methods']]
    else:
        packed['methods'] = [[symbol_ids[key], *row] for key, *row in data['methods']]
    packed['invocations'] = [[caller, symbol_ids[key], opcode, line]
                             for caller, key, opcode, line in data['invocations']]
    packed['classes'] = [[owner_ids[owner], file, flags, owner_ids[parent] if parent else None,
                           [owner_ids[name] for name in interfaces]]
                          for owner, file, flags, parent, interfaces in data['classes']]
    _compact_tables(packed)
    _share_calls(packed)
    return packed


def _compact_tables(data):
    """Share consumer admission with the producer before atomic publication."""
    _table_bounds(data, 'COMPACT_TABLES')
    owners, signatures, symbols = (data.get(key) for key in ('symbol_owners', 'symbol_signatures', 'symbols'))
    methods, invocations, classes = (data.get(key) for key in ('methods', 'invocations', 'classes'))
    if (any(not type_name(name) for name in owners) or len(set(owners)) != len(owners)
            or any(not isinstance(name, str) for name in signatures)):
        raise ValueError('Invalid compact JVM identity')
    if len(set(signatures)) != len(signatures):
        raise ValueError('Duplicate compact JVM signature')
    for signature in signatures:
        if method_key('X.' + signature)[1] != signature:
            raise ValueError('Invalid compact JVM signature')
    seen, expanded_bytes = set(), 0
    for row in symbols:
        if (not isinstance(row, list) or len(row) != 2 or not numbered(row[0], len(owners))
                or not numbered(row[1], len(signatures)) or tuple(row) in seen):
            raise ValueError('Invalid compact JVM symbol')
        seen.add(tuple(row))
        owner, signature = owners[row[0]], signatures[row[1]]
        if len(owner) + len(signature) + 1 > 8192:
            raise ValueError('Invalid compact JVM symbol length')
        expanded_bytes += len(owner.encode('utf-8')) + len(signature.encode('utf-8')) + 1
        if expanded_bytes > JSON_LIMIT:
            raise ValueError('Compact JVM symbol expansion exceeds its bound')
    encoded = FINGERPRINT_ENCODING in data
    if encoded and data[FINGERPRINT_ENCODING] != 'base64':
        raise ValueError('Unknown JVM method fingerprint encoding')
    for row in methods:
        if not isinstance(row, list) or len(row) != 4 or not numbered(row[0], len(symbols)):
            raise ValueError('Invalid compact JVM method')
        if encoded:
            _unpack_fingerprint(row[3])
    for row in invocations:
        if (not isinstance(row, list) or len(row) != 4 or not numbered(row[0], len(methods))
                or not numbered(row[1], len(symbols))):
            raise ValueError('Invalid compact JVM invocation')
    parent_count = 0
    for row in classes:
        if (not isinstance(row, list) or len(row) != 5 or not numbered(row[0], len(owners))
                or row[3] is not None and not numbered(row[3], len(owners))
                or not isinstance(row[4], list) or len(row[4]) > 64
                or any(not numbered(parent, len(owners)) for parent in row[4])):
            raise ValueError('Invalid compact JVM class')
        parent_count += int(row[3] is not None) + len(row[4])
        if parent_count > MAX_PARENTS:
            raise ValueError('Compact JVM parent bound exceeded')
    calls = data.get('calls')
    if isinstance(calls, dict):
        if (set(calls) != {'from_invocations'} or not numbered(calls['from_invocations'], len(invocations) + 1)
                or calls['from_invocations'] < 1):
            raise ValueError('Invalid compact JVM call count')
        if sum(1 for _ in _local_calls(methods, invocations)) != calls['from_invocations']:
            raise ValueError('Inconsistent compact JVM call count')
    return owners, signatures, symbols, methods, invocations, classes


def decode_index(data):
    """Validate compact references before allocating any expanded symbol table."""
    if not isinstance(data, dict) or type(data.get('schema')) is not int or data['schema'] not in {1, 2, 3}:
        raise ValueError('Invalid JVM wire schema')
    if data['schema'] != 3:
        if TABLES.intersection(data) or isinstance(data.get('calls'), dict):
            raise ValueError('Conflicting JVM wire identities')
        return data
    owners, signatures, symbols, methods, invocations, classes = _compact_tables(data)
    # Keep all rows that reference one symbol on the same Python string object.
    # Repeating a long descriptor at a million call sites cannot repeat its bytes.
    keys = [owners[owner] + '.' + signatures[signature] for owner, signature in symbols]
    expanded = {key: value for key, value in data.items() if key not in TABLES}
    encoded = FINGERPRINT_ENCODING in data
    expanded.update(schema=2,
                    methods=[[keys[symbol], file, line, _unpack_fingerprint(digest) if encoded else digest]
                             for symbol, file, line, digest in methods],
                    invocations=[[caller, keys[symbol], opcode, line] for caller, symbol, opcode, line in invocations],
                    classes=[[owners[owner], file, flags, owners[parent] if parent is not None else '',
                              [owners[name] for name in interfaces]]
                             for owner, file, flags, parent, interfaces in classes])
    if isinstance(data.get('calls'), dict):
        expanded['calls'] = list(_local_calls(methods, invocations))
    return expanded
