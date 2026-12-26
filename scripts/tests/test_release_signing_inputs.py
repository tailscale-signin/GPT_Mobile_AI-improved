"""Release transfer and key lifetime tests with no access to a production key."""
import base64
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

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from bundle_signer import verify_bundle_signer
from release_signing_inputs import APKS, BUNDLE, identity, stage

SOURCE = 'a' * 40
RUN = '60293'


class SigningTransferTests(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.root = Path(workspace.name)
        self.stage = self.root / 'release-inputs'
        outputs = self.root / 'outputs'
        for apk in APKS:
            src = outputs / 'apk' / 'release' / apk
            src.parent.mkdir(parents=True, exist_ok=True)
            src.write_bytes(apk.encode())
        bundle = outputs / 'bundle' / 'release' / BUNDLE
        bundle.parent.mkdir(parents=True)
        with ZipFile(bundle, 'w') as archive:
            archive.writestr('base/manifest/AndroidManifest.xml', b'fixture')
        self.digest = stage(outputs, self.stage, SOURCE, RUN)

    def test_transfer_requires_original_workflow_revision_and_package_bytes(self):
        self.assertEqual(self.digest, identity(self.stage, SOURCE, RUN))
        self.assertNotEqual(self.digest, identity(self.stage, SOURCE, '2'))
        self.assertNotEqual(self.digest, identity(self.stage, 'b' * 40, RUN))
        (self.stage / APKS[0]).write_bytes(b'replaced')
        self.assertNotEqual(self.digest, identity(self.stage, SOURCE, RUN))
        (self.stage / APKS[0]).unlink()
        with self.assertRaises(ValueError):
            identity(self.stage, SOURCE, RUN)

    def test_extra_signing_material_is_refused(self):
        (self.stage / 'unexpected').write_bytes(b'fixture')
        with self.assertRaises(ValueError):
            identity(self.stage, SOURCE, RUN)

    def test_signing_runner_is_separate_from_compilation_and_secrets_are_step_local(self):
        workflow = (ROOT / '.github/workflows/release-build.yml').read_text()
        android, companions = workflow.split('\n  publish_companions:\n')
        self.assertIn('uses: ./.github/workflows/publish-companions.yml', companions)
        self.assertNotIn('inherit', companions)
        self.assertNotIn('run:', companions)
        self.assertEqual(4, companions.count('secrets.'))
        unsigned, signer = android.split('\n  unsigned_candidate:\n')[1].split('\n  build:\n')
        self.assertIn('contents: read', unsigned)
        self.assertNotIn('secrets.', unsigned)
        self.assertIn('needs: [release_intent, validate, unsigned_candidate]', signer)
        self.assertNotIn('gradle/actions', signer)
        self.assertNotIn('android_pipeline.py', signer)
        self.assertIn('persist-credentials: false', signer)
        self.assertIn('artifact-ids: ${{ needs.unsigned_candidate.outputs.artifact_id }}', signer)
        before, after = signer.split('      - name: Sign and verify APKs and bundle')
        signing, rest = after.split('      - name: Validate signed Android packages')
        self.assertIn('scripts/release_signing_inputs.py verify', before)
        self.assertIn('scripts/verify_release_identity.py', rest)
        for name in ('KEYSTORE_BASE64', 'KEYSTORE_PASSWORD', 'KEY_PASSWORD', 'KEY_ALIAS'):
            self.assertIn('secrets.' + name, signing)
            self.assertEqual(1, android.count('secrets.' + name))
            self.assertIn(name + ': ${{ secrets.' + name + ' }}', companions)
        self.assertNotIn('GH_TOKEN', signing)
        self.assertNotIn('GITHUB_ENV', (ROOT / 'scripts/setup_release_keystore.sh').read_text())

    @unittest.skipUnless(os.name == 'posix' and shutil.which('keytool') and shutil.which('java') and shutil.which('sha256sum'), 'Requires POSIX signing tools')
    def test_private_key_is_removed_on_failure_and_success_with_no_environment_export(self):
        # APK invocation is a fixture. The JDK generates the key, signs the
        # fixture bundle and verifies its signed entries without a network call.
        tools = self.root / 'tools'
        tools.mkdir()
        temp = self.root / 'runner-temp'
        temp.mkdir()
        sdk = self.root / 'sdk'
        apk_tool = sdk / 'build-tools' / '37.0.0' / 'apksigner'
        apk_tool.parent.mkdir(parents=True)
        apk_tool.write_text("""#!/bin/bash
set -eu
[[ -z "${KEYSTORE_BASE64:-}" && "$1" == sign && "$2" == --ks && -f "$3" ]]
[[ "$3" == "$RUNNER_TEMP"/android-sign.*/release.keystore ]]
while [[ "$1" != --out ]]; do shift; done
cp "$3" "$2"
""")
        apk_tool.chmod(0o700)
        if not shutil.which('jarsigner'):
            wrapper = tools / 'jarsigner'
            wrapper.write_text('#!/bin/bash\nexec java -m jdk.jartool/sun.security.tools.jarsigner.Main "$@"\n')
            wrapper.chmod(0o700)
        key = self.root / 'fixture.p12'
        password = secrets.token_hex(20)
        env = dict(os.environ, KEYSTORE_PASSWORD=password, KEY_PASSWORD=password, KEY_ALIAS='fixture',
                   ANDROID_HOME=str(sdk), RUNNER_TEMP=str(temp), GITHUB_ENV=str(self.root / 'actions.env'),
                   PATH=str(tools) + os.pathsep + os.environ['PATH'])
        options = ['-keystore', key, '-storepass:env', 'KEYSTORE_PASSWORD', '-alias', 'fixture']
        subprocess.run(['keytool', '-genkeypair', *options, '-keyalg', 'RSA', '-keysize', '2048', '-validity', '1',
                        '-dname', 'CN=Fixture'], env=env, capture_output=True, check=True, timeout=60)
        der = subprocess.check_output(['keytool', '-exportcert', *options], env=env, timeout=60)
        env['KEYSTORE_BASE64'] = base64.b64encode(key.read_bytes()).decode()
        key.unlink()
        for pin in ['0' * 64, hashlib.sha256(der).hexdigest()]:
            result = subprocess.run(['bash', ROOT / 'scripts/setup_release_keystore.sh'], cwd=self.root,
                env=dict(env, EXPECTED_CERT_SHA256=pin), capture_output=True, timeout=90)
            self.assertNotIn(password.encode(), result.stdout + result.stderr)
            self.assertFalse((self.root / 'actions.env').exists())
            self.assertEqual([], list(temp.iterdir()))
            if pin == '0' * 64:
                self.assertNotEqual(0, result.returncode)
                self.assertFalse((self.root / 'release-artifacts').exists())
            else:
                self.assertEqual(0, result.returncode)
                self.assertEqual(3, len(list((self.root / 'release-artifacts').glob('*.apk'))))
                self.assertEqual(1, verify_bundle_signer(self.root / 'release-artifacts' / BUNDLE, pin)['verifiedPayloads'])
