"""Managed Ming setup keeps the shared desktop/phone installer lock."""
import hashlib
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import httpx

from desktop.image_setup import configure
from v14 import image_catalog, image_download, image_market
from v14.image_catalog import Asset
from v14.image_comfy import ImageError
from v14.image_market_state import asset_target, model_directory


class ManagedMingInstallationTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        base = model_directory(self.root)
        base.mkdir(parents=True)
        (base.parent / 'main.py').touch()
        self.payloads = {}
        assets = []
        for original in image_catalog.CATALOG['ming-02-design']['assets']:
            payload = ('Verified fixture: ' + original.destination).encode()
            item = Asset('fixture/ming', original.destination, original.destination, hashlib.sha256(payload).hexdigest())
            self.payloads[item.url] = payload
            assets.append(item)
        self.spec = dict(image_catalog.CATALOG['ming-02-design'], assets=tuple(assets))
        catalog = {'ming-02-design': self.spec}
        for module in (image_catalog, image_market):
            self.enterContext(patch.object(module, 'CATALOG', catalog))
        self.enterContext(patch('desktop.image_setup.probe', return_value=dict(state='waiting', models=[])))
        self.real_client = httpx.Client
        self.addCleanup(image_market.stop, self.root)

    def client(self, handler):
        return patch.object(image_download.httpx, 'Client',
                            side_effect=lambda **kw: self.real_client(transport=httpx.MockTransport(handler), **kw))

    def wait_worker(self):
        deadline = time.monotonic() + 3
        while time.monotonic() < deadline:
            with image_market._guard:
                active = image_market._active.get(str(self.root.resolve()))
            if not active:
                return
            active['thread'].join(.02)
        self.fail('Phone installer did not finish')

    def test_configure_downloads_every_ming_component_under_one_guard(self):
        requests, updates = [], []
        def serve(request):
            requests.append(str(request.url))
            return httpx.Response(200, content=self.payloads[str(request.url)])
        with self.client(serve):
            result = configure(self.root, dict(operation='install-ming', confirmed=True), updates.append)
        self.assertEqual(requests, list(self.payloads))
        self.assertIn('Ming model files installed', result['message'])
        self.assertEqual(sum(update.progress['phase'] == 'complete' for update in updates), 3)
        for item in self.spec['assets']:
            self.assertEqual(asset_target(self.root, item).read_bytes(), self.payloads[item.url])

    def test_desktop_ming_install_excludes_phone_install_and_remove_until_release(self):
        refused = []
        def serve(request):
            for operation in ('install', 'remove'):
                with self.assertRaises(ImageError) as error:
                    if operation == 'install':
                        image_market.install(self.root, 'ming-02-design', lambda: True)
                    else:
                        image_market.remove(self.root, 'ming-02-design')
                self.assertEqual(error.exception.status, 409)
                refused.append(operation)
            return httpx.Response(200, content=self.payloads[str(request.url)])
        with self.client(serve):
            configure(self.root, dict(operation='install-ming', confirmed=True), lambda _: None)
        self.assertEqual(refused, ['install', 'remove'] * 3)

        # Releasing desktop ownership permits a phone verification and removal.
        with patch.object(image_download.httpx, 'Client', side_effect=AssertionError('Verified files must be reused')):
            image_market.install(self.root, 'ming-02-design', lambda: True)
            self.wait_worker()
        self.assertTrue(image_market.catalog(self.root)[0]['verified'])
        image_market.remove(self.root, 'ming-02-design')
        self.assertFalse(asset_target(self.root, self.spec['assets'][0]).exists())
        self.assertTrue(all(asset_target(self.root, item).exists() for item in self.spec['assets'][1:]))


if __name__ == '__main__':
    unittest.main()
