"""Offline projection and comparison of revision-pinned GitHub task observations."""
from collections import Counter
from hashlib import sha256
import json
import re
from zipfile import ZipFile

SCHEMA = "github.routing-replay.v1"
FAILURE_SCHEMA = "github.routing-replay.v2"
SCHEMAS = {SCHEMA, FAILURE_SCHEMA}
SHA = re.compile("[0-9a-f]{40}")
DIGEST = re.compile("[0-9a-f]{64}")
POLICIES = {"recorded", "legacy", "shadow", "active", "read-each-range", "reuse-pinned-range"}
ROUTES = {"cached-range", "lookup", "reviewer", "other"}
FAILURE_CATEGORIES = {"transport", "permission", "quota", "budget", "validation", "verification", "unknown-outcome"}
FAILURE_STAGES = {"admission", "discovery", "read", "mutation", "verification", "publication"}
FAILURE_OUTCOMES = {"blocked", "partial", "failed", "recovered"}
FAILURE_ACTIONS = {"retry-read", "request-authorization", "resume-checkpoint", "inspect-failure", "reconcile-remote-state", "stop"}
LIMIT = 4096


def canonical(value):
    return json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode()


def natural(value):
    return type(value) is int and 0 <= value <= 2**63 - 1


def check(condition, message):
    if not condition:
        raise ValueError(message)


def logical_rows(archive, name):
    """The app writes the chunks of one logical row contiguously in a single part."""
    pending = []
    digest = None
    offset = 0
    count = characters = None
    with archive.open(name) as stream:
        for line in stream:
            row = json.loads(line)
            check(isinstance(row, dict), "Malformed staged row")
            if row.get("kind") != "diagnostic_record_chunk":
                check(not pending, "Incomplete staged row")
                yield row
                continue
            content = row["content"].encode("utf-8")
            current = row["recordSha256"]
            chunk_count, record_characters = row["chunkCount"], row["recordCharacters"]
            check(type(chunk_count) is int and chunk_count > len(pending)
                  and type(record_characters) is int and record_characters > offset
                  and type(row["chunkIndex"]) is int and row["chunkIndex"] == len(pending)
                  and type(row["offsetUtf16"]) is int and row["offsetUtf16"] == offset
                  and isinstance(current, str) and DIGEST.fullmatch(current)
                  and row["recordId"] == "sha256:" + current
                  and (not pending or (current, chunk_count, record_characters) == (digest, count, characters))
                  and row["chunkSha256"] == sha256(content).hexdigest(), "Invalid staged row chunk")
            digest, count, characters = current, chunk_count, record_characters
            pending.append(content)
            offset += len(row["content"].encode("utf-16-le")) // 2
            check(offset <= characters, "Invalid staged row chunk")
            if len(pending) == count:
                data = b"".join(pending)
                check(characters == offset and sha256(data).hexdigest() == digest, "Invalid staged row digest")
                row = json.loads(data)
                check(isinstance(row, dict), "Malformed staged row")
                yield row
                pending.clear()
                offset = 0
    check(not pending, "Incomplete staged row")


def workspace_payloads(rows):
    """Restore only digest-verified references to earlier rows in this archive part."""
    originals = {}

    def resolve(reference):
        check(isinstance(reference, dict)
              and reference.get("schema") == "gptmobile.workspace-payload-reference.v1"
              and reference.get("table") == "workspace_records",
              "Invalid workspace payload reference")
        row_id = reference.get("rowId")
        check(type(row_id) is int and row_id in originals, "Workspace reference requires an earlier row in this part")
        pointer = reference.get("pointer")
        check(isinstance(pointer, str) and not re.search(r"~(?![01])", pointer), "Invalid workspace JSON pointer")
        parts = pointer.split("/")
        check(parts[:3] == ["", "fields", "payload"] and len(parts) in (3, 4), "Invalid workspace JSON pointer")
        value = originals[row_id]
        if len(parts) == 4:
            key = parts[3].replace("~1", "/").replace("~0", "~")
            check(isinstance(value, dict) and key in value, "Workspace body reference is unavailable")
            value = value[key]
        check(sha256(json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode()).hexdigest()
              == reference.get("redactedJsonSha256"), "Workspace payload reference digest mismatch")
        return value

    for record in rows:
        if record.get("kind") == "database_capture_coverage":
            check("rowId" not in record and "fields" not in record, "Conflicting workspace coverage record")
            continue
        fields = record.get("fields", {})
        payload = fields.get("payload")
        if "payload_ref" in fields:
            check("payload" not in fields and "payload_body_refs" not in fields, "Conflicting workspace payload representation")
            payload = resolve(fields["payload_ref"])
        if "payload_body_refs" in fields:
            references = fields["payload_body_refs"]
            check(isinstance(payload, dict) and isinstance(references, dict) and 0 < len(references) <= 32,
                  "Malformed workspace body references")
            check(not (payload.keys() & references.keys()), "Workspace body reference overwrites current evidence")
            payload = dict(payload)
            for key, reference in references.items():
                payload[key] = resolve(reference)
        row_id = record.get("rowId")
        check(type(row_id) is int and row_id not in originals, "Duplicate or invalid workspace row identity")
        originals[row_id] = payload
        yield record, payload


