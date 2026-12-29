"""Read local single-run diagnostic ZIPs. Print counts only, never prompts, tools' arguments or IDs."""
import argparse
from collections import defaultdict
import hashlib
import json
from zipfile import ZipFile


def rows(bundle, section):
    chunks = defaultdict(list)
    entry = bundle.getinfo(section + ".jsonl")
    if entry.file_size > 128 * 1024 * 1024:
        raise ValueError("Export section exceeds local reader size")
    with bundle.open(entry) as stream:
        for line in stream:
            record = json.loads(line)
            if record.get("kind") == "diagnostic_record_chunk":
                chunks[record["recordId"]].append(record)
            elif "fields" in record:
                yield record["fields"]
    for parts in chunks.values():
        parts.sort(key=lambda p: p["chunkIndex"])
        if len(parts) != parts[0]["chunkCount"] or any(
            i != part["chunkIndex"] or hashlib.sha256(part["content"].encode()).hexdigest() != part["chunkSha256"]
            for i, part in enumerate(parts)
        ):
            raise ValueError("Missing or corrupt diagnostic fragment")
        data = "".join(p["content"] for p in parts)
        if hashlib.sha256(data.encode()).hexdigest() != parts[0]["recordSha256"]:
            raise ValueError("Diagnostic record checksum mismatch")
        record = json.loads(data)
        if "fields" in record:
            yield record["fields"]


def measured_cache(primary):
    samples = []
    for invocation in primary:
        evidence = invocation.get("usageEvidenceJson") or {}
        if isinstance(evidence, str):
            evidence = json.loads(evidence)
        cached = evidence.get("cached_input_tokens")
        total = (evidence.get("input") or {}).get("selected")
        if type(cached) is int and type(total) is int and 0 <= cached <= total and total > 0:
            samples.append((cached, total))
    fraction = None
    if samples and len(samples) == len(primary):
        fraction = sum(cached for cached, _ in samples) / sum(total for _, total in samples)
    return len(samples), fraction


def report_observed(receipt, cohort):
    if receipt.get("schema") != "github.evidence.v1" or receipt.get("tool", "").split("__")[0] not in ("github_issue", "github"):
        return None
    if receipt.get("binding") != cohort.get("binding") or receipt.get("repository") != cohort.get("repository"):
        return None
    if not all(receipt.get(flag) is True for flag in ("trusted", "success", "verification_eligible")):
        return None
    if receipt.get("repository_role") == "READ_SOURCE":
        return None
    args = receipt.get("arguments") or {}
    if args.get("action") not in ("context", "issue_context"):
        return None
    result = receipt.get("result") or {}
    if not isinstance(result, dict):
        return None
    data = result.get("data", result)
    issue = data.get("issue") or {} if isinstance(data, dict) else {}
    if not isinstance(issue, dict) or "pull_request" in issue or "body" not in issue or issue.get("number") != args.get("issue_number"):
        return None
    if issue["body"] is not None and not isinstance(issue["body"], str):
        return None
    if any(row.get(key) for row in (result, data, issue) for key in ("truncated", "observationTruncated", "body_truncated")):
        return None
    return issue.get("number")


def verified_outcomes(final, cohort):
    """Use per-issue acceptance phases from the delivered snapshot, never infer them from tool names."""
    if not cohort or final.get("binding") != cohort.get("binding"):
        return None, None
    expected = {group["issue_number"] for group in cohort["groups"]}
    records = [r for r in final["requirements"] if "issue_number" in r]
    if len(records) != len(expected) or {r["issue_number"] for r in records} != expected:
        return None, None
    if any(not r.get("issue_phases") for r in records):
        return None, None
    phases = [{s["stage"] for s in r["issue_phases"] if s.get("state") == "PASS"} for r in records]
    return sum({"CHANGE", "TEST"} <= p for p in phases), sum("CLOSURE" in p for p in phases)


def measure(bundle):
    runs = list(rows(bundle, "runs"))
    if len(runs) != 1:
        raise ValueError("Select one run per diagnostic export")
    run = runs[0]["run_id"]
    calls = [r for r in rows(bundle, "tool-receipts") if r.get("run_id") == run]
    invocations = [r for r in rows(bundle, "invocations") if r.get("parentRunId") == run]
    primary = [r for r in invocations if r.get("kind") == "primary"]
    samples, cached = measured_cache(primary)
    reports, cohorts, evidence = [], [], []
    for row in rows(bundle, "workspace"):
        payload = row.get("payload")
        if row.get("runId") != run or not isinstance(payload, dict):
            continue
        if payload.get("schema") == "github.issue-remediation-cohort.v1":
            cohorts.append(payload)
        elif payload.get("schema") == "github.evidence.v1" and payload.get("source_run_id") == run:
            evidence.append(payload)
        elif payload.get("response_delivered") is True and "requirements" in payload:
            reports.append((row.get("updatedAt", 0), payload))
    snapshots = [r for r in reports if r[1].get("schema") == "github.verification.v1"]
    final = max(snapshots or reports, default=(0, {}), key=lambda s: s[0])[1]
    cohort = cohorts[0] if len(cohorts) == 1 else None
    observed, count = None, None
    if cohort:
        ids = {g["issue_number"] for g in cohort["groups"]}
        count = len(ids)
        observed = len(ids.intersection(report_observed(r, cohort) for r in evidence))
    repaired, closed = verified_outcomes(final, cohort)
    failed = sum(bool(r.get("is_error")) or r.get("status") == "FAILED" for r in calls)
    return {
        "model_calls": len(invocations), "primary_calls": len(primary),
        "claim_extractions": sum(r.get("kind") == "github-claim-extraction" for r in invocations),
        "tool_calls": len(calls), "failed_tools": failed, "failure_fraction": failed / len(calls) if calls else None,
        "discovery_calls": sum(r.get("tool_name") == "discover_available_tools" for r in calls),
        "issues": count, "full_report_receipts": observed,
        "issues_patched_and_tested": repaired,
        "issues_closure_verified": closed,
        "verified_criteria_in_summary": sum(r.get("acceptance_state") == "PASS" for r in final["requirements"]) if final else None,
        "criteria_in_summary": len(final["requirements"]) if final else None,
        "cache_samples": samples, "cached_input_fraction": cached,
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundles", nargs="+")
    for index, path in enumerate(parser.parse_args().bundles, 1):
        try:
            with ZipFile(path) as bundle:
                print(json.dumps({"sample": index, **measure(bundle)}, sort_keys=True))
        except Exception:
            raise SystemExit(f"Sample {index} could not be verified. Use a complete single-run diagnostic ZIP.") from None
