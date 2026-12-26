"""Exercise publication checks with temporary files and a simulated clean phone."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import companion_release as release
import device_smoke as smoke


class CompanionReleaseTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.hashes = {name: hashlib.sha256((slug + "-plugin.apk").encode()).hexdigest()
                       for name, slug in release.SLUGS.items()}
        (self.directory / "digests.json").write_text(json.dumps(self.hashes))
        self.signer = "a" * 64

    def test_checks_identity_and_rejects_foreign_keys_or_split_apks(self):
        for name in release.SLUGS:
            slug, package, version, code = release.spec(name)
            expected = f"package: name='{package}' versionCode='{code}' versionName='{version}'"
            signer = "Signer #1 certificate SHA-256 digest: " + self.signer
            for cert, badging in [(signer, expected), (signer, expected + " split='base'"),
                                  (signer, expected.replace(package, "wrong")),
                                  (signer, expected.replace(version, "0.0.0")), (signer[:-1] + "b", expected)]:
                with self.subTest(slug=slug, cert=cert, badging=badging), patch.object(
                        release.subprocess, "check_output", side_effect=[cert, badging]):
                    if (cert, badging) == (signer, expected):
                        release.verify_package("test.apk", name, self.signer, self.directory)
                    else:
                        self.assertRaises(ValueError, release.verify_package,
                                          "test.apk", name, self.signer, self.directory)

    def test_verified_release_cannot_change_between_lab_and_publication(self):
        def info(*args):
            tag = args[-1].split("/")[-1]
            file = tag.split("-v")[0] + ".apk"
            return json.dumps(dict(draft=False, prerelease=False, tag_name=tag, assets=[
                dict(name=file, size=len(file), state="uploaded",
                     digest="sha256:" + hashlib.sha256(file.encode()).hexdigest())]))

        def download(args, check):
            self.assertTrue(check)
            file = args[args.index("--pattern") + 1]
            (args[-1] / file).write_bytes(file.encode())

        with patch.object(release, "output", side_effect=info), patch.object(release, "verify_package"), \
                patch.object(release.subprocess, "run", side_effect=download):
            self.assertEqual(self.hashes, release.resolve(self.directory, self.signer, None))
            self.hashes["local"] = "b" * 64
            self.assertRaisesRegex(ValueError, "changed after", release.resolve,
                                   self.directory, self.signer, None, self.hashes)

    def test_existing_installations_are_not_touched(self):
        with patch.object(smoke, "installed", return_value=["base"]), patch.object(smoke, "adb") as call:
            self.assertRaisesRegex(ValueError, "already installed", smoke.check_companions, self.directory, "host")
            call.assert_not_called()

    def exercise(self, fail):
        packages = {"host"}
        files = {release.spec(n)[0] + ".apk": release.spec(n)[1] for n in release.SLUGS}

        def adb(verb, target):
            if verb == "install":
                self.assertEqual({"host"}, packages)
                packages.add(files[Path(target).name])
            else:
                self.assertEqual("uninstall", verb)
                self.assertNotEqual("host", target)
                packages.remove(target)
            return "Success"

        with patch.object(smoke, "installed", side_effect=lambda p: ["base"] if p in packages else []), \
                patch.object(smoke, "adb", side_effect=adb), \
                patch.object(smoke, "require_stable_launch", side_effect=RuntimeError() if fail else None) as launch:
            if fail:
                self.assertRaises(RuntimeError, smoke.check_companions, self.directory, "host")
            else:
                self.assertEqual(self.hashes, smoke.check_companions(self.directory, "host"))
                self.assertEqual(12, launch.call_count)
            self.assertEqual({"host"}, packages)

    def test_every_companion_is_exercised_in_isolation(self):
        self.exercise(False)

    def test_failed_launch_cleans_only_the_test_companion(self):
        self.exercise(True)
