"""Verify a closed set of public metadata declarations before scanner controls exist.

No pattern, field-name convention, or hexadecimal shape grants an exception.
Every returned value has an immutable inventory witness and an independently
recomputed public preimage. This module neither reads scanner configuration nor
changes scanner classifications. The caller owns exact match-scoped controls.
"""
from __future__ import annotations

import ast
import hashlib
import json
from pathlib import Path
import re
import struct
from typing import Callable
from xml.etree import ElementTree
import zlib


BASE = "docs/repairs/evidence/public-metadata-recovery-2026-12-13"
REGISTRY_PATH = BASE + "/registry.json"
REGISTRY_CHECKSUM = "11130ff639762db2920a9074258301d9a75d0b674db238c48f8fe6462979a12e"
REGISTRY_BYTES = 293488
FIXTURE_INPUTS = (
    "scripts/recovery_public_declarations.py",
    REGISTRY_PATH,
    BASE + "/portable-preimages.json",
    BASE + "/phoneme-recipes.json",
)
MAX_OBJECT_BYTES = 4 * 1024 * 1024
MAX_TOTAL_OBJECT_BYTES = 96 * 1024 * 1024
MAX_ARTIFACT_BYTES = 4 * 1024 * 1024
MAX_ASSET_BYTES = 1024 * 1024
MAX_COMPRESSED_BYTES = 1024 * 1024
EXPECTED_DECLARATIONS = 360
_OBJECT_ID = re.compile(r"[0-9a-f]{40}\Z")
_CHECKSUM = re.compile(r"[0-9a-f]{64}\Z")
_RULES = {"generic-api-key", "sentry-access-token"}


def _fail(code: str) -> None:
    # Failures never interpolate a declaration, inventory line, or candidate value.
    raise ValueError("recovery_public_" + code)


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _integer(value, minimum: int, maximum: int) -> bool:
    return type(value) is int and minimum <= value <= maximum


def _file(root: Path, relative: str, size: int, checksum: str) -> bytes:
    if not _integer(size, 1, MAX_ARTIFACT_BYTES) or not _CHECKSUM.fullmatch(checksum):
        _fail("artifact_bound")
    base = Path(root).resolve()
    path = (base / relative).resolve()
    if not path.is_relative_to(base):
        _fail("artifact_path")
    try:
        with path.open("rb") as stream:
            data = stream.read(size + 1)
    except OSError:
        _fail("artifact_unavailable")
    if len(data) != size or _sha(data) != checksum:
        _fail("artifact_identity")
    return data


def _json(data: bytes):
    try:
        return json.loads(data)
    except (ValueError, UnicodeError, RecursionError):
        _fail("json_format")


def _registry(root: Path) -> dict:
    registry = _json(_file(root, REGISTRY_PATH, REGISTRY_BYTES, REGISTRY_CHECKSUM))
    if (type(registry) is not dict or registry.get("schema") != "public-metadata-recovery.v1"
            or len(registry.get("declarations", [])) != EXPECTED_DECLARATIONS):
        _fail("registry_schema")
    objects = registry.get("objects", [])
    if not isinstance(objects, list) or not objects or len(objects) > 256:
        _fail("object_catalog")
    identities = set()
    total = 0
    for item in objects:
        identity, size = item.get("oid"), item.get("bytes")
        if (not isinstance(identity, str) or not _OBJECT_ID.fullmatch(identity)
                or identity in identities or not _integer(size, 0, MAX_OBJECT_BYTES)):
            _fail("object_catalog")
        identities.add(identity)
        total += size
    if total > MAX_TOTAL_OBJECT_BYTES:
        _fail("object_total_bound")
    artifacts = registry.get("artifacts", [])
    if {x.get("path") for x in artifacts} != set(FIXTURE_INPUTS[2:]) or len(artifacts) != 2:
        _fail("artifact_catalog")
    return registry


def object_limits(root: Path) -> dict[str, int]:
    """Exact reviewed object sizes, for a caller's narrowly bounded Git reader."""
    return {item["oid"]: item["bytes"] for item in _registry(root)["objects"]}


