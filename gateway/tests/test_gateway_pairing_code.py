"""Test the pairing challenge independently of UI timers and networking."""
import concurrent.futures
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.control_store import ControlError
from desktop.phone_approval import LIFETIME, PairingCode


class PairingCodeTests(unittest.TestCase):
    def test_expiry_and_rotation_are_monotonic(self):
        now = 1000
        challenge = PairingCode(clock=lambda: now)
        code = challenge.show()['code']
        now += LIFETIME - 1
        self.assertEqual(1, challenge.show()['seconds_left'])
        now += 1
        with self.assertRaisesRegex(ControlError, 'pairing_code_invalid'):
            challenge.consume(code)
        current = challenge.show()['code']
        self.assertNotEqual(code, current)
        new = challenge.show(rotate=True)['code']
        self.assertNotEqual(current, new)
        with self.assertRaisesRegex(ControlError, 'pairing_code_invalid'):
            challenge.consume(current)
        challenge.clear()
        with self.assertRaisesRegex(ControlError, 'pairing_code_invalid'):
            challenge.consume(new)

    def test_only_one_claim_can_spend_the_code(self):
        challenge = PairingCode()
        value = challenge.show()['code']
        def consume(_):
            try:
                challenge.consume(value)
                return True
            except ControlError:
                return False
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            self.assertEqual(1, sum(pool.map(consume, range(20))))

    def test_invalid_inputs_cannot_be_normalized_into_a_match(self):
        challenge = PairingCode()
        with patch('desktop.phone_approval.secrets.choice', return_value='S'):
            self.assertEqual('SSSS', challenge.show()['code'])
        for value in ('ſſſſ', 'SSSS ', ['S'], 2222):
            with self.assertRaisesRegex(ControlError, 'pairing_code_invalid'):
                challenge.consume(value)
        challenge.consume('ssss')

    def test_local_manager_consumes_code_reply(self):
        from desktop import manager
        from desktop.configuration import atomic_json
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            def fake_supervisor(path, item, **kw):
                self.assertEqual('control-pairing-code', item['action'])
                atomic_json(root / 'response.json', dict(id=item['id'], accepted=True, result={'code': 'A9AZ'}))
            with patch.object(manager, 'atomic_json', side_effect=fake_supervisor):
                self.assertEqual('A9AZ', manager.request(root, 'control-pairing-code')['result']['code'])
            self.assertFalse((root / 'response.json').exists())
