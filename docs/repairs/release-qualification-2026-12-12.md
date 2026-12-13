# Release qualification continuation — December 12, 2026

This work continues PR #2651, `feature/windows-native-benchmark-kit`, from
`5e75b3f74368722941472de0f176931098d7a0b9`, against main
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. The
[task checkpoint](release-qualification-2026-12-12-task.json) records integration
and publication state. The [retained evidence](evidence/release-qualification-2026-12-12/)
separates the executed scopes below.

## Confirmed CI defects

### The compiler call index exceeded its transport limit

PR Validation run `49048816281`, job `150872725730`, generated a
284,650,296-byte JVM call index. The unchanged Gateway JSON limit is
134,217,728 bytes. Generated-source deduplication was already present in that
failing revision, so repeating that repair would not address this failure.

The producer now writes schema 3, sharing class owners, method signatures and
symbol identities. The reader accepts schemas 1, 2 and 3 and reconstructs the
same graph. Methods, calls, possible-dispatch invocations, source mappings,
compiler fingerprints, hierarchy, generated origins and runtime coverage remain
present. There is no truncation. Repeated call sites share decoded symbol
strings. The writer and reader enforce the same expansion bound before an
artifact can replace the last complete output. The archive, JSON and record
limits remain unchanged.

A two-method synthetic fixture with 4,000 repeated call sites shrinks from
6,631,943 bytes to 123,175 bytes. Round-trip equality and equivalent reverse
impact pass. This measurement does not establish the size of the full Android
artifact; the resulting hosted build must measure that artifact.

### Pure compiler readers imported unavailable network dependencies

The repository-contract job in that same run imported `requests` through JVM
index/provenance tests before the later Gateway dependency installation. Pure
index readers now share the source-path classifier without importing the
networked graph engine. Network failures use the standard `OSError` hierarchy;
interruption still propagates. An isolated Python process with site packages
disabled verifies that these readers load without `requests` or `cryptography`.

The two new runtime files are mandatory package-manifest inputs. The existing
startup import-closure test rejects their omission even if an unlisted file
still exists on disk.

### An Android evidence-preparation method exceeded the DEX bound

UI Review run `49051219373`, job `150882335684`, measured
`prepareGitHubTaskEvidence` at 16,724 code units against the unchanged exclusive
16,383-unit limit. Its source was unchanged in the starting PR head.

Four non-inline stages now build trusted tool names, input contracts, web origins
and saved task pointers. The collection expressions and pointer fields retain
their previous meaning. Authorization, coroutine ordering, original task/source
identity, persistence writes and ownership fences remain in their original
positions. The helper names remain covered by the existing DEX scanner.

Five compiled helper tests pass, as do 29 existing scanner tests. This bounded
harness does not compile the complete repository coroutine or measure a packaged
APK. The existing local full-Android memory guard remains intact; current-head
hosted compilation and DEX measurement are still required.

## Pocket early-caption recovery

Speech run `49054969801` failed on generated French `fr_fr-1.wav`: complete-source
alignment succeeded, but the open-prefix sequence never produced a stable word
before the final known word. The local baseline reproduced that failure with
the pinned real model and rebuilt production JNI.

One bounded off-cycle retry per rejected regular prefix now uses one additional
20 ms encoder frame of real PCM, instead of waiting 125 ms. The regular 250 ms cadence, two-second retry
window, source anchor, six-second audio bound, 160 ms right-context requirement
and acoustic thresholds remain unchanged. The receipt validator requires the
same schedule and rejects the old midpoint observation as a current receipt.

The fixed native run passes all 28 recordings: 14 independent publisher
references and 14 cached, source-bound Pocket-generated samples across seven
languages. Fifteen align at the first tested prefix; thirteen align after more
real PCM. All 62 prefix observations retain their actual outcomes. The French
sample becomes aligned at frame 25,260 (four words), after the regular frame
24,780 was rejected. Wrong-text, silence, mandatory-word, crop, source-domain,
cancellation, reuse and closed-handle controls also pass. All 23 Python receipt
validation tests pass. Native implementation and acceptance thresholds were not
changed.

Review also found a production scheduling gap: retained PCM could arrive while
an earlier request was busy, and its subsequent retirement did not drain the
eligible retry. Retirement now drains the existing bounded queue. It retains
the wrapper's original generation ticket, privacy ownership, cancellation checks
and PCM cleanup. It does not introduce a timer, thread or additional buffer.

All 82 compiled capture, worker, coalescing, wrapper, prefix and timing tests pass.
The delayed-worker regression supplies 1,000 real frames while the first request
is busy, then observes the exact 6,480-frame retry without another audio callback.
The next regular crop remains at 12,000 frames. Finished and closed captures do
not retry; stopped or cancelled owners cannot execute the retained native work.
Independent source review found no new privacy or capture/worker lock inversion.