def _decode_asset(asset: dict) -> bytes:
    """Decode one bounded gzip member; concatenated members and suffixes fail."""
    size = asset.get("decoded_bytes")
    encoded = asset.get("encoded_bytes")
    checksum = asset.get("checksum")
    text = asset.get("gzip_hex")
    if (asset.get("encoding") != "gzip-hex"
            or not _integer(size, 1, MAX_ASSET_BYTES)
            or not _integer(encoded, 18, MAX_COMPRESSED_BYTES)
            or not isinstance(checksum, str) or not _CHECKSUM.fullmatch(checksum)
            or not isinstance(text, str) or len(text) != encoded * 2
            or re.fullmatch(r"[0-9a-f]+", text) is None):
        _fail("preimage_bound")
    try:
        compressed = bytes.fromhex(text)
        decoder = zlib.decompressobj(16 + zlib.MAX_WBITS)
        data = decoder.decompress(compressed, size + 1)
    except (ValueError, zlib.error):
        _fail("preimage_encoding")
    if (len(data) != size or not decoder.eof or decoder.unused_data
            or decoder.unconsumed_tail or _sha(data) != checksum):
        _fail("preimage_identity")
    return data


def _pointer(document, parts: list):
    if not isinstance(parts, list) or not 1 <= len(parts) <= 16:
        _fail("witness_pointer")
    value = document
    try:
        for part in parts:
            if isinstance(value, list) and type(part) is int and part >= 0:
                value = value[part]
            elif isinstance(value, dict) and isinstance(part, str):
                value = value[part]
            else:
                _fail("witness_pointer")
    except (KeyError, IndexError):
        _fail("witness_pointer")
    return value


def _json_line(line: str, field: str, value: str) -> None:
    """Require a complete property, with no adjacent field or extra content."""
    try:
        decoder = json.JSONDecoder()
        text = line.strip(" \t")
        key, end = decoder.raw_decode(text)
        remaining = text[end:].lstrip(" \t")
        if key != field or not remaining.startswith(":"):
            _fail("declaration_field")
        remaining = remaining[1:].lstrip(" \t")
        parsed, end = decoder.raw_decode(remaining)
        if parsed != value or remaining[end:].strip(" \t") not in ("", ","):
            _fail("declaration_value")
    except (ValueError, TypeError):
        _fail("declaration_line")


def _names(line: str) -> list[str]:
    try:
        text = line.strip()
        tree = ast.parse(text)
        assignment = tree.body[0]
        if (len(tree.body) != 1 or not isinstance(assignment, ast.Assign)
                or len(assignment.targets) != 1
                or not isinstance(assignment.targets[0], ast.Name)
                or assignment.targets[0].id != "names"
                or assignment.end_lineno != 1 or assignment.end_col_offset != len(text.encode("utf-8"))):
            _fail("names_declaration")
        value = ast.literal_eval(assignment.value)
    except (ValueError, SyntaxError, IndexError, TypeError):
        _fail("names_declaration")
    if (not isinstance(value, list) or len(value) != 18
            or any(not isinstance(x, str) or re.fullmatch(r"[A-Za-z0-9_.-]+\.jar", x) is None for x in value)
            or len(set(value)) != 18):
        _fail("names_items")
    return value


def _canonical(value) -> bytes:
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")


