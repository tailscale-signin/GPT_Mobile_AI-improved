#!/usr/bin/env python3
"""Compare the production Sopro tokenizer with official SentencePiece (offline).

Requires the pinned publisher tokenizer.model, Kotlin/JVM compiler, Java,
and sentencepiece 0.2.1. Only fixed public test strings are used.
"""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
VOICE = ROOT / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice"
SOURCES = (
    VOICE / "SoproTokenizer.kt",
    VOICE / "SoproTextSegments.kt",
    ROOT / "scripts/validation/SoproTokenizerOracle.kt",
)
MODEL_BYTES = 370821
MODEL_SHA256 = "2d76e7a4e8dbd0a4d2137c13200ac9710ad3fd93fad20a61f71102ab7bae754d"
SP_VERSION = "0.2.1"
TAG = "<|lang_pt|>"
CASES = (
    ("short", "Olá. Tudo bem?", "Olá. Tudo bem?"),
    ("regional", "Bom dia! Amanhã vamos passear pela Ribeira Grande e pelas Furnas.",
     "Bom dia! Amanhã vamos passear pela Ribeira Grande e pelas Furnas."),
    ("conversation", "Queres vir comigo amanhã? Podemos tomar um café e conversar um bocadinho.",
     "Queres vir comigo amanhã? Podemos tomar um café e conversar um bocadinho."),
    ("azores", "açores e são miguel", "Açores e são miguel."),
    ("terceira", "De Angra do Heroísmo à Praia da Vitória.", "De Angra do Heroísmo à Praia da Vitória."),
    ("nasal", "Pão, limões, coração e irmãos.", "Pão, limões, coração e irmãos."),
    ("punctuation", "  olá ,\u00a0São Miguel ! ", "Olá, São Miguel!"),
    ("newlines", "queres\nvir amanhã?", "Queres vir amanhã?"),
    ("ellipsis", "açores…", "Açores..."),
    ("quotes", "disse “sim”", 'Disse "sim".'),
    ("clitics", "Dá-me o livro; levá-lo-ei amanhã.", "Dá-me o livro; levá-lo-ei amanhã."),
    ("numbers", "São 12,50 € às 10h30.", "São 12,50 € às 10h30."),
    ("decomposed", "Cafe\u0301 e Sa\u0303o Miguel.", "Cafe\u0301 e Sa\u0303o Miguel."),
    ("compatibility", "Café Ａ ½.", "Café Ａ ½."),
    ("byte_fallback", "Olá 🦜 𐍈.", "Olá 🦜 𐍈."),
    ("long_limit", ("Olá, vamos passear. " * 160).rstrip(), ("Olá, vamos passear. " * 160).rstrip()),
)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_model(path):
    if path.is_symlink() or not path.is_file() or path.stat().st_size != MODEL_BYTES or digest(path) != MODEL_SHA256:
        raise ValueError("Publisher tokenizer size or SHA-256 mismatch")


def b64(text):
    return base64.b64encode(text.encode("utf-8")).decode("ascii")


def decode(text):
    return base64.b64decode(text, validate=True).decode("utf-8")


def write_cases(path):
    path.write_text("".join(name + "\t" + b64(source) + "\n" for name, source, _ in CASES), encoding="utf-8")


def parse_output(stdout):
    rows = {}
    for line in stdout.splitlines():
        fields = line.split("\t")
        if len(fields) != 3 or fields[0] in rows:
            raise ValueError("Malformed or duplicate Kotlin oracle row")
        name, prepared, tokens = fields
        ids = "LIMIT" if tokens == "LIMIT" else [int(token) for token in tokens.split(",")]
        if ids != "LIMIT" and (not 1 <= len(ids) <= 127 or not all(0 <= token < 8192 for token in ids)):
            raise ValueError("Invalid token IDs")
        rows[name] = (decode(prepared), ids)
    if list(rows) != [name for name, _, _ in CASES]:
        raise ValueError("Missing, reordered or unexpected Kotlin oracle cases")
    return rows


def expected_tokens(processor, prepared):
    ids = processor.encode(TAG + " " + prepared, out_type=int, add_bos=True, add_eos=True)
    if not ids or not all(0 <= token < 8192 for token in ids):
        raise ValueError("Official SentencePiece returned an invalid token sequence")
    return ids if len(ids) <= 127 else "LIMIT"


def compare(rows, processor):
    results = []
    for name, _, prepared in CASES:
        actual_prepared, actual = rows[name]
        expected = expected_tokens(processor, prepared)
        results.append({
            "id": name,
            "prepared_match": actual_prepared == prepared,
            "token_match": actual == expected,
            "expected": expected,
            "actual": actual,
            "passed": actual_prepared == prepared and actual == expected,
        })
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--kotlinc", default="kotlinc")
    parser.add_argument("--java", default="java")
    args = parser.parse_args()
    check_model(args.model)
    import sentencepiece as sp
    if sp.__version__ != SP_VERSION:
        raise RuntimeError("Install the declared SentencePiece version: " + SP_VERSION)
    processor = sp.SentencePieceProcessor(model_file=str(args.model))
    if processor.get_piece_size() != 8192 or processor.piece_to_id(TAG) == processor.unk_id():
        raise ValueError("Unexpected publisher vocabulary or Portuguese language tag")
    source_hashes = {str(path.relative_to(ROOT)): digest(path) for path in (*SOURCES, Path(__file__).resolve())}
    args.output.mkdir(parents=True, exist_ok=False)
    receipt = {
        "schema": "sopro-tokenizer-parity-v1",
        "status": "FAILED",
        "scope": "production_kotlin_tokenizer_vs_official_sentencepiece",
        "model_sha256": MODEL_SHA256,
        "sentencepiece_version": SP_VERSION,
        "source_sha256": source_hashes,
        "android_synthesis": "NOT_TESTED",
        "accent_quality": "NOT_TESTED",
        "cases": [],
    }
    try:
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory)
            jar = work / "oracle.jar"
            fixture = work / "cases.tsv"
            write_cases(fixture)
            with (args.output / "compile.log").open("wb") as log:
                subprocess.run([args.kotlinc, *map(str, SOURCES), "-include-runtime", "-d", str(jar)],
                               stdout=log, stderr=subprocess.STDOUT, check=True, timeout=180)
            with (args.output / "runtime.log").open("wb") as log:
                execution = subprocess.run([args.java, "-jar", str(jar), str(args.model.resolve()), str(fixture)],
                                           stdout=subprocess.PIPE, stderr=log, check=True, timeout=120)
            rows = parse_output(execution.stdout.decode("utf-8"))
            receipt["cases"] = compare(rows, processor)
            check_model(args.model)
            if any(digest(ROOT / path) != hash_value for path, hash_value in source_hashes.items()):
                raise ValueError("Source files changed during qualification")
            if not all(case["passed"] for case in receipt["cases"]):
                raise ValueError("Tokenizer parity mismatch")
            receipt["status"] = "PASSED"
    except Exception as failure:
        receipt["failure_type"] = type(failure).__name__
        raise
    finally:
        (args.output / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print("All fixed production Kotlin token IDs match official SentencePiece. Speech synthesis remains untested.")


if __name__ == "__main__":
    main()
