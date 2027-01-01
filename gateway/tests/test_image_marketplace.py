"""Host tests for curated image discovery, workflows and installation."""
from dataclasses import replace
import hashlib
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

from v14.image_catalog import CATALOG, comfy_models
from v14.image_comfy import image_path, parse_job, workflow, ImageError
from v14 import image_market


class ImageMarketplaceTests(unittest.TestCase):
    def test_assets_are_pinned_and_paths_are_local(self):
        for spec in CATALOG.values():
            for asset in spec['assets']:
                self.assertRegex(asset.sha256, r'^[0-9a-f]{64}$')
                self.assertNotIn('..', asset.destination)
                self.assertTrue(asset.url.startswith('https://huggingface.co/'))

    def test_split_models_require_every_component(self):
        for key in ('z-turbo', 'qwen', 'ming-02-design'):
            spec = CATALOG[key]
            files = {}
            for asset in spec['assets']:
                folder, name = asset.destination.split('/')
                files.setdefault(folder, []).append(name)
            self.assertEqual(len(comfy_models(files)), 1)
            files.pop('vae')
            self.assertEqual(comfy_models(files), [])

    def test_nested_split_workflows_keep_exact_components_without_crossing_folders(self):
        for key in ('z-turbo', 'qwen', 'ming-02-design'):
            with self.subTest(key=key):
                assets = dict(a.destination.split('/') for a in CATALOG[key]['assets'])
                files = {kind: ['North\\' + name, 'South/' + name] for kind, name in assets.items()}
                models = comfy_models(files)
                self.assertEqual(2, len(models))
                self.assertNotEqual(models[0]['id'], models[1]['id'])
                for index, model in enumerate(models):
                    job = parse_job(dict(id='test_job_123', model=model['id'], prompt='A landscape'), model)
                    graph, _ = workflow(model, job, [])
                    for kind, field in [('diffusion_models', 'unet_name'), ('text_encoders', 'clip_name'), ('vae', 'vae_name')]:
                        self.assertEqual([files[kind][index]], [node['inputs'][field] for node in graph.values()
                                                                 if field in node['inputs']])
                files['vae'].pop()
                self.assertEqual([models[0]], comfy_models(files))
                files['vae'] = [assets['vae']]
                self.assertEqual(2, len(comfy_models(files)))

    def test_split_workflows_use_correct_loaders(self):
        for key, encoder in (('z-turbo', 'lumina2'), ('qwen', 'qwen_image')):
            assets = CATALOG[key]['assets']
            files = dict(a.destination.split('/') for a in assets)
            model = comfy_models({k: [v] for k, v in files.items()})[0]
            job = parse_job(dict(id='test_job_123', model=model['id'], prompt='A landscape'), model)
            graph, output = workflow(model, job, [])
            types = {node['class_type'] for node in graph.values()}
            self.assertIn('EmptySD3LatentImage', types)
            self.assertIn('VAELoader', types)
            self.assertEqual(graph[output]['class_type'], 'PreviewImage')
            self.assertTrue(any(n['class_type'] == 'CLIPLoader' and n['inputs']['type'] == encoder
                                for n in graph.values()))
            with self.assertRaises(ImageError):
                parse_job(dict(id='test_job_123', model=model['id'], prompt='test', negative='unsupported'), model)

    def test_ming_quality_workflow_and_download_offer(self):
        spec = CATALOG['ming-02-design']
        files = dict(a.destination.split('/') for a in spec['assets'])
        model = comfy_models({k: [v] for k, v in files.items()})[0]
        self.assertEqual((model['family'], model['maxCount']), ('ming', 1))
        job = parse_job(dict(id='test_job_123', model=model['id'], prompt='A poster', width=2048, height=2048), model)
        self.assertEqual((job['steps'], job['guidance']), (12, 1.0))
        graph, output = workflow(model, job, [])
        nodes = {n['class_type']: n['inputs'] for n in graph.values()}
        self.assertEqual(nodes['BasicScheduler']['scheduler'], 'simple')
        self.assertEqual(nodes['CLIPLoader']['type'], 'qwen_image')
        self.assertEqual(nodes['EmptyLatentImage']['width'], 2048)
        self.assertTrue({'ModelSamplingFlux', 'BasicGuider', 'SamplerCustomAdvanced'} <= nodes.keys())
        self.assertEqual(graph[output]['class_type'], 'PreviewImage')
        self.assertNotIn('TextGenerateV2', nodes)
        row = next(x for x in image_market.catalog(None) if x['id'] == 'ming-02-design')
        self.assertEqual((row['state'], row['downloadGB'], row['license']), ('available', 19.3, 'MIT'))
        with self.assertRaises(ImageError):
            parse_job(dict(id='test_job_123', model=model['id'], prompt='A poster', count=2), model)

    def test_flux1_checkpoint_uses_flux_latents(self):
        filename = 'flux1-schnell-fp8.safetensors'
        model = comfy_models({'checkpoints': [filename]})[0]
        job = parse_job(dict(id='test_job_123', model=model['id'], prompt='A forest'), model)
        graph, _ = workflow(model, job, [])
        types = {node['class_type'] for node in graph.values()}
        self.assertTrue({'CheckpointLoaderSimple', 'EmptySD3LatentImage', 'FluxGuidance'} <= types)
        self.assertEqual(job['steps'], 4)
        with self.assertRaises(ImageError):
            parse_job(dict(id='test_job_123', model=model['id'], prompt='A forest', references=['x']), model)

    def test_edit_workflow_requires_a_reference(self):
        spec = CATALOG['qwen-edit']
        files = {}
        for asset in spec['assets']:
            folder, name = asset.destination.split('/')
            files.setdefault(folder, []).append(name)
        model = comfy_models(files)[0]
        with self.assertRaises(ImageError):
            parse_job(dict(id='test_job_123', model=model['id'], prompt='Change the sky'), model)
        graph, output = workflow(model, dict(prompt='Change the sky', width=1024, height=1024,
                                            count=1, seed=1, steps=20, guidance=2.5), ['source.png'])
        self.assertIn('TextEncodeQwenImageEditPlus', {node['class_type'] for node in graph.values()})
        self.assertEqual(graph[output]['class_type'], 'PreviewImage')

    def test_adapters_are_allowlisted_and_control_map_is_separate(self):
        model = dict(id='checkpoint/test', family='checkpoint', weights='test.safetensors',
                     maxReferences=1, mask=True, loras=['style.safetensors'], controlNets=['edge.safetensors'])
        with self.assertRaises(ImageError):
            parse_job(dict(id='test_job_123', model=model['id'], prompt='Test', lora='../bad'), model)
        with self.assertRaises(ImageError):
            parse_job(dict(id='test_job_123', model=model['id'], prompt='Test',
                           controlNet='edge.safetensors'), model)
        graph, _ = workflow(model, dict(prompt='Test', negative='', width=512, height=512, count=1,
                                         seed=1, steps=20, guidance=7, strength=.65, references=['image'],
                                         lora='style.safetensors', controlNet='edge.safetensors'), ['map.png'])
        types = {node['class_type'] for node in graph.values()}
        self.assertTrue({'LoraLoader', 'ControlNetLoader', 'ControlNetApplyAdvanced'} <= types)
        self.assertNotIn('VAEEncode', types)

    def test_routes_are_explicit(self):
        self.assertTrue(image_path('/gateway/images/marketplace', 'GET'))
        self.assertTrue(image_path('/gateway/images/marketplace/install', 'POST'))
        self.assertFalse(image_path('/gateway/images/marketplace/install', 'GET'))
        self.assertFalse(image_path('/gateway/images/marketplace/arbitrary', 'POST'))

    def test_install_verifies_only_catalog_assets_and_resumes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            base = root / 'image-studio/ComfyUI_windows_portable/ComfyUI'
            (base / 'models').mkdir(parents=True)
            (base / 'main.py').touch()
            payload = b'test checkpoint'
            asset = replace(CATALOG['sd15']['assets'][0], sha256=hashlib.sha256(payload).hexdigest())
            def download(url, digest, target, report):
                self.assertEqual(digest, CATALOG['sd15']['assets'][0].sha256)
                report('Downloading')
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(payload)
                return image_market.file_observation(target, digest)
            with patch.dict(CATALOG['sd15'], assets=(asset,)), patch.object(image_market, 'verified_download', side_effect=download):
                image_market.install(root, 'sd15', lambda: True)
                for _ in range(200):
                    if not image_market._active:
                        break
                    time.sleep(.01)
            self.assertEqual(image_market.catalog(root)[0]['state'], 'installed')
            with self.assertRaises(ImageError):
                image_market.install(root, '../other', lambda: True)


if __name__ == '__main__':
    unittest.main()
