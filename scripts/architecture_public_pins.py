"""Exact public source pins; no credential text or broad path exclusions."""
import hashlib
import json
from pathlib import Path

MANIFEST = "docs/architecture/feature-map.json"
EVIDENCE = "docs/architecture/intelligence-upgrade.json"
PROVENANCE = "docs/repairs/architecture-digest-scanner-provenance-2026-12-06.json"
# Store source identities as explicitly named metadata, not credential-like
# path-to-value declarations. The exported tuples and verification are unchanged.
MANIFEST_PINS = tuple((row["path"], row["blob"]) for row in [
    {
        "blob": "b21d3255474ba0fe2d75b699ede00033d7354bc1",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ProviderTokenCalibration.kt"
    },
    {
        "blob": "61e241e126405e8e3939d604968f61c2b009d9bb",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/OpenAIAPIImpl.kt"
    },
    {
        "blob": "d93d950e9cc8e5317a43cdd53838271a407874d1",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPI.kt"
    },
    {
        "blob": "efb6d1df26e6033184f63f9328ee8fbaa1c56569",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt"
    },
    {
        "blob": "c92cc378243d3dac053b6921f89f44cc817f3199",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledTokenizer.kt"
    },
    {
        "blob": "375c504a7ef2392abde4dfda87f6e3744b9385d1",
        "path": "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationTokenCalibrationTest.kt"
    },
    {
        "blob": "8c86efbe396acf2cfd4a619d956e5d569f4cdd41",
        "path": "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ProviderTokenCalibrationTest.kt"
    },
    {
        "blob": "38619ae6c3431a2eef88033a26041cb4c924f54c",
        "path": "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledTokenizerTest.kt"
    },
    {
        "blob": "e9d5650b4cb937beeafd86f23f43958bc0bb5752",
        "path": "scripts/check_mediapipe_android_smoke.py"
    },
    {
        "blob": "888f1b9249fdf7e5afa5154aaa9b344fe6d0b4c8",
        "path": "scripts/smoke_mediapipe_speech.py"
    },
    {
        "blob": "818c42834d7274090b4335830d7686661d5ee972",
        "path": "scripts/tests/test_mediapipe_android_smoke.py"
    }
])
EVIDENCE_PINS = tuple((row["path"], row["blob"], row["checksum"]) for row in [
    {
        "blob": "7026593e5b6dbf464e8e15e86df10cde42ab662f",
        "checksum": "b815c95c03247c438462e6212a5973a69fe16f1b4843a2c01c18202a53b7b35c",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/MemoryTokenWindow.kt"
    },
    {
        "blob": "9fcf2d9bab44a5b071113f675b26c53c28d8cbb5",
        "checksum": "2885736816fd1d88f7f0044961c4d7220b28defb17b6325bc5abd1e7628e0d69",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/TextTokenEstimate.kt"
    }
])

# Additional current declarations retain their own immutable source preimages.
# The original thirteen inventory/provenance declarations above stay unchanged.
# This blob is SecretVault.kt in commit 93a8521c326a53add193df9f4d95d9ba7ba384d5.
CURRENT_EVIDENCE_PINS = tuple((row["path"], row["blob"], row["checksum"]) for row in [
    {
        "blob": "a41ceabfba2c1a4076d679b99a12244ebf26eb64",
        "checksum": "ce5692a56e43fdf80f92e3a25d379ef981bf32f4aa28152a17055a1b44b5ca63",
        "path": "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/security/SecretVault.kt"
    }
])


def current_evidence_objects(read_object):
    objects = {}
    for _path, blob, expected in CURRENT_EVIDENCE_PINS:
        raw = read_object(blob, "blob")
        identity = hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest()
        if identity != blob or hashlib.sha256(raw).hexdigest() != expected:
            raise ValueError("architecture_current_source_checksum_provenance")
        objects[blob] = raw
    return objects


