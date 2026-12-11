"""Locate Python statements made unreachable by exits or constant branches."""
import ast

from .engine import encoded
from .extract import identity
from .paging import cursor, cursor_offset

MAX_ANALYSIS_BYTES = 256 * 1024


def unreachable_ranges(source):
    # Compilation rejects context-invalid ASTs, e.g. a return at module scope.
    # No module is imported and no repository bytecode is executed.
    tree = ast.parse(source)
    compile(tree, '<repository source>', 'exec', dont_inherit=True)
    findings = []

    def report(statements, cause, reason):
        if statements:
            first, end = statements[0], statements[-1]
            decorators = getattr(first, 'decorator_list', [])
            start = decorators[0] if decorators else first
            findings.append({'line': start.lineno, 'end_line': end.end_lineno,
                             'column_utf8': max(0, start.col_offset - int(bool(decorators))),
                             'end_column_utf8': end.end_col_offset, 'exit': reason,
                             'exit_line': cause.lineno, 'exit_column_utf8': cause.col_offset})

    def visit(node):
        if isinstance(node, ast.If):
            if isinstance(node.test, ast.Constant) and type(node.test.value) is bool:
                taken, dead = (node.body, node.orelse) if node.test.value else (node.orelse, node.body)
                report(dead, node, 'constant_condition')
                return block(taken)
            left, right = block(node.body), block(node.orelse)
            return 'all_branches_terminate' if left and right else None
        for _, field in ast.iter_fields(node):
            if isinstance(field, list) and field:
                if isinstance(field[0], ast.stmt):
                    block(field)
                else:
                    for child in field:
                        if isinstance(child, (ast.ExceptHandler, ast.match_case)):
                            visit(child)
        if isinstance(node, (ast.Return, ast.Raise, ast.Break, ast.Continue)):
            return type(node).__name__.lower()
        return None

    def block(statements):
        for index, statement in enumerate(statements):
            reason = visit(statement)
            if reason:
                report(statements[index + 1:], statement, reason)
                return reason
        return None

    block(tree.body)
    return sorted(findings, key=lambda row: (row['line'], row['column_utf8'], row['end_line']))


def inspect_source(request, namespace, path, blob, raw, envelope):
    result = dict(envelope, path=path, blob_sha=blob, analysis='python.control_flow',
                  commit_sha=request['commit_sha'])
    try:
        findings = unreachable_ranges(raw)
    except (SyntaxError, ValueError, RecursionError, OverflowError):
        return dict(result, status='SOURCE_NOT_ANALYZED')
    binding = identity(namespace, 'python.control_flow.v2', request['commit_sha'], path, blob)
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
