"""Synthetic contract tests. These fixtures cannot approve a physical release."""
import hashlib
import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

import build
import qualification as gate

ROOT = Path(__file__).resolve().parents[2]


class QualificationTests(unittest.TestCase):
    def setUp(self):
        self.commit = "c" * 40
        digest = "a" * 64
        self.device = dict(physicalDevice=True, commit=self.commit, deviceFingerprintSha256=digest, payloadIdentity={"base": digest})
        hashes = {slug: hashlib.sha256(slug.encode()).hexdigest() for slug in gate.PLUGINS}
        self.device["companionSha256"] = hashes
        self.campaign = dict(
            schema="nexus.modular.qualification.v1", deviceFingerprintSha256=digest, baseSha256=digest,
            remoteRuntimeLoads=0, gatewayRuntimeLoads=0,
            migration={name: dict(records=2, before=digest, after=digest) for name in gate.MIGRATION},
            companions={name: dict(apkSha256=hashes[name], install=True, execute=True, reconnect=True,
                                    uninstall=True, fallback=True) for name in gate.PLUGINS},
            trials=[])
        for task in json.loads(gate.SUITE.read_text())["tasks"]:
            for n in range(1, 6):
                case = f"{task}-{n}"
                self.campaign["trials"].append(dict(
                    schema="gptmobile.recovery-trial.v1", case_id=case, source_sha=self.commit,
                    corpus_sha256=hashlib.sha256(gate.SUITE.read_bytes()).hexdigest(), campaign_id="test",
                    run_sha256=hashlib.sha256(case.encode()).hexdigest(), observation_kind="PHYSICAL_DEVICE_CAPTURE",
                    model_hash=digest, route_hash=digest, accepted_policy_hash=digest,
                    completion="SUCCESS", attempt_count=2, recovery_count=1, private_data_leaked=False,
                    unsafe_duplicate_mutation=False, deadline_reset=False, stale_owner_release=False,
                    answer_persisted=True, side_effects_settled=True, warm=True, operations=40, discovery=1,
                    evidence_complete=True, required=7, verified=7, page_recovered=True, head_reconciled=True,
                    total_tokens=90000, decision_resumes=1, eligible_reads=74, verified_reads=71))

    def verify(self):
        return gate.verify(self.campaign, self.device, self.commit)

    def test_fixed_denominator_and_boundary(self):
        rows = self.campaign["trials"]
        rows[0]["completion"] = "WAITING"
        self.assertEqual(19, self.verify()["verified"])
        rows[1]["completion"] = "PARTIAL"
        self.assertRaises(ValueError, self.verify)
        rows.pop()
        self.assertRaises(ValueError, self.verify)

    def test_measures_progress_and_cache_separately_without_inventing_missing_usage(self):
        rows = self.campaign["trials"][5:10]
        for row in rows:
            row.update(model_calls=3, input_tokens=5000, output_tokens=900, total_tokens=5900,
                       cached_input_tokens=1000, newly_verified=4, janky_frames=2, rendered_frames=200)
        rows[-1].update(completion="PARTIAL", newly_verified=0, input_tokens=10000, total_tokens=10900)
        rows[0].update(first_answer_ms=100, final_draw_ms=500)
        measurements = self.verify()["workloads"]
        self.assertEqual(16 / 30, measurements["ci"]["newly_verified_per_1000_input_tokens"])
        self.assertEqual(1 / 6, measurements["ci"]["cached_share"])
        self.assertEqual(15, measurements["ci"]["model_calls"])
        self.assertEqual(0.01, measurements["ci"]["jank_share"])
        self.assertEqual({"observed": 1, "median": 500}, measurements["ci"]["final_draw_ms"])
        self.assertIsNone(measurements["review"]["newly_verified_per_1000_input_tokens"])
        rows[0].pop("cached_input_tokens")
        self.assertIsNone(self.verify()["workloads"]["ci"]["cached_share"])
        rows[1]["model_calls"] = 0
        self.assertRaises(ValueError, self.verify)

    def test_no_replay_or_unverified_success(self):
        for index, changes in (
                (0, dict(run_sha256=self.campaign["trials"][1]["run_sha256"])),
                (0, dict(verified=6)), (0, dict(private_data_leaked=True)), (0, dict(head_reconciled=False)),
                (0, dict(discovery=2)), (5, dict(total_tokens=100000)), (5, dict(page_recovered=False)),
                (10, dict(decision_resumes=2)), (15, dict(verified_reads=70)), (15, dict(discovery=4)),
                (0, dict(observation_kind="HOST_FAULT_INJECTION")), (0, dict(source_sha="e" * 40))):
            with self.subTest(changes=changes):
                row = self.campaign["trials"][index]
                before = dict(row)
                row.update(changes)
                self.assertRaises(ValueError, self.verify)
                self.campaign["trials"][index] = before

    def test_no_data_loss_or_placeholder_engines(self):
        self.assertEqual(20, self.verify()["verified"])
        for name in gate.PLUGINS:
            self.campaign["companions"][name]["execute"] = False
            self.assertRaises(ValueError, self.verify)
            self.campaign["companions"][name]["execute"] = True
        self.campaign["migration"]["model_files"]["after"] = "b" * 64
        self.assertRaises(ValueError, self.verify)

    def test_campaign_is_bound_to_the_six_installed_assets(self):
        self.assertEqual(self.verify()["companions"], self.device["companionSha256"])
        self.device["companionSha256"]["voice"] = "0" * 64
        self.assertRaisesRegex(ValueError, "changed since", self.verify)
        del self.device["companionSha256"]["voice"]
        self.assertRaisesRegex(ValueError, "Missing independent", self.verify)

    def test_no_unrouted_optional_libraries(self):
        for owner, patterns in json.loads((ROOT / "gradle/play-native-ownership.json").read_text()).items():
            for pattern in patterns:
                self.assertEqual(owner, build.owner("lib/arm64-v8a/" + pattern.replace("*", ".so")), pattern)

    def test_package_contracts_match_host(self):
        android = "{http://schemas.android.com/apk/res/android}"
        host = ET.parse(ROOT / "app/src/main/AndroidManifest.xml")
        visible = {p.get(android + "name") for p in host.findall("./queries/package")}
        requested = {p.get(android + "name") for p in host.findall("./uses-permission")}
        for slug in ("image", "maps", "document", "local", "voice", "memory"):
            folder = ROOT / (slug + "-plugin")
            package = (folder / "build.gradle.kts").read_text().split('applicationId = "')[1].split('"')[0]
            self.assertIn(package, visible)
            manifest = ET.parse(folder / "src/main/AndroidManifest.xml")
            entry = manifest.find("./application/" + ("activity" if slug == "maps" else "service"))
            self.assertIn(entry.get(android + "permission"), requested)
            self.assertEqual("true", entry.get(android + "exported"))
            permission = manifest.find("./permission")
            self.assertEqual(permission.get(android + "name"), entry.get(android + "permission"))
            self.assertEqual("signature", permission.get(android + "protectionLevel"))
            self.assertEqual("1", entry.find("meta-data").get(android + "value"))

    def test_delivery_policy(self):
        workflows = ROOT / ".github/workflows"
        release = (workflows / "modular-release.yml").read_text()
        self.assertIn("--latest=true", release)
        self.assertLess(release.index("companion_release.py --recheck"), release.index("gh release create"))
        self.assertLess(release.index("modular-qualified-outcomes"), release.index("gh release create"))
        android = (workflows / "release-build.yml").read_text()
        self.assertIn("false) MAKE_LATEST=true", android)
        self.assertIn("true)  MAKE_LATEST=false; FLAGS+=(--prerelease)", android)
        self.assertIn('make_latest=$MAKE_LATEST', android)
        self.assertIn('releases/latest', android)
        self.assertIn('[[ "$LATEST_ID" != "$RELEASE_ID" ]]', android)
        self.assertIn("--latest=false", (workflows / "runtime-companions.yml").read_text())
        self.assertIn("scripts/modular/qualification.py", (workflows / "modular-device-qualification.yml").read_text())
