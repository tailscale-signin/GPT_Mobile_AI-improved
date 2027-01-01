"""Workflow regressions grounded in the managed ComfyUI release's public node contracts.

Source revision: Comfy-Org/ComfyUI 426f5eea52a7ece1dd599fff4cb6cd1f352ddd24 (v0.43.0).
Contracts: nodes.py and comfy_extras/nodes_{qwen,cfg,custom_sampler,model_advanced}.py.
Qwen 2509 reference: Comfy-Org/workflow_templates template blob
0c89ee46c4b59281141f513e203c8f5b42e69d21, without the optional Lightning LoRA.
These are schema/graph checks, not GPU execution or model-quality qualification.
"""
import base64
import json
from pathlib import Path
import tempfile
import unittest

from v14.image_catalog import CATALOG, discover_models
from v14.image_comfy import ImageError, parse_job, workflow
from v14.image_model_capabilities import annotate_model, workflow_issues
from v14.image_model_profiles import read_profiles
from test_gateway_desktop_image_studio import png


def pinned_schema(model):
    """Relevant v0.43.0 declarations, specified independently of generated nodes."""
    integer = ['INT', dict(min=1, max=16384)]
    required = {
        'UNETLoader': dict(unet_name=[[model['weights']]], weight_dtype=[['default', 'fp8_e4m3fn', 'fp8_e4m3fn_fast', 'fp8_e5m2']]),
        'CheckpointLoaderSimple': dict(ckpt_name=[[model['weights']]]),
        'CLIPLoader': dict(clip_name=[[model.get('encoder')]], type=[['stable_diffusion', 'qwen_image', 'flux2', 'lumina2']]),
        'VAELoader': dict(vae_name=[[model.get('vae')]]),
        'ModelSamplingAuraFlow': dict(model=['MODEL'], shift=['FLOAT', dict(min=0, max=100)]),
        'CFGNorm': dict(model=['MODEL'], strength=['FLOAT', dict(min=0, max=100)]),
        'LoadImage': dict(image=[['source.png']]),
        'ImageScale': dict(image=['IMAGE'], upscale_method=[['lanczos', 'nearest-exact']],
                           crop=[['disabled', 'center']], width=integer, height=integer),
        'TextEncodeQwenImageEditPlus': dict(clip=['CLIP'], prompt=['STRING']),
        'TextEncodeQwenImageEdit': dict(clip=['CLIP'], prompt=['STRING']),
        'CLIPTextEncode': dict(clip=['CLIP'], text=['STRING']),
        'VAEEncode': dict(pixels=['IMAGE'], vae=['VAE']),
        'VAEDecode': dict(samples=['LATENT'], vae=['VAE']),
        'EmptyLatentImage': dict(width=integer, height=integer, batch_size=integer),
        'PreviewImage': dict(images=['IMAGE']),
        'KSampler': dict(model=['MODEL'], positive=['CONDITIONING'], negative=['CONDITIONING'],
                         latent_image=['LATENT'], seed=['INT'], steps=['INT', dict(min=1, max=10000)],
                         cfg=['FLOAT', dict(min=0, max=100)], sampler_name=[['euler', 'euler_ancestral']],
                         scheduler=[['normal', 'simple']], denoise=['FLOAT', dict(min=0, max=1)]),
        'SamplerCustom': dict(model=['MODEL'], add_noise=['BOOLEAN'], noise_seed=['INT'], cfg=['FLOAT'],
                              positive=['CONDITIONING'], negative=['CONDITIONING'], sampler=['SAMPLER'],
                              sigmas=['SIGMAS'], latent_image=['LATENT']),
        'KSamplerSelect': dict(sampler_name=[['euler', 'euler_ancestral']]),
        'SDTurboScheduler': dict(model=['MODEL'], steps=['INT', dict(min=1, max=10)],
                                 denoise=['FLOAT', dict(min=0, max=1)]),
    }
    schema = {name: dict(input=dict(required=inputs)) for name, inputs in required.items()}
    schema['TextEncodeQwenImageEditPlus']['input']['optional'] = dict(vae=['VAE'], image1=['IMAGE'], image2=['IMAGE'], image3=['IMAGE'])
    schema['TextEncodeQwenImageEdit']['input']['optional'] = dict(vae=['VAE'], image=['IMAGE'])
    return schema


def installed_model(key):
    files = {}
    for asset in CATALOG[key]['assets']:
        directory, name = asset.destination.split('/', 1)
        files.setdefault(directory, []).append(name)
    return discover_models(files)[0][0]


