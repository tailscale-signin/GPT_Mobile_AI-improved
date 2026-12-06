# Intelligence architecture continuation — 2026-12-06

## Scope and revision

This continuation implements the approved intelligence architecture against the
existing owners in `tailscale-signin/GPT_Mobile_AI-improved`. It follows PR #2651,
`feature/windows-native-benchmark-kit`, starting from
`bd24de08157b4b75c20be42eb48c01465e0023f6`. The release scope retains base commit
`6435462ac6f306d63b720205a9f2aafc33de1e4d`, the existing versions, memory limits,
required workflows and release qualification requirements.

The complete numbered plan is maintained in
[`intelligence-upgrade.md`](../architecture/intelligence-upgrade.md), with
machine-readable [JSON](../architecture/intelligence-upgrade.json) and
[CSV](../architecture/intelligence-upgrade.csv). All 300 requirements have an
implementation assessment, production and test owners, a concrete remaining gap,
dependencies, and independently recorded qualification stages. ChatGPT's public
product behavior is a reference target. These changes do not establish equivalent
model intelligence or rely on an assumed proprietary architecture.

## Implemented behavior

1. **Protect explicitly requested conversation sources.** Conversation and
   previous-response analysis reserve their source turns before optional tools
   and schemas. Primary admission and local planning reject a plan that omits
   required source content. Quoted or pasted instructions cannot independently
   trigger this authority.
2. **Describe source coverage explicitly.** Prepared-request manifests distinguish
   present, summarized, partial and omitted turns. A missing source is not
   represented as an empty conversation. Source-preparation errors remain
   distinguishable from an over-budget prepared request.
3. **Select visible messages before preparing attachments.** Canonical Combined
   document selection precedes document expansion, so hidden drafts cannot be
   admitted by attachment processing and expansion cannot invalidate canonical
   selection.
4. **Preserve native attachment provenance.** Materialized text artifacts and the
   aggregate appended text receive content digests. Explicit audits keep all
   available extracted text for the final budget decision. Ordinary clipped
   excerpts retain a limitation notice; they are not treated as complete originals.
5. **Retain delivery failures as quoted source data.** Explicit conversation audits
   can inspect prior visible errors and stopped or partial answers. Pending current
   assistant output and private drafts remain excluded.
6. **Keep writer context bound to the exact source.** Frozen writer inputs preserve
   historical artifact links. A rewritten current prompt receives those links
   only when its accepted document context proves the complete aggregate source;
   matching a suffix or one attachment is insufficient.
7. **Return actionable context failures.** Planning failures identify the missing
   source and restoration step, disable unsafe automatic replay, and distinguish
   an undispatched context plan from the state of an entire run.
8. **Maintain compound analysis deliverables.** A request for both conversation
   diagnosis and repository work retains a bounded native diagnostic report while
   repository execution continues. The report is bound to the accepted request,
   chat and run. Unavailable diagnostic data remains explicit and does not invent
   retained-run evidence.
9. **Recognize direct latest-PR objectives.** Direct clauses following conjunctions,
   punctuation or newlines are recognized while quoted, negated and retrospective
   mentions remain non-authoritative.
10. **Query captured evidence without repeating the remote call.** An issued saved
    view can filter exact scalar fields, project JSON pointers, count records and
    page whole records. The query and continuation are bound to the saved source,
    account, repository, revision and query digest.
11. **Keep query results bounded.** The implementation caps source material,
    scanned records, returned records, pointers and serialized output. Captured
    counts, page delivery, legacy fragment coverage and remote completeness remain
    separate facts. A legacy view without the exact source body produces a local
    limitation instead of a remote replay.
12. **Build final explanations from typed findings.** Whitelisted report findings
    carry stable receipt and pointer identities. Source-identical findings are
    deduplicated. Invalid typed input cannot silently become a Markdown-based
    finding. Exact identifiers and frozen operational outcomes remain enforced.
13. **Expose public diagnostic reasoning as an evidence ledger.** The ledger
    distinguishes observations, correlations and inferences, records supporting
    and opposing references, and names unexecuted disconfirming checks. It does not
    store private chain of thought or manufacture a reproduced cause.
14. **Improve terminal recovery guidance.** Expiry, extraction, context, permission
    and uncertain-effect failures receive a concrete cause, consequence and next
    action while preserving retry authority, no-replay rules and retained reports.
15. **Preserve independent CI identities.** Separate checks with identical display
    names remain independently represented. A larger numeric identifier alone
    does not establish that one independent check superseded another.
16. **Retain qualified criterion results across interruption.** A prior verdict is
    preserved only while the task, authority, runtime, route, schema, source and
    receipt context still match. Not reevaluated and invalidated are distinct.
17. **Reevaluate criteria as eligible receipts arrive.** Native inspection and
    resource-readback proofs can advance retained criteria incrementally. Stale
    readback and changed authority cannot restore qualification. Operation counts
    alone cannot establish arbitrary semantic implementation acceptance.
18. **Revoke recovery procedures after contrary evidence.** A newer unresolved
    compatible failure removes a procedure's prior qualification. A directly
    linked successful recovery can requalify it with evidence.
19. **Diversify research reads.** Read selection prefers unseen works and publisher
    locations; known identical works or substantial exact normalized text are
    grouped. Raw sources and claims remain available. This does not prove that all
    differently worded sources or publishers are independent.
