"""Exercise signed fixture archives using temporary keys and real JDK verifiers."""
import hashlib
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from bundle_signer import verify_bundle_signer


@unittest.skipUnless(shutil.which('java') and shutil.which('keytool'), 'Requires a JDK')
class BundleSigningTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        workspace = tempfile.TemporaryDirectory()
        cls.addClassCleanup(workspace.cleanup)
        root = Path(workspace.name)
        env = dict(os.environ, BUNDLE_TEST_PASSWORD=secrets.token_hex(20))

        def run(*args):
            return subprocess.run(args, capture_output=True, check=True, timeout=60, env=env).stdout

        cls.signed = root / 'release.aab'
        with ZipFile(cls.signed, 'w') as archive:
            archive.writestr('base/manifest/AndroidManifest.xml', b'controlled manifest')
            archive.writestr('base/dex/classes.dex', b'controlled payload')
            archive.writestr('META-INF/services/example', b'also signed')
        cls.appended = root / 'appended.aab'
        cls.double = root / 'two.aab'
        cls.different = root / 'different.aab'
        shutil.copyfile(cls.signed, cls.different)
        for alias in ('approved', 'other'):
            key = root / (alias + '.p12')
            options = ['-keystore', key, '-storepass:env', 'BUNDLE_TEST_PASSWORD']
            run('keytool', '-genkeypair', *options, '-alias', alias, '-keyalg', 'RSA', '-keysize', '2048',
                '-dname', 'CN=Temporary fixture ' + alias, '-validity', '1')
            signer = ['jarsigner'] if shutil.which('jarsigner') else ['java', '-m', 'jdk.jartool/sun.security.tools.jarsigner.Main']
            if alias == 'approved':
                cls.pin = hashlib.sha256(run('keytool', '-exportcert', *options, '-alias', alias)).hexdigest()
                run(*signer, *options, cls.signed, alias)
                shutil.copyfile(cls.signed, cls.appended)
                shutil.copyfile(cls.signed, cls.double)
            else:
                run(*signer, *options, cls.different, alias)
                run(*signer, *options, cls.double, alias)
        with ZipFile(cls.appended, 'a') as archive:
            archive.writestr('base/assets/later.txt', b'unsigned')

    def test_every_payload_including_metadata_matches_the_approved_leaf(self):
        result = verify_bundle_signer(self.signed, self.pin)
        self.assertEqual(3, result['verifiedPayloads'])
        self.assertEqual(self.pin, result['certificateSha256'])
        self.assertEqual(hashlib.sha256(self.signed.read_bytes()).hexdigest(), result['sha256'])

    def test_additional_signer_is_rejected(self):
        with self.assertRaises(ValueError):
            verify_bundle_signer(self.double, self.pin)

    def test_different_signer_is_rejected(self):
        with self.assertRaises(ValueError):
            verify_bundle_signer(self.different, self.pin)

    def test_unsigned_payload_appended_to_a_signed_bundle_is_rejected(self):
        with self.assertRaises(ValueError):
            verify_bundle_signer(self.appended, self.pin)
