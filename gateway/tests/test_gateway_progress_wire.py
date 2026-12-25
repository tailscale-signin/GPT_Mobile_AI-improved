import json
import unittest
from pathlib import Path
from typing import get_type_hints

from v14.events import replay_snapshot, terminal_progress
from v14.progress_wire import GatewayProgress, GatewayProgressUi, GatewaySequenceRange, PROTOCOL


class GatewayProgressWireTest(unittest.TestCase):
    vectors = json.loads((Path(__file__).resolve().parent / 'fixtures/gateway-progress-v2.json').read_text())

    def test_gateway_restart_and_terminal_frames_match_shared_android_examples(self):
        job = {'generation': 'new', 'last_sequence': 2, 'status': 'running'}
        actual = replay_snapshot('saved-job', job, [], 9, PROTOCOL, 'old')
        self.assertEqual(self.vectors['restartAfterCursorNine'], actual)
        self.assertIsNone(terminal_progress('saved-job', job, 2, PROTOCOL))
        for expected in self.vectors['terminals']:
            with self.subTest(expected['status']):
                observed = terminal_progress('saved-job', dict(job, status=expected['status']), 2, PROTOCOL)
                self.assertEqual(expected, observed)
        self.assertIsNone(replay_snapshot('saved-job', job, [], 2, PROTOCOL, 'new'))

    def test_generated_full_frame_exercises_every_declared_wire_member(self):
        sample = self.vectors['allFields']
        for model, values in ((GatewayProgress, sample), (GatewayProgressUi, sample['ui']),
                              (GatewaySequenceRange, sample['missingRanges'][0])):
            self.assertEqual(set(get_type_hints(model)), set(values))


if __name__ == '__main__':
    unittest.main()
