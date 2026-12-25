#!/usr/bin/env python3
"""Compare two CPU encoders with the app's CTC decoder on identical Pocket WAVs.

Linux, Python 3.12, numpy, onnxruntime==1.22.1, C++17 compiler. Run
python scripts/benchmark_pocket_alignment.py samples/manifest.json --cache models --output results.json
after generating WAVs with generate_pocket_samples.py. The first run needs --download
to populate a cache from hash-pinned sources. Subsequent runs can be offline.
No mic, audio upload, account, GPU or Android device required.

This is a host measurement. It does not run Android's worker scheduler or output
route. Paired offsets measure disagreement only, never human timing accuracy.
"""
import argparse
from concurrent.futures import ProcessPoolExecutor
import ctypes as ct
import json
import multiprocessing
from pathlib import Path
import platform
import re
import resource
import subprocess
import tarfile
import tempfile
from time import perf_counter
import unicodedata
import wave

import numpy as np
import onnxruntime as ort

from prepare_pocket_alignment_inputs import digest, fetch, verified


SCRIPT = Path(__file__).resolve()
BRIDGE = SCRIPT.with_name("benchmark_pocket_ctc.cpp")
S6 = "student-s6-r4fix.int8.onnx"
S6_REV = "95cd555d1eeceb46950ab9e0ecf5b0b7130513de"
S6_URL = f"https://huggingface.co/clairemcw/mimia-student-aligner/resolve/{S6_REV}/{S6}"
S6_SHA = "05d7098c9e0b802b90a61014f7e39ae89705a80577699ff690f72b26f1aa7fef"
TEACHER = "model.int8.onnx"
RATE = 24000
LEAD_MS = 500


def build(root, cache, temporary, download):
    def asset(url, destination, size, checksum):
        if download:
            fetch(url, destination, size, checksum)
        elif not verified(destination, size, checksum):
            raise ValueError(f"Missing or unverified {destination.name}. Use --download to populate the cache.")

    spec = json.loads((root / "scripts/testdata/pocket-forced-alignment-inputs.json").read_text())["models"]
    for item in spec["files"]:
        asset(spec["base_url"] + item["name"], cache / item["name"], item["bytes"], item["sha256"])
    asset(S6_URL, cache / S6, 10855088, S6_SHA)
    native = root / "local-kokoro-runtime/src/main/cpp"
    deps = json.loads((native / "streaming_asr_dependencies.json").read_text())["dependencies"]
    for dep in deps:
        if dep["name"] in ("kaldi_native_fbank", "eigen"):
            archive = cache / dep["file"]
            asset(dep["url"], archive, dep["bytes"], dep["sha256"])
            with tarfile.open(archive) as source:
                source.extractall(temporary, filter="data")
    knf = temporary / "kaldi-native-fbank-1.23.1"
    code = knf / "kaldi-native-fbank/csrc"
    dll = temporary / "ctc.so"
    subprocess.run(["c++", "-std=c++17", "-O3", "-fPIC", "-shared", "-Wl,--no-undefined",
                    "-I", native, "-I", knf, "-I", temporary / "eigen-5.0.1", BRIDGE,
                    code / "resample.cc", code / "kaldi-math.cc", "-o", dll], check=True)
    return dll, digest(native / "pocket_ctc_alignment.h")


def bridge(dll):
    lib = ct.CDLL(str(dll))
    fp = np.ctypeslib.ndpointer(dtype=np.float32, flags="C_CONTIGUOUS")
    ip = np.ctypeslib.ndpointer(dtype=np.int32, flags="C_CONTIGUOUS")
    i = ct.c_int
    lib.prepare.argtypes = [fp, i, i, i, fp, i]
    lib.decode.argtypes = [fp, i, i, i, ip, ip, i, i, ip, ip, ct.POINTER(ct.c_char), i, fp]
    return lib


