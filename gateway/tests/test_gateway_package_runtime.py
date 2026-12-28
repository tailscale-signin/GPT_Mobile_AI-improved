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
    """Include module imports and direct imports in unconditionally called installers."""
    modules = {}
    for path in root.rglob('*.py'):
        relative = path.relative_to(root)
        if 'tests' not in relative.parts:
            name = '.'.join(relative.with_suffix('').parts).removesuffix('.__init__')
            modules[name] = relative.as_posix()
    startup = ast.parse((root / 'gateway_v14.py').read_text(encoding='utf-8')).body
    bindings = {alias.asname or alias.name: (node.module, alias.name)
                for node in startup if isinstance(node, ast.ImportFrom) for alias in node.names}
    installers = set()
    for node in startup:
        call = node.value if isinstance(node, (ast.Expr, ast.Assign, ast.AnnAssign)) else None
        if (isinstance(call, ast.Call) and isinstance(call.func, ast.Name)
                and call.func.id.startswith('install_') and call.func.id in bindings):
            installers.add(bindings[call.func.id])
    pending, observed = deque(['gateway_v14']), set()
    while pending:
        name = pending.popleft()
        if name in observed:
            continue
        observed.add(name)
        path = modules[name]
        package = name if path.endswith('__init__.py') else name.rpartition('.')[0]
        body = ast.parse((root / path).read_text(encoding='utf-8')).body
        imports = list(body)
        for node in body:
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) and (name, node.name) in installers:
                imports.extend(node.body)
        # Only the installer body runs during composition. Its route handlers,
        # conditionals and try/except blocks retain their feature-specific checks.
        for node in imports:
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
        self.assertIn('v14/web_filters.py', required)
        self.assertIn('v14/code_graph/fragments.py', required)
        self.assertIn('desktop/phone_policies.py', required)
        self.assertIn('v14/retained_work_control.py', required)
        self.assertIn('v14/engineering_intelligence.py', required)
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
            studio_and_search = {
                'desktop/native/Core/RouterMesh.cs',
                'desktop/native/MainWindow.RouterMesh.cs',
                'photo_search/compose.yaml',
                'photo_search/settings.yml',
            }
            for missing in sorted(required | studio_and_search):
                with self.subTest(missing=missing):
                    altered = dict(manifest, files={key: value for key, value in manifest['files'].items() if key != missing})
                    path.write_text(json.dumps(altered), encoding='utf-8')
                    # An unlisted existing file is unauthenticated too: reject
                    # omission before an attacker or broken updater replaces it.
                    with self.assertRaisesRegex(ValueError, 'Incomplete or incompatible v14 manifest'):
                        validate_package(target)


if __name__ == '__main__':
    unittest.main()
