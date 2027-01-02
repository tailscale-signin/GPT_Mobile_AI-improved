"""Slow configured metadata does not serialize the whole local image catalog."""
from contextlib import closing
import threading
import unittest

import httpx

from v14.image_tools import LocalTools, MAX_DISCOVERY_WORKERS, tool_settings


def manifest(model):
    return {'spec': 'gms/0.1', 'manifest': {'id': model, 'tasks': {'text_to_image': {
        'inputs': {'prompt': {'type': 'text'}}, 'outputs': {'image': {'type': 'image'}},
        'parameters': {'width': {'type': 'integer'}, 'height': {'type': 'integer'}}}}}}


class ImageDiscoveryConcurrencyTests(unittest.TestCase):
    def test_all_configured_pipelines_are_checked_concurrently_with_a_bounded_pool(self):
        pipelines = ['owner/model-' + str(index) for index in range(16)]
        gate, mutex = threading.Barrier(len(pipelines), timeout=3), threading.Lock()
        active = peak = 0
        observed = []

        def reply(request):
            nonlocal active, peak
            self.assertEqual(request.method, 'GET')
            self.assertEqual((request.url.host, request.url.port), ('127.0.0.1', 8000))
            self.assertNotIn('cookie', request.headers)
            model = request.url.path.removeprefix('/v1/models/')
            self.assertIn(model, pipelines)
            with mutex:
                observed.append(model)
                active += 1
                peak = max(peak, active)
            try:
                try:
                    gate.wait()
                except threading.BrokenBarrierError:
                    pass  # The old serial implementation reaches the assertion below.
                if model == pipelines[2]:
                    return httpx.Response(503)
                return httpx.Response(200, json=manifest(model), headers={'Set-Cookie': 'local_session=fixture; Path=/'})
            finally:
                with mutex:
                    active -= 1

        with closing(LocalTools(*tool_settings(dict(diffusers=8000, pipelines=pipelines)))) as tool:
            tool.client.close()
            tool.client = httpx.Client(transport=httpx.MockTransport(reply))
            tool.client.cookies.set('previous_session', 'fixture', domain='127.0.0.1')
            models = list(tool.models())
            self.assertEqual(peak, len(pipelines))
            self.assertLessEqual(peak, MAX_DISCOVERY_WORKERS)
            self.assertCountEqual(observed, pipelines)
            self.assertEqual([model['weights'] for model in models], [name for name in pipelines if name != pipelines[2]])
            self.assertEqual(active, 0)
        self.assertFalse(any(thread.name.startswith('image-model-discovery') for thread in threading.enumerate()))

    def test_all_renderer_families_fit_in_one_bounded_metadata_cohort(self):
        pipelines = ['owner/model-' + str(index) for index in range(16)]
        config = dict(rembg=7000, withoutbg=7001, automatic1111=7002, localai=7003,
                      model='local-image', diffusers=7004, pipelines=pipelines)
        gate, mutex = threading.Barrier(20, timeout=3), threading.Lock()
        initial_requests = []

        def reply(request):
            self.assertEqual(request.method, 'GET')
            self.assertNotIn('cookie', request.headers)
            path = request.url.path
            if path not in ('/ready', '/sdapi/v1/sd-models'):
                with mutex:
                    initial_requests.append((request.url.port, path))
                try:
                    gate.wait()
                except threading.BrokenBarrierError:
                    self.fail('The configured metadata requests were split into serial cohorts.')
            if request.url.port == 7000:
                data = {'paths': {'/api/remove': {'post': {}}}}
            elif request.url.port == 7001:
                data = {'status': 'ok', 'model': 'withoutbg-local'}
            elif request.url.port == 7002:
                data = ([{'title': 'checkpoint.safetensors'}] if path.endswith('/sd-models')
                        else {'samples_format': 'png', 'sd_model_checkpoint': 'checkpoint.safetensors'})
            elif request.url.port == 7003:
                data = {'data': [{'id': 'local-image'}]}
            else:
                data = manifest(path.removeprefix('/v1/models/'))
            return httpx.Response(200, json=data, headers={'Set-Cookie': 'local_session=fixture; Path=/'})

        with closing(LocalTools(*tool_settings(config))) as tool:
            tool.client.close()
            tool.client = httpx.Client(transport=httpx.MockTransport(reply))
            models = list(tool.models())
            self.assertEqual(len(initial_requests), 20)
            self.assertEqual(len(set(initial_requests)), 20)
            self.assertLessEqual(len(initial_requests), MAX_DISCOVERY_WORKERS)
            self.assertEqual([model['family'] for model in models],
                             ['rembg', 'withoutbg', 'automatic1111', 'localai'] + ['diffusers'] * 16)
            self.assertEqual([model['weights'] for model in models[4:]], pipelines)
        self.assertFalse(any(thread.name.startswith('image-model-discovery') for thread in threading.enumerate()))

    def test_parallel_discovery_is_read_only_and_selected_family_still_scopes_requests(self):
        seen = []
        mutex = threading.Lock()

        def reply(request):
            self.assertEqual(request.method, 'GET')
            self.assertNotIn('cookie', request.headers)
            with mutex:
                seen.append((request.url.port, request.url.path))
            if request.url.port == 8081:
                return httpx.Response(200, json={'data': [{'id': 'local-image'}]}, headers={'Set-Cookie': 'local_session=fixture; Path=/'})
            return httpx.Response(200, json=manifest(request.url.path.removeprefix('/v1/models/')))

        config = dict(localai=8081, model='local-image', diffusers=8000, pipelines=['owner/one', 'owner/two'])
        with closing(LocalTools(*tool_settings(config))) as tool:
            tool.client.close()
            tool.client = httpx.Client(transport=httpx.MockTransport(reply))
            self.assertEqual([model['weights'] for model in tool.models()], ['local-image', 'owner/one', 'owner/two'])
            self.assertCountEqual(seen, [(8081, '/v1/models'), (8000, '/v1/models/owner/one'), (8000, '/v1/models/owner/two')])
            seen.clear()
            self.assertEqual([model['weights'] for model in tool.models('localai')], ['local-image'])
            self.assertEqual(seen, [(8081, '/v1/models')])

    def test_cookie_added_during_request_preparation_cannot_reach_another_service(self):
        class InterleavedClient(httpx.Client):
            def build_request(self, *args, **kwargs):
                # Reproduce another worker receiving Set-Cookie between the
                # former shared-jar clear and this request's header merge.
                self.cookies.set('concurrent_session', 'fixture', domain='127.0.0.1')
                return super().build_request(*args, **kwargs)

        def reply(request):
            self.assertNotIn('cookie', request.headers)
            return httpx.Response(200, json={'data': [{'id': 'local-image'}]})

        with closing(LocalTools(*tool_settings(dict(localai=8081, model='local-image')))) as tool:
            tool.client.close()
            tool.client = InterleavedClient(transport=httpx.MockTransport(reply))
            self.assertEqual([model['weights'] for model in tool.models()], ['local-image'])


if __name__ == '__main__':
    unittest.main()