def transcript(text, vocabulary):
    # Limited to the generator's source grammar. Unsupported spellings fail closed.
    text = unicodedata.normalize("NFC", text.lower()).replace("’", "'")
    if len(text) > 128 or not re.fullmatch(r"[\w .,!?']+", text):
        raise ValueError("Unsupported test phrase")
    words = re.findall(r"[^\W_]+(?:'[^\W_]+)*", text)
    if not 1 <= len(words) <= 8:
        raise ValueError("Expected 1 to 8 words")
    ids = [vocabulary[c] for c in " ".join(words)]
    owners = []
    for i, word in enumerate(words):
        if owners:
            owners.append(-1)
        owners.extend([i] * len(word))
    return np.asarray(ids, np.int32), np.asarray(owners, np.int32)


def recording(folder, entry):
    path = folder / entry["path"]
    if path.parent != folder or path.is_symlink() or digest(path) != entry["sha256"]:
        raise ValueError("Unverified WAV")
    with wave.open(str(path), "rb") as wav:
        size = wav.getnframes()
        if (wav.getnchannels(), wav.getframerate(), wav.getsampwidth()) != (1, RATE, 2) or not 0 < size <= RATE * 6:
            raise ValueError("Expected a 24 kHz mono PCM16 WAV up to six seconds")
        pcm = np.frombuffer(wav.readframes(size), dtype="<i2").astype(np.float32) / 32768.0
    packets = entry["packet_frames"]
    if len(pcm) != size or not np.any(pcm) or sum(packets) != size or any(n < 0 for n in packets):
        raise ValueError("Incomplete or silent recording")
    # Probe at real packet boundaries, leaving future audio out of the resampler.
    prefix = []
    for stop in np.cumsum(packets).tolist():
        if stop < size and stop - (prefix[-1] if prefix else 0) >= RATE // 4:
            prefix.append(stop)
    return pcm, prefix


def load_session(path):
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 2
    opts.inter_op_num_threads = 1
    opts.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    opts.enable_mem_pattern = opts.enable_cpu_mem_arena = False
    for kind in ("intra_op", "inter_op"):
        opts.add_session_config_entry(f"session.{kind}.allow_spinning", "0")
    start = perf_counter()
    session = ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])
    load_ms = (perf_counter() - start) * 1000
    inp, = session.get_inputs()
    out, = session.get_outputs()
    if (inp.name != ("x" if path.name == TEACHER else "samples") or out.name != "logits"
            or inp.type != "tensor(float)" or out.type != "tensor(float)" or len(inp.shape) != 2
            or len(out.shape) != 3 or out.shape[-1] != 10288):
        raise ValueError("Unexpected model schema")
    return session, inp.name, round(load_ms, 3)


