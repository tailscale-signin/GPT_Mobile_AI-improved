# Open issue follow-up — December 12, 2026

## Scope and disposition

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. All 16 open issues were
enumerated from the live issues collection, excluding the open pull request.
The latest active PR is #2651 on `feature/windows-native-benchmark-kit`.
The initial inspected head was `8ecfec57e06cb5fe5927c696f85186f2876c4f2c`;
concurrent commits through `49f247c89d2ecfb1af2713e4273ec35b34102ba8` were
reconciled without replacing their objective-ranking, Gateway/service, job-attempt,
package, intent, key/restore, or benchmark-export work.
Generated inventories were regenerated from the combined source. Of 131
checked source bindings across six passing host scopes, 130 whole files remain
unchanged. The remaining GitHubTool change only adds the workflow-job attempt
projection; both compiled transport declarations remain byte-identical.

The user explicitly requested closure after action is taken. Each issue below
has a reviewed current implementation and a recorded corrective or verification
action. Closure is an issue-management disposition. It does not establish that
the phone's DNS, provider quota, audio focus, or live integration prerequisites
have changed, nor that the complete draft PR has passed release qualification.

| Issues | Finding and action | Remaining observation boundary |
| --- | --- | --- |
| #3657 | Corrected the URL reader's denial/cooldown key to retain the exact scheme, hostname, and effective port. Added origin and real HTTP regressions. | The report proves a cached denial, but omits the URL needed to establish that this defect caused that particular refusal. A real same-origin 401/403 remains blocked. |
| #3658 | Rechecked actual HTTP-200 `response.failed` quota classification and added whole-owner regression tests for `insufficient_quota` in either code or type. | External API quota is not restored. The larger stream assembler and replay gate were source-reviewed, not executed in this host suite. |
| #3659 | Verified the existing saved-page receipt pinning against more than 1,024 subsequent deliveries and a subsequent appended page. Added missing/changed-proof rejection controls. | The complete Android runner and durable checkpoint integration were not executed. Invalid or missing source proof remains a validation failure. |
| #3660, #3661 | Reviewed audio-focus refusal and the following unclassified upstream failure. Added a regression preserving partial answer text and the dictated draft through that exact order, without resending or restarting listening. | Android refused audio focus after four attempts; hardware playback was not exercised. The later provider event lacks causal metadata, so its cause remains unknown. |
| #3662–#3664, #3666–#3668 | Repaired endpoint selection for shared GitHub circuit admission, including live CI reads, mutations, build-catalog reads and engineering GraphQL health reads. Added resource-isolation, quota, HTTP-status and transport regressions. | The reports record DNS failures and one open circuit. Host tests verify recovery and isolation, not restoration of the device's DNS service. |
| #3665, #3669–#3672 | Verified existing branch/run page-one restarts and added the missing integration restart for an expired native issue cursor, guarded by the exact native receipt. | A fresh traversal remains incomplete until observed. Missing fixtures, workflow/job identities and unexercised operations remain unqualified. |

## Production corrections

### URL denial and cooldown isolation

The previous key removed `www.` and used `URI.port` directly. That combined
distinct hostnames, combined HTTP and HTTPS when both omitted their ports, and
treated an implicit default port differently from its explicit spelling. A
denial from one origin could suppress a different readable origin; explicitly
writing a default port could also miss the existing same-origin denial.

`readUrlCacheOrigin` now includes the scheme, exact normalized hostname and
effective port. The existing denial set remains shared by bounded readers.
The URL validation, destination restrictions, redirect checks and HTTP rejection
handling are unchanged. The HTTP regression requests a denied `www` origin,
successfully reads the independent bare hostname, then verifies that another
request to the denied origin is still rejected before dispatch.

### GitHub transport isolation

Some native HTTP call sites still selected circuit health from an optional
request-sharing key. A live request had no sharing key and therefore used the
general API circuit. A repository name or query containing `search` could also
affect this routing. A workflow DNS outage could consequently stop unrelated
branch or release discovery.

Actual HTTP boundaries now pass their API resource path to `executeForPath`.
Request-sharing eligibility and credential-bound keys retain their original
purpose. Writes remain writes and cannot acquire a read-only probe or join.
Actions, core, search and GraphQL observations retain separate circuit health.
The native `get_job_logs` alias now obtains the Actions cooldown.

