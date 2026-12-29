"""Exercise coordinated companion publication offline without real signing credentials."""
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import publish_companions as gate


SHA = "a" * 40


class CompanionPublicationTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        for field in ("QUALIFIED", "SIGNED"):
            folder = self.root / field
            folder.mkdir()
            mock = patch.object(gate, field, folder)
            mock.start()
            self.addCleanup(mock.stop)
        self.request = {short: gate.spec(name)[2] for name, short in gate.SLUGS.items()}
        self.scope = dict(companionPublication=self.request, requiredWorkflows=list(gate.RUNS))

    def test_only_an_explicit_complete_version_increase_can_publish(self):
        def previous(_):
            return 'versionCode = 1\nversionName = "1.0.0"'

        self.assertFalse(gate.requested({}, {}, previous))
        self.assertTrue(gate.requested(self.scope, {}, previous))
        self.assertRaises(ValueError, gate.requested, self.scope, self.scope, previous)
        for request in (None, {}, dict(self.request, other="1.0.1"), dict(self.request, voice="7.7.7")):
            self.assertRaises(ValueError, gate.requested, dict(self.scope, companionPublication=request), {}, previous)
        self.assertRaises(ValueError, gate.requested, dict(self.scope, requiredWorkflows=[]), {}, previous)
        for source in ('versionCode = 999999\nversionName = "1.0.0"', 'versionCode = 1\nversionName = "99.0.0"'):
            self.assertRaises(ValueError, gate.requested, self.scope, {}, lambda _: source)

    def test_unchanged_versions_are_a_noop_and_only_bumped_packages_are_published(self):
        def source(path):
            return Path(__file__).resolve().parents[2].joinpath(path).read_text()

        self.assertFalse(gate.requested(self.scope, self.scope, source))
        before = dict(companionPublication=dict(self.request, image="1.0.0"))
        image_upgrade = lambda path: 'versionCode = 1\nversionName = "1.0.0"' if path.startswith("image-") else source(path)
        self.assertEqual(("image",), gate.publication_plan(self.scope, before, image_upgrade))
        with self.assertRaises(ValueError):
            gate.publication_plan(self.scope, self.scope, lambda path: source(path).replace("versionCode = 2", "versionCode = 1"))
        with self.assertRaises(ValueError):
            gate.publication_plan(self.scope, before, source)
        with patch.object(gate, "checked_run", side_effect=RuntimeError) as checked:
            gate.QUALIFIED.rmdir()
            self.assertRaises(RuntimeError, gate.fetch, {}, SHA, ("image",))
            checked.assert_called_once_with({}, "Image companion qualification", SHA)

    def test_only_the_verified_workflow_at_the_same_main_push_attempt_can_supply_an_apk(self):
        for name, (workflow, _) in gate.RUNS.items():
            row = dict(name=name, headSha=SHA, runId=301, attempt=2, status="completed", conclusion="success")
            checks = dict(status="PASSED", sourceSha=SHA, workflows=[row], requiredWorkflows=[name])
            run = dict(id=301, head_sha=SHA, run_attempt=2, name=name, event="push", head_branch="main",
                       status="completed", conclusion="success", path=f".github/workflows/{workflow}.yml")
            with patch.object(gate, "api", return_value=run) as lookup:
                self.assertEqual(301, gate.checked_run(checks, name, SHA))
                self.assertRaises(ValueError, gate.checked_run, dict(checks, status="PENDING"), name, SHA)
                self.assertRaises(ValueError, gate.checked_run, dict(checks, workflows=[]), name, SHA)
                for key, value in dict(head_branch="other", event="pull_request", path="other",
                                       head_sha="b" * 40, run_attempt=3, conclusion="skipped").items():
                    lookup.return_value = {**run, key: value}
                    self.assertRaises(ValueError, gate.checked_run, checks, name, SHA)

    def test_archive_integrity_and_single_apk(self):
        src, dest = self.root / "source.zip", self.root / "selected.apk"
        with ZipFile(src, "w") as archive:
            archive.writestr("example.apk", b"payload")
        proof = dict(expired=False, size_in_bytes=src.stat().st_size, digest="sha256:" + gate.sha256(src))
        for key, value in dict(expired=True, digest="sha256:other", size_in_bytes=54).items():
            self.assertRaises(ValueError, gate.extract, src, {**proof, key: value}, dest)
        gate.extract(src, proof, dest)
        self.assertEqual(b"payload", dest.read_bytes())
        with ZipFile(src, "a") as archive:
            archive.writestr("second.apk", b"different")
        proof.update(size_in_bytes=src.stat().st_size, digest="sha256:" + gate.sha256(src))
        self.assertRaises(ValueError, gate.extract, src, proof, dest)

    def test_mixed_revision_or_modified_asset_is_rejected(self):
        file = self.root / "example.apk"
        file.write_bytes(b"original")
        row = dict(name=file.name, digest="sha256:" + gate.sha256(file), size=file.stat().st_size, state="uploaded")
        release = dict(assets=[row], tag_name="test", target_commitish=SHA, prerelease=False)
        gate.checked_assets(release, "test", SHA, [file])
        for key, value in dict(target_commitish="main", prerelease=True, tag_name="other",
                               assets=[row, row]).items():
            self.assertRaises(ValueError, gate.checked_assets, {**release, key: value}, "test", SHA, [file])
        file.write_bytes(b"modified")
        self.assertRaises(ValueError, gate.checked_assets, release, "test", SHA, [file])

    def test_serial_publication_reconciles_lost_responses_and_never_replaces_a_release(self):
        for short in gate.SLUGS.values():
            for folder in (gate.QUALIFIED, gate.SIGNED):
                with ZipFile(folder / f"{short}-plugin.apk", "w") as apk:
                    apk.writestr("classes.dex", short)
        live, ids, writes = {}, {}, []

        def lookup(route):
            if route.startswith("git/ref/tags/"):
                return {"object": {"sha": SHA}}
            return live[route]

        def mutate(command, check):
            self.assertFalse(check)
            writes.append(command[2])
            if command[2] == "create":
                tag, apk, sums = command[3:6]
                self.assertNotIn(tag, ids)
                ids[tag] = str(len(ids) + 1)
                assets = [dict(name=p.name, size=p.stat().st_size, digest="sha256:" + gate.sha256(p), state="uploaded")
                          for p in (apk, sums)]
                live["releases/" + ids[tag]] = dict(tag_name=tag, id=int(ids[tag]), html_url=tag, draft=True,
                                                   assets=assets, target_commitish=SHA, prerelease=False)
            else:
                self.assertEqual(len(live), 6)
                self.assertIn("make_latest=false", command)
                live[command[4].removeprefix(gate.API)]["draft"] = False

        with (patch.object(gate, "verify_package") as verify, patch.object(gate, "validate"),
              patch.object(gate, "api", side_effect=lookup), patch.object(gate, "release_id", side_effect=ids.get),
              patch.object(gate, "output", return_value=""), patch.object(gate.subprocess, "run", side_effect=mutate),
              patch("sys.stdout", new=io.StringIO())):
            first = gate.publish(SHA, "pin", "tools")
            self.assertEqual(6, verify.call_count)
            self.assertEqual(6, len(first))
            self.assertEqual(first, gate.publish(SHA, "pin", "tools"))
            self.assertEqual(["create"] * 6 + ["--method"] * 6, writes)
            live["releases/1"]["target_commitish"] = "another"
            self.assertRaises(ValueError, gate.publish, SHA, "pin", "tools")
            self.assertEqual(12, len(writes))

    def test_automation_stays_on_the_signed_main_path_and_outside_build_steps(self):
        workflows = Path(__file__).resolve().parents[2] / ".github/workflows"
        source = (workflows / "release-build.yml").read_text()
        caller = source.split("\n  publish_companions:\n")[1]
        self.assertIn("needs: [release_intent, build]", caller)
        self.assertIn("needs.release_intent.outputs.publish_companions == 'true'", caller)
        self.assertIn("steps.intent.outputs.publish_gateway == 'true'", source)
        self.assertIn("needs.build.outputs.signing_certificate", caller)
        workflow = (workflows / "publish-companions.yml").read_text()
        self.assertIn("github.event_name == 'push' && github.ref == 'refs/heads/main'", workflow)
        self.assertNotIn("gradlew", workflow)
        self.assertIn("release-evidence-${{ github.sha }}", workflow)
        fetch, sign = workflow.split("      - name: Sign with the verified Android release identity")
        sign, publish = sign.split("      - name: Verify the six signed payloads")
        self.assertIn("publish_companions.py fetch", fetch)
        self.assertIn("publish_companions.py publish", publish)
        self.assertNotIn("GH_TOKEN", sign)
        self.assertIn('trap \'rm -f "$key"\' EXIT', sign)
        for key in ("KEYSTORE_BASE64", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD"):
            self.assertEqual(1, workflow.count("secrets." + key))
            self.assertIn("secrets." + key, sign)
