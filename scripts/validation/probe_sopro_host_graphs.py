#!/usr/bin/env python3
"""Execute the actual pinned Sopro graphs with synthetic numerical inputs.

This is a Linux CPU Interpreter check, not Android CompiledModel qualification,
an end-to-end utterance, a latency benchmark, or an accent/listening test.
No reference recordings or WAV files are read or created.
"""
import argparse
import hashlib
import importlib.metadata
import json
import math
from pathlib import Path
import subprocess
import sys
import time

import prepare_sopro_litert_android as assets

RUNTIME = "2.4.1"
ROOT = Path(__file__).resolve().parents[2]
VOICE = ROOT / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice"
BINDINGS = ("SoproLiteRtCandidateSession.kt", "SoproLiteRtReferenceGraph.kt",
            "SoproLiteRtAr.kt", "SoproCpuFloatGraph.kt", "SoproLiteRtAcousticVocoder.kt")
GROUPS = ("speaker", "semantic-style", "ar", "acoustic-short", "acoustic-long",
          "vocoder-offline", "vocoder-stream")
BASE = "contract.json"
R6 = "contract_r6.json"
R9 = "contract_r9.json"
DEFAULT = "serving_default"
FEATURES = 1026
SEMANTIC_TOKEN_WIDTH = 4375
STATES = (600, 24576, 12288)
AR_GRAPH = "r6/int8/sopro_ar_merged_i8native.tflite"
SPEAKER = "wfp16/sopro_speaker_encoder_wfp16.tflite"
SEMANTIC = "r6/wfp16/sopro_semantic_encoder_wfp16.tflite"
STYLE = "r9/fp32/sopro_style_prefix_fp32.tflite"


