import importlib.util
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location('modular_build', Path(__file__).resolve().parents[1] / 'modular' / 'build.py')
modular = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(modular)


class ModularPlatformTest(unittest.TestCase):
    def test_either_installed_api_37_directory_is_used_and_a_missing_one_is_reported(self):
        for name in ('android-37', 'android-37.0'):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as directory:
                sdk = Path(directory)
                with self.assertRaisesRegex(ValueError, 'not installed'):
                    modular.platform_jar(sdk)
                jar = sdk / 'platforms' / name / 'android.jar'
                jar.parent.mkdir(parents=True)
                jar.touch()
                self.assertEqual(jar, modular.platform_jar(sdk))


if __name__ == '__main__':
    unittest.main()
