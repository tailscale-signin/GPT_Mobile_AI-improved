"""A valid manifest must cover the composition root's mandatory import closure."""
import ast
from collections import deque
import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.package import validate_package


def startup_imports(root):
    """Inspect unconditional module imports only; do not promote optional tools."""
    modules = {}
    for path in root.rglob('*.py'):
        relative = path.relative_to(root)
        if 'tests' not in relative.parts:
            name = '.'.join(relative.with_suffix('').parts).removesuffix('.__init__')
            modules[name] = relative.as_posix()
    pending, observed = deque(['gateway_v14']), set()
    while pending:
        name = pending.popleft()
        if name in observed:
            continue
        observed.add(name)
        path = modules[name]
        package = name if path.endswith('__init__.py') else name.rpartition('.')[0]
        # Functions, conditionals and try/except blocks do not belong to this
        # unconditional import inventory. Runtime tests cover those features.
        for node in ast.parse((root / path).read_text(encoding='utf-8')).body:
            if isinstance(node, ast.Import):
                targets = [alias.name for alias in node.names]
            elif isinstance(node, ast.ImportFrom):
                parents = package.split('.')[:len(package.split('.')) - node.level + 1] if node.level else []
                base = '.'.join(parents + ([node.module] if node.module else []))
                targets = [base] + [base + '.' + alias.name for alias in node.names]
            else:
                continue
            pending.extend(target for target in targets if target in modules and target not in observed)
    return {modules[name] for name in observed}


class RuntimePackageTests(unittest.TestCase):
    def test_every_unconditional_startup_module_is_required_in_distribution_manifest(self):
        root = Path(__file__).resolve().parents[1]
        manifest = validate_package(root)
        required = startup_imports(root)
        self.assertIn('v14/prefix_cache.py', required)
        self.assertIn('v14/code_graph/fragments.py', required)
        self.assertNotIn('desktop/windows_job.py', required)
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder)
            for relative in manifest['files']:
                destination = target / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(root / relative, destination)
            path = target / 'manifest-v14.json'
            path.write_text(json.dumps(manifest), encoding='utf-8')
            self.assertEqual(manifest, validate_package(target))
            for missing in sorted(required):
                with self.subTest(missing=missing):
                    altered = dict(manifest, files={key: value for key, value in manifest['files'].items() if key != missing})
                    path.write_text(json.dumps(altered), encoding='utf-8')
                    # An unlisted existing file is unauthenticated too: reject
                    # omission before an attacker or broken updater replaces it.
                    with self.assertRaisesRegex(ValueError, 'Incomplete or incompatible v14 manifest'):
                        validate_package(target)


if __name__ == '__main__':
    unittest.main()
