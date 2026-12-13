"""Lossless, bounded wire representation for compiler call-index identities.

Generated Kotlin classes and JVM descriptors are long and repeat at many call
sites. Schema 3 shares their owners, signatures and symbols without omitting any
source, method, call or provenance record. Expanded symbols are created once and
shared by every referring row; the input cannot amplify the unique symbol bytes
beyond the existing decoded-artifact budget.
"""
from .jvm_hierarchy import MAX_CLASSES, MAX_INVOCATIONS, MAX_PARENTS, method_key, numbered, type_name
from .jvm_index_limits import JSON_LIMIT

MAX_METHODS = 350000
MAX_SYMBOLS = MAX_METHODS + MAX_INVOCATIONS
TABLES = {'symbol_owners', 'symbol_signatures', 'symbols'}


def encode_index(data):
    if type(data.get('schema')) is not int or data['schema'] not in {1, 2, 3}:
        raise ValueError('Invalid JVM wire schema')
    if data['schema'] == 3:
        _compact_tables(data)
        return data
    if data['schema'] == 1:
        if TABLES.intersection(data):
            raise ValueError('Conflicting JVM wire identities')
        return data
    if TABLES.intersection(data):
        raise ValueError('Conflicting JVM wire identities')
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
    packed['methods'] = [[symbol_ids[key], *row] for key, *row in data['methods']]
    packed['invocations'] = [[caller, symbol_ids[key], opcode, line]
                             for caller, key, opcode, line in data['invocations']]
    packed['classes'] = [[owner_ids[owner], file, flags, owner_ids[parent] if parent else None,
                           [owner_ids[name] for name in interfaces]]
                          for owner, file, flags, parent, interfaces in data['classes']]
    _compact_tables(packed)
    return packed


def _compact_tables(data):
    """Share consumer admission with the producer before atomic publication."""
    owners, signatures, symbols = (data.get(key) for key in ('symbol_owners', 'symbol_signatures', 'symbols'))
    methods, invocations, classes = (data.get(key) for key in ('methods', 'invocations', 'classes'))
    if (not isinstance(owners, list) or len(owners) > MAX_CLASSES + MAX_PARENTS
            or not isinstance(signatures, list) or len(signatures) > MAX_SYMBOLS
            or not isinstance(symbols, list) or len(symbols) > MAX_SYMBOLS
            or not isinstance(methods, list) or len(methods) > MAX_METHODS
            or not isinstance(invocations, list) or len(invocations) > MAX_INVOCATIONS
            or not isinstance(classes, list) or len(classes) > MAX_CLASSES):
        raise ValueError('Invalid compact JVM bounds')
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
    for row in methods:
        if not isinstance(row, list) or len(row) != 4 or not numbered(row[0], len(symbols)):
            raise ValueError('Invalid compact JVM method')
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
    return owners, signatures, symbols, methods, invocations, classes


def decode_index(data):
    """Validate compact references before allocating any expanded symbol table."""
    if not isinstance(data, dict) or type(data.get('schema')) is not int or data['schema'] not in {1, 2, 3}:
        raise ValueError('Invalid JVM wire schema')
    if data['schema'] != 3:
        if TABLES.intersection(data):
            raise ValueError('Conflicting JVM wire identities')
        return data
    owners, signatures, symbols, methods, invocations, classes = _compact_tables(data)
    # Keep all rows that reference one symbol on the same Python string object.
    # Repeating a long descriptor at a million call sites cannot repeat its bytes.
    keys = [owners[owner] + '.' + signatures[signature] for owner, signature in symbols]
    expanded = {key: value for key, value in data.items() if key not in TABLES}
    expanded.update(schema=2,
                    methods=[[keys[symbol], *row] for symbol, *row in methods],
                    invocations=[[caller, keys[symbol], opcode, line] for caller, symbol, opcode, line in invocations],
                    classes=[[owners[owner], file, flags, owners[parent] if parent is not None else '',
                              [owners[name] for name in interfaces]]
                             for owner, file, flags, parent, interfaces in classes])
    return expanded