def staged_runs(path, revision):
    """Read only the original checked capture stages, replacing all task, argument and receipt identities."""
    from replay_conversation_debug import load_snapshot, STAGED_SCHEMA

    manifest = load_snapshot(path)
    check(manifest.get("schema") == STAGED_SCHEMA, "Select one original staged diagnostic archive")
    check(isinstance(revision, str) and SHA.fullmatch(revision), "A 40-character repository revision is required")
    evidence, checkpoints, calls, runs = {}, {}, {}, {}
    ambiguous_checkpoints = set()
    with ZipFile(path) as archive:
        check({"workspace.jsonl", "tool-receipts.jsonl", "runs.jsonl"} <= set(archive.namelist()), "Required diagnostic stages are missing")
        workspace = [r for r in logical_rows(archive, "workspace.jsonl") if r.get("table") == "workspace_records"]
        for record, p in workspace_payloads(workspace):
            f = record.get("fields", {})
            if f.get("kind") not in {"github_evidence", "synthesis_checkpoint"}:
                continue
            if not isinstance(p, dict):
                continue
            run = f.get("runId")
            if p.get("schema") == "github.evidence.v1" and isinstance(p.get("call_id"), str) and p.get("source_run_id", run) == run:
                key = (run, p["call_id"])
                check(key not in evidence or evidence[key] == p, "Conflicting evidence for the same invocation")
                evidence[key] = p
            if p.get("acceptance_ledger", {}).get("requirements") and natural(f.get("updatedAt")):
                if run not in checkpoints or f["updatedAt"] > checkpoints[run][0]:
                    checkpoints[run] = (f["updatedAt"], p)
                    ambiguous_checkpoints.discard(run)
                elif f["updatedAt"] == checkpoints[run][0] and p != checkpoints[run][1]:
                    ambiguous_checkpoints.add(run)
        for record in logical_rows(archive, "tool-receipts.jsonl"):
            f = record.get("fields", {})
            if record.get("table") == "tool_events" and isinstance(f.get("call_id"), str):
                calls.setdefault(f.get("run_id"), []).append(f)
        for record in logical_rows(archive, "runs.jsonl"):
            f = record.get("fields", {})
            if record.get("table") == "agent_runs":
                run_id = f.get("run_id")
                check(run_id not in runs or runs[run_id] == f, "Conflicting run accounting")
                runs[run_id] = f
    output = []
    for run, (_, checkpoint) in checkpoints.items():
        if run not in calls or run not in runs:
            continue
        check(run not in ambiguous_checkpoints, "Conflicting latest acceptance checkpoints")
        identities, witnesses, projected = {}, {}, []
        for event in sorted(calls[run], key=lambda e: e["sequence"]):
            receipt = evidence.get((run, event["call_id"]), {})
            bound = receipt.get("binding") == checkpoint.get("binding") and bool(checkpoint.get("binding"))
            args = receipt.get("arguments", {})
            scoped = bound and receipt.get("trusted") is True and receipt.get("verification_eligible") is True and receipt.get("success") is True
            pinned = scoped and receipt.get("immutable") is True and args.get("commit_sha") == revision and receipt.get("source_head_sha") in (None, revision)
            fingerprint = canonical([event.get("model_tool_name"), event.get("arguments"), receipt.get("repository"), receipt.get("epoch")])
            key = identities.setdefault(fingerprint, len(identities) + 1)
            start, end = event.get("started_at"), event.get("completed_at")
            elapsed = end - start if natural(start) and natural(end) and end >= start else None
            digest = receipt.get("source_result_sha256")
            receipt_id = receipt.get("receipt_id")
            verified_pin = bool(pinned and receipt.get("remote_mutation") is False
                                and isinstance(receipt_id, str) and receipt_id
                                and isinstance(digest, str) and DIGEST.fullmatch(digest))
            if verified_pin:
                check(receipt_id not in witnesses, "Duplicate pinned receipt identity")
                witnesses[receipt_id] = len(projected)
            route = "cached-range" if receipt.get("evidence_origin") == "CACHED" and verified_pin else "lookup" if scoped and receipt.get("remote_mutation") is False else "other"
            projected.append(dict(key=key, route=route, elapsedMs=elapsed, result=digest if verified_pin else None))
        if not witnesses:
            continue
        ledger = checkpoint["acceptance_ledger"]
        task = ledger.get("request_digest") or checkpoint.get("request_digest")
        if not isinstance(task, str) or not DIGEST.fullmatch(task):
            continue
        requirements = []
        for row in ledger["requirements"]:
            if row.get("required") is False:
                continue
            ids = row.get("receipt_ids", [])
            proof = [witnesses[i] for i in ids] if (isinstance(ids, list) and ids
                    and all(isinstance(i, str) and i in witnesses for i in ids)) else []
            requirements.append(dict(key=sha256(canonical([task, row["id"]])).hexdigest(),
                                     witnesses=proof if row.get("state") == "PASS" else []))
        run_info = runs[run]
        elapsed = [run_info.get(k) for k in ("started_at", "completed_at")]
        total = run_info.get("total_tokens")
        # A missing total may include estimates, partial provider usage, or unmetered helper calls.
        mode = checkpoint.get("next_action_decision", {}).get("mode")
        policy = mode.lower() if mode in ("ACTIVE", "LEGACY", "SHADOW") else "recorded"
        record = dict(policy=policy, calls=projected, requirements=requirements,
                      completionVerified=checkpoint.get("completion_verified") is True and ledger.get("completion_verified") is True,
                      elapsedMs=elapsed[1] - elapsed[0] if all(map(natural, elapsed)) and elapsed[1] >= elapsed[0] else None,
                      tokens=total if natural(total) else None)
        output.append(dict(schema=SCHEMA, revision=revision, task=task, runs=[record]))
    check(output, "No bound task with pinned receipts, a verifier ledger and run accounting was found")
    return output


