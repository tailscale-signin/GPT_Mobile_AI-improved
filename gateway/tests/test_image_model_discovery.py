"""Backend-facing catalogue, capability and local profile regressions."""
import json
from pathlib import Path
import tempfile
import unittest

import httpx

from v14.image_catalog import CATALOG, comfy_models, discover_models
from v14.image_comfy import Comfy, ImageError, parse_job, workflow
from v14.image_model_capabilities import workflow_issues
from v14.image_model_profiles import read_profiles, relative_model_path


def components(key, directory=''):
    result = {}
    for item in CATALOG[key]['assets']:
        kind, name = item.destination.split('/', 1)
        result.setdefault(kind, []).append(directory + name)
    return result


def checkpoint_schema(filename):
    # Explicit public core-node contracts, independent of the generated workflow.
    required = {
        'CheckpointLoaderSimple': {'ckpt_name': [[filename]]},
        'CLIPTextEncode': {'text': ['STRING'], 'clip': ['CLIP']},
        'EmptyLatentImage': {'width': ['INT'], 'height': ['INT'], 'batch_size': ['INT']},
        'KSampler': {'model': ['MODEL'], 'positive': ['CONDITIONING'], 'negative': ['CONDITIONING'],
                     'latent_image': ['LATENT'], 'seed': ['INT'], 'steps': ['INT'], 'cfg': ['FLOAT'],
                     'sampler_name': [['euler']], 'scheduler': [['normal', 'simple']], 'denoise': ['FLOAT']},
        'VAEDecode': {'samples': ['LATENT'], 'vae': ['VAE']},
        'PreviewImage': {'images': ['IMAGE']},
    }
    return {key: {'input': {'required': value}} for key, value in required.items()}


