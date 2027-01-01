"""Explicit desktop selections reach the exact local backend model, without cloud discovery."""
import base64
from contextlib import closing
import json
from pathlib import Path
import sys
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.image_setup import configure
from v14.image_comfy import ImageError, parse_job
from v14.image_jobs import ImageJobs, settings
from v14.image_tools import LocalTools, pipeline_ids, tool_settings
from v14.inference_scheduler import FairInferenceScheduler
from test_gateway_desktop_image_studio import png


class LocalModelCatalogTests(unittest.TestCase):
    def tool(self, config, response):
        tool = LocalTools(*config)
        tool.client.close()
        tool.client = httpx.Client(transport=httpx.MockTransport(response))
        return tool

    def test_explicit_list_round_trips_desktop_setup_and_reports_missing_model(self):
        names = ['image-' + str(i) + '-' + 'a' * 110 for i in range(16)]
        tools = dict(localai=8081, models=names)
        def response(req):
            self.assertEqual(req.method, 'GET')
            self.assertEqual(req.url.path, '/v1/models')
            return httpx.Response(200, json={'data': [{'id': name} for name in names[:-1]]})
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            with patch('desktop.image_setup.LocalTools', side_effect=lambda *args: self.tool(args, response)):
                result = configure(root, dict(operation='tools', confirmed=True, tools=tools), lambda _: None)
            self.assertEqual(result['tools'], tools)
            self.assertEqual(result['state'], 'ready')
            self.assertEqual(len(result['models']), 15)
            self.assertIn(names[-1], result['message'])
            self.assertGreater((root / 'data' / 'image-studio.json').stat().st_size, 512)
            self.assertEqual(settings(root), tool_settings(tools))

    def test_list_requires_exact_bounded_unique_offline_ids_and_copies_selection(self):
        invalid = [[], ['x'] * 2, ['x'] * 17, 'a,b', [None], ['../path'], ['test-cloud'], ['https://host']]
        for value in invalid:
            with self.subTest(value=value), self.assertRaises(ValueError):
                tool_settings(dict(localai=8081, models=value))
        for selection in (dict(localai=8081, model='a', models=['b']), dict(rembg=7000, models=['a'])):
            with self.subTest(selection=selection), self.assertRaises(ValueError):
                tool_settings(selection)
        source = dict(localai=8081, models=['a', 'b'])
        selected = tool_settings(source)
        source['models'].append('c')
        self.assertEqual(selected[2]['models'], ['a', 'b'])
        self.assertNotEqual(selected[0], tool_settings(source)[0])

    def test_only_selected_unambiguous_models_are_advertised_and_dispatch_exact_id(self):
        calls = []
        def response(req):
            calls.append((req.method, req.url.path, req.content))
            self.assertEqual(req.url.host, '127.0.0.1')
            if req.method == 'GET':
                return httpx.Response(200, json={'data': [None, 'malformed', {'id': 'other-chat'},
                    {'id': 'first'}, {'id': 'duplicate'}, {'id': 'duplicate'}, {'id': 'second'}]})
            return httpx.Response(200, json={'data': [{'b64_json': base64.b64encode(png()).decode()}]})
        config = tool_settings(dict(localai=8081, models=['first', 'second', 'missing', 'duplicate']))
        with closing(self.tool(config, response)) as tool:
            models = list(tool.models())
            self.assertEqual([item['weights'] for item in models], ['first', 'second'])
            self.assertNotEqual(models[0]['id'], models[1]['id'])
            request = parse_job(dict(id='exact-model-1', model=models[1]['id'], prompt='a lantern', width=256, height=256), models[1])
            self.assertEqual(tool.render(models[1], request), png())
        self.assertEqual(len(calls), 2)
        self.assertEqual(json.loads(calls[-1][2])['model'], 'second')

    def test_model_catalog_hides_private_dispatch_bindings(self):
        config = tool_settings(dict(localai=8081, models=['first', 'second']))
        def renderer():
            return closing(self.tool(config, lambda _: httpx.Response(200, json={'data': [{'id': 'first'}, {'id': 'second'}]})))
        owner = type('Owner', (), {'renderer': staticmethod(renderer)})()
        catalog = ImageJobs.models(owner)
        self.assertEqual(len(catalog['models']), 2)
        self.assertTrue(all('weights' not in model for model in catalog['models']))

    def test_queue_dispatch_rechecks_and_uses_the_chosen_model(self):
        for remove_before_dispatch in (False, True):
            with self.subTest(remove_before_dispatch=remove_before_dispatch), tempfile.TemporaryDirectory() as folder:
                advertised, rendered = ['first', 'second'], []
                def response(req):
                    if req.method == 'GET':
                        return httpx.Response(200, json={'data': [{'id': name} for name in advertised]})
                    rendered.append(json.loads(req.content)['model'])
                    return httpx.Response(200, json={'data': [{'b64_json': base64.b64encode(png()).decode()}]})
                class FixtureLocalTools(LocalTools):
                    def __init__(self, *args):
                        super().__init__(*args)
                        self.client.close()
                        self.client = httpx.Client(transport=httpx.MockTransport(response))
                scheduler = FairInferenceScheduler()
                runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=Path(folder) / 'jobs.sqlite',
                    gateway_conversations=SimpleNamespace(gateway_id=lambda: 'test-gateway'),
                    selected_model_scheduler=scheduler)
                config = tool_settings(dict(localai=8081, models=['first', 'second']))
                ticket = scheduler.acquire('interactive', timeout=2)
                with patch('v14.image_jobs.LocalTools', FixtureLocalTools):
                    jobs = ImageJobs(runtime, lambda _: True, configuration=lambda: config)
                    try:
                        selected = jobs.models()['models'][1]
                        jobs.submit('owner', dict(id='queued-selected-model', model=selected['id'],
                                                 prompt='a lantern', width=256, height=256))
                        if remove_before_dispatch:
                            advertised.remove('second')
                        scheduler.release(ticket)
                        ticket = None
                        deadline = time.monotonic() + 3
                        while time.monotonic() < deadline:
                            status = jobs.read('owner', 'queued-selected-model')['status']
                            if status in ('completed', 'failed'):
                                break
                            time.sleep(.01)
                        self.assertEqual(status, 'failed' if remove_before_dispatch else 'completed')
                        self.assertEqual(rendered, [] if remove_before_dispatch else ['second'])
                    finally:
                        if ticket is not None:
                            scheduler.release(ticket)
                        jobs.stop()

    def test_automatic1111_enumerates_checkpoints_and_scopes_override_to_request(self):
        calls = []
        selected = r'Art\night.safetensors [1234567890]'
        def response(req):
            calls.append((req.method, req.url.path, req.content))
            if req.url.path == '/sdapi/v1/options':
                return httpx.Response(200, json=dict(samples_format='png', sd_model_checkpoint='day.safetensors'))
            if req.url.path == '/sdapi/v1/sd-models':
                return httpx.Response(200, json=[dict(title='day.safetensors'), dict(title=selected),
                    dict(title='duplicate'), dict(title='duplicate'), dict(title='bad\nname'), None])
            return httpx.Response(200, json={'images': [base64.b64encode(png()).decode()]})
        with closing(self.tool(tool_settings(dict(automatic1111=7860)), response)) as tool:
            models = list(tool.models())
            self.assertEqual(len(models), 2)
            self.assertNotIn('Art', models[1]['name'])
            request = parse_job(dict(id='exact-model-2', model=models[1]['id'], prompt='a lantern', width=256, height=256), models[1])
            self.assertEqual(tool.render(models[1], request), png())
        body = json.loads(calls[-1][2])
        self.assertEqual(body['override_settings'], {'sd_model_checkpoint': selected})
        self.assertIs(body['override_settings_restore_afterwards'], True)
        self.assertEqual([path for method, path, _ in calls if method == 'POST'], ['/sdapi/v1/txt2img'])

    def test_older_a1111_api_falls_back_to_only_its_current_checkpoint(self):
        def response(req):
            if req.url.path == '/sdapi/v1/options':
                return httpx.Response(200, json=dict(samples_format='png', sd_model_checkpoint='only.safetensors'))
            return httpx.Response(404)
        with closing(self.tool(tool_settings(dict(automatic1111=7860)), response)) as tool:
            self.assertEqual([item['weights'] for item in tool.models()], ['only.safetensors'])

    def test_sd_cpp_compatibility_api_keeps_single_current_model_contract(self):
        calls = []
        def response(req):
            if req.method == 'GET':
                return httpx.Response(200, json={'data': [{'id': 'sd-cpp-local'}]})
            calls.append(json.loads(req.content))
            return httpx.Response(200, json={'data': [{'b64_json': base64.b64encode(png()).decode()}]})
        config = tool_settings(dict(localai=8081, models=['sd-cpp-local', 'not-advertised']))
        with closing(self.tool(config, response)) as tool:
            models = list(tool.models())
            self.assertEqual(len(models), 1)
            request = parse_job(dict(id='exact-model-3', model=models[0]['id'], prompt='a lantern', width=256, height=256), models[0])
            tool.render(models[0], request)
            with self.assertRaises(ImageError):
                tool.render(dict(models[0], weights='unconfigured'), request)
        self.assertEqual(calls, [dict(prompt='a lantern', n=1, size='256x256', output_format='png')])

    def test_diffusers_pipeline_list_is_bounded_exact_and_backward_compatible(self):
        self.assertEqual(pipeline_ids(dict(pipeline='owner/one')), ('owner/one',))
        for invalid in ([], ['one'] * 2, [str(i) for i in range(17)], ['../one'], ['owner/one/extra'],
                        ['https://example.test'], ['owner/one?key=x'], ['owner/one#fragment'], [None]):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                tool_settings(dict(diffusers=8000, pipelines=invalid))
        with self.assertRaises(ValueError):
            tool_settings(dict(diffusers=8000, pipeline='owner/one', pipelines=['owner/two']))
        with self.assertRaises(ValueError):
            tool_settings(dict(rembg=7000, pipelines=['owner/one']))
        source = dict(diffusers=8000, pipelines=['owner/one', 'owner/two'])
        config = tool_settings(source)
        source['pipelines'].append('owner/three')
        self.assertEqual(config[2]['pipelines'], ['owner/one', 'owner/two'])

    def test_diffusers_discovers_only_selected_manifests_and_dispatches_exact_pipeline(self):
        calls = []
        def response(req):
            calls.append((req.method, req.url.path, req.content))
            self.assertEqual(req.url.host, '127.0.0.1')
            if req.method == 'GET':
                pipeline = req.url.path.removeprefix('/v1/models/')
                if pipeline == 'owner/missing':
                    return httpx.Response(404)
                return httpx.Response(200, json={'spec': 'gms/0.1', 'manifest': {
                    'id': 'wrong' if pipeline == 'owner/wrong' else pipeline,
                    'tasks': {'text_to_image': {'inputs': {'prompt': {'type': 'text'}},
                        'outputs': {'image': {'type': 'image'}}, 'parameters': {
                            'width': {'type': 'integer'}, 'height': {'type': 'integer'}}}}}})
            return httpx.Response(200, json=dict(id='gen_exact', model='owner/two', status='complete',
                outputs={'image': [dict(media_type='image/png', base64=base64.b64encode(png()).decode())]}))
        config = tool_settings(dict(diffusers=8000, pipelines=['owner/missing', 'owner/one', 'owner/wrong', 'owner/two']))
        with closing(self.tool(config, response)) as tool:
            models = list(tool.models())
            self.assertEqual([model['weights'] for model in models], ['owner/one', 'owner/two'])
            request = parse_job(dict(id='pipeline-dispatch', model=models[1]['id'], prompt='a lantern', width=256, height=256), models[1])
            self.assertEqual(tool.render(models[1], request), png())
            with self.assertRaises(ImageError):
                tool.render(dict(models[1], weights='owner/unconfigured'), request)
        self.assertEqual(len(calls), 5)
        self.assertEqual(json.loads(calls[-1][2])['model'], 'owner/two')


if __name__ == '__main__':
    unittest.main()
