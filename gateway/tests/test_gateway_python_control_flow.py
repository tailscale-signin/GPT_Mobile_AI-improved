import sys
import textwrap
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.code_graph.extract import identity
from v14.code_graph.paging import cursor
from v14.code_graph.unreachable import inspect_source, unreachable_ranges


class ControlFlowTests(unittest.TestCase):
    def test_exception_paths_and_guarded_match_preserve_reachable_code(self):
        source = textwrap.dedent("""\
            def classify(value):
                try:
                    return int(value)
                except ValueError:
                    recover()
                reachable()
                match value:
                    case 0:
                        return 0
                    case _ if ready():
                        return 1
                reachable()
                try:
                    compute()
                except ValueError:
                    return 2
                else:
                    raise LookupError()
                dead_after_handlers()

            def cleanup(value):
                try:
                    work()
                finally:
                    return value
                dead_after_finally()

            def describe(value):
                match value:
                    case [first]:
                        raise ValueError(first)
                    case _ as other:
                        return other
                dead_after_match()
        """)
        lines = source.splitlines()
        actual = [(lines[item['line'] - 1].strip(), item['exit']) for item in unreachable_ranges(source)]
        self.assertEqual([('dead_after_handlers()', 'try_paths_terminate'), ('dead_after_finally()', 'finally_terminates'),
                          ('dead_after_match()', 'all_match_cases_terminate')], actual)

    def test_constant_loops_respect_break_target_and_pagination_version(self):
        source = textwrap.dedent("""\
            def run(rows):
                while False:
                    dead_loop_body()
                while True:
                    for row in rows:
                        consume(row)
                    else:
                        break
                else:
                    dead_loop_else()
                reachable_after_outer_break()
                while True:
                    for row in rows:
                        if row:
                            break
                dead_after_infinite_loop()
        """)
        lines = source.splitlines()
        findings = unreachable_ranges(source)
        self.assertEqual(['dead_loop_body()', 'dead_loop_else()', 'dead_after_infinite_loop()'],
                         [lines[item['line'] - 1].strip() for item in findings])
        sha, blob, namespace, path = 'c' * 40, 'b' * 40, 'owner', 'main.py'
        previous = cursor(identity(namespace, 'python.control_flow.v2', sha, path, blob), 1)
        with self.assertRaises(ValueError):
            inspect_source(dict(commit_sha=sha, result_cursor=previous), namespace, path, blob, source.encode(), {})
