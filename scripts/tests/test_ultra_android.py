"""Protocol tests only. Synthetic packets here do not qualify Android inference."""
from contextlib import redirect_stdout
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from scripts.validation import ultra_android as live


class AndroidMatrixTest(unittest.TestCase):
    def setUp(self):
        capture = redirect_stdout(io.StringIO())
        capture.__enter__()
        self.addCleanup(capture.__exit__, None, None, None)
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.log = Path(directory.name) / 'instrumentation.txt'
        self.job = live.checkpoint('a' * 40, 'qwen', 'fixture')
        self.packet = live.wave(self.job)

    def transcript(self, previous=None):
        phase = int(previous is not None)
        identity = f'INSTRUMENTATION_STATUS: class={live.TEST}\nINSTRUMENTATION_STATUS: test={live.METHOD}\n'
        lines = [identity + 'INSTRUMENTATION_STATUS_CODE: 1']
        for i, name in enumerate(live.INSTANCES):
            prompt = f'fnv1a64:{phase}{i:015x}'
            ref = previous[name]['receipt'] if previous else 'empty'
            lines.append(f'INSTRUMENTATION_STATUS: ultra=fixture|qwen|{phase}|{name}|{prompt}|{"a"*64}|8|{ref}')
            lines.append('INSTRUMENTATION_STATUS_CODE: 2')
        lines.extend([identity + 'INSTRUMENTATION_STATUS_CODE: 0', 'INSTRUMENTATION_CODE: -1'])
        return '\n'.join(lines)

    def test_native_smoke_runs_for_agent_only_changes(self):
        from fnmatch import fnmatchcase
        workflow = (live.ROOT / '.github/workflows/native-memory-smoke.yml').read_text()
        paths = workflow.split('    paths:', 1)[1].split('  workflow_dispatch:', 1)[0]
        patterns = [line.strip()[3:-1] for line in paths.splitlines() if line.strip().startswith("- '")]
        for path in ('scripts/validation/ultra_android.py', 'scripts/tests/test_ultra_android.py',
                     'gateway/v14/engineering_team.py', 'gateway/v14/inference_budget.py',
                     'app/src/androidTest/kotlin/dev/chungjungsoo/gptmobile/data/github/UltraAgentLiveTest.kt'):
            with self.subTest(path=path):
                self.assertTrue(any(fnmatchcase(path, pattern) for pattern in patterns))
        self.assertFalse(any(fnmatchcase('docs/unrelated.md', pattern) for pattern in patterns))
        runner = (live.ROOT / 'scripts/run_native_memory_smoke.sh').read_text()
        self.assertIn('python3 scripts/validation/ultra_android.py', runner)

    def test_both_rounds_have_twelve_separate_memories_and_goals_across_ten_roles(self):
        self.log.write_text(self.transcript())
        previous = live.receipts(self.log, self.packet)
        packet = live.wave(self.job, previous)
        self.assertEqual(10, len({a['role'] for a in packet['assignments'].values()}))
        self.assertEqual(12, len({a['goal'] for a in packet['assignments'].values()}))
        for name, assignment in packet['assignments'].items():
            self.assertEqual(assignment['tasks'][1], assignment['next_task'])
            self.assertEqual([previous[name]['receipt']], assignment['personal_memory'][0]['references'])
        self.log.write_text(self.transcript(previous))
        self.assertEqual(12, len(live.receipts(self.log, packet, previous)))

    def test_partial_assignment_cannot_reach_the_device_as_a_complete_notebook(self):
        admit = live.fit_engineering_payload
        def lose_task(*args):
            fitted, budget, report = admit(*args)
            message = fitted['messages'][-1]
            message['content'] = message['content'].replace('"next_task"', '"lost_task"')
            return fitted, budget, report
        with patch.object(live, 'fit_engineering_payload', side_effect=lose_task):
            with self.assertRaisesRegex(ValueError, 'lost an agent assignment'):
                live.wave(self.job)

    def test_missing_duplicated_stale_cross_model_and_skipped_packets_fail(self):
        source = self.transcript()
        for invalid in (source.replace('ultra=', 'missing=', 1), source + '\n' + source,
                        source.replace('fixture|', 'old|'), source.replace('|qwen|', '|smol|', 1),
                        source.replace('STATUS_CODE: 0', 'STATUS_CODE: -4'), source.replace('|8|', '|0|', 1)):
            self.log.write_text(invalid)
            with self.assertRaises(ValueError):
                live.receipts(self.log, self.packet)

    def test_reviewer_instance_cannot_recall_peer_receipts(self):
        self.log.write_text(self.transcript())
        previous = live.receipts(self.log, self.packet)
        packet = live.wave(self.job, previous)
        self.log.write_text(self.transcript(previous).replace(previous['reviewer']['receipt'], previous['patch reviewer']['receipt']))
        with self.assertRaisesRegex(ValueError, 'Another agent'):
            live.receipts(self.log, packet, previous)
