"""Dispatch tolerates fresh diagnostics but rejects changed model files and capabilities."""
from contextlib import contextmanager
from pathlib import Path
import os
import sys
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.image_comfy import ImageError, parse_job
from v14.image_jobs import ImageJobs, memory_wait_seconds
from v14.llama_launch import DEFAULT_SLEEP_IDLE_SECONDS


class Renderer:
    managed_root = None

    def __init__(self, model, blocked=False):
        self.model, self.blocked = model, blocked
        self.events, self.sent = [], None

    def models(self):
        return [self.model]

    def validate_workflow(self, graph):
        self.events.append('validate')
        if self.blocked:
            raise ImageError('Unsupported renderer node.', 409, 'IMAGE_WORKFLOW_UNSUPPORTED')

    @contextmanager
    def observe(self, _):
        yield lambda _: None

    def upload(self, data, name):
        self.events.append('upload')

    def call(self, path, **kwargs):
        if path == '/prompt':
            self.events.append('prompt')
            self.sent = kwargs['json']
            return {'prompt_id': self.sent['prompt_id']}
        if path.startswith('/history/'):
            output = next(key for key, node in self.sent['prompt'].items() if node['class_type'] == 'PreviewImage')
            return {self.sent['prompt_id']: dict(status=dict(status_str='success'),
                    outputs={output: dict(images=[dict(filename='render.png')])})}
        raise AssertionError(path)

    def output(self, _):
        return b'rendered'

    def stats(self):
        return {}

    def cleanup(self, *args):
        self.events.append('cleanup')


class DispatchBindingTests(unittest.TestCase):
    def setUp(self):
        self.model = dict(id='checkpoint/scene.safetensors', family='checkpoint', weights='scene.safetensors',
                          name='Scene', architecture='sdxl', variant='base', maxCount=4, maxSize=1536,
                          maxReferences=1, mask=True, negative=True, loras=['style.safetensors'], controlNets=[])
        self.request = parse_job(dict(id='dispatch-binding-1', model=self.model['id'], prompt='a lantern',
                                      width=1024, height=1024, lora='style.safetensors'), self.model)
        self.job = dict(weights=self.model, status='queued', promptId='fixture-prompt', clientId='fixture-client',
                        created=time.time(), count=1, private=False, cancelled=False)
        self.owner = SimpleNamespace(closing=False,
            _mark_running=lambda job, verify, **kwargs: job.update(status='running'),
            _stats=lambda client, job: None)

    def render(self, model, blocked=False):
        client = Renderer(model, blocked)
        with ImageJobs._render(self.owner, self.job, self.request, client, lambda: None) as output:
            self.assertEqual(output, [b'rendered'])
        return client

    def test_launcher_default_sleep_is_within_image_memory_wait(self):
        with tempfile.TemporaryDirectory() as root, patch.dict(os.environ, GATEWAY_DESKTOP_ROOT=root):
            profile = Path(root) / 'data' / 'llama-server.json'
            profile.parent.mkdir()
            profile.write_text('{}', encoding='utf-8')
            self.assertEqual(memory_wait_seconds(), DEFAULT_SLEEP_IDLE_SECONDS + 10)
            profile.write_text('{"sleep_idle_seconds": 20}', encoding='utf-8')
            self.assertEqual(memory_wait_seconds(), 30)
            profile.write_text('{"sleep_idle_seconds": 0}', encoding='utf-8')
            self.assertEqual(memory_wait_seconds(), 12)

    def test_additive_or_temporarily_unavailable_observations_preserve_accepted_graph(self):
        fresh = dict(self.model, name='New display name', compatibility='unverified', compatibilityMessage='Check renderer',
                     generationVerified=False, catalogId='new-catalog-id', defaultSteps=4, defaultGuidance=1,
                     loras=['style.safetensors', 'new-style.safetensors'])
        client = self.render(fresh)
        self.assertEqual(client.events, ['validate', 'prompt', 'cleanup'])
        graph = list(client.sent['prompt'].values())
        checkpoint = next(node['inputs']['ckpt_name'] for node in graph if node['class_type'] == 'CheckpointLoaderSimple')
        sampler = next(node['inputs'] for node in graph if node['class_type'] == 'KSampler')
        self.assertEqual(checkpoint, self.model['weights'])
        self.assertEqual(sampler['steps'], self.request['steps'])
        self.assertEqual(sampler['cfg'], self.request['guidance'])

    def test_changed_bindings_or_shrunken_capabilities_stop_before_prompt(self):
        cases = [dict(weights='different.safetensors'), dict(architecture='sd15'), dict(variant='turbo'),
                 dict(maxSize=512), dict(maxSteps=10), dict(loras=[]), dict(compatibility='unsupported')]
        for change in cases:
            with self.subTest(change=change):
                client = Renderer(dict(self.model, **change))
                with self.assertRaises(ImageError):
                    with ImageJobs._render(self.owner, self.job, self.request, client, lambda: None):
                        self.fail('Changed selection dispatched')
                self.assertIsNone(client.sent)
                self.assertNotIn('upload', client.events)

    def test_unsupported_nodes_block_before_uploading_reference(self):
        # The input has already passed admission; this test checks ordering at dispatch.
        self.request['references'] = ['accepted PNG']
        client = Renderer(self.model, blocked=True)
        with self.assertRaisesRegex(ImageError, 'Unsupported renderer node'):
            with ImageJobs._render(self.owner, self.job, self.request, client, lambda: None):
                self.fail('Unsupported graph dispatched')
        self.assertEqual(client.events, ['validate', 'cleanup'])
        self.assertIsNone(client.sent)

    def test_selected_encoder_and_vae_bindings_cannot_change_while_queued(self):
        self.model.update(encoder='encoder.safetensors', vae='vae.safetensors')
        for change in (dict(encoder='other.safetensors'), dict(vae='other.safetensors')):
            with self.subTest(change=change), self.assertRaises(ImageError):
                self.render(dict(self.model, **change))


if __name__ == '__main__':
    unittest.main()
