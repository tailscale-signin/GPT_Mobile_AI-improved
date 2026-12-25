"""The public registry proves exact preimages and never authorizes nearby data."""
import copy
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import recovery_public_declarations as recovery


class RecoveryPublicDeclarationsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.registry = json.loads((ROOT / recovery.REGISTRY_PATH).read_text())
        cls.objects = {}
        for identity, size in recovery.object_limits(ROOT).items():
            result = subprocess.run(["git", "cat-file", "blob", identity], cwd=ROOT,
                                    capture_output=True, check=True, timeout=10)
            if len(result.stdout) != size:
                raise AssertionError("Fixture object size changed")
            cls.objects[identity] = result.stdout
        cls.rows = recovery.verified_declarations(ROOT, cls.read_object)

    @classmethod
    def read_object(cls, identity, kind):
        if kind != "blob":
            raise AssertionError("Only the reviewed blob closure is permitted")
        return cls.objects[identity]

    def copied_root(self, directory):
        root = Path(directory)
        for path in recovery.FIXTURE_INPUTS[1:]:
            target = root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / path, target)
        return root

    def test_every_returned_declaration_has_an_exact_verified_fixture_closure(self):
        self.assertEqual(360, len(self.rows))
        self.assertEqual(378, sum(len(row["exact_lines"]) for row in self.rows))
        self.assertEqual(len(self.rows), len({(r["inventory"], r["field"], r["value"]) for r in self.rows}))
        self.assertTrue(all(row["witnesses"] and row["exact"] in row["exact_lines"] for row in self.rows))
        fixtures = recovery.history_fixture_objects(ROOT, self.read_object)
        self.assertEqual(set(recovery.object_limits(ROOT)), set(fixtures))
        self.assertTrue(all(fixtures[k] == v for k, v in self.objects.items()))

    def test_unproven_source_pair_and_failure_identity_are_not_exported(self):
        state = recovery._Verification(ROOT, self.read_object)
        allowed = {(r["inventory"], r["field"], r["value"]) for r in self.rows}
        self.assertEqual({"AP035", "static-failure-key"}, {r["id"] for r in self.registry["exclusions"]})
        for excluded in self.registry["exclusions"]:
            value = recovery._pointer(state.document(excluded["object"]), excluded["pointer"])
            # Avoid including the opaque value in assertion diagnostics.
            self.assertTrue((excluded["inventory"], excluded["field"], value) not in allowed,
                            "An unresolved identity was exported")

    def test_missing_inventory_object_aborts_the_whole_registry(self):
        target = self.registry["declarations"][0]["witnesses"][0]["object"]

        def missing(identity, kind):
            if identity == target:
                raise OSError("fixture-only error must not escape")
            return self.read_object(identity, kind)

        with self.assertRaisesRegex(ValueError, "^recovery_public_object_unavailable$"):
            recovery.verified_declarations(ROOT, missing)

    def test_changed_source_object_is_rejected_by_git_identity(self):
        target = next(p["source_object"] for p in self.registry["proofs"] if p["kind"] == "source-digest")

        def changed(identity, kind):
            original = self.read_object(identity, kind)
            return original + b"\n" if identity == target else original

        with self.assertRaisesRegex(ValueError, "^recovery_public_object_identity$"):
            recovery.verified_declarations(ROOT, changed)

    def test_unregistered_object_is_rejected_before_reading(self):
        calls = []
        state = recovery._Verification(ROOT, lambda *args: calls.append(args))
        with self.assertRaisesRegex(ValueError, "^recovery_public_unregistered_object$"):
            state.blob("f" * 40)
        self.assertEqual([], calls)

    def test_registry_extension_is_rejected_before_reading_objects(self):
        calls = []
        with tempfile.TemporaryDirectory() as directory:
            root = self.copied_root(directory)
            with (root / recovery.REGISTRY_PATH).open("ab") as stream:
                stream.write(b" ")
            with self.assertRaisesRegex(ValueError, "^recovery_public_artifact_identity$"):
                recovery.verified_declarations(root, lambda *args: calls.append(args))
        self.assertEqual([], calls)

    def test_changed_portable_bytes_are_rejected_before_reading_objects(self):
        calls = []
        with tempfile.TemporaryDirectory() as directory:
            root = self.copied_root(directory)
            path = root / recovery.BASE / "portable-preimages.json"
            data = bytearray(path.read_bytes())
            index = data.index(b'"gzip_hex": "') + len(b'"gzip_hex": "')
            data[index] = ord("0") if data[index] != ord("0") else ord("1")
            path.write_bytes(data)
            with self.assertRaisesRegex(ValueError, "^recovery_public_artifact_identity$"):
                recovery.verified_declarations(root, lambda *args: calls.append(args))
        self.assertEqual([], calls)

    def test_an_archive_digest_requires_the_exact_gradle_pin(self):
        state = recovery._Verification(ROOT, self.read_object)
        proof = next(p for p in self.registry["proofs"] if p["kind"] == "dependency-checksum")
        state.assets[proof["asset"]] = b"a different public fixture archive"
        with self.assertRaisesRegex(ValueError, "^recovery_public_dependency_pin$"):
            state.value(proof["id"])

    def test_all_twenty_four_public_numeric_preimages_are_recomputed(self):
        state = recovery._Verification(ROOT, self.read_object)
        state.verify_all_phonemes()
        self.assertEqual(24, len(state.phonemes["cases"]))

    def test_valid_numeric_shape_cannot_replace_the_original_preimage(self):
        state = recovery._Verification(ROOT, self.read_object)
        recipe = copy.deepcopy(state.phonemes["cases"][0])
        row = next(r for r in state.document(state.phonemes["receipt_object"])["cases"]
                   if r.get("id") == recipe["id"])
        token = recipe["chunks"][0]["ids"][1]
        recipe["chunks"][0]["ids"][1] = 3 if token != 3 else 5
        with self.assertRaisesRegex(ValueError, "^recovery_public_phoneme_preimage$"):
            state.phoneme_value(recipe, row)

    def test_routing_recipe_cannot_select_a_different_public_task(self):
        state = recovery._Verification(ROOT, self.read_object)
        proof = next(p for p in state.proofs.values() if p["kind"] == "routing-recipe")
        proof["task_recipe"][2] = 2
        with self.assertRaisesRegex(ValueError, "^recovery_public_routing_public_recipe$"):
            state.value(proof["id"])

    def test_exact_json_property_rejects_prefix_suffix_and_adjacent_fields(self):
        row = next(r for r in self.rows if r["syntax"] == "json")
        recovery._json_line(row["exact"], row["field"], row["value"])
        nearby = '"unrelated": "fixture-only",'
        for text in (nearby + row["exact"], row["exact"] + nearby,
                     row["exact"] + "\n" + nearby, nearby + "\n" + row["exact"]):
            with self.subTest(position=len(text)), self.assertRaises(ValueError):
                recovery._json_line(text, row["field"], row["value"])

    def test_names_assignment_rejects_extra_statements_and_comments(self):
        row = next(r for r in self.rows if r["syntax"] == "python-assignment")
        self.assertEqual(18, len(recovery._names(row["exact"])))
        self.assertIsInstance(row["value"], str)
        for suffix in ("; other = 1", " # unrelated content", "\nother = 1"):
            with self.assertRaises(ValueError):
                recovery._names(row["exact"] + suffix)