A negative control uses the identical 20 ms policy and tests with the original
capture implementation from `5e75b3f7`. Three of 15 prefix tests fail as expected,
including the actual delayed worker. Both positive and negative receipts report
no source mismatch. Their explicit Android model-store and JNI-loading test
ports remain disclosed; these compiled tests do not execute Android or acoustic
inference. The separate native run supplies the scoped acoustic observations.

An initial local native run was stopped by automatic approval review after
unexpected Microsoft telemetry traffic. It is not counted as a completed test.
Both retained baseline and fixed runs execute under a kernel-enforced seccomp
filter that denies socket operations and is inherited by descendants, with
inherited descriptors closed. IPv4, IPv6, UNIX and child-process socket-denial
controls passed before the reruns. The filter and build receipt are retained.

The native evidence covers the production alignment JNI and resampler on this
CPU host. It does not establish a complete Android binary, new synthesis capture,
human-annotated boundary accuracy, physical audio/caption synchronization or
handset latency and battery behavior.

## Newly observed Windows job failures

During integration, the Windows Python 3.12 job `150897672790` in Gateway
stability run `49056420212` failed at the starting head. The enclosing workflow
still appeared queued while other jobs remained pending. Nine test modules
reported failures or a module timeout; workflow-level counts alone hid this.

The diagnosed fixture repairs preserve the production assertions:

- Dependency resolution, scheduled validation and native Git fixtures now emit
  their declared UTF-8 LF bytes explicitly. The production paths still preserve
  actual resolver bytes, output digests and exact Git blob identity. A real CRLF
  Git fixture remains rejected before publication; the matching LF fixture
  passes through the existing verified publication path.
- The GPU command test checks the native resolved executable path, including a
  path with spaces, and retains exact read-only arguments and environment bounds.
- Linux CPU quota fixtures select their platform explicitly. Separate controls
  preserve both Windows capacity observations and unknown results without
  substituting Linux observations or changing process-global platform state.
- Three receipt-inspection tests close their SQLite connections after their
  transaction scopes. Tracking real connections reproduces one open handle per
  original case and none after repair. Production storage already closes its
  owned connections and is unchanged.
- The actual POSIX process test declares its Linux task-container prerequisite.
  Its seven cases pass on this POSIX host. Under a controlled Windows platform
  declaration, six portable observation cases pass and one real-process case
  is explicitly skipped. This is not a Windows native-process qualification.

The retained focused runs pass 29 dependency/GPU/resource cases, 56 SQLite and
scheduled-validation cases, and 10 real local Git/provider cases. The scheduled
output control reproduces the original Windows CRLF digest before showing the
unchanged expected LF digest after repair. The current-candidate hosted Windows
run remains required; these host controls do not certify it.

The native Git module had grown to 39 cases competing for one generic 120-second
module budget. Four cohorts now retain the same original class, method bodies
and unittest identities, with 10, 10, 10 and 9 cases. Each keeps the original
120-second budget, and production deadlines and workflow limits are unchanged.
All 39 cases and a discovery control pass through the canonical per-file runner
on this host. Missing, duplicate and unassigned-case controls fail as expected.
This partition does not by itself resolve the separate Windows cleanup errors.

The production cleanup repair addresses read-only Git objects inside the
original retained workspace. It checks the captured root, pins ancestor names,
rejects reparse points and pre-existing hard links, and compares the full native
file identity before requesting atomic deletion through the same handle. It
does not change file attributes, so a concurrent external hard link cannot
inherit a temporary permission change. The original task journal, process
retirement, directory locks, physical-absence check and retry identity remain
required. Unsupported OS or filesystem capabilities and access failures keep
cleanup failed with the original plan retained.

The implementation uses the documented
[Windows extended file disposition](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-fscc/2e860264-018a-47b3-8555-565a13b35a45)
operation. Controlled execution reproduces the prior read-only deletion failure
and verifies the repair and refusal paths. The original detailed Windows cleanup
tracebacks were lost at the module timeout, so that causal match remains an
inference from the retained output and controlled reproduction. A dedicated
native Windows regression requires actual read-only pack and index files and
observes both passing through the real helper; it is conditionally skipped on
this Linux host and must pass on the hosted Windows candidate.

## Task continuation and remaining delivery

### Final integrated host validation

| Executed scope | Run | Passed | Conditional skips | Failures/errors |
| --- | ---: | ---: | ---: | ---: |
| Canonical `bash scripts/validate-local.sh fast` unit population | 1,549 | 1,542 | 7 | 0 |
| Twenty affected Gateway modules through the canonical isolated runner | 270 | 269 | 1 | 0 |

