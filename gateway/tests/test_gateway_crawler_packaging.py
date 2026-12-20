"""Validate packaged data on any host without installing Docker or running a browser."""
import hashlib
from pathlib import Path
import shutil
import tempfile
import unittest

from desktop.build_windows import verify_crawler_bundle
from v14.crawler_worker import FILES, RECIPES


class CrawlerPackagingTests(unittest.TestCase):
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
