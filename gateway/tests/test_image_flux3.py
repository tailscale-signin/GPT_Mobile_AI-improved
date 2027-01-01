"""FLUX 3 Image Klein desktop, phone, download and managed ComfyUI contracts."""
import base64
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import httpx

from desktop.image_setup import configure
from v14 import image_catalog, image_download, image_market
from v14.image_comfy import ImageError, parse_job, workflow
from v14.image_jobs import dispatch_model
from v14.image_market_state import asset_target, model_directory, read_state
from v14.image_model_capabilities import annotate_model
from test_gateway_desktop_image_studio import png
from test_image_workflow_contracts import pinned_schema


KEY = 'flux3-klein-int8'


def components(spec):
    files = {}
    for asset in spec['assets']:
        kind, name = asset.destination.split('/')
        files.setdefault(kind, []).append(name)
    return files


class Flux3Tests(unittest.TestCase):
    def test_official_split_bundles_are_distinct_and_complete(self):
        rows = [r for r in image_market.catalog(None) if r['family'] == 'flux3']
        keys = {'flux3-klein-' + tier + precision for tier in ('', 'base-')
                for precision in ('int8', 'bf16', 'nvfp4')}
        self.assertEqual(keys, {r['id'] for r in rows})
        combined = {}
        for row in rows:
            key = row['id']
            spec = image_catalog.CATALOG[key]
            self.assertEqual(row['license'], 'FLUX Kommunity License')
            if 'nvfp4' in key:
                self.assertIn('Blackwell', row['memory'])
            self.assertGreater(row['downloadGB'], 19)
            self.assertEqual(4, len(spec['assets']))
            for asset in spec['assets']:
                self.assertRegex(asset.url, r'^https://huggingface.co/black-forest-labs/flux-3-image-klein-comfy/resolve/[a-f0-9]{40}/')
                self.assertEqual(asset.source, asset.destination)
                self.assertRegex(asset.sha256, '^[0-9a-f]{64}$')
            files = components(spec)
            for folder, names in files.items():
                combined.setdefault(folder, []).extend(names)
                for name in names:
                    partial = dict(files, **{folder: [n for n in names if n != name]})
                    self.assertFalse(image_catalog.comfy_models(partial))
        models, errors = image_catalog.discover_models(combined)
        self.assertEqual([], errors)
        self.assertEqual(keys, {m['catalogId'] for m in models})
        self.assertEqual(6, len({m['id'] for m in models}))

    def test_generation_and_reference_edit_use_flux3_workflow_and_sampling(self):
        for key in (KEY, 'flux3-klein-base-bf16'):
            model, = image_catalog.comfy_models(components(image_catalog.CATALOG[key]))
            base = 'base' in key
            request = dict(id='request-1234', model=model['id'], prompt='In a forest')
            for edit in (False, True):
                refs = [base64.b64encode(png()).decode()] if edit else []
                job = parse_job(dict(request, references=refs), model)
                self.assertEqual((50, 3.5) if base else (16, 1.0), (job['steps'], job['guidance']))
                graph, output = workflow(model, job, ['source.png'] if edit else [])
                self.assertEqual('PreviewImage', graph[output]['class_type'])
                nodes = list(graph.values())
                self.assertEqual({model['encoder'], model['upsampler']},
                                 {n['inputs']['clip_name'] for n in nodes if n['class_type'] == 'CLIPLoader'
                                  and n['inputs']['type'] == 'flux3'})
                upsample, = [k for k, n in graph.items() if n['class_type'] == 'TextGenerate']
                self.assertEqual(edit, 'image' in graph[upsample]['inputs'])
                self.assertTrue(any(n['class_type'] == 'CLIPTextEncode' and n['inputs']['text'] == [upsample, 0] for n in nodes))
                self.assertEqual(2 if edit else 0, sum(n['class_type'] == 'ReferenceLatent' for n in nodes))
                self.assertIn('EmptyFlux2LatentImage', {n['class_type'] for n in nodes})
                sampler, = [n['inputs'] for n in nodes if n['class_type'] == 'KSampler']
                self.assertEqual(('simple', 'euler', job['guidance'], 1.0),
                                 (sampler['scheduler'], sampler['sampler_name'], sampler['cfg'], sampler['denoise']))
                with self.assertRaises(ImageError):
                    dispatch_model(model, [dict(model, upsampler='other.safetensors')], job)
            for invalid in [dict(width=520), dict(negative='no'), dict(count=2), dict(references=['x', 'y'])]:
                with self.assertRaises(ImageError):
                    parse_job(dict(request, **invalid), model)

    def test_renderer_must_support_flux3_and_local_caption_generation(self):
        model, = image_catalog.comfy_models(components(image_catalog.CATALOG[KEY]))
        schema = pinned_schema(model)
        self.assertEqual('unsupported', annotate_model(model, schema, workflow)['compatibility'])
        schema['CLIPLoader']['input']['required'].update(type=[['flux3']], clip_name=[[model['encoder'], model['upsampler']]])
        schema['EmptyFlux2LatentImage'] = schema['EmptyLatentImage']
        schema['TextGenerate'] = dict(input=dict(required=dict(clip=['CLIP'], prompt=['STRING'], max_length=['INT'],
                                                               sampling_mode=['COMFY_DYNAMICCOMBO']),
                                                  optional=dict(system_prompt=['STRING'], image=['IMAGE'], thinking=['BOOLEAN'])))
        supported = annotate_model(model, schema, workflow)
        self.assertEqual('compatible', supported['compatibility'])
        self.assertEqual(0, supported['maxReferences'])
        schema['TextGenerate']['api_node'] = True
        self.assertEqual('unsupported', annotate_model(model, schema, workflow)['compatibility'])