The canonical command completed with exit code zero in 239.068 seconds, including
real javac/Kotlin compiler fixtures, policy checks, generated references, package
integrity, secret scanning, regex/resource checks and whitespace validation.
The Gateway skip is the explicit native Windows cleanup case. Both final
receipts compare production/test input hashes before and after execution and
report no mismatches. The focused populations above overlap earlier checks and
must not be added to them as unique coverage. Host logs contain intentional
rejection, retry and synthetic CI-output fixtures; those messages do not claim
actual Android instrumentation, provider execution or publication.

### Concurrent Android integration and recovered source

After the retained run above, the PR advanced to
`124313d34166f34986b551b5c84bfe904957978f`. Its new private
`restoreGitHubTaskExecutionPolicy` stage was merged with the four metadata
stages. Both groups retain their exact source bytes. The merged caller is
SHA-256 `ff9c246cfeeebbc8a0cecffd95089a4d90a09b13aec9d1f2b8ff7eb99e11eb7a`.
Review confirms the same load/read order and immutable execution-allowance and
authorization inputs across suspension.

The new helper's name initially escaped the existing DEX stage matcher. It is
now included, along with its generated continuation and access bridge. A real
packaged-DEX fixture accepts each shape at 16,382 code units and rejects it at
the unchanged exclusive limit of 16,383. All 30 combined scanner tests pass;
removing the new guarded name causes all six expected subtest failures.

The merged metadata harness passes five cases. A separate compiled harness
passes ten resumed-policy cases covering exact arguments and order, new and
resumed work, denied execution, report/status requests, missing context/store,
changes across suspension, load failure, cancellation and admission failure.
Removing the execution-allowance predicate compiles but fails exactly one of
the ten cases. Actual report-only parsing and conversation steering are retained;
book/store operations are explicit recording ports. These observations do not
establish complete Android coroutine, storage or live authorization behavior.
Kotlin formatting passes against the merged source.

A workspace restart occurred before publication. All original validated files
were recovered from prepared GitHub commit
`95aa95ef651d15cf863079572af3cb8de697bef1`, whose tree exactly matches the original
local tree `a96161f77b10338b57ae464499a82b3436735b35`. The
[source recovery record](evidence/release-qualification-2026-12-12/concurrent-android/source-recovery.json)
retains the original and prepared component identities. No branch ref was moved
during recovery. The retained 270-case Gateway run still matches all 615 recorded
source inputs after this Android integration; it is not represented as a new run.

The [concurrent-source evidence](evidence/release-qualification-2026-12-12/concurrent-android/)
retains both negative controls, exact source identities, publisher-verified compiler
dependencies, and a separate fresh canonical host receipt. The old canonical
receipt remains a historical record of its own source. Full Android admission
was checked again on the replacement host and returned `UNKNOWN`: cgroup
headroom was unavailable, with observed available RAM below the fixed
9,395,240,960-byte requirement. No full Android compilation or retry was started.

The fresh canonical run completed with exit code zero: **1,550 tests run,
1,543 passed, seven conditional skips, zero failures/errors**, in 189.963 seconds.
Its 7,156 production, test, configuration and navigation inputs remained unchanged
during execution. The compact receipt identifies the original complete input map
by its content hash and records every changed input explicitly. The compiler
fixtures used recovered, publisher-verified real javac/Kotlin dependencies.
These counts overlap the focused suites and are not additive.

### Publication scope

The existing scoped publication request is Android `0.9.66.19` (build `153`)
and Gateway `18.1.6`. It is not a request to tag the binary as Gateway 20.
The fifteen-item Adaptive Intelligence signed-publication hold remains open,
alongside the other recorded acceptance requirements. This work does not change
those holds or promote the release scope to full qualification.

Three concurrent commits through `c3abd997e6cff1d1a396a48128e818d4b725e5f5`
were inspected and merged without replacing their work: typed benchmark fixture
evidence and CodeQL memory configuration. They do not change the production
inputs covered by the retained caption, JVM index or Android metadata receipts.

The [separate packaged HTTP run](gateway20-continuity-5e75b3f7.md) passes all 12
assertions against the pinned starting runtime, including actual process
termination/restart, retained task/deadline/spend, duplicate Continue, wrong owner,
widened scope and hostile-data mutation refusal. It observes four controlled
model dispatches, 52 fixture reads and zero GitHub mutations. GitHub identity and
model responses are fixtures, so the corresponding live scenarios remain
unqualified.

The architecture ledger is not promoted by this work. All 400 implementation
identifications remain distinct from seven outstanding mandatory scenarios and
eleven historical scenario passes. The original runtime, provider, platform,
signing and publication requirements remain in force. Exact current PR checks,
branch policy, merged-main checks and signed asset provenance must establish
delivery. Historical or overlapping test populations are not added together.
