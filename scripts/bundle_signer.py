"""Check the exact signed Android bundle before release provenance is written."""
from pathlib import Path
import subprocess

from release_evidence import certificate_sha, file_digest


def verify_bundle_signer(bundle, approved):
    expected = certificate_sha(approved)
    verifier = Path(__file__).with_name('VerifyBundleSigner.java')
    before = file_digest(bundle)
    result = subprocess.run(['java', str(verifier), str(bundle), expected], capture_output=True, text=True, timeout=300)
    count = result.stdout.strip()
    if result.returncode or not count.isdecimal() or int(count) <= 0:
        raise ValueError('Every AAB payload must be signed by the approved Android release certificate')
    if file_digest(bundle) != before:
        raise ValueError('Bundle changed while verifying release signature')
    return {'sha256': before, 'verifiedPayloads': int(count), 'certificateSha256': expected}
