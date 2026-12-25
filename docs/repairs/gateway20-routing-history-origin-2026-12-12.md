# Engineering routes, history and JVM source tracing

## Select a model for a new job

Existing clients keep their selected execution binding. To compare two approved bindings, call `POST /gateway/engineering/route-preview` with a normal validated job under `request` and this policy shape under `policy`.

```json
{
  "mode": "OBSERVE",
  "task_class": "ROUTINE_CLASSIFICATION",
  "baseline": {"qualification_id": "baseline-trial", "binding_id": "selected-binding"},
  "candidate": {"qualification_id": "candidate-trial", "binding_id": "approved-alternative"}
}
```

Supply the actual owner-bound IDs. Use a new, revision-pinned, session-only request. A routine classification requires read scope. Set `task_class` to `ARCHITECTURE` for a plan. Neither path can move a conversation or authorize a write.

The Gateway reloads both trials and checks binding revisions, access, matched cases, capture identity and the engineering qualification gate. A faster candidate must reduce both elapsed time and token use. An architecture candidate must increase the measured engineering score. A regression in a single measured dimension, a lost first-attempt success or a higher repair count prevents promotion.

`BASELINE` and `OBSERVE` keep the original binding and return the comparison. Only `ENFORCE` can select the candidate. Copy the selected model, profile UID and binding ID to the job's `model`, `profile_id` and `execution_binding_id`. Send the original policy and returned `decision_digest` under `route_receipt` to `POST /gateway/engineering/jobs`. All remaining job fields must stay unchanged. The server checks again before admission. Retry an uncertain admission with the same request identity so an accepted job can be recovered even after a trial expires.

## Search saved work

Use `GET /gateway/engineering/history` with optional `query`, `repository`, `state`, `limit` (1–50) and `cursor`. Search treats wildcard characters literally. The response contains navigation metadata. Follow `next_cursor` with the same owner and filters while `has_more` is true. A page can be empty when the first 100 examined jobs contain no match. Opening the job still requires authorization.

## Inspect a JVM origin

Use the authenticated code graph with a repository, exact commit and full JVM method descriptor. The `build_origin` action reports the verified build, source location, bytecode digest and any compiler synthesis or bridge markers. The `runtime_origin` action also requires integer `run_id`, `run_attempt` and `job_id`. It checks the completed run and job, then searches a bounded redacted excerpt for the class, method, file and valid line. Overloads, missing source positions and unmatched frames return `UNAVAILABLE`. Treat observed lines as log evidence only. The operation never sets `execution_verified` to true.

## Validation boundary

The host tests use controlled captures, archives and HTTP responses. Rerun the three test files named `test_gateway_engineering_rollout.py`, `test_gateway_engineering_history.py` and `test_gateway_jvm_origin.py` with `python3 gateway/check_gateway.py` as part of the Gateway suite. The ledger also records independent checks of the existing workspace, worker isolation, ownership and saved-task paths. Live provider trials, Android termination and release signing require separate qualification.

## Clone a selected directory tree

Use the existing `clone_repository` request with `source_commit_sha`, `clone_mode` set to `blobless`, and optionally `sparse_directories` such as `["app/src/main", "gateway/v14"]`. Omit the directory list to materialize the full current tree while deferring historical blobs. Cone checkout includes files in the root and ancestors. Use up to 32 literal, non-overlapping directories. Git must support filtered fetch, cone checkout and verification with lazy fetching disabled.

The Gateway verifies the exact remote, revision, tree, initially missing objects, checked-out index and filter configuration. An ignored filter blocks success even if the server already transferred the full contents. The initial deferred object count measures objects before checkout and does not estimate bytes saved. Select a full clone for LFS materialization and history imports.

## Inspect GitHub work with fewer model calls

From an authorized engineering workspace, request `github_surface` with `operation` set to `capabilities`. The response describes individual reads and five read-only workflows. Each workflow checks the Gateway REST version pin, repository identity and applicable feature settings. It then runs up to four data pages without another inference call. Use the same task, head, workflow parameters and capture ID to continue. Follow the returned step parameters and capture ID for the detailed records.

| Workflow | Required number | Collections |
| --- | --- | --- |
| `issue_review` | `issue_number` | Blocked by, blocking, project memberships |
| `pull_request_review` | `pull_request_number` | Repository projects and pull request project items |
| `discussion_review` | `discussion_number` | Discussions and comments |
| `milestone_review` | `milestone_number` | Milestones and associated issues or pull requests |
| `delivery_inventory` | None | Environments, deployments and packages |

Use `discussion_replies` with `comment_id` or `package_versions` with `package_id` from an existing page. Provide the originating `parent_capture_id`, the cursor used to obtain that parent page as `parent_page_cursor` when applicable, and a distinct capture ID for the child collection. Repository and parent mismatches block the read. None of these inspections create, change or delete provider data. A complete page sequence describes the observed results and grants no completion or release authority.
