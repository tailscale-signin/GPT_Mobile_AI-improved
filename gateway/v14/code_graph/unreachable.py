"""Find Python statements after an unconditional exit in the same lexical suite."""
import ast

from .engine import encoded
from .extract import identity
from .paging import cursor, cursor_offset

MAX_ANALYSIS_BYTES = 256 * 1024
EXITS = (ast.Return, ast.Raise, ast.Break, ast.Continue)


def unreachable_ranges(source):
    # Compilation rejects context-invalid ASTs, e.g. a return at module scope.
    # No module is imported and no repository bytecode is executed.
    tree = ast.parse(source)
    compile(tree, '<repository source>', 'exec', dont_inherit=True)
    findings = []
    for owner in ast.walk(tree):
        for field in ('body', 'orelse', 'finalbody'):
            suite = getattr(owner, field, None)
            if not isinstance(suite, list):
                continue
            for index, statement in enumerate(suite):
                if isinstance(statement, EXITS) and index + 1 < len(suite):
                    following = suite[index + 1]
                    findings.append({'line': following.lineno, 'end_line': suite[-1].end_lineno,
                                     'column_utf8': following.col_offset, 'end_column_utf8': suite[-1].end_col_offset,
                                     'exit': type(statement).__name__.lower(), 'exit_line': statement.lineno,
                                     'exit_column_utf8': statement.col_offset})
                    break
    return sorted(findings, key=lambda row: (row['line'], row['column_utf8'], row['end_line']))


def inspect_source(request, namespace, path, blob, raw, envelope):
    result = dict(envelope, path=path, blob_sha=blob, analysis='python.same_suite_exit',
                  commit_sha=request['commit_sha'])
    try:
        findings = unreachable_ranges(raw)
    except (SyntaxError, ValueError, RecursionError, OverflowError):
        return dict(result, status='SOURCE_NOT_ANALYZED')
    binding = identity(namespace, 'python.same_suite_exit.v1', request['commit_sha'], path, blob)
    start = cursor_offset(request.get('result_cursor'), binding, len(findings))
    result.update(status='ANALYZED', total_findings=len(findings), findings=[], next_cursor=None, has_more=False)
    for index in range(start, min(start + request.get('limit', 30), len(findings))):
        next_cursor = cursor(binding, index + 1) if index + 1 < len(findings) else None
        candidate = dict(result, findings=[*result['findings'], findings[index]],
                         has_more=bool(next_cursor), next_cursor=next_cursor)
        if len(encoded(candidate).encode()) > request.get('budget_bytes', 16000):
            if not result['findings']:
                return dict(result, status='RESULT_ITEM_EXCEEDS_BUDGET', has_more=True)
            break
        result = candidate
    return result
