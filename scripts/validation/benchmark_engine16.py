#!/usr/bin/env python3
"""Matched host policy trials or explicit live adapter trials. No model requests by default."""
import argparse
from collections import Counter
import hashlib
import json
import math
import os
from pathlib import Path
import random
import re
import statistics
import subprocess
import tempfile

if __package__:
    from .gateway_remaining_jvm import PINS
else:
    from gateway_remaining_jvm import PINS

ROOT = Path(__file__).resolve().parents[2]
LEVELS = {"INSTANT": 3000, "FAST": 7000, "BALANCED": 13000, "DEEP": 25000, "PRO": 45000}
PACKAGE = 'dev.chungjungsoo.gptmobile.data.agent'
CASES = [
    ("Aster", "March", "84"),
    ("Juniper", "May", "112"),
    ("Iris", "July", "56"),
]
FAILURES = {"timeout", "quota", "authentication", "context", "provider", "tool", "verification",
            "storage", "cancelled", "unclassified"}


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def schedule(repeats, seed, ultra):
    randomizer = random.Random(seed)
    levels = list(LEVELS) + (["ULTRA"] if ultra else [])
    for turn in range(repeats):
        name, month, answer = CASES[turn % len(CASES)]
        randomizer.shuffle(levels)
        for level in levels:
            yield dict(level=level, repeat=turn,
                       question=f"How many samples did the {name} observatory receive in {month} according to the research record?",
                       source=f"{name} observatory received {answer} samples in {month}. https://observatory.example/{name.lower()}"), answer


