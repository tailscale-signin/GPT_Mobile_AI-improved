#!/usr/bin/env python3
"""Wait for successful required push checks on the exact release commit; never accept skipped checks."""
import argparse
import json
import os
import time
import urllib.request
from urllib.parse import urlsplit, parse_qs
from pathlib import Path
import re

REQUIRED_WORKFLOWS = ('PR Validation', 'Build Android APK', 'Post-merge correctness', 'CodeQL Advanced', 'v0.9.50 Android acceptance')


class IncompleteWorkflowInventory(ValueError):
    """Another poll is required before using this workflow listing."""


def required_workflows(manifest):
    # Full releases may omit a scoped manifest, but never the exact-commit checks.
    configured = manifest.get('requiredWorkflows', [])
    if not isinstance(configured, list) or not all(isinstance(name, str) and name.strip() for name in configured):
        raise ValueError('Invalid required workflow names')
    return list(dict.fromkeys([*REQUIRED_WORKFLOWS, *configured]))


def latest_runs(runs, sha, required, *, main_push=()):
    latest = {}
    for run in runs:
        if run.get("head_sha") != sha or run.get("event") not in {"push", "workflow_dispatch"} or run.get("name") not in required:
            continue
        name = run["name"]
        if name in main_push and (run.get("event") != "push" or run.get("head_branch") != "main"):
            continue
        if name not in latest or (run.get("id", 0), run.get("run_attempt", 1)) > (latest[name].get("id", 0), latest[name].get("run_attempt", 1)):
            latest[name] = run
    return latest


def conclusions(runs, sha, required, *, main_push=()):
    latest = latest_runs(runs, sha, required, main_push=main_push)
    failures = [name for name, run in latest.items() if run.get("status") == "completed" and run.get("conclusion") != "success"]
    pending = [name for name in required if name not in latest or latest[name].get("status") != "completed"]
    return failures, pending


def fetch_runs(repository, sha, token, *, opener=urllib.request.urlopen):
    """Finish every server-issued page; incomplete inventory never satisfies CI."""
    root = f"/repos/{repository}/actions/runs"
    first_url = f"https://api.github.com{root}?head_sha={sha}&per_page=100"
    url, page_number = first_url, 1
    runs = []
    run_ids = set()
    expected_total = None
    while url:
        request = urllib.request.Request(url, headers={"Authorization": "Bearer " + token,
                                                      "Accept": "application/vnd.github+json"})
        with opener(request, timeout=30) as response:
            raw = response.read(8 * 1024 * 1024 + 1)
            if len(raw) > 8 * 1024 * 1024:
                raise ValueError("Workflow page exceeds the response bound")
            document = json.loads(raw)
            page = document.get("workflow_runs")
            total = document.get("total_count")
            if type(total) is not int or total < 0:
                raise ValueError("Invalid workflow inventory total")
            if expected_total is not None and total != expected_total:
                raise IncompleteWorkflowInventory("Workflow inventory total changed during pagination")
            expected_total = total
            if not isinstance(page, list) or len(page) > 100:
                raise ValueError("Invalid workflow page")
            for run in page:
                run_id = run.get("id") if isinstance(run, dict) else None
                if type(run_id) is not int or run_id < 1:
                    raise ValueError("Invalid workflow run identity")
                if run_id in run_ids:
                    raise IncompleteWorkflowInventory("Observed duplicate workflow run during pagination")
                run_ids.add(run_id)
            runs.extend(page)
            matches = re.findall(r'<([^>]+)>;\s*rel="next"', response.headers.get("Link", ""))
            if len(matches) > 1:
                raise ValueError("Ambiguous workflow pagination")
            url = None
            if matches:
                continuation = urlsplit(matches[0])
                next_page = page_number + 1
                # GitHub may advertise its numeric repository route. Use the
                # link only as a page marker and keep the outbound route unchanged.
                if (continuation.scheme != "https" or continuation.netloc != "api.github.com"
                        or (continuation.path != root and not re.fullmatch(
                            r"/repositories/[1-9][0-9]*/actions/runs", continuation.path))
                        or continuation.fragment or next_page > 10
                        or parse_qs(continuation.query, keep_blank_values=True) != {
                            "head_sha": [sha], "per_page": ["100"], "page": [str(next_page)]}):
                    raise ValueError("Untrusted or incomplete workflow continuation")
                page_number = next_page
                url = f"{first_url}&page={page_number}"
            if not url and len(run_ids) != expected_total:
                raise IncompleteWorkflowInventory("Workflow inventory differs from its reported total")
    return runs