class Flux3DownloadTests(unittest.TestCase):
    def setUp(self):
        from dataclasses import replace
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.addCleanup(image_market.stop, self.root)
        base = model_directory(self.root)
        base.mkdir(parents=True)
        (base.parent / 'main.py').touch()
        self.enterContext(patch('desktop.image_setup.probe', return_value=dict(installed=True, state='off', message='Off')))
        self.client = httpx.Client
        self.payloads = {}
        spec = image_catalog.CATALOG[KEY]
        assets = []
        for asset in spec['assets']:
            body = ('fixture ' + asset.destination).encode()
            self.payloads[asset.url] = body
            assets.append(replace(asset, sha256=hashlib.sha256(body).hexdigest()))
        self.assets = assets
        self.enterContext(patch.dict(image_catalog.CATALOG, {KEY: dict(spec, assets=tuple(assets))}))
        self.download = dict(operation='install-flux', confirmed=True, model=KEY)
        self.token = 'hf_' + 'X' * 32

    def transport(self, handler):
        return patch.object(image_download.httpx, 'Client',
                            side_effect=lambda **kw: self.client(transport=httpx.MockTransport(handler), **kw))

    def phone_install(self):
        image_market.install(self.root, KEY, lambda: True)
        with image_market._guard:
            worker = image_market._active.get(str(self.root.resolve()))
        if worker:
            worker['thread'].join(5)
            self.assertFalse(worker['thread'].is_alive())
        return next(row for row in image_market.catalog(self.root) if row['id'] == KEY)

    def test_desktop_and_phone_share_receipts_and_do_not_forward_credentials(self):
        requests, notes = [], []
        def serve(request):
            requests.append((str(request.url), request.headers.get('Authorization')))
            if request.url.host == 'huggingface.co':
                return httpx.Response(302, headers={'Location': 'https://cdn.example.org/download'})
            return httpx.Response(200, content=self.payloads[requests[-2][0]])
        with patch('desktop.image_access.read', return_value=self.token), self.transport(serve):
            result = configure(self.root, self.download, notes.append)
        self.assertEqual(len(requests), 8)
        self.assertEqual(requests[::2], [(url, 'Bearer ' + self.token) for url in self.payloads])
        self.assertEqual(requests[1::2], [('https://cdn.example.org/download', None)] * 4)
        self.assertIn('File 4 of 4', str(notes))
        self.assertNotIn(self.token, json.dumps([result, notes, read_state(self.root)]))
        self.assertTrue(next(r for r in result['fluxCatalog'] if r['id'] == KEY)['verified'])
        with patch('desktop.image_access.read', side_effect=AssertionError), self.transport(lambda _: self.fail()):
            self.assertTrue(self.phone_install()['verified'])
        image_market.remove(self.root, KEY)
        self.assertFalse(asset_target(self.root, self.assets[0]).exists())
        self.assertTrue(all(asset_target(self.root, asset).is_file() for asset in self.assets[1:]))

    def test_phone_permission_failure_resume_from_windows_and_tamper_detection(self):
        with patch('desktop.image_access.read', return_value=None):
            failed = self.phone_install()
        self.assertEqual(failed['failureCode'], 'IMAGE_DOWNLOAD_PERMISSION')
        self.assertIn('FLUX 3 access', failed['message'])
        with patch('desktop.image_access.read', return_value=self.token), self.transport(
                lambda _: httpx.Response(403, content=self.token.encode())):
            result = configure(self.root, self.download, lambda _: None)
            self.assertTrue(result['fluxInstallFailed'])
            self.assertIn('FLUX 3 access', result['message'])
        self.assertNotIn(self.token, json.dumps(read_state(self.root)))
        with patch('desktop.image_access.read', return_value=self.token), self.transport(
                lambda _: httpx.Response(200, content=b'wrong bytes')):
            self.assertEqual(self.phone_install()['failureCode'], 'IMAGE_DOWNLOAD_VERIFICATION_FAILED')
        target = asset_target(self.root, self.assets[0])
        self.assertFalse(target.exists())
        target.with_suffix('.partial').write_bytes(self.payloads[self.assets[0].url][:5])
        observed = []
        def send(request):
            data = self.payloads[str(request.url)]
            observed.append(request.headers.get('range'))
            if observed[-1]:
                return httpx.Response(206, headers={'Content-Range': f'bytes 5-{len(data)-1}/{len(data)}'}, content=data[5:])
            return httpx.Response(200, content=data)
        with patch('desktop.image_access.read', return_value=self.token), self.transport(send):
            self.assertTrue(self.phone_install()['verified'])
        self.assertEqual(observed, ['bytes=5-', None, None, None])
        self.assertEqual(target.read_bytes(), self.payloads[self.assets[0].url])
        target.write_bytes(b'changed')
        self.assertFalse(next(row for row in image_market.catalog(self.root) if row['id'] == KEY)['verified'])

    def test_no_unconfirmed_writes_or_credentials_outside_the_curated_repo(self):
        for args in [dict(self.download, confirmed=False), dict(self.download, model='sdxl'),
                     dict(self.download, model='../other'), dict(self.download, token=self.token),
                     dict(operation='save-flux-access', token=self.token),
                     dict(operation='save-flux-access', token='invalid', confirmed=True),
                     dict(operation='forget-flux-access', confirmed=False)]:
            with self.assertRaises(ValueError):
                configure(self.root, args, lambda _: None)
        calls = []
        def respond(request):
            calls.append(request.headers.get('Authorization'))
            return httpx.Response(200, content=b'public')
        with patch('desktop.image_access.read', return_value=self.token) as read, self.transport(respond):
            image_download.verified_download('https://huggingface.co/example/public/resolve/main/file',
                                            hashlib.sha256(b'public').hexdigest(), self.root / 'public.safetensors',
                                            lambda _: None, access_root=self.root)
        read.assert_not_called()
        self.assertEqual(calls, [None])

    def test_first_run_installs_only_the_selected_flux3_bundle_and_enables_managed_mode(self):
        from v14.image_jobs import settings
        main = model_directory(self.root).parent / 'main.py'
        main.unlink()
        (self.root / 'data').mkdir()
        def runtime(folder, report, *, starter_model):
            self.assertFalse(starter_model)
            main.touch()
        with patch('desktop.image_setup.install', side_effect=runtime) as setup, \
                patch('desktop.image_access.read', return_value=self.token), \
                self.transport(lambda request: httpx.Response(200, content=self.payloads[str(request.url)])):
            result = configure(self.root, dict(self.download, operation='setup-flux'), lambda _: None)
            self.assertIn('files verified', result['message'])
            self.assertEqual(settings(self.root)[0], 8198)
            with self.assertRaisesRegex(ValueError, 'Renderer settings changed'):
                configure(self.root, dict(self.download, operation='setup-flux'), lambda _: None)
            setup.assert_called_once()

    def test_poll_that_crosses_completion_must_not_stop_android_at_paused(self):
        with patch('desktop.image_access.read', return_value=self.token), self.transport(
                lambda request: httpx.Response(200, content=self.payloads[str(request.url)])):
            self.assertTrue(self.phone_install()['verified'])
        complete = read_state(self.root)
        pending = {KEY: dict(complete[KEY], state='installing')}
        with patch.object(image_market, 'read_state', side_effect=[pending, complete]), \
                patch.object(image_market, '_installation_alive', return_value=False):
            row = next(r for r in image_market.catalog(self.root) if r['id'] == KEY)
        self.assertEqual('installed', row['state'])
        self.assertTrue(row['verified'])