def validate(trace):
    check(isinstance(trace, dict) and set(trace) == {"schema", "revision", "task", "runs"}
          and trace["schema"] in SCHEMAS and SHA.fullmatch(trace["revision"]) and DIGEST.fullmatch(trace["task"]), "Invalid replay identity")
    check(isinstance(trace["runs"], list) and 1 <= len(trace["runs"]) <= 64, "Invalid replay run count")
    criteria = None
    for run in trace["runs"]:
        expected = {"policy", "calls", "requirements", "elapsedMs", "tokens", "completionVerified"}
        if trace["schema"] == FAILURE_SCHEMA:
            expected.add("failures")
        check(isinstance(run, dict) and set(run) == expected
              and type(run["completionVerified"]) is bool and run["policy"] in POLICIES and all(v is None or natural(v) for v in (run["elapsedMs"], run["tokens"])), "Invalid measured run")
        calls = run["calls"]
        check(isinstance(calls, list) and len(calls) <= LIMIT, "Invalid call count")
        for call in calls:
            check(isinstance(call, dict) and set(call) == {"key", "route", "elapsedMs", "result"} and natural(call["key"])
                  and call["route"] in ROUTES and (call["elapsedMs"] is None or natural(call["elapsedMs"]))
                  and (call["result"] is None or DIGEST.fullmatch(call["result"])), "Invalid call observation")
        rows = run["requirements"]
        check(isinstance(rows, list) and 1 <= len(rows) <= LIMIT, "Invalid obligation count")
        for row in rows:
            check(isinstance(row, dict) and set(row) == {"key", "witnesses"} and DIGEST.fullmatch(row["key"])
                  and isinstance(row["witnesses"], list) and len(row["witnesses"]) <= LIMIT
                  and all(natural(i) and i < len(calls) and calls[i]["result"] is not None for i in row["witnesses"]), "Invalid verified evidence")
        keys = {row["key"] for row in rows}
        check(len(keys) == len(rows) and criteria in (None, keys), "Different or duplicated task obligations")
        criteria = keys
        if trace["schema"] == FAILURE_SCHEMA:
            failures = run["failures"]
            check(isinstance(failures, list) and len(failures) <= LIMIT, "Invalid failure count")
            failure_keys = set()
            for failure in failures:
                check(isinstance(failure, dict) and set(failure) == {
                    "key", "category", "stage", "outcome", "receipt", "replayAllowed", "nextAction"
                } and isinstance(failure["key"], str) and DIGEST.fullmatch(failure["key"])
                  and failure["category"] in FAILURE_CATEGORIES and failure["stage"] in FAILURE_STAGES
                  and failure["outcome"] in FAILURE_OUTCOMES and isinstance(failure["receipt"], str)
                  and DIGEST.fullmatch(failure["receipt"]) and type(failure["replayAllowed"]) is bool
                  and failure["nextAction"] in FAILURE_ACTIONS, "Invalid failure observation")
                check(failure["key"] not in failure_keys, "Duplicated failure observation")
                failure_keys.add(failure["key"])
                if failure["category"] == "unknown-outcome":
                    check(not failure["replayAllowed"] and failure["nextAction"] == "reconcile-remote-state",
                          "Unknown outcomes require remote reconciliation")
                if failure["replayAllowed"]:
                    check(failure["category"] == "transport" and failure["stage"] == "read"
                          and failure["nextAction"] == "retry-read", "Only an observed read transport failure may be replayed")