def compile_host(root, out, dependencies):
    jars = [dependencies / name for name in PINS]
    if any(digest(j.read_bytes()) != PINS[j.name] for j in jars):
        raise ValueError("Unexpected JVM dependency")
    cp = os.pathsep.join(map(str, jars))
    agent = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent'
    adaptive = agent / 'AdaptiveIntelligenceController.kt'
    policy = [agent / f'{name}.kt' for name in ('IntelligenceExecutionPolicy', 'IntelligenceEffort',
                                               'IntelligenceResearchPacket')]
    if adaptive.exists():
        policy.append(adaptive)
    # Compile the exact production handoff. Platform/team admission and provider DTOs are outside this test.
    ultra = agent.parent / 'delegation/UltraAgentPolicy.kt'
    workflow = agent / 'IntelligenceWorkflowSession.kt'
    fixture = Path(__file__).with_name('IntelligenceTrial.kt')
    plan = ultra.with_name("DelegationPlan.kt")
    inputs = policy + [ultra, workflow, plan]
    hashes = {p.relative_to(root).as_posix(): digest(p.read_bytes()) for p in inputs}
    role_keys = [line for line in workflow.read_text().splitlines()
                 if any(f'const val {name}_ROLE =' in line for name in ('PLAN', 'REVIEW', 'REPAIR'))]
    handoff = ultra.read_text()
    declaration = plan.read_text()
    checkpoint = declaration[declaration.index("enum class PlanStepState"):declaration.index("data class DelegationPlanCheckpoint")].replace("@Serializable", "")
    helper = out / 'Host.kt'
    helper.write_text(f"""package {PACKAGE}
internal object IntelligenceWorkflowSession {{
{chr(10).join(role_keys)}
}}
internal enum class ResponseDetail {{ CONCISE, NORMAL, DETAILED }}
class SharedEvidenceReference
{checkpoint}
internal object UltraAgentPolicy {{
{handoff[handoff.index('    fun handoff('):]}
internal data class Allocation(val searches: Int, val reads: Int, val parallelism: Int, val output: Int)
internal fun allocationFor(task: String, effort: IntelligenceEffort, level: String): Allocation {{
""" + ("""    val plan = AdaptiveIntelligenceController.allocate(AdaptiveIntelligenceController.classify(task), level)
    return Allocation(plan.searches, plan.reads, plan.concurrency, plan.answerTokens)
""" if adaptive.exists() else """    val budget = effort.budget
    return Allocation(budget.searches, budget.pages, budget.parallelism, budget.output)
""") + "}\n")
    context = out / 'Context.kt'
    context.write_text('package dev.chungjungsoo.gptmobile.data.context\nclass ProfileReasoningPreference\n')
    binary = out / 'trial.jar'
    subprocess.run(['java', '-XX:-UsePerfData', '-Xmx420m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                    '-no-stdlib', '-no-reflect', '-cp', cp, '-d', binary, *policy, helper, context, fixture],
                   check=True, timeout=180)
    if any(hashes[p.relative_to(root).as_posix()] != digest(p.read_bytes()) for p in inputs):
        raise ValueError("Sources changed during compilation")
    return (['java', '-XX:-UsePerfData', '-Xmx160m', '-cp', str(binary) + os.pathsep + cp, PACKAGE + '.IntelligenceTrialKt'],
            hashes, digest(helper.read_bytes()))


def host_batch(command, trials):
    lines = ''.join(json.dumps(row) + '\n' for row, _ in trials)
    result = subprocess.run(command, input=lines, capture_output=True, check=True, text=True, timeout=180)
    return [json.loads(line) for line in result.stdout.splitlines()]


def run_adapter(command, request, answer):
    """A trusted local executable owns the runtime. Its stdout must contain one JSON object."""
    import time

    failure = dict(completed=False, correct=False, tokens=None, successful_tools=None, tools=None)
    start = time.perf_counter_ns()
    try:
        result = subprocess.run([command], input=json.dumps(request), capture_output=True, check=True,
                                text=True, timeout=180)
        elapsed = time.perf_counter_ns() - start
        raw = json.loads(result.stdout)
        if not isinstance(raw, dict) or type(raw.get("completed")) is not bool:
            raise ValueError("Missing outcome")
        if raw['completed'] and (not isinstance(raw.get("answer"), str) or not raw["answer"].strip()):
            raise ValueError("Completed runs need an answer")
        numbers = {key: raw.get(key) for key in ("tokens", "successful_tools", "tools")}
        if any(value is not None and (type(value) is not int or value < 0) for value in numbers.values()):
            raise ValueError("Invalid usage")
        if ((numbers["tools"] is None) != (numbers["successful_tools"] is None) or
                (numbers["tools"] is not None and numbers["tools"] < numbers["successful_tools"])):
            raise ValueError("Invalid tool counts")
        if raw['completed'] and numbers["tokens"] == 0:
            raise ValueError("Missing generation usage")
        correct = raw["completed"] and raw["answer"].strip() == answer
        # This secondary count explains format errors. It never satisfies the strict answer gate.
        number_only_match = raw["completed"] and re.findall(r"[-+]?\d+(?:[.,]\d+)?", raw["answer"]) == [answer]
        cause = raw.get('cause')
        if not isinstance(cause, str) or cause not in FAILURES:
            cause = 'unclassified'
        return dict(elapsed_ns=elapsed, completed=raw['completed'], correct=correct, **numbers,
                    number_only_match=number_only_match,
                    cause=None if correct else ("format" if number_only_match else "verification" if raw["completed"] else cause))
    except (ValueError, subprocess.SubprocessError, OSError) as exc:
        return dict(**failure, elapsed_ns=time.perf_counter_ns() - start,
                    cause="timeout" if isinstance(exc, subprocess.TimeoutExpired) else "adapter")


def summarize(rows):
    if not rows:
        raise ValueError("Empty benchmark")
    timings = sorted(r["elapsed_ns"] for r in rows)
    completed = sum(r["completed"] for r in rows)
    correct = sum(r["correct"] for r in rows)
    tokens = sum(r["tokens"] for r in rows) if all(r.get("tokens") is not None for r in rows) else None
    tools = sum(r["tools"] for r in rows) if all(r.get("tools") is not None for r in rows) else None
    return dict(samples=len(rows), completed=completed, correct=correct, completion=completed / len(rows),
                only_number_matches=(sum(bool(r.get("number_only_match")) for r in rows)
                                     if any("number_only_match" in r for r in rows) else None),
                accuracy=correct / len(rows), median_ms=statistics.median(timings) / 1e6,
                p95_ms=timings[math.ceil(.95 * len(rows)) - 1] / 1e6,
                tokens=tokens, tokens_per_correct=tokens / correct if tokens is not None and correct else None,
                tool_attempts=tools, tool_success=sum(r["successful_tools"] for r in rows) / tools if tools else None,
                failures=dict(Counter(r['cause'] for r in rows if r.get('cause'))))


def compare(before, after, live=False):
    if not before or len(before) != len(after):
        raise ValueError("Missing paired trials")
    by_level = {}
    for index, (old, new) in enumerate(zip(before, after)):
        if old["level"] != new["level"] or old["repeat"] != new["repeat"]:
            raise ValueError("Unmatched trial")
        by_level.setdefault(old["level"], []).append(index)
    report = {}
    for level, indices in by_level.items():
        baseline, candidate = [summarize([group[i] for i in indices]) for group in (before, after)]
        regressions = [metric for metric in ("completion", "accuracy") if candidate[metric] < baseline[metric]]
        if any(before[i]["correct"] and not after[i]["correct"] for i in indices):
            regressions.append("lost_correct_pair")
        for metric in ("median_ms", "p95_ms", "tokens_per_correct", "tool_success"):
            a, b = baseline[metric], candidate[metric]
            if a is not None and b is None:
                regressions.append("missing_" + metric)
            elif a is not None and ((b < a) if metric == "tool_success" else (b > a * (1.2 if metric.endswith("_ms") else 1))):
                regressions.append(metric)
        quality_ok = candidate['correct'] == len(indices)
        goals = {}
        if live:
            goals["latency"] = candidate["median_ms"] <= LEVELS[level] if quality_ok and level in LEVELS else None
            goals["tools"] = candidate["tool_success"] >= .98 if candidate["tool_success"] is not None else None
        report[level] = dict(before=baseline, after=candidate, regressions=regressions, quality_passed=quality_ok, targets_met=goals)
    return report


def run(args):
    trials = list(schedule(args.repeats, args.seed, args.ultra))
    warmup = list(schedule(24, 0, args.ultra))
    sources, runs = [], []
    for root in (args.baseline.resolve(), args.candidate.resolve()):
        def git(*opts):
            return subprocess.check_output(["git", *opts], cwd=root, text=True).strip()
        revision = git("rev-parse", "HEAD")
        with tempfile.TemporaryDirectory() as path:
            command, hashes, bridge = compile_host(root, Path(path), args.dependencies.resolve())
            measured = host_batch(command, warmup + trials)[len(warmup):]
        if len(measured) != len(trials) or any(row["level"] != task["level"] for row, (task, _) in zip(measured, trials)):
            raise ValueError("Host trial count or order changed")
        for row, (task, _) in zip(measured, trials):
            row["repeat"] = task["repeat"]
            row["cause"] = None if row["completed"] and row["correct"] else "policy_or_packet"
        runs.append(measured)
        sources.append(dict(base_commit=revision, source_sha256=hashes, bridge_sha256=bridge,
                            inputs_modified=bool(git("status", "--porcelain", "--", *hashes))))
    report = dict(schema="engine16.1", seed=args.seed, warmup_per_level=24, sources=sources,
                  trial_sha256=digest(Path(__file__).with_name("IntelligenceTrial.kt").read_bytes()),
                  runner_sha256=digest(Path(__file__).read_bytes()),
                  schedule_sha256=digest(json.dumps(trials).encode()),
                  host_scope="JVM admission, restore, research packet integrity and optional ULTRA handoff with fixture drafts. No device, provider or tool dispatch.",
                  host=compare(*runs), allocations={})
    for level in report["host"]:
        report["allocations"][level] = [
            {k: v for k, v in next(r for r in rows if r["level"] == level).items()
             if k in ("searches", "reads", "parallelism", "answer_ceiling", "review_ceiling",
                      "review_passes", "plan", "optional_deadline_ms")} for rows in runs]
    if args.adapter:
        adapter = args.adapter.resolve()
        adapter_digest = digest(adapter.read_bytes())
        paired = [[], []]
        order = random.Random(args.seed)
        for i, (task, answer) in enumerate(trials):
            for side in order.sample([0, 1], 2):
                row = runs[side][i]
                request = dict(**task, build=sources[side], packet=row['packet'],
                               allocation=report['allocations'][row['level']][side],
                               instruction="Answer with the integer only.")
                result = run_adapter(adapter, request, answer)
                paired[side].append(dict(result, level=row['level'], repeat=task['repeat']))
        if digest(adapter.read_bytes()) != adapter_digest:
            raise ValueError("Adapter changed during measurement")
        report['adapter'] = dict(scope="External adapter wall time including process startup. Fixture-based integer extraction.",
                                 sha256=adapter_digest, levels=compare(*paired, live=True))
        report['adapter']['totals'] = [summarize(group) for group in paired]
        tokens = report['adapter']['totals'][1]['tokens']
        exact = all(level['quality_passed'] for level in report['adapter']['levels'].values())
        report['adapter']['matched_suite_within_40000_tokens'] = tokens <= 40000 if exact and tokens is not None else None
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--baseline', type=Path, required=True, help='Separate Git checkout of the comparison build')
    parser.add_argument('--candidate', type=Path, default=ROOT)
    parser.add_argument('--dependencies', type=Path, required=True, help='Directory with pinned JVM dependencies')
    parser.add_argument('--adapter', type=Path, help='Explicitly run a trusted local executable for live measurements')
    parser.add_argument('--repeats', type=int, default=40)
    parser.add_argument('--seed', type=int, default=16)
    parser.add_argument('--ultra', action='store_true')
    parser.add_argument('--fail-on-regression', action='store_true')
    options = parser.parse_args()
    if not 1 <= options.repeats <= 100:
        parser.error("Use 1 to 100 repetitions")
    report = run(options)
    print(json.dumps(report, indent=2))
    levels = [*report['host'].values(), *report.get('adapter', {}).get('levels', {}).values()]
    if options.fail_on_regression and any(level['regressions'] or not level['quality_passed'] for level in levels):
        raise SystemExit(1)