def run(lib, session, name, pcm, target, prefix):
    ids, owners = target
    starts, ends = np.empty_like(ids), np.empty_like(ids)
    status = ct.create_string_buffer(64)
    evidence = np.empty(3, np.float32)
    start = perf_counter()
    samples = np.empty((1, (len(pcm) * 2 + 2) // 3), np.float32)
    if lib.prepare(pcm, len(pcm), RATE, name == "x", samples, samples.size) != samples.size:
        raise RuntimeError("Resampling failed")
    before = perf_counter()
    logits, = session.run(["logits"], {name: samples})
    after = perf_counter()
    if logits.shape != (1, (samples.size - 400) // 320 + 1, 10288):
        raise ValueError("CTC frame geometry mismatch")
    n = lib.decode(logits, logits.shape[1], RATE, len(pcm), ids, owners, len(ids),
                   prefix, starts, ends, status, len(status), evidence)
    done = perf_counter()
    result = status.value.decode()
    if n < 0 or (result == "ALIGNED") != (n > 0) or result not in {
        "ALIGNED", "PREFIX_PENDING", "NO_PATH", "TEXT_MISMATCH", "BOUNDARY_TRUNCATED"
    }:
        raise ValueError("Decoder failure: " + result)
    if n and (not prefix and n != len(ids) or owners[n - 1] < 0 or owners[n - 1] in owners[n:]):
        raise ValueError("Incomplete word")
    intervals = []
    for i in range(n):
        owner = int(owners[i])
        if not 0 <= starts[i] < ends[i] <= len(pcm) or i and ends[i - 1] > starts[i]:
            raise ValueError("Invalid token interval")
        if owner < 0:
            continue
        if owner == len(intervals):
            intervals.append([int(starts[i]), int(ends[i])])
        intervals[owner][1] = int(ends[i])
    return {"status": result, "words": intervals, "evidence": [round(float(v), 7) for v in evidence],
            "inference_ms": round((after - before) * 1000, 3),
            "total_ms": round((done - start) * 1000, 3)}


def stats(values):
    if not values:
        return None
    return {"n": len(values), **{f"p{p}": round(float(np.percentile(values, p)), 3) for p in (50, 95)}}


def benchmark(model, cache, dll, entries, folder, repeats):
    ort.disable_telemetry_events()
    lib = bridge(dll)
    lines = (cache / "tokens.txt").read_text(encoding="utf-8").rstrip("\n").split("\n")
    vocabulary = {token: int(index) for token, index in (line.rsplit(" ", 1) for line in lines)}
    if vocabulary[" "] != 4 or vocabulary["<s>"] != 0 or len(vocabulary) != 10288:
        raise ValueError("Unexpected vocabulary")
    inputs = [(*recording(folder, entry), transcript(entry["text"], vocabulary)) for entry in entries]
    session, name, load_ms = load_session(cache / model)
    cold = run(lib, session, name, inputs[0][0], inputs[0][2], False)
    rows, full_ms, ort_ms, prefix_ms = [], [], [], []
    for index, (audio, stops, target) in enumerate(inputs):
        print(f"{model} {entries[index]['id']}", flush=True)
        samples = [run(lib, session, name, audio, target, False) for _ in range(repeats)]
        full_ms.extend(s["total_ms"] for s in samples)
        ort_ms.extend(s["inference_ms"] for s in samples)
        full = samples[0]
        if any((s["status"], s["words"]) != (full["status"], full["words"]) for s in samples):
            raise RuntimeError("Non-repeatable alignment")
        negative = run(lib, session, name, audio, inputs[(index + 1) % len(inputs)][2], False)
        first_seen, probes = {}, []
        for stop in stops:
            probe = run(lib, session, name, audio[:stop], target, True)
            prefix_ms.append(probe["total_ms"])
            probes.append([stop, probe["status"], len(probe["words"]), probe["total_ms"]])
            for word, (a, b) in enumerate(probe["words"]):
                # Counterfactual only: 1x producer with fixed PCM lead and no scheduler wait.
                position = max(0, stop + (probe["total_ms"] - LEAD_MS) * RATE / 1000)
                first_seen.setdefault(word, "before" if position <= a else "during" if position < b else "expired")
        rows.append({"id": entries[index]["id"], "status": full["status"], "intervals_24k": full["words"],
                     "evidence": full["evidence"], "wrong_text_status": negative["status"], "total_ms": [s["total_ms"] for s in samples],
                     "probes": probes, "modeled_first_arrival": list(first_seen.values())})
    arrivals = [state for row in rows for state in row["modeled_first_arrival"]]
    words = sum(int(owners[-1]) + 1 for _, _, (_, owners) in inputs)
    return {
        "model": model, "input": name, "session_load_ms": load_ms, "first_call_ms": cold["total_ms"],
        "process_peak_rss_mib": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024, 2),
        "warm_inference_ms": stats(ort_ms), "warm_total_ms": stats(full_ms), "open_prefix_total_ms": stats(prefix_ms),
        "words_expected": words, "accepted_full_words": sum(len(r["intervals_24k"]) for r in rows),
        "accepted_full_phrases": sum(r["status"] == "ALIGNED" for r in rows),
        "wrong_text_accepted": sum(r["wrong_text_status"] == "ALIGNED" for r in rows),
        "unique_open_prefix_words": len(arrivals), "missing_from_prefixes": words - len(arrivals),
        "modeled_500ms_lead": {k: arrivals.count(k) for k in ("before", "during", "expired")},
        "rows": rows,
    }


def compare(models):
    teacher, student = models
    differences = []
    for a, b in zip(teacher["rows"], student["rows"], strict=True):
        if a["id"] != b["id"]:
            raise ValueError("Unpaired recordings")
        if a["status"] == b["status"] == "ALIGNED":
            differences.extend(np.abs(np.array(a["intervals_24k"]) - b["intervals_24k"]) * 1000 / RATE)
    return {"common_accepted_words": len(differences),
            "absolute_start_difference_ms": stats([pair[0] for pair in differences]),
            "absolute_end_difference_ms": stats([pair[1] for pair in differences]),
            "teacher_over_s6_warm_total_p50": round(
                teacher["warm_total_ms"]["p50"] / student["warm_total_ms"]["p50"], 3)}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("manifest", type=Path)
    p.add_argument("--cache", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--repeats", type=int, default=7)
    p.add_argument("--download", action="store_true", help="Fetch missing pinned assets")
    p.add_argument("--repo", type=Path, default=SCRIPT.parents[1])
    args = p.parse_args()
    if ort.__version__ != "1.22.1":
        p.error("Use onnxruntime==1.22.1 for the Linux host baseline")
    if platform.system() != "Linux" or args.repeats < 1:
        p.error("Linux and a positive repeat count required")
    entries = json.loads(args.manifest.read_text(encoding="utf-8"))
    if not 2 <= len(entries) <= 256 or len({e["id"] for e in entries}) != len(entries) or len({e["text"] for e in entries}) != len(entries):
        p.error("Provide multiple distinct test cases")
    models = []
    with tempfile.TemporaryDirectory() as tmp:
        dll, header = build(args.repo, args.cache, Path(tmp), args.download)
        for model in (TEACHER, S6):
            # Independent spawn, no inherited session, model bytes or active competing worker.
            with ProcessPoolExecutor(1, mp_context=multiprocessing.get_context("spawn")) as pool:
                models.append(pool.submit(benchmark, model, args.cache, dll, entries,
                                          args.manifest.parent, args.repeats).result())
    report = {
        "scope": "Host CPU only. CTC acceptance and inter-model disagreement are not accuracy against human timing.",
        "cpu": next((s.split(":", 1)[1].strip() for s in Path("/proc/cpuinfo").read_text().splitlines()
                     if s.startswith("model name")), "unknown"),
        "runtime": {"system": platform.system(), "machine": platform.machine(), "python": platform.python_version(),
                    "onnxruntime": ort.__version__, "numpy": np.__version__, "intra_op_threads": 2,
                    "inter_op_threads": 1, "repeats_per_clip": args.repeats},
        "definitions": {
            "warm_total_ms": "Kaldi resampling, model-specific normalization, ONNX inference and native Align. No file I/O.",
            "process_peak_rss_mib": "Whole child process high water including libraries and session, not incremental memory.",
            "probes": "[end frame at 24 kHz, AlignPrefix status, accepted words, total ms]. At least 250 ms of new PCM per probe.",
            "modeled_500ms_lead": "First prefix observation, fixed 500 ms audio lead, 1x isolated calls. No Android playback or queue.",
            "evidence": "[text agreement, path gap, minimum word score]. Existing thresholds >=0.55, <=0.50, >=0.005.",
            "wrong_text_status": "Same waveform, next fixture's transcript, wrapping at end."
        },
        "decoder_sha256": header, "script_sha256": digest(SCRIPT), "bridge_sha256": digest(BRIDGE),
        "assets": {f: {"bytes": (args.cache / f).stat().st_size, "sha256": digest(args.cache / f)}
                   for f in (TEACHER, S6, "tokens.txt")},
        "fixtures": entries, "models": models, "paired": compare(models)
    }
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False, allow_nan=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