def expected_cases():
    cases = [
        (SPEAKER, DEFAULT), (SEMANTIC, DEFAULT), (STYLE, DEFAULT),
        (AR_GRAPH, "prefill"), (AR_GRAPH, "step"),
    ]
    for suffix in ("", "_t4096"):
        for stage in ("condition", "velocity"):
            cases.append((f"r6/wfp16/sopro_acoustic_{stage}{suffix}_wfp16.tflite", DEFAULT))
    cases.append(("wfp16/sopro_vocoder_wfp16.tflite", DEFAULT))
    cases.extend((f"wfp16/sopro_vocoder_stream_{name}_wfp16.tflite", DEFAULT)
                 for name in ("start", "step", "flush"))
    return cases


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def publish(path, payload):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(payload, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    temporary.replace(path)


def descriptor_slots(rows, prefix, sizes):
    """Validate the names, flattened shapes and explicit buffer indices the app expects."""
    expected = {f"{prefix}{i}": size for i, size in enumerate(sizes)}
    if len(rows) != len(expected):
        raise ValueError("Unexpected descriptor tensor count")
    slots = {}
    indices = []
    for row in rows:
        name = row["name"]
        index = row["buffer_index"]
        byte_count = row["buffer_bytes"]
        if (name not in expected or name in slots or row["dtype"] != "float32"
                or type(index) is not int or byte_count != expected[name] * 4):
            raise ValueError("Descriptor tensor identity/size mismatch: " + name)
        slots[name] = byte_count // 4
        indices.append(index)
    if sorted(indices) != list(range(len(expected))):
        raise ValueError("Descriptor buffer indices are not a permutation")
    return slots


def check_details(details, prefix, sizes, np):
    expected = {f"{prefix}{i}": size for i, size in enumerate(sizes)}
    if set(details) != set(expected):
        raise ValueError("Runtime signature names mismatch: " + str(sorted(details)))
    shapes = {}
    for name, size in expected.items():
        row = details[name]
        shape = tuple(int(d) for d in row["shape"])
        if any(d <= 0 for d in shape) or math.prod(shape) != size or np.dtype(row["dtype"]) != np.dtype("float32"):
            raise ValueError(f"Runtime tensor mismatch: {name}, shape={shape}, dtype={row['dtype']}")
        shapes[name] = shape
    return shapes


def load_inventory(directory):
    manifest = assets.validate_manifest(json.loads(assets.MANIFEST.read_text(encoding="utf-8")))
    by_path = {entry["file"]: entry for entry in manifest}
    if not {path for path, _ in expected_cases()} <= set(by_path):
        raise ValueError("Missing required graph inventory")
    return by_path


def acoustic_condition_input_sizes(token_capacity, frame_capacity):
    return (token_capacity * SEMANTIC_TOKEN_WIDTH, token_capacity, frame_capacity * token_capacity)


class Probe:
    def __init__(self, directory, output, threads, np, interpreter, receipt):
        self.directory = directory
        self.output = output
        self.threads = threads
        self.np = np
        self.interpreter = interpreter
        self.receipt = receipt
        self.manifest = load_inventory(directory)
        self.rng = np.random.default_rng(1729)

    def verified(self, name):
        entry = self.manifest[name]
        path = assets.destination(self.directory, name)
        assets.verify(path, entry)
        return path

    def random(self, size):
        return self.rng.standard_normal(size, dtype=self.np.float32) * self.np.float32(.1)

    def zeros(self, size):
        return self.np.zeros(size, dtype=self.np.float32)

    def invoke(self, graph, contract, signature, args, sizes, outputs):
        np = self.np
        row = {"graph": graph, "signature": signature, "status": "FAILED", "stage": "descriptor"}
        self.receipt["cases"].append(row)
        publish(self.output, self.receipt)
        try:
            path = self.verified(graph)
            row["sha256"] = self.manifest[graph]["sha256"]
            descriptor = json.loads(self.verified(contract).read_text(encoding="utf-8"))
            entry, = [item for item in descriptor["models"] if item["path"] == graph]
            spec, = [item for item in entry["signatures"] if item["name"] == signature]
            descriptor_slots(spec["inputs"], "args_", sizes)
            descriptor_slots(spec["outputs"], "output_", outputs)
            row["stage"] = "runtime_open"
            publish(self.output, self.receipt)
            model = self.interpreter(model_path=str(path), num_threads=self.threads)
            runner = model.get_signature_runner(signature)
            row["stage"] = "runtime_metadata"
            # Capture runtime metadata before validation, to distinguish a bad
            # Android shape assumption from actual model execution failure.
            observed_inputs = runner.get_input_details()
            observed_outputs = runner.get_output_details()
            row["observed_inputs"] = {k: {"shape": v["shape"].tolist(), "dtype": str(np.dtype(v["dtype"]))}
                                      for k, v in observed_inputs.items()}
            row["observed_outputs"] = {k: {"shape": v["shape"].tolist(), "dtype": str(np.dtype(v["dtype"]))}
                                       for k, v in observed_outputs.items()}
            publish(self.output, self.receipt)
            input_shapes = check_details(observed_inputs, "args_", sizes, np)
            output_shapes = check_details(observed_outputs, "output_", outputs, np)
            if len(args) != len(sizes):
                raise ValueError("Fixture input count mismatch")
            tensors = {}
            for i, (values, size) in enumerate(zip(args, sizes)):
                values = np.asarray(values, dtype=np.float32)
                if values.size != size or not np.isfinite(values).all():
                    raise ValueError("Invalid fixture tensor")
                name = f"args_{i}"
                tensors[name] = values.reshape(input_shapes[name])
            row["stage"] = "invoke"
            publish(self.output, self.receipt)
            started = time.monotonic()
            result = runner(**tensors)
            row["invoke_ms"] = round((time.monotonic() - started) * 1000)
            if set(result) != set(output_shapes):
                raise ValueError("Runtime output names changed")
            values = []
            observations = []
            for i, size in enumerate(outputs):
                name = f"output_{i}"
                tensor = result[name]
                if (tuple(tensor.shape) != output_shapes[name] or tensor.size != size
                        or tensor.dtype != np.float32 or not np.isfinite(tensor).all()):
                    raise ValueError("Nonfinite or invalid runtime output: " + name)
                flat = tensor.reshape(-1).copy()
                observations.append({"name": name, "elements": size,
                                     "min": float(flat.min()), "max": float(flat.max()),
                                     "sha256": hashlib.sha256(flat.astype("<f4", copy=False).tobytes()).hexdigest()})
                values.append(flat)
            row["outputs"] = observations
            row["status"] = "PASSED"
            row["stage"] = "completed"
            print(f"{graph}#{signature}: {row['invoke_ms']} ms", flush=True)
            return values
        except Exception as exc:
            row["error_type"] = type(exc).__name__
            row["error"] = str(exc)[:1000]
            raise
        finally:
            publish(self.output, self.receipt)

    def run(self, group):
        np = self.np
        if group == "speaker":
            self.invoke(SPEAKER, BASE, DEFAULT, [self.random(80 * 1001)],
                        (80 * 1001,), (192, 128, 8, 512))
        elif group == "semantic-style":
            logits, = self.invoke(SEMANTIC, R6, DEFAULT, [self.random(80 * 1002)],
                                  (80 * 1002,), (235 * 27,))
            ids = np.zeros(235, dtype=np.int64)
            offset, base = 0, 1
            for radix in (7, 5, 5, 5, 5):
                ids += logits.reshape(235, 27)[:, offset:offset + radix].argmax(axis=1) * base
                offset += radix
                base *= radix
            table = np.fromfile(self.verified("host_assets/ar_tables_fp32.bin"), dtype="<f4")
            if table.size != (8192 + 4377) * 512:
                raise ValueError("Embedding table size mismatch")
            semantic = table[8192 * 512:].reshape(4377, 512)
            self.invoke(STYLE, R9, DEFAULT, [semantic[ids[:160]]], (160 * 512,), (8 * 512,))
        elif group == "ar":
            length = 130
            prefix = self.zeros(256 * 512).reshape(256, 512)
            prefix[:length] = self.random(length * 512).reshape(length, 512)
            position = np.arange(256)
            mask = np.where((position[None, :] < length) & (position[None, :] <= position[:, None]), 0, -10000).astype(np.float32)
            selector = self.zeros(256)
            selector[length - 1] = 1
            _, keys, values = self.invoke(AR_GRAPH, R6, "prefill", [prefix, mask, selector],
                                           (256 * 512, 256 * 256, 256),
                                           (4377, 96 * 256 * 64, 96 * 256 * 64))
            def cache(source):
                target = self.zeros(96 * 1024 * 64).reshape(96, 1024, 64)
                target[:, :length] = source.reshape(96, 256, 64)[:, :length]
                return target
            angles = length / (10000 ** ((np.arange(64) % 32) / 32))
            step_bias = np.where(np.arange(1024) <= length, 0, -10000)
            self.invoke(AR_GRAPH, R6, "step",
                        [self.random(512), np.cos(angles), np.sin(angles), step_bias, cache(keys), cache(values)],
                        (512, 64, 64, 1024, 96 * 1024 * 64, 96 * 1024 * 64),
                        (4377, 96 * 64, 96 * 64))
        elif group.startswith("acoustic-"):
            long = group.endswith("long")
            n, t, generated = (1024, 4096, 278) if long else (512, 2048, 24)
            suffix = "_t4096" if long else ""
            tokens, valid = 235 + generated, 938 + 4 * generated
            token_one_hot = self.zeros(n * SEMANTIC_TOKEN_WIDTH).reshape(n, SEMANTIC_TOKEN_WIDTH)
            token_one_hot[np.arange(tokens), np.arange(tokens) % 4375] = 1
            frame_one_hot = self.zeros(t * n).reshape(t, n)
            frame_one_hot[np.arange(t), np.minimum(np.arange(t) * tokens // valid, tokens - 1)] = 1
            mu, = self.invoke(f"r6/wfp16/sopro_acoustic_condition{suffix}_wfp16.tflite", R6, DEFAULT,
                              [token_one_hot, np.arange(n) < tokens, frame_one_hot],
                              acoustic_condition_input_sizes(n, t), (100 * t,))
            mu = mu.reshape(100, t)
            mu[:, valid:] = 0
            noise = self.zeros(100 * t).reshape(100, t)
            noise[:, :valid] = self.random(100 * valid).reshape(100, valid)
            padded = self.zeros(100 * t).reshape(100, t)
            padded[:, :938] = self.random(100 * 938).reshape(100, 938)
            self.invoke(f"r6/wfp16/sopro_acoustic_velocity{suffix}_wfp16.tflite", R6, DEFAULT,
                        [noise, [0.29289323], mu, self.random(512), padded, np.arange(t) < 938,
                         np.where(np.arange(t) < valid, 0, -10000)],
                        (100 * t, 1, 100 * t, 512, 100 * t, t, t), (100 * t,))
        elif group == "vocoder-offline":
            mel = self.zeros(100 * 1024).reshape(100, 1024)
            mel[:, :64] = self.random(6400).reshape(100, 64) - 4
            self.invoke("wfp16/sopro_vocoder_wfp16.tflite", BASE, DEFAULT,
                        [mel, np.arange(1024) < 64], (100 * 1024, 1024), (1024 * FEATURES,))
        elif group == "vocoder-stream":
            _, *state = self.invoke("wfp16/sopro_vocoder_stream_start_wfp16.tflite", BASE, DEFAULT,
                                    [self.random(6400) - 4], (6400,), (37 * FEATURES, *STATES))
            _, *state = self.invoke("wfp16/sopro_vocoder_stream_step_wfp16.tflite", BASE, DEFAULT,
                                    [self.random(6400) - 4, *state], (6400, *STATES), (64 * FEATURES, *STATES))
            self.invoke("wfp16/sopro_vocoder_stream_flush_wfp16.tflite", BASE, DEFAULT,
                        state, STATES, (27 * FEATURES,))
        else:
            raise ValueError("Unknown probe group")


def worker(args):
    receipt = {"group": args.worker, "status": "FAILED", "cases": []}
    publish(args.output, receipt)
    try:
        import numpy as np
        from ai_edge_litert.interpreter import Interpreter
        if importlib.metadata.version("ai-edge-litert") != RUNTIME:
            raise RuntimeError("Unexpected LiteRT version")
        Probe(args.asset_dir, args.output, args.threads, np, Interpreter, receipt).run(args.worker)
        receipt["status"] = "PASSED"
    except Exception as exc:
        receipt["error_type"] = type(exc).__name__
        receipt["error"] = str(exc)[:1000]
        raise
    finally:
        publish(args.output, receipt)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--asset-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--threads", type=int, choices=range(1, 9), default=2)
    parser.add_argument("--worker", choices=GROUPS, help=argparse.SUPPRESS)
    args = parser.parse_args()
    if args.worker:
        worker(args)
        return
    args.output.mkdir(parents=True, exist_ok=False)
    sources = [VOICE / name for name in BINDINGS] + [Path(__file__).resolve()]
    receipt = {
        "schema": "sopro-host-graph-smoke-v1", "status": "FAILED",
        "runtime": "ai-edge-litert-interpreter-" + RUNTIME,
        "scope": "synthetic_linux_cpu_graph_invocations",
        "model_revision": assets.REVISION,
        "source_sha256": {str(path.relative_to(ROOT)): digest(path) for path in sources},
        "android_compiled_model": "NOT_TESTED", "speech": "NOT_TESTED",
        "physical_playback": "NOT_TESTED", "accent_quality": "NOT_TESTED",
        "groups": [],
    }
    summary = args.output / "receipt.json"
    publish(summary, receipt)
    for group in GROUPS:
        case_file = args.output / (group + ".json")
        with (args.output / (group + ".log")).open("wb") as log:
            try:
                process = subprocess.run([sys.executable, str(Path(__file__).resolve()),
                                          "--asset-dir", str(args.asset_dir.resolve()),
                                          "--output", str(case_file), "--threads", str(args.threads),
                                          "--worker", group], stdout=log, stderr=subprocess.STDOUT, timeout=120)
                exit_code = process.returncode
            except subprocess.TimeoutExpired:
                exit_code = "TIMEOUT"
        observed = json.loads(case_file.read_text(encoding="utf-8")) if case_file.exists() else {
            "group": group, "status": "FAILED", "cases": []}
        observed["process_exit"] = exit_code
        if exit_code != 0:
            observed["status"] = "FAILED"
        receipt["groups"].append(observed)
        publish(summary, receipt)
    actual = [(case["graph"], case["signature"]) for group in receipt["groups"] for case in group["cases"]
              if case["status"] == "PASSED"]
    if (actual != expected_cases() or not all(group["status"] == "PASSED" for group in receipt["groups"])
            or any(digest(ROOT / path) != sha for path, sha in receipt["source_sha256"].items())):
        raise RuntimeError("Incomplete or failed Sopro graph probes; inspect receipt and per-group logs")
    receipt["status"] = "PASSED"
    publish(summary, receipt)
    print("All 13 real host graph signatures executed; Android and speech quality remain untested.")


if __name__ == "__main__":
    main()
