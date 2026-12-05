# Diagnostic audit: runtime and presentation work

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`
- Parent PR: #2651
- Base branch: `feature/windows-native-benchmark-kit`
- Base revision: `f9e3dd5e9a18f3ed8ac92cb489fa3ead49794ffc`
- Working branch: `work/audit30-runtime`
- Intent: complete audit items 24–29 through the existing route, protected diagnostic,
  output lineage, report rendering and microphone ownership boundaries.

The diagnostic capture predates this revision. Existing production repairs are
preserved; code and behavior tests determine remaining gaps. Host tests do not
qualify physical microphone, native inference or release-device rendering.

## Implementation and validation

The parent integration owns generated source navigation, complete CI, merge and
publication. These changes preserve the latest branch's existing fixes and add
the remaining production behavior at their current boundaries.

### 24: Actual Gateway ownership

The route is visible without opening its detail disclosure. Unsupported profiles
remain on the configured client route. A Gateway label or preference cannot
establish authorship: retained job identity and dispatch are required. Existing
capability negotiation and uncertain-submission reconciliation remain in place.

### 25: Complete criterion links and reachable continuations

Protected export validates the complete source SHA and current row authorization
before emitting independent criterion records. A compact criterion index has its
own 256 KiB / 16-page limit. Receipt and pending-dependency references are derived
directly from the raw authenticated ledger, hashing identifiers incrementally so
long dependency arrays cannot lose a tail in the summary's scalar budget. Their
counts and compact hash prefixes must agree with the validated criterion index.

Reference pages retain all admitted digests. An independent 256 KiB inline limit
falls back to a typed source pointer; at most 1,024 criterion manifests and 256
recovery roots are retained in memory. Any index or root limit preserves one
generic diagnostic index/root continuation instead of discarding the rest. It
retains criterion identities/states/references/readiness and the permitted recovery
roots; history, exchanges, drafts and unrelated fields remain excluded. Every child
record binds its parent row, record identity and source SHA; the export cursor
advances only after the children and parent are committed together.

The continuation is reachable through **Workspaces > Evidence > Read diagnostic
continuation**. The user selects the original conversation and pastes the exported
reference record. The reader resolves that exact row, validates current
conversation authorization and unchanged source metadata before and after reading,
redacts active configured credentials on the complete selected value, and returns
at most 4,096 characters. Later pages must match the first returned representation's
digest as well as the original source digest, so changing redaction policy cannot
splice incompatible pages. Switching conversations clears the prior view.

The ordinary protected source cap remains 1,500,000 bytes. Raw checkpoint/history
omission stays explicit; source continuations require the still-retained,
authorized original and do not grant execution permission. They are not a claim
that omitted original bytes were included in the archive or that a diagnostic ZIP
alone is a resumable execution checkpoint.

Regressions cover a 1.3 MB checkpoint with 133 criteria; 137 criteria with 12 receipt
references each and 40 dependencies; 100 dependency IDs of 1,024 characters each;
inline-reference overflow; 333 criteria plus 257 recovery roots; private cursor
reconstruction; forged/missing pages, pointers and hashes; credential redaction
across a page boundary; changed source, authorization and redaction policy. The
Room regression uses the same request and row lookup as the production UI; the
Compose regression exercises user paging and conversation changes.

### 26: Authorized reuse inside one export

Latest-state and workspace stages share one export-owned, frozen-policy cache of
encoded, content-redacted output and fixed-vocabulary/hash indices. It retains at
most 512 KiB (128 KiB under the existing reduced-memory mode) and 16 entries.
Chat/row identity, byte policy, plaintext hash and every encrypted chunk revision
bind a cache key; fresh authorization and storage revisions are checked on reuse.
Each row still consumes its own projection budget. New or resumed exports do not
share the cache, and completion, memory pressure or authority loss clears it.

Host tests measure avoided decryption calls and refusal controls. They establish
neither a device allocation reduction nor an end-to-end export speedup; the
suggested 50% workspace-stage target still requires a controlled device benchmark.

### 27: Output origin survives copy/export

Actual assistant clipboard and file-export paths now preserve the selected
revision's source-checked run, fence, route and part origin/invocation metadata.
The exact copied/exported bytes are fingerprinted. Historical revisions cannot
borrow a current ownership fence; application reports, retained model output,
mixed output and unknown lineage remain distinct. Clipboard text is unchanged;
its description carries the provenance. Copying or displaying a report never
creates provider execution or first-token timing evidence.

### 28: Existing incremental renderer verified

The base revision already prepares long reports off the main thread, uses stable
owner/revision identities, a bounded eight-page cache and 2,048-character visual
pages above a 4,096-character inline threshold. Two exact existing paging tests
retain the entire 5,892-character report while keeping visual and durable storage
pages independent. No redundant renderer rewrite was made. Release-like frame
tracing and actual device refresh-rate qualification remain unmeasured here.

### 29: Capture readiness and decoder health are separate

Listening readiness and the cue follow the first nonempty admitted PCM buffer.
Exhausting the existing bounded input-route grace ends recorder recovery until a
manual retry; brief route changes retain the same recorder where already allowed.
A capture-only failure may retain a healthy initialized reusable decoder after
confirmed capture release. An independent decoder-failure flag prevents reuse if
a later native accept/finish/callback failure was hidden by equal-priority capture
error reporting. Existing permission, private-capture, route ownership, stop and
native retirement boundaries are preserved.

### Validation scope

The source-hashed portable receipts are retained with the parent task evidence.
They compile actual production algorithms with explicit unrelated boundary ports;
they are not full Android build evidence. The Android capture suite uses real
Robolectric API 34 and 36 framework classes with injected AudioRecord/AudioManager.
No physical microphone arbitration, JNI/model inference, native warmup latency or
device rendering measurement is asserted.

The local Android compile gate declined UNKNOWN verified headroom. It was not
bypassed. Full Android/Compose/Room checks and the canonical required CI aggregate
remain integration requirements. Generated reference regeneration is owned by the
parent integration, not this worktree.

Final scoped execution: 37 protected diagnostics/continuation/reuse tests,
42 Android AudioRecord/route tests across API 34 and 36, 13 route/provenance tests,
two existing report-paging tests and 13 voice lifecycle tests passed (107 total).
All 34 touched Kotlin files passed ktlint; the final invalid-reference-shape
overflow control also passed its focused lint and the complete 37-test diagnostic
suite. Source hashes in the retained harness receipts match the tested files.
Android regex validation reported 2,628 literal patterns, 171 dynamic patterns
skipped and zero errors. `git diff --check` passed.

`bash scripts/validate-local.sh fast` passed CI policy and then stopped at the
expected stale architecture index. This is an outstanding integration gate, not
a passing canonical run. The independent execution reviewer and parent reviewed
the production continuation path and its authority, policy, privacy and bounded
fallback controls; the final added overflow-shape regression prevents invalid
references from becoming complete merely because they need a continuation.