def current_evidence_declaration_cases(read_object, alternate):
    current_evidence_objects(read_object)
    cases = []
    for index, (path, _blob, expected) in enumerate(CURRENT_EVIDENCE_PINS):
        exact = "    " + json.dumps(path) + ": " + json.dumps(expected) + ","
        prefix = "architecture_current_evidence_" + str(index)
        nearby = '"api_key":"' + alternate + '",'
        cases.extend([
            (prefix + "_exact", EVIDENCE, exact, 0),
            (prefix + "_path", "other/intelligence-upgrade.json", exact, 1),
            (prefix + "_value", EVIDENCE, exact.replace(expected, alternate), 1),
            (prefix + "_field", EVIDENCE, exact.replace(path, "api_key"), 1),
            (prefix + "_same_line", EVIDENCE, exact + nearby, 1),
            (prefix + "_next_line", EVIDENCE, exact + "\n" + nearby, 1, 3),
            (prefix + "_previous_line", EVIDENCE, nearby + "\n" + exact, 1),
        ])
    return cases


def declaration_cases(root, read_object, alternate):
    # These exceptions cover historical declarations. A later verified source
    # update must not force its old digest back into the live evidence registry.
    proof = json.loads((root / PROVENANCE).read_text(encoding="utf-8"))
    rows = proof.get("declarations", [])
    declarations = {(row["inventory"], row["source"]): row for row in rows}
    expected = {(MANIFEST, path) for path, _blob in MANIFEST_PINS} | {
        (EVIDENCE, path) for path, _blob, _digest in EVIDENCE_PINS}
    if proof.get("schemaVersion") != 1 or len(rows) != len(expected) or set(declarations) != expected:
        raise ValueError("architecture_public_declaration_provenance")
    inventories = {}
    for inventory in (MANIFEST, EVIDENCE):
        identities = {row["inventoryObject"] for row in rows if row["inventory"] == inventory}
        if len(identities) != 1:
            raise ValueError("architecture_public_inventory_provenance")
        inventories[inventory] = json.loads(read_object(identities.pop(), "blob"))
    manifest, evidence = inventories[MANIFEST], inventories[EVIDENCE]
    bindings = [item.get("source_binding", {}) for item in evidence["evidence"].values()]
    cases = []
    for index, (path, blob) in enumerate(MANIFEST_PINS):
        raw = read_object(blob, "blob")
        identity = hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest()
        declaration = declarations[MANIFEST, path]
        if (identity != blob or manifest["file_blobs"].get(path) != blob
                or (declaration["sourceObject"], declaration["algorithm"], declaration["value"])
                != (blob, "git-blob-sha1", blob)):
            raise ValueError("architecture_public_blob_provenance")
        field = Path(path).name
        exact = json.dumps(path) + ":" + json.dumps(blob) + ","
        prefix = "architecture_manifest_" + str(index)
        nearby = '"api_key":"' + alternate + '",'
        cases.extend([
            (prefix + "_exact", MANIFEST, exact, 0),
            (prefix + "_path", "other/feature-map.json", exact, 1),
            (prefix + "_value", MANIFEST, exact.replace(blob, alternate), 1),
            (prefix + "_field", MANIFEST, exact.replace(field, "OtherToken.kt"), 1),
            (prefix + "_same_line", MANIFEST, exact + nearby, 1),
            (prefix + "_next_line", MANIFEST, exact + "\n" + nearby, 1, 3),
        ])
    for index, (path, blob, expected) in enumerate(EVIDENCE_PINS):
        raw = read_object(blob, "blob")
        declaration = declarations[EVIDENCE, path]
        if (hashlib.sha256(raw).hexdigest() != expected or not any(row.get(path) == expected for row in bindings)
                or (declaration["sourceObject"], declaration["algorithm"], declaration["value"])
                != (blob, "sha256", expected)):
            raise ValueError("architecture_source_checksum_provenance")
        exact = "    " + json.dumps(path) + ": " + json.dumps(expected) + ","
        prefix = "architecture_evidence_" + str(index)
        nearby = '"api_key":"' + alternate + '",'
        cases.extend([
            (prefix + "_exact", EVIDENCE, exact, 0),
            (prefix + "_path", "other/intelligence-upgrade.json", exact, 1),
            (prefix + "_value", EVIDENCE, exact.replace(expected, alternate), 1),
            (prefix + "_field", EVIDENCE, exact.replace(path, "api_key"), 1),
            (prefix + "_same_line", EVIDENCE, exact + nearby, 1),
            (prefix + "_next_line", EVIDENCE, exact + "\n" + nearby, 1, 3),
        ])
    cases.extend(current_evidence_declaration_cases(read_object, alternate))
    return cases


