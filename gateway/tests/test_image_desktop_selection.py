"""Desktop readiness reflects the actual local catalog and explicit pipeline choices."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import httpx

from desktop.image_setup import configure, probe
from v14.image_catalog import CATALOG
from v14.image_comfy import Comfy
from v14.image_jobs import settings
from v14.image_tools import LocalTools, tool_settings
from test_image_model_discovery import checkpoint_schema


class ImageDesktopSelectionTests(unittest.TestCase):
    def test_diffusers_desktop_round_trips_all_choices_and_identifies_missing_pipeline(self):
        tools = dict(diffusers=8000, pipelines=['owner/first', 'owner/missing', 'owner/last'])
        paths = []

        def response(req):
            self.assertEqual(req.method, 'GET')
            self.assertEqual(req.url.host, '127.0.0.1')
            paths.append(req.url.path)
            model = req.url.path.removeprefix('/v1/models/')
            if model == 'owner/missing':
                return httpx.Response(404)
            return httpx.Response(200, json={'spec': 'gms/0.1', 'manifest': {'id': model, 'tasks': {
                'text_to_image': {'inputs': {'prompt': {'type': 'text'}}, 'outputs': {'image': {'type': 'image'}},
                                 'parameters': {'width': {'type': 'integer'}, 'height': {'type': 'integer'}}}}}})

        def renderer(*config):
            client = LocalTools(*config)
            client.client.close()
            client.client = httpx.Client(transport=httpx.MockTransport(response))
            return client

        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            with patch('desktop.image_setup.LocalTools', side_effect=renderer):
                result = configure(root, dict(operation='tools', confirmed=True, tools=tools), lambda _: None)
            self.assertEqual(settings(root), tool_settings(tools))
            self.assertEqual(result['tools'], tools)
            self.assertEqual(result['state'], 'ready')
            self.assertEqual(result['models'], ['Diffusers · owner/first', 'Diffusers · owner/last'])
            self.assertIn('Diffusers pipeline owner/missing', result['message'])
            self.assertCountEqual(paths, ['/v1/models/' + model for model in tools['pipelines']])

    def observed(self, root, *, schema=None, files=None):
        """Use the real Comfy discovery and compatibility checker, replacing only loopback transport."""
        calls = []
        def response(req):
            calls.append(req.url.path)
            if req.url.path == '/object_info':
                return httpx.Response(404) if schema is None else httpx.Response(200, json=schema)
            if req.url.path.startswith('/models/'):
                return httpx.Response(200, json=(files or {}).get(req.url.path.removeprefix('/models/'), []))
            if req.url.path == '/system_stats':
                return httpx.Response(200, json={'devices': [{'type': 'cpu', 'name': 'Fixture renderer'}]})
            self.fail('Unexpected renderer operation: ' + req.url.path)

        def renderer(*config):
            client = Comfy(*config)
            client.client.close()
            client.client = httpx.Client(transport=httpx.MockTransport(response), base_url='http://127.0.0.1:8188')
            return client

        (root / 'data').mkdir(exist_ok=True)
        (root / 'data' / 'image-studio.json').write_text(json.dumps({'mode': 'external'}))
        with patch('desktop.image_setup.Comfy', side_effect=renderer), patch.dict('os.environ', {'GATEWAY_DESKTOP_ROOT': str(root)}):
            result = probe(root)
        self.assertLess(calls.index('/object_info'), calls.index('/system_stats'))
        return result

    def test_known_missing_workflow_features_do_not_advertise_a_ready_renderer(self):
        with tempfile.TemporaryDirectory() as folder:
            result = self.observed(Path(folder), schema={'UnrelatedNode': {'input': {'required': {}}}},
                                   files={'checkpoints': ['example.safetensors']})
        self.assertEqual(result['state'], 'incompatible')
        self.assertEqual(result['models'], [])
        self.assertIn('Update ComfyUI', result['message'])
        self.assertEqual(result['device'], 'Fixture renderer')

    def test_legacy_renderer_keeps_unverified_models_available_and_reports_profile_warnings(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'image-studio').mkdir()
            (root / 'image-studio' / 'model-profiles.json').write_text('{invalid')
            result = self.observed(root, files={'checkpoints': ['example.safetensors']})
        self.assertEqual(result['state'], 'ready')
        self.assertEqual(len(result['models']), 1)
        self.assertIn('not been checked', result['message'])
        self.assertTrue(result['catalogWarnings'])
        self.assertIn(result['catalogWarnings'][0], result['message'])

    def test_invalid_turbo_profile_remains_visible_with_an_available_model(self):
        filename = CATALOG['sdxl']['assets'][0].destination.split('/', 1)[1]
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'image-studio').mkdir()
            (root / 'image-studio' / 'model-profiles.json').write_text(json.dumps({'schemaVersion': 1, 'models': [{
                'name': 'Local Turbo', 'family': 'checkpoint', 'architecture': 'sdxl', 'variant': 'turbo',
                'weights': 'custom/turbo.safetensors', 'defaultSteps': 11}]}))
            result = self.observed(root, schema=checkpoint_schema(filename), files={'checkpoints': [filename]})
        self.assertEqual(result['state'], 'ready')
        self.assertEqual(len(result['models']), 1)
        self.assertIn('Model profile 1 is invalid and was skipped.', result['message'])

    def test_compatible_workflow_is_available_without_claiming_a_successful_render(self):
        filename = CATALOG['sdxl']['assets'][0].destination.split('/', 1)[1]
        with tempfile.TemporaryDirectory() as folder:
            result = self.observed(Path(folder), schema=checkpoint_schema(filename),
                                   files={'checkpoints': [filename, 'unsupported.safetensors']})
        self.assertEqual(result['state'], 'ready')
        self.assertEqual(len(result['models']), 1)
        self.assertIn('remain unverified', result['message'])
        self.assertIn('1 additional model', result['message'])

    def test_empty_renderer_is_distinct_from_an_incompatible_installed_model(self):
        with tempfile.TemporaryDirectory() as folder:
            result = self.observed(Path(folder))
        self.assertEqual(result['state'], 'empty')
        self.assertEqual(result['models'], [])


if __name__ == '__main__':
    unittest.main()