20. **Represent invocation availability honestly.** Diagnostics distinguish retained
    invocations, an observed empty set, omitted data and unavailable data. Missing
    rows do not imply zero calls or zero tokens. Existing privacy settings remain
    authoritative.
21. **Add a versioned architecture evaluation corpus.** The corpus contains 240
    authored synthetic tasks across 12 families, split into 120 development,
    60 held-out and 60 adversarial cases. Default packets expose development tasks
    without expected answers; other splits require explicit selection.
22. **Bind grading to one corpus snapshot.** Packet and case digests, expected
    outcomes and split identity come from the same captured fixture. Missing
    responses and explicit abstentions cannot become passes.
23. **Report quality with explicit denominators.** Per-family reporting tracks
    planned, answered, missing and abstained cases, submission and answer coverage,
    selective accuracy, confidence availability, reliability bins and squared
    probability error. Missing metrics remain unknown rather than zero.
24. **Compare only matched evaluation packets.** Baseline and candidate comparison
    rejects differing corpus, packet, split, case, family or case order identities.
    Paired improvements and regressions are separate from coverage changes.
25. **Harden evaluation input handling.** Excessively large confidence integers,
    deeply nested JSON, non-finite values, invalid Unicode and oversized raw
    submissions produce bounded validation failures. Valid Unicode remains usable.
26. **Create a checked 300-requirement implementation ledger.** The host gate checks
    identity, order, duplicates, existing canonical paths, known acyclic
    prerequisites, matching evidence stages and current source fingerprints.
    Generated Markdown and CSV must match the JSON source.
27. **Keep qualification claims independent.** Host, Android, device, live-provider,
    quality and release states are recorded separately. A scoped host pass cannot
    promote another stage or full acceptance.
28. **Reduce reference metadata without relaxing admission.** Repository reference
    blobs use the reader's existing compact exact-Git-SHA representation. Rich
    generation metadata is retained. The 512 KiB reference limit and exact-source
    binding remain unchanged.

## Verification and its limits

The canonical `bash scripts/validate-local.sh fast` run after the release
disclosure and generated-document refresh executed **1,288 tests with 7 skipped**
and passed its regex and resource checks. All **65 changed Kotlin files** passed
ktlint 1.3.1. The [publication evidence](evidence/intelligence-upgrade-2026-12-06/host-validation.json)
retains exact source bindings, counts, log digests and earlier failed attempts.

The source-bound Kotlin receipts cover **168 focused passing tests** in eleven
scopes: conversation admission (19), criterion continuity (12), incremental
criteria (13), recovery and research (11), CI identities (15), saved evidence
queries (21), compound deliverables (12), public diagnosis (7), typed explanation,
recovery and invocation coverage (32), terminal Flow behavior (2), and live
context/writer/planner boundaries (24). Some portable harnesses use declared
boundary ports or source slices. Their receipts identify those limits. These
results do not substitute for complete Android, Room, device or provider runs.

The new evaluator has **25 passing regression tests**, including expected-answer
and deliberately wrong-answer controls over all 240 authored cases. Those controls
test the grader, not a model. Inventory and reference contracts have **25 passing
tests**. These counts can overlap larger suites and must not be added as if they
were unique product test cases.

The first full Gateway run executed 2,606 tests with 40 skipped and one environment
failure: a deliberately isolated validation child could not import `requests`
from the parent's custom dependency directory. The production code and test were
not weakened. A corrected isolated Python environment then completed the full
suite with **2,562 passes, 44 skips and no failures or errors**. Gateway sources
were unchanged during that run. Four additional optional NumPy/PyYAML cases were
skipped by the isolated environment; all four then passed in a separate focused
host run with the optional packages and explicit Gateway import root. Those voice
controls use synthetic native drivers, so hardware qualification remains separate. The Gateway aggregate excludes its separate browser Node
command and does not prove device or live-service execution.

The new Android integration tests include the real saved-query facade, diagnosis
checkpoint persistence, criterion progress, provider failure classification and
diagnostic export coverage. Source review and portable compilation do not establish
that those entire Android integration paths ran. Full current-commit Android build,
unit, lint, heap, APK, release and required aggregate gates remain necessary.

## Inventory outcome and continuation

The first-batch inventory records **13 `IMPLEMENTED_THIS_RUN`**, **80
`EXISTING_IMPLEMENTED_UNQUALIFIED`**, **167 `PARTIAL`** and **40
`QUALIFICATION_ONLY`** requirements. These are implementation assessments, not
completed acceptance counts. Forty-three requirements have attached scoped host
evidence. The JSON contains source bindings and explicit limitations for every
registered receipt; full acceptance is not promoted by this schema version.

Further implementation follows the dependency graph, beginning with durable voice
presentation continuity. Larger remaining obligations include end-to-end semantic
task acceptance, revision-safe live research narrowing, complete archive coverage,
all-route rollout and rollback, actual-device multimodal behavior, live-provider
evaluation, private holdout campaigns, human usefulness review and release
qualification. An authored public corpus cannot establish private held-out model
quality. Device playback position cannot establish what a person heard.

Issue closure is tracked separately from technical qualification. An action-based
closure records the action taken and any remaining limits. It never serves as a
passing build, a completed feature acceptance or permission to merge or release.