def compare(trace):
    validate(trace)
    results = []
    for run in trace["runs"]:
        counts = Counter(c["key"] for c in run["calls"] if c["route"] == "lookup")
        verified = sum(bool(r["witnesses"]) for r in run["requirements"])
        completed = run["completionVerified"] and verified == len(run["requirements"])
        result = dict(policy=run["policy"], requirements=len(run["requirements"]),
                      verifiedRequirements=verified, completedTask=completed,
                      tokensPerCompletedTask=run["tokens"] if completed else None,
                      calls=len(run["calls"]), repeatedLookups=sum(n - 1 for n in counts.values()),
                      cachedReads=sum(c["route"] == "cached-range" for c in run["calls"]),
                      tokens=run["tokens"], elapsedMs=run["elapsedMs"])
        if trace["schema"] == FAILURE_SCHEMA:
            failures = run["failures"]
            result.update(
                failures=len(failures),
                unresolvedFailures=sum(f["outcome"] != "recovered" for f in failures),
                replayableFailures=sum(f["replayAllowed"] for f in failures),
                failureCategories=dict(sorted(Counter(f["category"] for f in failures).items())),
                nextActions=dict(sorted(Counter(f["nextAction"] for f in failures).items()))
            )
        results.append(result)
    version = "v2" if trace["schema"] == FAILURE_SCHEMA else "v1"
    return dict(schema=f"github.routing-comparison.{version}", revision=trace["revision"], task=trace["task"], runs=results)


def load_traces(path, revision):
    if path.suffix.lower() == ".zip":
        return staged_runs(path, revision)
    check(path.stat().st_size <= 8 * 1024 * 1024, "Replay file is too large")
    trace = json.loads(path.read_bytes())
    validate(trace)
    if revision:
        check(revision == trace["revision"], "Requested revision differs from replay")
    return [trace]


def replay(paths, revision=None, project=False):
    grouped = {}
    for path in paths:
        for trace in load_traces(path, revision):
            key = (trace["revision"], trace["task"])
            if key in grouped:
                check(grouped[key]["schema"] == trace["schema"], "Compare only one replay schema for a task")
                grouped[key]["runs"].extend(trace["runs"])
            else:
                grouped[key] = trace
    if len(paths) > 1:
        check(len(grouped) == 1, "Compare only the same task and repository revision")
    for trace in grouped.values():
        validate(trace)
    values = [t if project else compare(t) for t in grouped.values()]
    return values[0] if len(values) == 1 else values
