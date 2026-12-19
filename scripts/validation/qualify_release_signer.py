"""Exercise the release identity gate with two temporary keys and real APK/AAB tooling."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import secrets
import subprocess
import sys
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from release_evidence import file_digest
from release_identity import release_application_id, release_build_tools_version


def run(args, **kwargs):
    return subprocess.run(args, cwd=ROOT, capture_output=True, timeout=120, check=True, **kwargs).stdout


def qualify(sdk, bundletool):
    build = (ROOT / 'app/build.gradle.kts').read_text()
    tools = sdk / 'build-tools' / release_build_tools_version(build)
    target = re.search(r'\btargetSdk\s*=\s*(\d+)', build)[1]
    minimum = re.search(r'\bminSdk\s*=\s*(\d+)', build)[1]
    version = re.search(r'versionName = "([^"]+)"', build)[1]
    code = re.search(r'versionCode = (\d+)', build)[1]
    sha = run(['git', 'rev-parse', 'HEAD'], text=True).strip()
    inputs = ['scripts/validation/qualify_release_signer.py', 'scripts/verify_release_identity.py',
              'scripts/bundle_signer.py', 'scripts/VerifyBundleSigner.java',
              'scripts/release_identity.py', 'scripts/release_evidence.py', 'app/build.gradle.kts']
    if run(['git', 'status', '--porcelain', '--', *inputs]):
        raise ValueError('Commit the tested release verifier and qualification inputs first')
    if file_digest(bundletool) != 'a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29':
        raise ValueError('Expected the bundletool 1.18.3 binary pinned by the release workflow')
    jars = [p for p in (sdk / 'platforms').glob('android-' + target + '*/android.jar')
            if p.parent.name in {'android-' + target, 'android-' + target + '.0'}]
    if not jars:
        raise ValueError('Install the Android platform used by the release')
    with tempfile.TemporaryDirectory() as directory:
        tmp = Path(directory)
        password = secrets.token_hex(20)
        env = dict(os.environ, QUALIFY_KEY_PASSWORD=password, ANDROID_HOME=str(sdk),
                   BUNDLETOOL_JAR=str(bundletool), RELEASE_TAG='v' + version + '-qualification',
                   GITHUB_REF_NAME='signer-qualification')
        certs = {}
        for name in ('approved', 'different'):
            key = tmp / (name + '.p12')
            run(['keytool', '-genkeypair', '-keystore', key, '-alias', name, '-keyalg', 'RSA',
                 '-storepass:env', 'QUALIFY_KEY_PASSWORD', '-keysize', '2048', '-validity', '1',
                 '-dname', 'CN=Temporary qualification ' + name], env=env)
            der = run(['keytool', '-exportcert', '-keystore', key, '-alias', name,
                       '-storepass:env', 'QUALIFY_KEY_PASSWORD'], env=env)
            certs[name] = hashlib.sha256(der).hexdigest()
        env['EXPECTED_CERT_SHA256'] = certs['approved']
        manifest = tmp / 'AndroidManifest.xml'
        manifest.write_text(f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{release_application_id(build)}">'
                            '<application android:hasCode="false"/></manifest>')
        link = [tools / 'aapt2', 'link', '--manifest', manifest, '-I', sorted(jars)[0],
                '--version-code', code, '--version-name', version, '--min-sdk-version', minimum, '--target-sdk-version', target]
        run([*link, '-o', tmp / 'unsigned.apk'])
        run([*link, '--proto-format', '-o', tmp / 'proto.zip'])
        with ZipFile(tmp / 'proto.zip') as proto, ZipFile(tmp / 'base.zip', 'w') as base:
            for member in proto.namelist():
                name = 'manifest/AndroidManifest.xml' if member == 'AndroidManifest.xml' else member
                base.writestr(name, proto.read(member))
        artifacts = tmp / 'candidate'
        artifacts.mkdir()
        bundle = artifacts / 'app.aab'
        run(['java', '-jar', bundletool, 'build-bundle', '--modules=' + str(tmp / 'base.zip'), '--output=' + str(bundle)])
        run(['jarsigner', '-keystore', tmp / 'approved.p12', '-storepass:env', 'QUALIFY_KEY_PASSWORD', bundle, 'approved'], env=env)
        receipts = {}
        for name in ('approved', 'different'):
            apk = artifacts / 'app.apk'
            run([tools / 'apksigner', 'sign', '--ks', tmp / (name + '.p12'), '--ks-key-alias', name,
                 '--ks-pass', 'env:QUALIFY_KEY_PASSWORD', '--out', apk, tmp / 'unsigned.apk'], env=env)
            gate = subprocess.run([sys.executable, 'scripts/verify_release_identity.py', artifacts, sha],
                                  cwd=ROOT, env=env, text=True, capture_output=True, timeout=120)
            provenance = artifacts / 'provenance.json'
            if name == 'approved':
                if gate.returncode or not provenance.is_file():
                    raise ValueError('Matching-signer control failed: ' + gate.stderr[-1000:])
                proof = json.loads(provenance.read_text())
                if proof['signingCertificateSha256'] != certs[name] or proof['commit'] != sha:
                    raise ValueError('Matching-signer provenance does not match the test inputs')
            elif gate.returncode == 0 or 'The packaged APK has a different signing identity' not in gate.stderr or provenance.exists():
                raise ValueError('Wrong signer failed to produce the required rejection')
            receipts[name] = {'apk_sha256': file_digest(apk), 'certificate_sha256': certs[name],
                              'exit_code': gate.returncode, 'provenance_created': provenance.exists()}
            provenance.unlink(missing_ok=True)
        return {'scenario': 'Reject artifact with wrong signing identity', 'end_to_end_status': 'PASSED',
                'source_revision': sha, 'environment': platform.system() + ' / Android build-tools ' + tools.name,
                'entry_point': 'scripts/verify_release_identity.py', 'expected_signer': certs['approved'],
                'scope': 'Release identity gate with generated app-metadata-matched APKs and signed AAB. Two disposable signing keys.',
                'observations': receipts, 'source_sha256': {p: file_digest(ROOT / p) for p in inputs}}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sdk', required=True, type=Path)
    parser.add_argument('--bundletool', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    args.output.write_text(json.dumps(qualify(args.sdk.resolve(), args.bundletool.resolve()), indent=2) + '\n')
