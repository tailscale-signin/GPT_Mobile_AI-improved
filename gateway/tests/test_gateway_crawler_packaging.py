"""Validate packaged data on any host without installing Docker or running a browser."""
import hashlib
import json
import re
from pathlib import Path
import shutil
import tempfile
import unittest

from desktop.build_windows import verify_crawler_bundle
from v14.crawler_worker import FILES, RECIPES


class CrawlerPackagingTests(unittest.TestCase):
    def test_profiles_lock_all_downloaded_python_and_node_packages(self):
        recipe = (RECIPES / 'Dockerfile').read_text()
        self.assertEqual(recipe.count('pip install --require-hashes'), 4)
        self.assertIn('npm ci --ignore-scripts', recipe)
        self.assertNotIn('npm install ', recipe)
        for profile in ('core', 'browser', 'documents', 'pillow-build'):
            self.assertIn(profile + '.lock', FILES)
            self.assertIn('-r ' + profile + '.lock', recipe)
            direct = (['setuptools==84.2.1', 'pybind11==3.0.1'] if profile == 'pillow-build'
                      else (RECIPES / (profile + '.in')).read_text().splitlines())
            lines = (RECIPES / (profile + '.lock')).read_text().replace('\\\n', ' ').splitlines()
            packages = {}
            for line in lines:
                if not line or line.startswith('#'):
                    continue
                name, *hashes = line.split()
                self.assertIn('==', name)
                self.assertTrue(hashes and all(re.fullmatch(r'--hash=sha256:[0-9a-f]{64}', x) for x in hashes))
                packages[name] = hashes
            for requested in direct:
                self.assertIn(re.sub(r'\[[^]]+\]', '', requested), packages)
        self.assertIn('package-lock.json', FILES)
        node = json.loads((RECIPES / 'package-lock.json').read_text())['packages']
        self.assertEqual(node['']['dependencies'], json.loads((RECIPES / 'package.json').read_text())['dependencies'])
        for name, item in node.items():
            if name:
                self.assertTrue(item['resolved'].startswith('https://registry.npmjs.org/'))
                self.assertTrue(item['integrity'].startswith('sha512-'))

    def test_frozen_context_matches_only_reviewed_recipe_files(self):
        with tempfile.TemporaryDirectory(prefix='Gateway worker ü ') as output:
            recipes = Path(output) / '_internal' / 'crawler_worker'
            recipes.mkdir(parents=True)
            source = {'files': {}}
            for name in FILES:
                path = RECIPES / name
                source['files']['crawler_worker/' + name] = hashlib.sha256(path.read_bytes()).hexdigest()
                shutil.copyfile(path, recipes / name)
            verify_crawler_bundle(output, source)
            stray = recipes / 'personal-settings.json'
            stray.write_bytes(b'{}')
            with self.assertRaises(ValueError):
                verify_crawler_bundle(output, source)
            stray.unlink()
            dockerfile = recipes / 'Dockerfile'
            dockerfile.write_bytes(b'FROM unreviewed')
            with self.assertRaises(ValueError):
                verify_crawler_bundle(output, source)
            dockerfile.unlink()
            with self.assertRaises(ValueError):
                verify_crawler_bundle(output, source)
