"""Exercise the real CI result validators with synthetic packets, never an Android device."""
import ast
import contextlib
import io
from pathlib import Path
import re
import sys
import tempfile
import textwrap
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from check_native_memory_smoke import check_instrumentation


def methods(source):
    return re.findall(r'@Test\s+fun\s+(\w+)\s*\(', source)


def packets(cases, missing=None, skipped=None):
    rows = []
    for test_class, test in cases:
        if (test_class, test) == missing:
            continue
        identity = f'INSTRUMENTATION_STATUS: class={test_class}\nINSTRUMENTATION_STATUS: test={test}\n'
        rows.append(identity + 'INSTRUMENTATION_STATUS_CODE: 1\n')
        rows.append(identity + f'INSTRUMENTATION_STATUS_CODE: {-3 if (test_class, test) == skipped else 0}\n')
    return ''.join(rows) + 'INSTRUMENTATION_CODE: -1\n'


class StartupCiProtocolTest(unittest.TestCase):
    def startup_cases(self):
        package = 'dev.chungjungsoo.gptmobile.presentation.ui.chat.'
        folder = ROOT / 'app/src/androidTest/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat'
        return {
            f'startup-{kind}-instrumentation.txt': [(package + name, method) for method in methods((folder / f'{name}.kt').read_text())]
            for kind, name in (('content', 'ChatStartupContentInstrumentedTest'), ('transition', 'ChatStartupTransitionInstrumentedTest'))
        }

    def acceptance_checks(self):
        runner = (ROOT / 'scripts/run_release0950_acceptance.sh').read_text()
        block = runner.split("python3 - <<'CHECK'\n", 1)[1].split('\nCHECK', 1)[0]
        names = set(self.startup_cases())
        nodes = [node for node in ast.parse(block).body if any(isinstance(part, ast.Constant) and isinstance(part.value, str) and part.value in names for part in ast.walk(node))]
        self.assertEqual(2, len(nodes), 'Both startup classes need their own complete result checks')
        return compile(ast.Module(body=nodes, type_ignores=[]), '<acceptance startup packet checks>', 'exec')

    def test_acceptance_requires_every_current_startup_method(self):
        calls = []
        exec(self.acceptance_checks(), {'folder': Path('evidence'), 'check_instrumentation': lambda path, test_class, test: calls.append((path.name, test_class, test))})
        expected = [(name, test_class, test) for name, cases in self.startup_cases().items() for test_class, test in cases]
        self.assertCountEqual(expected, calls)
        self.assertTrue(all(self.startup_cases().values()))

    def test_acceptance_rejects_missing_or_skipped_startup_results(self):
        cases = self.startup_cases()
        with tempfile.TemporaryDirectory() as directory, contextlib.redirect_stdout(io.StringIO()):
            folder = Path(directory)
            for name, entries in cases.items():
                (folder / name).write_text(packets(entries))
            scope = {'folder': folder, 'check_instrumentation': check_instrumentation}
            exec(self.acceptance_checks(), scope)
            for name, entries in cases.items():
                for defect in ('missing', 'skipped'):
                    with self.subTest(log=name, defect=defect):
                        (folder / name).write_text(packets(entries, **{defect: entries[0]}))
                        with self.assertRaises(ValueError):
                            exec(self.acceptance_checks(), scope)
                        (folder / name).write_text(packets(entries))

    def test_device_selector_and_validator_require_the_startup_benchmark(self):
        workflow = (ROOT / '.github/workflows/device-validation.yml').read_text()
        command = workflow.split('timeout 1800s adb shell am instrument', 1)[1].split("python3 - <<'PYPACKETS'", 1)[0]
        selected = re.search(r'-e class (\S+)', command)[1].split(',')
        expected = {'AppPerformanceBenchmark', 'BaselineProfileGenerator', 'StartupChatPerformanceBenchmark'}
        self.assertEqual({'dev.chungjungsoo.gptmobile.benchmark.' + name for name in expected}, set(selected))
        self.assertEqual(len(expected), len(selected))
        validator = textwrap.dedent(workflow.split("python3 - <<'PYPACKETS'\n", 1)[1].split('          PYPACKETS', 1)[0])
        benchmark_root = Path('macrobenchmark/src/main/kotlin/dev/chungjungsoo/gptmobile/benchmark')
        cases = []
        with tempfile.TemporaryDirectory() as directory, contextlib.redirect_stdout(io.StringIO()):
            folder = Path(directory)
            for filename in ('AppPerformanceBenchmark.kt', 'StartupChatPerformanceBenchmark.kt'):
                source = (ROOT / benchmark_root / filename).read_text()
                target = folder / benchmark_root / filename
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(source)
                for block in re.split(r'(?m)^class ', source)[1:]:
                    name = block.split(None, 1)[0]
                    cases.extend(('dev.chungjungsoo.gptmobile.benchmark.' + name, method) for method in methods(block))
            result = folder / 'device-evidence/performance-instrumentation.txt'
            result.parent.mkdir()
            startup = [case for case in cases if case[0].endswith('.StartupChatPerformanceBenchmark')]
            self.assertTrue(startup, 'The real startup benchmark must declare a test method')
            with contextlib.chdir(folder):
                result.write_text(packets(cases))
                exec(compile(validator, '<device performance packet checks>', 'exec'), {})
                for defect in ('missing', 'skipped'):
                    with self.subTest(defect=defect):
                        result.write_text(packets(cases, **{defect: startup[0]}))
                        with self.assertRaises(ValueError):
                            exec(compile(validator, '<device performance packet checks>', 'exec'), {})


if __name__ == '__main__':
    unittest.main()
