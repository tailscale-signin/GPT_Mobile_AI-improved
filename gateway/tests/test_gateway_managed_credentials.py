"""Portable host contracts. The Windows DPAPI call alone uses a controlled key wrapper."""
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop import addons
from v14.engineering_secret_scan import model_projection


class ManagedCredentialTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / 'mcp.json'
        self.original = {'mcpServers': {'example': {'command': 'tool', 'env': {'KEY': 'fixture-private'}}}}
        self.path.write_text(json.dumps(self.original))
        wrapper = patch.object(addons, '_protect', side_effect=lambda value, encrypt: value[::-1])
        wrapper.start()
        self.addCleanup(wrapper.stop)

    def migrate(self):
        with patch.object(addons.sys, 'platform', 'win32'):
            addons.managed_config(self.path)

    def test_migrate_reopen_and_edit_keep_the_managed_document_sealed(self):
        self.migrate()
        before = self.path.read_bytes()
        self.assertNotIn(b'fixture-private', before)
        self.migrate()
        self.assertEqual(before, self.path.read_bytes())
        config, revision = addons.load_addons(self.path)
        self.assertEqual(self.original, config)
        addons.save_addons(self.path, revision, {'example': False})
        self.assertNotIn(b'fixture-private', self.path.read_bytes())
        self.assertTrue(addons.load_addons(self.path)[0]['mcpServers']['example']['disabled'])
        with self.assertRaises(ValueError):
            addons.save_addons(self.path, revision, {'example': True})

    def test_corruption_relocation_or_key_loss_never_overwrites_the_file(self):
        self.migrate()
        original = self.path.read_bytes()
        other = self.path.with_name('copy.json')
        other.write_bytes(original)
        with self.assertRaises(ValueError):
            addons.load_addons(other)
        with patch.object(addons, '_protect', side_effect=OSError()):
            with self.assertRaises(ValueError):
                self.migrate()
        self.assertEqual(original, self.path.read_bytes())
        document = json.loads(original)
        document['payload'] = 'A' + document['payload'][2:]
        self.path.write_text(json.dumps(document))
        with self.assertRaises(ValueError):
            self.migrate()

    def test_the_management_sign_in_is_withheld_in_nested_evidence(self):
        value = {'Set-Cookie': 'fixture-private', 'data': ['Cookie: abc=fixture-private',
                 {'X-Gateway-Management': 'fixture-private'}, '{"X-Auth-Token":"fixture-private"}']}
        self.assertEqual(value, model_projection(value))
        with patch.dict(addons.os.environ, {'GATEWAY_MANAGEMENT_TOKEN': 'fixture-private'}):
            self.assertNotIn('fixture-private', json.dumps(model_projection(value)))
        self.assertEqual('fixture-private', value['Set-Cookie'])
        self.assertEqual('basic test', model_projection('basic test'))