class ImageModelDiscoveryTests(unittest.TestCase):
    def client(self, files, schema=None, managed=None):
        calls = []
        def request(req):
            calls.append(req.url.path)
            if req.url.path == '/object_info':
                return httpx.Response(404) if schema is None else httpx.Response(200, json=schema)
            if req.url.path.startswith('/models/'):
                return httpx.Response(200, json=files.get(req.url.path.removeprefix('/models/'), []))
            self.fail('Unexpected renderer operation: ' + req.url.path)
        renderer = Comfy(8198, managed)
        renderer.client.close()
        renderer.client = httpx.Client(transport=httpx.MockTransport(request), base_url='http://127.0.0.1:8198')
        self.addCleanup(renderer.close)
        return renderer, calls

    def job(self, model, **extra):
        return parse_job(dict(id='discovery_job_123', model=model['id'], prompt='A landscape', **extra), model)

    def test_nested_flux_checkpoint_keeps_exact_id_and_flux_workflow(self):
        for path in ['pack/flux1-schnell-fp8.safetensors', 'pack\\flux1-schnell-fp8.safetensors']:
            with self.subTest(path=path):
                renderer, _ = self.client({'checkpoints': [path]})
                model, = renderer.models()
                self.assertEqual((model['id'], model['family'], model['catalogId']),
                                 ('flux1/' + path, 'flux1', 'flux1-schnell'))
                graph, _ = workflow(model, self.job(model), [])
                loaders = [node['inputs'] for node in graph.values() if node['class_type'] == 'CheckpointLoaderSimple']
                self.assertEqual(loaders, [{'ckpt_name': path}])
                self.assertIn('EmptySD3LatentImage', {node['class_type'] for node in graph.values()})

    def test_nested_split_models_keep_component_paths_and_declared_limits(self):
        for key in ('qwen', 'qwen-edit', 'z-turbo', 'ming-02-design', 'flux2-klein-4b'):
            for separator in ('/', '\\'):
                with self.subTest(key=key, separator=separator):
                    files = components(key, 'bundle' + separator)
                    renderer, _ = self.client(files)
                    model, = renderer.models()
                    self.assertEqual(model['catalogId'], key)
                    self.assertTrue(all(model[field].startswith('bundle' + separator) for field in ('weights', 'encoder', 'vae')))
                    if key == 'qwen-edit':
                        self.assertEqual(model['variant'], '2509')
                    if key != 'flux2-klein-4b':
                        self.assertEqual(model['maxCount'], 1)
                        with self.assertRaises(ImageError):
                            self.job(model, count=2)
                    if key != 'qwen-edit':
                        graph, _ = workflow(model, self.job(model), [])
                        self.assertIn(model['vae'], [n['inputs'].get('vae_name') for n in graph.values()])

    def test_pack_components_precede_shared_root_and_ambiguous_components_are_not_guessed(self):
        files = components('qwen', 'pack/')
        for kind in ('text_encoders', 'vae'):
            files[kind] += components('qwen')[kind]
        model, = comfy_models(files)
        self.assertTrue(model['encoder'].startswith('pack/'))
        files['text_encoders'] = ['other/' + item for item in components('qwen')['text_encoders']] + [
            'third/' + item for item in components('qwen')['text_encoders']]
        self.assertEqual(comfy_models(files), [])

    def test_two_installed_variants_are_independent_exact_selections(self):
        files = {'checkpoints': ['one/flux1-dev-fp8.safetensors', 'two/flux1-dev-fp8.safetensors']}
        renderer, _ = self.client(files)
        models = renderer.models()
        self.assertEqual(len(models), 2)
        self.assertEqual({model['id'] for model in models}, {'flux1/' + name for name in files['checkpoints']})

    def test_backend_without_schema_preserves_rendering_and_labels_it_unverified(self):
        filename = CATALOG['sdxl']['assets'][0].destination.split('/', 1)[1]
        renderer, calls = self.client({'checkpoints': [filename]})
        model, = renderer.models()
        self.assertEqual((model['catalogId'], model['compatibility'], model['generationVerified']),
                         ('sdxl', 'unverified', False))
        graph, _ = workflow(model, self.job(model), [])
        renderer.validate_workflow(graph)
        self.assertEqual(calls.count('/object_info'), 1)

    def test_live_schema_support_is_distinct_from_generation_verification(self):
        filename = CATALOG['sdxl']['assets'][0].destination.split('/', 1)[1]
        renderer, _ = self.client({'checkpoints': [filename]}, checkpoint_schema(filename))
        model, = renderer.models()
        self.assertEqual(model['compatibility'], 'compatible')
        self.assertFalse(model['generationVerified'])
        self.assertEqual((model['maxReferences'], model['mask']), (0, False))
        self.job(model)

    def test_missing_workflow_node_blocks_dispatch_before_rendering(self):
        filename = CATALOG['sdxl']['assets'][0].destination.split('/', 1)[1]
        schema = checkpoint_schema(filename)
        del schema['KSampler']
        renderer, _ = self.client({'checkpoints': [filename]}, schema)
        model, = renderer.models()
        self.assertEqual(model['compatibility'], 'unsupported')
        self.assertEqual(model['missingNodes'], ['KSampler'])
        with self.assertRaisesRegex(ImageError, 'renderer'):
            self.job(model)

    def test_schema_rejects_unsupported_loader_choice_and_new_required_input(self):
        graph = {'1': {'class_type': 'CLIPLoader', 'inputs': {'clip_name': 'encoder.safetensors', 'type': 'qwen_image'}}}
        schema = {'CLIPLoader': {'input': {'required': {'clip_name': [['encoder.safetensors']],
                                                       'type': [['stable_diffusion', 'flux2']]}}}}
        self.assertEqual(workflow_issues(graph, schema)[:2], ([], ['CLIPLoader.type']))
        schema['CLIPLoader']['input']['required']['device'] = [['cpu', 'cuda']]
        self.assertIn('CLIPLoader.device', workflow_issues(graph, schema)[1])
        renderer, _ = self.client({}, schema)
        with self.assertRaises(ImageError):
            renderer.validate_workflow(graph)

    def test_custom_profile_uses_only_supported_workflow_and_exact_available_components(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            profile = dict(name='My Qwen variant', family='qwen', weights='custom/qwen.safetensors',
                           encoder='encoders/qwen.safetensors', vae='vaes/qwen.safetensors', maxSize=768)
            (root / 'model-profiles.json').write_text(json.dumps({'schemaVersion': 1, 'models': [profile]}))
            renderer, _ = self.client({'diffusion_models': [profile['weights']], 'text_encoders': [profile['encoder']],
                                      'vae': [profile['vae']]}, managed=root / 'scratch')
            model, = renderer.models()
            self.assertEqual((model['id'], model['maxCount']), ('qwen/custom/qwen.safetensors', 1))
            self.assertEqual(self.job(model)['width'], 768)
            with self.assertRaises(ImageError):
                self.job(model, width=1024)
            self.assertEqual(model['architecture'], 'qwen')

    def test_explicit_profile_can_classify_a_renamed_flux_checkpoint(self):
        files = {'checkpoints': ['my-model.safetensors']}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'model-profiles.json'
            path.write_text(json.dumps({'schemaVersion': 1, 'models': [dict(family='flux1', variant='schnell',
                                                                          weights='my-model.safetensors')]}))
            profiles, adapters, warnings = read_profiles(path)
            models, _ = discover_models(files, profiles, adapters)
            model, = models
            self.assertFalse(warnings)
            self.assertEqual(model['id'], 'flux1/my-model.safetensors')
            self.assertEqual(self.job(model)['steps'], 4)
            graph, _ = workflow(model, self.job(model), [])
            self.assertIn('FluxGuidance', {node['class_type'] for node in graph.values()})

    def test_unclassified_checkpoint_cannot_claim_architecture_or_any_adapter(self):
        models, _ = discover_models({'checkpoints': ['unknown.safetensors'], 'loras': ['random.safetensors'],
                                    'controlnet': ['control.safetensors']})
        model, = models
        self.assertEqual((model['architecture'], model['loras'], model['controlNets']), ('unknown', [], []))

    def test_explicit_flux_variant_overrides_filename_hint(self):
        filename = 'schnell-to-dev-finetune.safetensors'
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'model-profiles.json'
            path.write_text(json.dumps({'schemaVersion': 1, 'models': [dict(family='flux1', variant='dev',
                                                                          weights=filename)]}))
            profiles, adapters, warnings = read_profiles(path)
            models, _ = discover_models({'checkpoints': [filename]}, profiles, adapters)
            model, = models
            self.assertFalse(warnings)
            self.assertEqual(model['variant'], 'dev')
            self.assertEqual(self.job(model)['steps'], 20)

    def test_architecture_mismatch_and_conflicting_adapter_metadata_are_excluded(self):
        filename = CATALOG['sdxl']['assets'][0].destination.split('/', 1)[1]
        files = {'checkpoints': [filename], 'loras': ['sd15.safetensors', 'sdxl.safetensors', 'conflict.safetensors']}
        adapters = [dict(kind='lora', file=name + '.safetensors', architecture=family) for name, family in
                    [('sd15', 'sd15'), ('sdxl', 'sdxl'), ('conflict', 'sd15'), ('conflict', 'sdxl')]]
        model, = discover_models(files, adapters=adapters)[0]
        self.assertEqual(model['loras'], ['sdxl.safetensors'])

    def test_profile_rejects_executable_or_remote_fields_and_keeps_other_models(self):
        rows = [dict(family='checkpoint', architecture='sdxl', weights='ok.safetensors'),
                dict(family='qwen', weights='../outside.safetensors'),
                dict(family='checkpoint', architecture='sdxl', weights='bad.safetensors', url='https://example.com/model'),
                dict(family='checkpoint', architecture='sdxl', weights='bad.safetensors', nodes={}),
                dict(family='qwen', weights='bad.safetensors', encoder='encoder.safetensors', vae='vae.safetensors', maxCount=4)]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'model-profiles.json'
            path.write_text(json.dumps({'schemaVersion': 1, 'models': rows}))
            profiles, _, warnings = read_profiles(path)
            self.assertEqual(len(profiles), 1)
            self.assertEqual(len(warnings), 4)
            self.assertEqual(profiles[0]['weights'], 'ok.safetensors')

    def test_malformed_optional_profiles_do_not_hide_valid_curated_models(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'model-profiles.json'
            path.write_text(json.dumps({'schemaVersion': 1, 'models': [dict(family=['qwen'])],
                                       'adapters': [dict(kind='lora', file='style.safetensors', architecture=[])]}))
            profiles, adapters, warnings = read_profiles(path)
            self.assertEqual((profiles, adapters), ([], []))
            self.assertEqual(len(warnings), 2)
            models, _ = discover_models(components('sdxl'), profiles, adapters)
            self.assertEqual([model['catalogId'] for model in models], ['sdxl'])

    def test_local_metadata_cannot_misclassify_a_known_curated_architecture(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'model-profiles.json'
            filename = CATALOG['sdxl']['assets'][0].destination.split('/', 1)[1]
            path.write_text(json.dumps({'schemaVersion': 1, 'models': [dict(family='checkpoint', architecture='sd15',
                                                                          weights=filename)]}))
            profiles, adapters, _ = read_profiles(path)
            models, warnings = discover_models({'checkpoints': [filename]}, profiles, adapters)
            self.assertEqual(models[0]['architecture'], 'sdxl')
            self.assertTrue(warnings)

    def test_unknown_split_files_report_missing_profile_without_guessing_a_workflow(self):
        models, warnings = discover_models({'diffusion_models': ['future-image.safetensors']})
        self.assertEqual(models, [])
        self.assertIn('supported local model profile', warnings[0])

    def test_incomplete_curated_bundle_cannot_be_reclassified_by_local_profile(self):
        filename = 'pack/' + CATALOG['qwen']['assets'][0].destination.split('/', 1)[1]
        encoder, vae = 'alternate-encoder.safetensors', 'alternate-vae.safetensors'
        files = {'diffusion_models': [filename], 'text_encoders': [encoder], 'vae': [vae]}
        self.assertEqual(comfy_models(files), [])  # The canonical bundle is incomplete.
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'model-profiles.json'
            for family in ('zimage', 'qwen'):
                with self.subTest(family=family):
                    path.write_text(json.dumps({'schemaVersion': 1, 'models': [dict(
                        family=family, weights=filename, encoder=encoder, vae=vae)]}))
                    profiles, adapters, errors = read_profiles(path)
                    self.assertFalse(errors)
                    models, warnings = discover_models(files, profiles, adapters)
                    if family == 'zimage':
                        self.assertEqual(models, [])
                        self.assertTrue(any('conflicts' in message for message in warnings))
                    else:
                        self.assertEqual([model['family'] for model in models], ['qwen'])
                        self.assertFalse(warnings)

    def test_invalid_paths_are_not_discovered_and_known_catalog_ids_are_preserved(self):
        for value in ['/absolute.safetensors', '../escape.safetensors', 'pack/../escape.safetensors',
                      'C:\\model.safetensors', 'pack//model.safetensors', 'model.pkl', 'url:https.safetensors']:
            self.assertFalse(relative_model_path(value), value)
        for key in ('sd15', 'sdxl', 'sdxl-turbo', 'flux1-dev', 'flux2-klein-4b'):
            with self.subTest(key=key):
                renderer, _ = self.client(components(key, 'pack/'))
                self.assertEqual([row['catalogId'] for row in renderer.models()], [key])


if __name__ == '__main__':
    unittest.main()