class WorkflowContractTests(unittest.TestCase):
    def request(self, model, **fields):
        return parse_job(dict(id='workflow-contract-1', model=model['id'], prompt='A lantern', **fields), model)

    def test_qwen_2509_preserves_visual_condition_in_both_sampling_branches(self):
        model = installed_model('qwen-edit')
        request = self.request(model, references=[base64.b64encode(png()).decode()], width=768, height=512)
        graph, _ = workflow(model, request, ['source.png'])
        self.assertEqual(workflow_issues(graph, pinned_schema(model))[:2], ([], []))
        encoders = [node['inputs'] for node in graph.values() if node['class_type'] == 'TextEncodeQwenImageEditPlus']
        self.assertEqual(len(encoders), 2)
        self.assertEqual({node['prompt'] for node in encoders}, {'A lantern', ''})
        self.assertEqual(encoders[0]['image1'], encoders[1]['image1'])
        nodes = {node['class_type']: node['inputs'] for node in graph.values()}
        self.assertNotIn('ConditioningZeroOut', nodes)
        self.assertNotIn('EmptySD3LatentImage', nodes)
        self.assertEqual(nodes['ImageScale']['width'], 768)
        self.assertEqual(nodes['ImageScale']['height'], 512)
        self.assertEqual(nodes['VAEEncode']['pixels'], encoders[0]['image1'])
        self.assertEqual((nodes['KSampler']['steps'], nodes['KSampler']['cfg'], nodes['KSampler']['scheduler']), (20, 4.0, 'simple'))
        self.assertEqual(nodes['CFGNorm']['strength'], 1.0)
        self.assertEqual(nodes['UNETLoader']['weight_dtype'], 'default')

    def test_original_and_declared_2509_profiles_keep_distinct_encoding(self):
        for variant, expected in (('original', 'TextEncodeQwenImageEdit'), ('2509', 'TextEncodeQwenImageEditPlus')):
            with self.subTest(variant=variant), tempfile.TemporaryDirectory() as folder:
                path = Path(folder) / 'model-profiles.json'
                path.write_text(json.dumps(dict(schemaVersion=1, models=[dict(family='qwen-edit', variant=variant,
                    weights='renamed.safetensors', encoder='encoder.safetensors', vae='vae.safetensors')])))
                rows, _, warnings = read_profiles(path)
                self.assertFalse(warnings)
                model = dict(rows[0], id='qwen-edit/renamed.safetensors', maxReferences=1, mask=False)
                job = self.request(model, references=[base64.b64encode(png()).decode()])
                graph, _ = workflow(model, job, ['source.png'])
                self.assertEqual(sum(node['class_type'] == expected for node in graph.values()), 2)
                self.assertEqual(workflow_issues(graph, pinned_schema(model))[:2], ([], []))

    def test_renderer_without_qwen_plus_is_not_advertised_as_2509_compatible(self):
        model = installed_model('qwen-edit')
        schema = pinned_schema(model)
        del schema['TextEncodeQwenImageEditPlus']
        observed = annotate_model(model, schema, workflow)
        self.assertEqual(observed['compatibility'], 'unsupported')
        self.assertIn('TextEncodeQwenImageEditPlus', observed['missingNodes'])
        with self.assertRaises(ImageError):
            self.request(observed, references=[base64.b64encode(png()).decode()])

    def test_turbo_uses_distilled_schedule_with_bounded_steps(self):
        model = installed_model('sdxl-turbo')
        observed = annotate_model(model, pinned_schema(model), workflow)
        self.assertEqual(observed['maxSteps'], 10)
        self.assertFalse(observed['generationVerified'])
        job = self.request(observed)
        self.assertEqual((job['width'], job['height'], job['steps'], job['guidance']), (512, 512, 4, 1.0))
        graph, _ = workflow(model, job, [])
        self.assertEqual(workflow_issues(graph, pinned_schema(model))[:2], ([], []))
        nodes = {node['class_type']: node['inputs'] for node in graph.values()}
        self.assertNotIn('KSampler', nodes)
        self.assertEqual(nodes['SDTurboScheduler']['steps'], 4)
        self.assertEqual(nodes['KSamplerSelect']['sampler_name'], 'euler_ancestral')
        self.assertEqual(nodes['SamplerCustom']['cfg'], 1.0)
        self.request(observed, steps=1)
        self.request(observed, steps=10)
        with self.assertRaisesRegex(ImageError, 'steps'):
            self.request(observed, steps=11)

    def test_turbo_profile_defaults_cannot_exceed_scheduler_limit(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'model-profiles.json'
            row = dict(family='checkpoint', architecture='sdxl', variant='turbo', weights='renamed.safetensors')
            path.write_text(json.dumps(dict(schemaVersion=1, models=[dict(row, defaultSteps=11), dict(row, defaultSteps=10)])))
            accepted, _, warnings = read_profiles(path)
        self.assertEqual(len(warnings), 1)
        self.assertEqual([model['defaultSteps'] for model in accepted], [10])

    def test_control_map_does_not_reduce_denoising_of_an_empty_latent(self):
        model = dict(id='checkpoint/example.safetensors', family='checkpoint', weights='example.safetensors',
                     maxReferences=1, mask=True, controlNets=['edge.safetensors'])
        reference = base64.b64encode(png()).decode()
        for controls, expected in ((dict(controlNet='edge.safetensors'), 1.0), ({}, .25)):
            with self.subTest(controls=controls):
                job = self.request(model, references=[reference], strength=.25, **controls)
                graph, _ = workflow(model, job, ['source.png'])
                sampler = next(node['inputs'] for node in graph.values() if node['class_type'] == 'KSampler')
                self.assertEqual(sampler['denoise'], expected)

    def test_known_scalar_type_changes_are_rejected_before_dispatch(self):
        graph = {'1': dict(class_type='Controls', inputs=dict(count=True, strength='high', text=5, enabled=1))}
        schema = {'Controls': dict(input=dict(required=dict(count=['INT'], strength=['FLOAT'], text=['STRING'], enabled=['BOOLEAN'])))}
        self.assertEqual(workflow_issues(graph, schema)[:2], ([], ['Controls.count', 'Controls.enabled', 'Controls.strength', 'Controls.text']))
        graph['1']['inputs'].update(count=1, strength=.5, text='prompt', enabled=True)
        self.assertEqual(workflow_issues(graph, schema), ([], [], False))
        graph['1']['inputs']['strength'] = float('nan')
        self.assertEqual(workflow_issues(graph, schema)[1], ['Controls.strength'])


if __name__ == '__main__':
    unittest.main()