class PortablePreimageBoundTest(unittest.TestCase):
    @staticmethod
    def asset(data):
        encoded = gzip.compress(data, mtime=0)
        return {"encoding": "gzip-hex", "decoded_bytes": len(data),
                "checksum": hashlib.sha256(data).hexdigest(),
                "encoded_bytes": len(encoded), "gzip_hex": encoded.hex()}

    def test_exact_single_member_round_trips(self):
        data = b"public preimage fixture\n"
        self.assertEqual(data, recovery._decode_asset(self.asset(data)))

    def test_second_member_and_suffix_are_rejected(self):
        for suffix in (gzip.compress(b"extra", mtime=0), b"suffix"):
            asset = self.asset(b"public")
            encoded = bytes.fromhex(asset["gzip_hex"]) + suffix
            asset.update(encoded_bytes=len(encoded), gzip_hex=encoded.hex())
            with self.assertRaisesRegex(ValueError, "^recovery_public_preimage_identity$"):
                recovery._decode_asset(asset)

    def test_large_expansion_cannot_exceed_declared_output_bound(self):
        asset = self.asset(b"x" * (2 * recovery.MAX_ASSET_BYTES))
        asset.update(decoded_bytes=1, checksum=hashlib.sha256(b"x").hexdigest())
        with self.assertRaisesRegex(ValueError, "^recovery_public_preimage_identity$"):
            recovery._decode_asset(asset)

    def test_oversized_declared_size_is_rejected_before_decoding(self):
        asset = self.asset(b"public")
        asset["decoded_bytes"] = recovery.MAX_ASSET_BYTES + 1
        with self.assertRaisesRegex(ValueError, "^recovery_public_preimage_bound$"):
            recovery._decode_asset(asset)


if __name__ == "__main__":
    unittest.main()
