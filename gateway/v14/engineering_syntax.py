"""Bounded declaration edits against inspected, immutable source bytes.

Parsing selects a declaration; it never executes source or grants write authority.
The normal multi-file proposal, secret scan and exact-patch validation still own
application. Unsupported or damaged syntax requires the existing exact-hunk path.
"""
import ast
import hashlib
import importlib
import json
from pathlib import PurePosixPath

from v14.code_graph.extract import LANGUAGES

MAX_BYTES = 512 * 1024
MAX_NODES = 50000
DECLARATIONS = frozenset({
    'function_declaration', 'method_declaration', 'method_definition',
    'class_declaration', 'interface_declaration', 'object_declaration',
    'enum_declaration', 'constructor_declaration', 'type_alias_declaration',
})


def digest(value):
    return hashlib.sha256(value).hexdigest()


def declarations(path, content):
    if not isinstance(content, str) or '\0' in content:
        raise ValueError('SYNTAX_SOURCE_INVALID')
    raw = content.encode('utf-8')
    if len(raw) > MAX_BYTES:
        raise ValueError('SYNTAX_SOURCE_SIZE_LIMIT')
    language = LANGUAGES.get(PurePosixPath(path).suffix.lower())
    if language is None:
        raise ValueError('SYNTAX_LANGUAGE_UNSUPPORTED')
    rows = []
    count = 0
    try:
        if language == 'python':
            root = ast.parse(content)
            lines = raw.splitlines(keepends=True)
            offsets = [0]
            for line in lines:
                offsets.append(offsets[-1] + len(line))
            stack = [(root, ())]
            while stack:
                node, scope = stack.pop()
                count += 1
                if count > MAX_NODES:
                    raise ValueError('SYNTAX_NODE_LIMIT')
                nested = scope
                if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                    nested = (*scope, node.name)
                    first = min([node.lineno, *(d.lineno for d in node.decorator_list)])
                    # Whole Python declaration lines retain decorators, indentation,
                    # comments and CRLF. AST byte columns need no Unicode guessing.
                    start, end = offsets[first - 1], offsets[node.end_lineno]
                    rows.append((type(node).__name__, '.'.join(nested), start, end, first, node.end_lineno))
                stack.extend((child, nested) for child in reversed(list(ast.iter_child_nodes(node))))
        else:
            from tree_sitter import Language, Parser
            module = 'typescript' if language == 'tsx' else language
            grammar = importlib.import_module('tree_sitter_' + module)
            factory = getattr(grammar, 'language_' + language) if module == 'typescript' else grammar.language
            root = Parser(Language(factory())).parse(raw).root_node
            if root.has_error:
                raise ValueError('SYNTAX_SOURCE_INVALID')
            stack = [(root, ())]
            while stack:
                node, scope = stack.pop()
                count += 1
                if count > MAX_NODES:
                    raise ValueError('SYNTAX_NODE_LIMIT')
                nested = scope
                if node.type in DECLARATIONS:
                    name = node.child_by_field_name('name')
                    if name is None:
                        name = next((child for child in node.named_children
                                     if child.type in {'identifier', 'simple_identifier', 'type_identifier'}), None)
                    if name is not None and name.end_byte - name.start_byte <= 512:
                        nested = (*scope, raw[name.start_byte:name.end_byte].decode('utf-8'))
                        rows.append((node.type, '.'.join(nested), node.start_byte, node.end_byte,
                                     node.start_point[0] + 1, node.end_point[0] + 1))
                stack.extend((child, nested) for child in reversed(node.named_children))
    except ImportError:
        raise ValueError('SYNTAX_PARSER_UNAVAILABLE') from None
    except (SyntaxError, RecursionError, UnicodeError):
        raise ValueError('SYNTAX_SOURCE_INVALID') from None
    source = digest(raw)
    return [{
        'symbol_id': digest(json.dumps([path, source, kind, name, start, end], ensure_ascii=True).encode()),
        'name': name, 'kind': kind, 'start_byte': start, 'end_byte': end,
        'start_line': first, 'end_line': last, 'expected_sha256': digest(raw[start:end]),
    } for kind, name, start, end, first, last in sorted(rows, key=lambda row: (row[2], -row[3]))]


def inspect(path, content, head, *, cursor=None):
    rows = declarations(path, content)
    binding = digest(json.dumps([head, path, digest(content.encode()), 'syntax-symbols-v1']).encode())
    offset = 0
    if cursor is not None:
        if (not isinstance(cursor, dict) or set(cursor) != {'binding', 'offset'}
                or cursor['binding'] != binding or type(cursor['offset']) is not int
                or not 0 <= cursor['offset'] <= len(rows)):
            raise ValueError('Syntax cursor belongs to another source revision or file')
        offset = cursor['offset']
    end = min(offset + 40, len(rows))
    return {'path': path, 'symbols': rows[offset:end], 'total': len(rows),
            'next_cursor': {'binding': binding, 'offset': end} if end < len(rows) else None,
            'source_sha256': digest(content.encode()), 'source_inspected': False,
            'scope': 'DECLARATION_NAVIGATION', 'execution_status': 'NOT_RUN'}


def apply(path, original, edits, spans):
    if not isinstance(edits, list) or not 1 <= len(edits) <= 30:
        raise ValueError('Supply 1–30 structured declaration edits')
    rows = {row['symbol_id']: row for row in declarations(path, original)}
    raw = original.encode('utf-8')
    changes, consumed = [], 0
    for edit in edits:
        if (not isinstance(edit, dict) or set(edit) != {'symbol_id', 'expected_sha256', 'replacement'}
                or not isinstance(edit['symbol_id'], str) or not isinstance(edit['replacement'], str)):
            raise ValueError('Structured edit requires symbol_id, expected_sha256 and replacement')
        row = rows.get(edit['symbol_id'])
        if row is None or row['expected_sha256'] != edit['expected_sha256']:
            raise ValueError('SYNTAX_SYMBOL_CONFLICT: inspect the current declaration identity')
        start, end = row['start_byte'], row['end_byte']
        char_start, char_end = len(raw[:start].decode('utf-8')), len(raw[:end].decode('utf-8'))
        if not any(left <= char_start and char_end <= right for left, right in spans):
            raise ValueError('Read the complete declaration before proposing its replacement')
        replacement = edit['replacement'].encode('utf-8')
        consumed += end - start + len(replacement)
        if consumed > MAX_BYTES or b'\0' in replacement:
            raise ValueError('Structured patch exceeds the text budget')
        changes.append((start, end, replacement))
    changes.sort(key=lambda row: row[0])
    if any(left[1] > right[0] for left, right in zip(changes, changes[1:])):
        raise ValueError('Structured declarations must not overlap')
    result = raw
    for start, end, replacement in reversed(changes):
        result = result[:start] + replacement + result[end:]
    content = result.decode('utf-8')
    # Validate the entire resulting file, including the surrounding scope. No
    # declaration is partially accepted when another replacement is invalid.
    declarations(path, content)
    return content, consumed