Engineering API admission also checks the actual endpoint's primary quota while
retaining shared secondary cooldowns. A local quota pause keeps its original
absolute deadline and is converted to the engineering exception outside the
transport circuit. Actual engineering HTTP failures now share the existing typed
HTTP failure status: deterministic 401/403/404/422 responses do not masquerade as
DNS or connection failures, while server failures still count toward cooldown.
The original engineering message, category, and retry deadline are preserved.

### Integration pagination restart

The facade could already prove that an issued opaque issue cursor had expired.
The ordinary recovery owner understood that proof, but the integration checklist
rejected every request containing `after`. A restored integration run could
therefore remain blocked despite an admissible fresh query.

The checklist now requires the native `github.pagination-restart.v2` receipt,
the same call and selected tool, original and restart arguments, and the issued
cursor's hash. It rejects missing or contradictory fields, copied/shared results,
altered filters or connections, and permission failures. The failed traversal
retains its original result; the one-recovery allowance is unchanged.

## Verification work for existing fixes

Saved-page notes retain the exact delivery digests they reference. The new
capacity regression inserts more than the bounded delivery cache can retain,
appends another saved page, and validates both source identities. Independent
negative cases confirm that retention cannot manufacture a missing or changed
delivery proof. Note-prefix compaction and Unicode capacity tests also execute.

Voice recovery tests cover the reported sequence of an audio error, additional
partial answer text, and an upstream failure without a code. They preserve the
partial text and dictated request, reject stale callbacks, avoid automatic
resubmission, and require explicit review. The existing Android focus controller
remains responsible for delayed gain and bounded retry; this host result does
not prove that audible playback succeeded on a device.

Quota classification tests retain HTTP 200 or 429 as observed, recognize the
structured `insufficient_quota` code/type as a nonretryable provider-quota
failure, and exclude private upstream text from guidance. Unknown metadata does
not become a guessed credit diagnosis. No account settings or spending limits
are changed.

## Validation and evidence

| Focused host scope | Passing tests |
| --- | ---: |
| URL-origin, reader fallback, saved-page capacity and retention | 17 |
| Voice session and related policies | 138 |
| Provider quota classification | 2 |
| Pagination restart validation | 4 |
| Transport routing, retry and circuit policies | 31 |
| Full engineering API admission and HTTP-status handling | 8 |
| **Total** | **200** |

The original URL key, issue-cursor rejection, transport routing, and engineering
API were separately restored in isolated baseline controls. They reproduced
respectively 2, 1, 5, and 5 expected regression failures. Baseline cases are not
added to the passing-test total.


The combined source through parent `31a141a3` passed
`bash scripts/validate-local.sh fast`: 1,515
tests run, 1,506 passed, nine conditional skips, zero failures and zero errors.
Generated references, source inventory, resource checks and regex preflight
passed. All 21 changed Kotlin files passed formatting checks. An initial
provenance-fixture failure came from the shallow checkout; fetching complete
Git history restored the required immutable objects without changing any
provenance pin or guard. Both that exact regression and the complete fast gate
then passed. The later intent and Gateway key/restore updates through `df37aa58` are
outside all six focused compiled input sets; their exact bindings remain valid and the combined generated
inventories were refreshed. The earlier fast run is not represented as a fresh
execution on that later source. These are host results, not complete
Android/device qualification.


The final task record and the source-bound receipts under
`evidence/open-issues-followup-2026-12-12/` identify executed tests, dependency
hashes, exact source hashes, and excluded integration boundaries. Baseline
controls retain their expected failures separately from passing current tests.
Copied logs omit terminal blank lines; test output content is retained.
No compiled binaries, original private provider payloads, or credentials are
included in the evidence.

Later generated-reference, inventory, and benchmark-export commits through
`49f247c89d2ecfb1af2713e4273ec35b34102ba8` also preserve all focused compiled source
bindings. The earlier fast result remains bound to its recorded parent.

The final publication preserves concurrent commits and updates the existing PR
branch. Issue closure notes must cite that published commit and state the
remaining external or device observation boundaries from the table above.