# December 11: historical public source identities from the failed full-history
# scan. Verify both the immutable inventory declaration and actual source bytes
# before constructing any scanner controls. These are not qualification receipts.
GATEWAY_ARCHITECTURE = "docs/architecture/gateway-20-intelligence-10.json"
OPENROUTER_HEADER_SOURCE_BLOB = "2a26136cc9b98c33701ff842cce991d3a5ae7514"
DECEMBER_11_MANIFEST_PINS = (
    # (inventory blob, source blob)
    ("c30dd2f2a435b9b622709ce3712461b03d054006", "78afb494f09db7ea5b42c7ee53fcebc656311497"),
    ("c0250d515f5ddcba98b42416070f2992bc8f7ce6", "ef157482d54a6df2d449b74c4c09887232b651e6"),
    ("eb059de51e1c67e368404031f047dc4425462e45", "d259677ed045b982511f4ec8f07863cdf56dcfec"),
    # Later source revisions use the same inventory and source provenance checks.
    ("7e3f3d626d9ebacaa3eae3259e058789e7192a9d", OPENROUTER_HEADER_SOURCE_BLOB),
)
DECEMBER_11_GOVERNOR_INVENTORY = "97382dca0621f9f23cc0e42ae8f56b4533dd18b0"
DECEMBER_11_GOVERNOR_PINS = (
    (
        "gateway/tests/test_gateway_github_api_governor.py",
        "c2cf73d7721ab286cca5dc6a9277b5d13ce3a30e",
        "1f54f07c3b63f09f7b551cac52f35432bc87b151ac3bc2a01e4b4c11af2a5f7d",
    ),
    (
        "gateway/v14/github_api_governor.py",
        "0bb571138a8907c6a41bce26a26bc0ab92332d79",
        "0afae709f318754982facaa435adab5c9b2411216995ef5dc801c8b79947feee",
    ),
)


def december_11_declaration_cases(read_object, alternate):
    def checked_blob(blob):
        raw = read_object(blob, "blob")
        if hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest() != blob:
            raise ValueError("architecture_december_11_blob_provenance")
        return raw

    def controls(prefix, inventory, path, value, separator):
        exact = json.dumps(path) + separator + json.dumps(value) + ","
        nearby = '"api_key":"' + alternate + '",'
        # The OpenRouter entry is anchored to the whole line. An appended credential
        # invalidates the exception, so both the changed line and the extra field must fire.
        same_line_findings = 2 if value == OPENROUTER_HEADER_SOURCE_BLOB else 1
        return [
            (prefix + "_exact", inventory, exact, 0),
            (prefix + "_path", "other/" + Path(inventory).name, exact, 1),
            (prefix + "_value", inventory, exact.replace(value, alternate), 1),
            (prefix + "_field", inventory, exact.replace(path, "api_key"), 1),
            (prefix + "_same_line", inventory, exact + nearby, same_line_findings),
            (prefix + "_next_line", inventory, exact + "\n" + nearby, 1, 3),
            (prefix + "_previous_line", inventory, nearby + "\n" + exact, 1),
        ]

    cases = []
    path = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/OpenAIAPIImpl.kt"
    for index, (inventory_blob, source_blob) in enumerate(DECEMBER_11_MANIFEST_PINS):
        inventory = json.loads(checked_blob(inventory_blob))
        checked_blob(source_blob)
        if inventory["file_blobs"].get(path) != source_blob:
            raise ValueError("architecture_december_11_manifest_provenance")
        cases.extend(controls("architecture_december_11_manifest_" + str(index),
                              MANIFEST, path, source_blob, ":"))

    inventory = json.loads(checked_blob(DECEMBER_11_GOVERNOR_INVENTORY))
    binding = inventory["host_evidence"]["github-independent-quota-cooldowns"]["sha256"]
    for index, (path, source_blob, checksum) in enumerate(DECEMBER_11_GOVERNOR_PINS):
        if hashlib.sha256(checked_blob(source_blob)).hexdigest() != checksum or binding.get(path) != checksum:
            raise ValueError("architecture_december_11_governor_provenance")
        cases.extend(controls("architecture_december_11_governor_" + str(index),
                              GATEWAY_ARCHITECTURE, path, checksum, ": "))
    return cases
