# Intelligence Engine 8.0 and visual conversation replies

## Scope and source

These changes target [PR #2651](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/pull/2651), branch `feature/windows-native-benchmark-kit`, from observed head `4ed495a612b2511e0219d045fc58867d4c6d6c00`. Base `main` was `6435462ac6f306d63b720205a9f2aafc33de1e4d`. The shared implementation uses an isolated worktree. Before publication it incorporates concurrent commits `3d898725c214f9ab6c0e33634434d4fffbd2a31d` and `fa4fbcab32c77da60d5ce806c8b6a0fa54512de1`, preserving their task, research, Gateway, voice, privacy, artifact and frozen-policy compatibility changes.

The user requested the proposed repairs/features and native data presentation resembling the supplied conversation screenshot. The [150-entry behavior map](../architecture/intelligence-engine-8.md) reconciles existing production owners with this implementation. It is an implementation map, not proof that every platform, provider or empirical acceptance gate passed. The existing 300-entry architecture inventory remains separately maintained with current-source evidence bindings.

## What changed

### Native visual replies

The existing AnswerDataset/Markdown renderer now supports metric cards, overview cards, signed comparison bars and distribution bars, alongside its tables, source lists, diagrams and maps. Cards respond to width and font scaling. Exact values remain available to accessibility services; unknown values are not converted to zero. Captions, units, notes and HTTPS source links travel with the data.

Normal and newly accepted Combined requests advertise the bounded `gptmobile-visual` format when the task and context capacity make it useful. `gpt-ui` remains compatible. Simple conversation, voice policies and explicit text-only instructions retain their existing behavior. Complete validated fences have readable copy/selection/export projections; malformed or partial blocks keep code fallback, and speech uses the existing concise on-screen-data notice. Saved source text is retained.

See [visual reply contract](../architecture/visual-replies.md) for supported types and limits.

### Combined collection and writer recovery

Writer election consults credential/model/route-bound billing, quota and transient provider observations. It stays within accepted enabled participants, preserves explicit primary preferences and reuses saved contributions. Typed uncertain remote outcomes still require reconciliation before retry. Retry-After cooldowns are not shortened, including waits longer than a day. Final writer readiness repeats the credential/output/context checks; an ineligible alternative cannot discard a usable retained plan. Automatic successorship rechecks cancellation before preparation and persistence; the explicit Try another writer action remains a separate user authorization.

Complete per-writer envelopes are prepared locally before larger-context selection. Alternative destinations require transferable sources and authorization for every retained evidence record. If no accepted route has a demonstrated larger fit, the original incremental inspection plan is retained. Current configured prices break only otherwise-equal observed delivery ties, with separate fresh final-delivery evidence; unknown prices or quality observations never count as zero cost or equivalent quality.

An optional majority setting is off by default. It requires tools off, no research contract, source diversity below Every contributor, no explicit all-contributor request and no separately excluded member. Only completed usable contributions count. A sealed receipt binds the exact pending attempts; the Room transaction rejects changed or settled attempts. Later contributions remain individually available, and the answer discloses its collection limit. Bounded claim extraction and outline preparation can begin while other replies are still running, without speculative model calls.

If no writer can finish, the conversation retains a nonblank recovery notice and the original contributor responses. It does not publish raw contributor concatenation as a checked unified answer.

### Tool, research and GitHub repairs

Ordinary GitHub read schemas now hydrate the optional saved-query definition through explicit discovery. Full authorized definitions keep the feature. Typed query/cursor calls settle discovery correctly, while argument constraints, permission checks and context limits stay in force. Pending tool batches explicitly warn against repeating uncertain writes.

Immutable research-source fingerprints avoid repeatedly normalizing and hashing all prior full texts during acquisition. The identical cumulative 1-to-1,000-source benchmark fell from **60,820 ms to 2,303 ms** on this host, with all count assertions passing. This measures the isolated counting loop, not an end-to-end research speedup.

A confirmed current-head merge conflict now remains visible when CI or review inventory is incomplete. The result never marks validation passed or grants merge permission. Existing immutable-SHA missing-body recovery and consent/head-bound provider-assisted conflict handling remain intact.

### Diagnostics, resources and Gateway synchronization

Oversized run fields no longer discard small run metadata. Explicit forensic exports can stream structured JSON fields through bounded SQL slices, whole-scalar credential redaction, numbered fragments, per-fragment hashes and a committed hash-chain footer. Opaque oversized scalars, depth limits and source budgets remain explicitly partial. Safe redacted exports retain omissions rather than leaking raw fragments.

Readiness observers wait for actual heap capacity instead of repeatedly restarting under the same pressure. Repeated native/preparation warnings can group across producer tags while preserving raw records and identity boundaries. Failed repository-index transfers shrink pages and back off without losing the transfer identity, offset or previous verified snapshot.

The 28 observed historical scanner findings were source-digest declarations repeated at two revisions. Narrow exemptions are tied to verified Git/SHA provenance; adversarial scanner controls ensure nearby credentials remain detectable. A final working-directory scan also identified 14 new metadata-only false positives; those were removed by explicit path/digest record formatting, without adding scanner exemptions. Historical full-range scanning remains a hosted gate; prolonged local ancestry traversal was stopped and is not a pass.

The concurrent update exposed a whole-Android compiler error: database playback preservation called a private revision materializer. The latest concurrent follow-up supplies the canonical archived-revision reader; that implementation and the updated database call are preserved, including manifest validation and a regeneration's blank current body. Existing scope validation is retained; the scope manifest lists the individually reviewed implementation paths.

After the first publication at `93a8521c326a53add193df9f4d95d9ba7ba384d5`, completed predecessor CI revealed two further fixture defects still present in the integrated tree. The tool-event recorder's database fixture now accepts the playback-revision insertion argument required by the current DAO interface; its existing fail-fast behavior is retained. The legacy-schedule migration fixture now explicitly closes its SQLite connection after committing, preventing Windows cleanup from failing with a locked database file. The 11 schedule-recovery tests pass locally. These fixes do not waive or skip either hosted check.

Concurrent extension `6bb82b86e1496f7947ed23767f67f30624557ba4` retains this implementation and adds artifact, privacy and progress features. Its hosted preview passed production compilation, then found three Kotlin inference errors in the oversized-diagnostic SQL fixtures. The follow-up gives those mixed String/Int argument arrays an explicit `Any` element type, preserving their SQL, values and assertions. It also corrects a historical scanner-receipt link to the retained 641-control evidence. Full unit execution remains a hosted gate; a compiler repair is not an execution pass.

## Verification

Focused suites execute actual production sources with documented external/platform boundary ports. They do not substitute for the complete Android dependency graph, Room transactions, Compose runtime, live providers or physical accelerators. Counts below overlap and must not be summed as distinct end-to-end tests.

| Suite | Current scoped result |
| --- | --- |
| Query/schema/discovery and wire-budget checks | 37 passed |
| Research diversity/recovery procedures | 12 passed |
| Durable writer-health/outage classification | 11 passed |
| Saved-source restoration and PR health | 23 passed |
| Explanation, diagnostic coverage and terminal Flow | 37 passed |
| Dataset parsing and text/export projection | 19 passed |
| Speech projection | 35 passed |
| Merged voice session, playback receipts and context | 38 passed |
| Writer election/preflight/presentation/quorum/economy | 22 passed |
| Diagnostic fragmentation, heap observer, log grouping and sync backoff | 28 passed |
| Gateway repository-index synchronization | 46 passed |
| Complete Linux Gateway gate | 189 suites; 2,625 Python cases (44 skipped), plus 7 browser-bridge tests |
| Merged scanner provenance/adversarial controls | 641 passed; 24 scanner unit tests and 15 repository-reference tests also passed |
| Canonical repository fast checks | Passed after the concurrent extension and diagnostic fixture repair; 1,329 Python cases (7 skipped), metadata, resources and regex checks |
| Kotlin formatting for the integrated changes | Passed; 192 integrated application, test and evidence-port files, plus the follow-up DAO fixture (193 current files in total) |
| Hosted production Android compilation | Passed Kotlin/Java compilation, KSP and KAPT on feature commit `93a8521c326a` and extension `6bb82b86e149`; [latest preview job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47717591172/job/146297520870). Its three unit-fixture inference errors are repaired; unit compilation/execution still require updated-head CI |
| Full Android/Room/Compose and nine original failing classes | Pending exact-head hosted CI |
| CPU/GPU/NPU and audio device qualification | Not run on this host |

Ordinary repository-read schemas measured **1,396 estimated wire tokens**, below the unchanged 1,600 limit. Compact status/read schemas plus discovery measured **2,024 estimated admission tokens**, below the unchanged 2,766 limit.

Reproducible scripts, receipts, logs, source fingerprints and declared ports are in [the evidence directory](evidence/intelligence-engine-8-2026-12-06/). Historical receipts remain available; current-source registry entries were updated only after their scoped reruns passed.

## Remaining qualification and limits

The full local Android lane requires an Android SDK/toolchain and verified compile memory headroom. The environment gate must remain intact. Hosted checks on the pushed commit are authoritative for whole-application integration. Device and live-provider assertions require their actual environments. No merge or release readiness is inferred from these host subsets.

The behavior map keeps three entries explicitly partial: unbounded/opaque diagnostic scalar completeness, concurrent integration qualification, and final release qualification. Implemented features retain their stated bounds. This task updates the existing PR branch; it does not publish a release.
