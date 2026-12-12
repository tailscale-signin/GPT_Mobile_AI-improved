"""Real filesystem restart, identity and single-claim tests for the publication journal."""
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from release_journal import advance


class ReleaseJournalTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.sha = 'a' * 40
        self.tag = 'v1.2.3'
        self.manifest = self.root / 'release-artifacts/provenance.json'
        self.manifest.parent.mkdir()
        self.assets = [{'name': name, 'bytes': 12, 'sha256': 'b' * 64} for name in ('app.apk', 'app.aab')]
        self.manifest.write_text(json.dumps(dict(commit=self.sha, tag=self.tag, assets=self.assets,
                                                 signingCertificateSha256='d' * 64)))
        self.attempt = None
        self.attempt = self.update('PREPARED')
        self.ids = {'app.apk': 1, 'app.aab': 2, 'provenance.json': 3, 'SHA256SUMS.txt': 4}

    def update(self, stage):
        return advance(self.root, stage, 'owner/repo', self.sha, self.tag, self.attempt)

    def receipt(self, final=False, **changes):
        record = dict(publicationAttempt=self.attempt, sourceSha=self.sha, tag=self.tag, draft=not final,
                      releaseId=27, status='PUBLISHED_VERIFIED' if final else 'UPLOAD_VERIFIED',
                      assetSourceVerified=True, assets=self.assets, assetIds=self.ids, signingCertificateSha256='d' * 64)
        record.update(changes)
        name = 'release-publication.json' if final else 'release-upload.json'
        (self.root / 'build/reports' / name).write_text(json.dumps(record))

    def test_two_workers_cannot_both_claim_creation_or_publication_in_the_same_journal(self):
        def claim(stage):
            try:
                self.update(stage)
                return True
            except (FileExistsError, ValueError):
                return False
        for stage in ['CREATE_INTENT', 'PUBLISH_INTENT']:
            if stage == 'PUBLISH_INTENT':
                self.receipt()
                self.update('UPLOAD_VERIFIED')
            with ThreadPoolExecutor(max_workers=4) as pool:
                self.assertEqual(1, sum(pool.map(claim, [stage] * 4)))

    def test_old_attempt_unattested_asset_and_already_public_release_do_not_permit_publish(self):
        self.update('CREATE_INTENT')
        for changes in [dict(publicationAttempt='previous'), dict(assetSourceVerified=False), dict(draft=False),
                        dict(sourceSha='e' * 40), dict(assetIds={'app.apk': 1}), dict(releaseId=True)]:
            self.receipt(**changes)
            with self.assertRaises(ValueError):
                self.update('UPLOAD_VERIFIED')

    def test_tampered_predecessor_or_replaced_upload_receipt_prevents_dispatch(self):
        self.update('CREATE_INTENT')
        self.receipt()
        self.update('UPLOAD_VERIFIED')
        self.receipt(releaseId=66)
        with self.assertRaises(ValueError):
            self.update('PUBLISH_INTENT')
        self.receipt()
        old = self.root / 'build/reports/release-transition-1-PREPARED.json'
        old.write_text(old.read_text() + ' ')
        with self.assertRaises(ValueError):
            self.update('PUBLISH_INTENT')

    def test_final_readback_must_retain_every_asset_and_same_release_id(self):
        self.update('CREATE_INTENT')
        self.receipt()
        self.update('UPLOAD_VERIFIED')
        self.assertEqual('27', self.update('PUBLISH_INTENT'))
        for changes in [dict(releaseId=28), dict(assetIds={**self.ids, 'app.apk': 12}), dict(draft=True)]:
            self.receipt(True, **changes)
            with self.assertRaises(ValueError):
                self.update('PUBLISHED_VERIFIED')
        self.receipt(True)
        self.update('PUBLISHED_VERIFIED')
        self.assertEqual(5, len(list((self.root / 'build/reports').glob('release-transition-*.json'))))
        with self.assertRaises(ValueError):
            self.update('PUBLISH_INTENT')