def observed_main_workflows(runs, sha, publisher):
    """Include all independently running main CI alongside the mandatory workflow names."""
    return sorted({run["name"] for run in runs if run.get("head_sha") == sha and run.get("event") == "push"
                   and run.get("head_branch") == "main" and run.get("name") and run["name"] != publisher
                   and run.get("conclusion") != "skipped"})


def evidence_document(runs, sha, required, *, main_push=()):
    latest = latest_runs(runs, sha, required, main_push=main_push)
    failed, pending = conclusions(runs, sha, required, main_push=main_push)
    return {"schemaVersion": 1, "sourceSha": sha, "requiredWorkflows": required,
            "status": "FAILED" if failed else "PENDING" if pending else "PASSED",
            "failed": failed, "pending": pending,
            "workflows": [{"name": name, "headSha": run.get("head_sha"), "runId": run.get("id"),
                           "attempt": run.get("run_attempt", 1), "status": run.get("status"),
                           "conclusion": run.get("conclusion"), "url": run.get("html_url")}
                          for name, run in latest.items()]}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--sha", required=True)
    p.add_argument("--repository", required=True)
    p.add_argument("--timeout", type=int, default=3600)
    p.add_argument("--output", type=Path, default=Path("build/reports/release-checks.json"))
    p.add_argument("--require-main-push", action="append", default=[], metavar="WORKFLOW",
                   help="Require a successful independent push run on main for this workflow.")
    p.add_argument("--all-main-checks", action="store_true", help="Require every independently running main push workflow.")
    args = p.parse_args()
    scope = Path("release-scope.json")
    required = required_workflows(json.loads(scope.read_text()) if scope.exists() else {})
    required = list(dict.fromkeys([*required, *args.require_main_push]))
    if not re.fullmatch(r"[0-9a-f]{40}", args.sha) or not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", args.repository):
        p.error("A repository identity and full immutable source SHA are required")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    end = time.monotonic() + args.timeout
    while time.monotonic() < end:
        try:
            runs = fetch_runs(args.repository, args.sha, os.environ["GH_TOKEN"])
        except IncompleteWorkflowInventory as error:
            document = evidence_document([], args.sha, required)
            document["inventoryError"] = str(error)
            args.output.write_text(json.dumps(document, indent=2) + "\n")
            print(f"Waiting for a complete workflow inventory: {error}", flush=True)
            time.sleep(30)
            continue
        observed = observed_main_workflows(runs, args.sha, os.environ.get("GITHUB_WORKFLOW")) if args.all_main_checks else []
        workflows = list(dict.fromkeys([*required, *observed]))
        main_push = [*args.require_main_push, *observed]
        document = evidence_document(runs, args.sha, workflows, main_push=main_push)
        args.output.write_text(json.dumps(document, indent=2) + "\n")
        failed, pending = document["failed"], document["pending"]
        if failed:
            raise SystemExit("Required exact-commit checks failed: " + ", ".join(failed))
        if not pending:
            print("All required checks passed on " + args.sha)
            return
        print("Waiting for: " + ", ".join(pending), flush=True)
        time.sleep(30)
    raise SystemExit("Timed out waiting for exact-commit checks")


if __name__ == "__main__":
    main()