class _Verification:
    def __init__(self, root: Path, read_object: Callable[[str, str], bytes]):
        self.registry = _registry(root)
        self.bounds = {item["oid"]: item["bytes"] for item in self.registry["objects"]}
        self.read_object = read_object
        self.objects: dict[str, bytes] = {}
        self.documents: dict[str, object] = {}
        self.lines: dict[str, list[str]] = {}
        self.manifests: dict[str, dict] = {}
        self.assets: dict[str, bytes] = {}
        self.derived: dict[str, str] = {}
        artifacts = {item["path"]: _json(_file(root, item["path"], item["bytes"], item["checksum"]))
                     for item in self.registry["artifacts"]}
        portable = artifacts[BASE + "/portable-preimages.json"]
        self.phonemes = artifacts[BASE + "/phoneme-recipes.json"]
        if (portable.get("schema") != "public-metadata-preimages.v1"
                or self.phonemes.get("schema") != "public-phoneme-recipes.v1"):
            _fail("preimage_schema")
        for asset in portable.get("assets", []):
            if asset["id"] in self.assets:
                _fail("preimage_duplicate")
            self.assets[asset["id"]] = _decode_asset(asset)
        if len(self.assets) != 6:
            _fail("preimage_count")
        self.proofs = {p["id"]: p for p in self.registry["proofs"]}
        if len(self.proofs) != len(self.registry["proofs"]):
            _fail("proof_duplicate")

    def blob(self, identity: str) -> bytes:
        if identity not in self.bounds:
            _fail("unregistered_object")
        if identity not in self.objects:
            try:
                data = self.read_object(identity, "blob")
            except Exception:
                _fail("object_unavailable")
            if (type(data) is not bytes or len(data) != self.bounds[identity]
                    or hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest() != identity):
                _fail("object_identity")
            self.objects[identity] = data
        return self.objects[identity]

    def document(self, identity: str):
        if identity not in self.documents:
            self.documents[identity] = _json(self.blob(identity))
        return self.documents[identity]

    def line(self, identity: str, number: int) -> str:
        if identity not in self.lines:
            try:
                self.lines[identity] = self.blob(identity).decode("utf-8").splitlines()
            except UnicodeError:
                _fail("inventory_encoding")
        lines = self.lines[identity]
        if not _integer(number, 1, len(lines)):
            _fail("witness_line")
        return lines[number - 1]

    def manifest(self, identity: str) -> dict[str, set[str]]:
        if identity not in self.manifests:
            try:
                xml = ElementTree.fromstring(self.blob(identity))
            except ElementTree.ParseError:
                _fail("dependency_manifest")
            for node in xml.iter():
                node.tag = node.tag.split("}")[-1]
            pins: dict[str, set[str]] = {}
            for artifact in xml.findall(".//artifact"):
                pins.setdefault(artifact.get("name"), set()).update(
                    pin.get("value") for pin in artifact.findall("sha256"))
            self.manifests[identity] = pins
        return self.manifests[identity]

    def verify_phoneme_sources(self) -> None:
        receipt = self.document(self.phonemes["receipt_object"])
        expected = {row["path"]: row["sha256"] for row in receipt["sources"]}
        bindings = self.phonemes["sources"]
        if len(bindings) != 15 or len({row["path"] for row in bindings}) != 15:
            _fail("phoneme_source_count")
        for row in bindings:
            if _sha(self.blob(row["object"])) != expected.get(row["path"]):
                _fail("phoneme_source_pin")
        producer = next(row for row in bindings if row["path"] == self.phonemes["producer_path"])
        source = self.blob(producer["object"]).decode("utf-8")
        for marker in ("ByteOrder.LITTLE_ENDIAN", "bytes.putLong(call.tokens[index])",
                       "bytes.putLong(call.stress[index])", "tokenHash.update(bytes.array())"):
            if marker not in source:
                _fail("phoneme_producer")

    def phoneme_value(self, recipe: dict, row: dict) -> str:
        chunks = recipe.get("chunks")
        text = recipe.get("text")
        if (not isinstance(text, str) or len(text.encode("utf-8")) > 4096
                or not isinstance(chunks, list) or not 1 <= len(chunks) <= 16):
            _fail("phoneme_recipe_bound")
        payload = bytearray()
        tokens = 0
        for chunk in chunks:
            ids, stress = chunk.get("ids"), chunk.get("stress")
            if (not isinstance(ids, list) or not isinstance(stress, list)
                    or not 2 <= len(ids) <= 128 or len(ids) != len(stress)
                    or ids[0] != 1 or ids[-1] != 2):
                _fail("phoneme_chunk")
            for token, flag in zip(ids, stress):
                if not _integer(token, 0, 65535) or not _integer(flag, 0, 1):
                    _fail("phoneme_scalar")
                payload.extend(struct.pack("<qq", token, flag))
            tokens += len(ids)
        value = _sha(payload)
        if (value != row.get("tokenSha256") or _sha(text.encode("utf-8")) != row.get("sourceSha256")
                or tokens != row.get("modelTokens") or len(chunks) != row.get("modelChunks")):
            _fail("phoneme_preimage")
        return value

    def verify_all_phonemes(self) -> None:
        self.verify_phoneme_sources()
        recipes = self.phonemes["cases"]
        rows = {row["id"]: row for row in self.document(self.phonemes["receipt_object"])["cases"] if "id" in row}
        if len(recipes) != 24 or len(rows) != 24 or {x["id"] for x in recipes} != set(rows):
            _fail("phoneme_case_set")
        for recipe in recipes:
            self.phoneme_value(recipe, rows[recipe["id"]])

    def value(self, identity: str) -> str:
        if identity in self.derived:
            return self.derived[identity]
        proof = self.proofs.get(identity)
        if proof is None:
            _fail("proof_reference")
        kind = proof["kind"]
        if kind == "source-digest":
            source = self.blob(proof["source_object"])
            if proof["algorithm"] == "sha256":
                value = _sha(source)
            elif proof["algorithm"] == "git-blob-sha1":
                value = proof["source_object"]
            else:
                _fail("source_algorithm")
        elif kind in ("dependency-checksum", "external-preimage"):
            value = _sha(self.assets[proof["asset"]])
            if (kind == "dependency-checksum"
                    and value not in self.manifest(proof["manifest_object"]).get(proof["artifact"], set())):
                _fail("dependency_pin")
        elif kind == "dependency-names":
            names = proof["names"]
            if any(name not in self.manifest(proof["manifest_object"]) for name in names):
                _fail("dependency_names_pin")
            source = self.blob(proof["published_witness_object"]).decode("utf-8")
            matching = [line for line in source.splitlines() if re.match(r"\s*names\s*=", line)]
            if len(matching) != 1 or _names(matching[0]) != names:
                _fail("dependency_names_source")
            value = json.dumps(names, separators=(",", ":"))
        elif kind == "phoneme-recipe":
            recipe = next((r for r in self.phonemes["cases"] if r["id"] == proof["case_id"]), None)
            row = self.document(proof["receipt_object"])["cases"][proof["case_index"]]
            if recipe is None or row.get("id") != recipe["id"]:
                _fail("phoneme_case_identity")
            value = self.phoneme_value(recipe, row)
        elif kind == "routing-recipe":
            source = self.blob(proof["producer_object"]).decode("utf-8")
            canonical = self.blob(proof["canonical_object"]).decode("utf-8")
            constants = {}
            for node in ast.parse(source).body:
                if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
                    if node.targets[0].id in ("SOURCE", "FIELDS"):
                        constants[node.targets[0].id] = ast.literal_eval(node.value)
            task = proof["task_recipe"]
            public_fields = json.loads(json.dumps(constants.get("FIELDS")))
            if (task != ["focused-schema-fields-v1", constants.get("SOURCE"), 1, 100, public_fields]
                    or [proof["action"], proof["field"]] not in task[-1]
                    or "sort_keys=True" not in canonical or "ensure_ascii=False" not in canonical):
                _fail("routing_public_recipe")
            task_value = _sha(_canonical(task))
            if self.document(proof["inventory_object"]).get("task") != task_value:
                _fail("routing_public_task")
            value = _sha(_canonical([task_value, proof["action"], proof["field"]]))
        else:
            _fail("proof_kind")
        self.derived[identity] = value
        return value

    def declarations(self) -> tuple[dict, ...]:
        self.verify_all_phonemes()
        result = []
        seen = set()
        for declaration in self.registry["declarations"]:
            value = self.value(declaration["proof"])
            key = declaration["inventory"], declaration["field"], value
            if key in seen:
                _fail("declaration_duplicate")
            seen.add(key)
            original_lines = set()
            for witness in declaration["witnesses"]:
                if witness["rule"] not in _RULES:
                    _fail("witness_rule")
                line = self.line(witness["object"], witness["line"])
                if declaration["syntax"] == "json":
                    if (not witness["pointer"] or witness["pointer"][-1] != declaration["field"]
                            or _pointer(self.document(witness["object"]), witness["pointer"]) != value):
                        _fail("witness_value")
                    _json_line(line, declaration["field"], value)
                elif declaration["syntax"] == "python-assignment":
                    if json.dumps(_names(line), separators=(",", ":")) != value:
                        _fail("witness_names")
                else:
                    _fail("declaration_syntax")
                original_lines.add(line)
            if not original_lines:
                _fail("witness_missing")
            lines = tuple(sorted(original_lines))
            result.append({"id": declaration["id"], "inventory": declaration["inventory"],
                           "field": declaration["field"], "value": value, "syntax": declaration["syntax"],
                           "exact": lines[0], "exact_lines": lines,
                           "witnesses": tuple(dict(w) for w in declaration["witnesses"]),
                           "provenance": dict(self.proofs[declaration["proof"]])})
        # Opaque historical identities remain rejected even beside verified rows
        # with the same field name. Read the exact excluded tuple without ever
        # returning it as a declaration or treating its shape as evidence.
        exclusions = self.registry["exclusions"]
        if {row["id"] for row in exclusions} != {"AP035", "static-failure-key"}:
            _fail("exclusion_catalog")
        for excluded in exclusions:
            opaque = _pointer(self.document(excluded["object"]), excluded["pointer"])
            if (excluded["inventory"], excluded["field"], opaque) in seen:
                _fail("unproven_declaration")
        return tuple(result)


def verified_declarations(root: Path, read_object: Callable[[str, str], bytes]) -> tuple[dict, ...]:
    """Return only exact, fully verified declarations; any missing proof aborts."""
    return _Verification(root, read_object).declarations()


def history_fixture_objects(root: Path, read_object: Callable[[str, str], bytes]) -> dict[str, bytes]:
    """Exact immutable blob closure for an isolated Git fixture, after verification."""
    verification = _Verification(root, read_object)
    verification.declarations()
    for identity in verification.bounds:
        verification.blob(identity)
    return dict(verification.objects)
