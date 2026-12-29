#!/usr/bin/env python3
"""Compare measured startup/frame latency on the same device model and Android build."""
import argparse
import json
import math
from pathlib import Path

LATENCY_METRICS = {"timeToInitialDisplayMs", "timeToFullDisplayMs", "frameDurationCpuMs", "frameOverrunMs"}
LAUNCH_MARKERS = {"introduction": "NexusIntroReadyCount", "chat": "NexusChatReadyCount"}
LAUNCH_ITERATIONS = 10


def launch_observation(row):
    """Read the actual destination and all Android frame timings for one launch arm."""
    measured = row.get("metrics", {})
    result = {}
    for name in ("timeToInitialDisplayMs", "timeToFullDisplayMs"):
        metric = measured.get(name, {})
        median = metric.get("median")
        runs = metric.get("runs")
        if not isinstance(runs, list) or len(runs) != LAUNCH_ITERATIONS or any(
            type(v) not in (int, float) or not math.isfinite(v) or v <= 0 for v in [median, *runs]
        ):
            raise ValueError(f"{row['name']} needs {LAUNCH_ITERATIONS} finite {name} observations")
        result[name] = median
    for destination, marker in LAUNCH_MARKERS.items():
        counts = measured.get(marker, {}).get("runs")
        if not isinstance(counts, list) or any(type(x) not in (int, float) for x in counts):
            raise ValueError("Launcher trace marker data is missing or invalid")
        if counts == [1] * LAUNCH_ITERATIONS and "destination" not in result:
            result["destination"] = destination
        elif counts != [0] * LAUNCH_ITERATIONS:
            raise ValueError("Launcher samples have missing, mixed or ambiguous destinations")
    if "destination" not in result:
        raise ValueError("No launcher destination was observed")
    return result


def launcher_suite(document):
    """Full device workflow only. Standalone workloads need not run the app startup suite."""
    launches = {}
    for row in document.get("benchmarks", []):
        name = row["name"].replace("#", ".").rsplit(".", 1)[-1]
        if name in ("coldStart", "warmStart"):
            if name in launches:
                raise ValueError("Duplicate launcher measurement")
            launches[name] = launch_observation(row)
    if set(launches) != {"coldStart", "warmStart"}:
        raise ValueError("The launcher suite needs both cold and warm starts")
    if launches["coldStart"]["destination"] != launches["warmStart"]["destination"]:
        raise ValueError("Cold and warm launches reached different screens")
    return launches


def metrics(document):
    output = {}
    for benchmark in document.get("benchmarks", []):
        # Archived workloads without markers keep their original comparison keys.
        label = benchmark["name"]
        if any(key in benchmark.get("metrics", {}) for key in LAUNCH_MARKERS.values()):
            label += ":" + launch_observation(benchmark)["destination"]
        for category in ("metrics", "sampledMetrics"):
            for name, data in benchmark.get(category, {}).items():
                if name not in LATENCY_METRICS:
                    continue
                for statistic in ("median", "P50", "P90", "P95", "P99"):
                    value = data.get(statistic)
                    if isinstance(value, (int, float)) and math.isfinite(value):
                        output[f"{label}:{name}:{statistic}"] = value
    return output


def identity(document):
    build = document.get("context", {}).get("build", {})
    value = (build.get("device"), build.get("model"), build.get("fingerprint"), build.get("version", {}).get("sdk"))
    if not all(value):
        raise ValueError("Device model, build fingerprint and SDK are required in both result files.")
    return value


def check(baseline, current, tolerance):
    if identity(baseline) != identity(current):
        raise ValueError("Baseline and candidate must use the same device model and Android build.")
    before, after = metrics(baseline), metrics(current)
    if not before or before.keys() != after.keys():
        raise ValueError("Benchmark suites or measured latency metrics do not match.")
    # Absolute tolerance prevents a near-zero/negative frame-overrun baseline from reversing the comparison.
    return [f"{key}: {after[key]:.2f} ms exceeds {before[key]:.2f} ms + tolerance" for key in before if after[key] > before[key] + max(abs(before[key]) * tolerance, 0.1)]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("current", type=Path)
    parser.add_argument("--tolerance", type=float, default=0.15)
    args = parser.parse_args()
    if not 0 <= args.tolerance <= 1:
        parser.error("Tolerance must be between 0 and 1.")
    failures = check(json.loads(args.baseline.read_text()), json.loads(args.current.read_text()), args.tolerance)
    if failures:
        raise SystemExit("\n".join(failures))
    print("Measured latency gate passed. Confirm the same physical device and workload configuration were used.")
