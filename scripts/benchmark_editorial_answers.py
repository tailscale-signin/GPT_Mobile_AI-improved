"""Run offline on one Android diagnostic ZIP. Prints aggregate metrics without chat text or URLs."""
import argparse
from collections import defaultdict
import hashlib
import json
import re
from urllib.parse import urlsplit
from zipfile import ZipFile

TARGET_SECONDS = {"Instant": 3, "Fast": 6, "High": 12, "Extra High": 20, "PRO": 30, "Ultra": 60}
EFFORT = {"INSTANT": "Instant", "FAST": "Fast", "BALANCED": "High", "DEEP": "Extra High", "PRO": "PRO", "ULTRA": "Ultra"}
MODE = re.compile(r"^(Extra High|High|Instant|Fast|PRO|Ultra)(?: mode)? · ")
CITATION = re.compile(r"(?<!!)\[[^\]\n]{1,180}]\((https?://[^\s()]+)\)")
LIMIT = 128 * 1024 * 1024


def rows(archive, name):
    path = name + ".jsonl"
    if path not in archive.namelist():
        return
    if archive.getinfo(path).file_size > LIMIT:
        raise ValueError(f"{name} exceeds the offline benchmark size limit")
    parts = defaultdict(dict)
    with archive.open(path) as data:
        for line in data:
            row = json.loads(line)
            if row.get("kind") == "diagnostic_record_chunk":
                key = row["recordSha256"]
                chunks = parts[key]
                chunks[row["chunkIndex"]] = row["content"]
                if len(chunks) != row["chunkCount"]:
                    continue
                raw = "".join(chunks[i] for i in range(len(chunks)))
                if hashlib.sha256(raw.encode()).hexdigest() != key:
                    raise ValueError(f"Invalid chunk digest in {name}")
                row = json.loads(raw)
                del parts[key]
            if "fields" in row:
                yield row["fields"]
            elif "line" in row:
                yield row
    if parts:
        raise ValueError(f"Incomplete chunked records in {name}. Supply a complete diagnostic capture.")


def links(text):
    result = {}
    for url in CITATION.findall(text):
        try:
            parsed = urlsplit(url)
            if parsed.hostname and parsed.username is None:
                result[url] = parsed.hostname.removeprefix("www.")
        except ValueError:
            continue
    return result


def benchmark(archive):
    modes, answers = {}, {}
    segments, tools, calls = defaultdict(list), defaultdict(list), defaultdict(list)
    visible = defaultdict(set)
    for msg in rows(archive, "conversation"):
        run = msg.get("current_run_id")
        if not run:
            continue
        answers[run] = msg.get("content") or ""
        for item in msg.get("timeline") or []:
            match = MODE.match(item.get("content") or "")
            if item.get("type") == "NOTICE" and match:
                modes[run] = match[1]
                break
    for item in rows(archive, "answer-segments"):
        segments[item["runId"]].append(item)
    for item in rows(archive, "tool-receipts"):
        tools[item["run_id"]].append(item)
    for item in rows(archive, "invocations"):
        calls[item["parentRunId"]].append(item)
    for entry in rows(archive, "recent-app-logs"):
        line = entry["line"]
        event = re.search(r"(?:ACTUAL_SEARCH_EFFORT|BLOCK_DRAWN_IN_VIEWPORT|PREVIEW_DRAWN_IN_VIEWPORT) · .*", line)
        if not event:
            continue
        fields = dict(re.findall(r"(\w+)=([\w-]+)", event[0]))
        run = fields.get("run")
        if not run:
            continue
        if event[0].startswith("ACTUAL_SEARCH_EFFORT") and fields.get("effort") in EFFORT:
            modes[run] = EFFORT[fields["effort"]]
        elif event[0].startswith("BLOCK_DRAWN") and fields.get("kind") in ("FACT", "TIMELINE"):
            visible[run].add(fields["kind"])
        elif event[0].startswith("PREVIEW_DRAWN") and fields.get("surface") in ("inline", "editorial_hero"):
            visible[run].add("PHOTO")
    for run in rows(archive, "runs"):
        key = run["run_id"]
        mode = modes.get(key)
        reads = [t for t in tools[key] if t["tool_name"] == "read_url"]
        complete = [t for t in reads if t["status"] == "COMPLETED" and not t.get("is_error")]
        parts = sorted(segments[key], key=lambda x: x["sequence"])
        answer = answers.get(key) or "\n".join(s["text"] for s in parts if s.get("fence") == run.get("ownership_fence"))
        cited = links(answer)
        domains = len(set(cited.values()))
        elapsed = None
        if run.get("completed_at") is not None and run.get("started_at") is not None:
            elapsed = run["completed_at"] - run["started_at"]
        advisors = [c for c in calls[key] if c["kind"].startswith("ultra-advisor-")]
        yield {
            "mode": mode,
            "status": run["status"],
            "seconds": elapsed,
            "within_target": elapsed <= TARGET_SECONDS[mode] if elapsed is not None and mode and run["status"] == "COMPLETED" else None,
            "tokens": run.get("total_tokens"),
            "reads": len(complete),
            "attempts": len(reads),
            "cited_hosts": domains if answer else None,
            "review_source_diversity": bool(mode in ("Extra High", "PRO", "Ultra") and len(complete) >= 3 and domains < 2) if answer else None,
            "advisors": len(advisors),
            "advisors_completed": sum(c["status"] == "COMPLETED" for c in advisors),
            "viewport_receipts": sorted(visible[key]) or None,
        }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive")
    with ZipFile(parser.parse_args().archive) as capture:
        print(json.dumps(list(benchmark(capture)), indent=2))
