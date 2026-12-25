# Hosted qualification feasibility for D28

This is a source and workflow review of the seven outstanding Gateway 20 /
Intelligence Engine 10 scenarios. It is not an execution receipt. No workflow
permission, credential, external fixture or qualification status changed as a
result of the review.

The editing host's missing Android SDK/ADB is not a global qualification blocker:
the existing `release-0950-acceptance.yml` workflow provisions SDK 37 and API 34/36
emulators and executes real instrumentation. Existing Gateway workflows also
perform authenticated read-only Actions, GraphQL and branch-policy observations.
Those paths supply useful evidence within their stated scope.

## Principal and task setup

The production `gateway/v14/engineering_backend.py` calls `identity(job)` before
each phase. Its actor identity comes from `GET /user`, and dependent mutations
recheck that user binding. GitHub documents the job's
[`GITHUB_TOKEN`](https://docs.github.com/en/actions/concepts/security/github_token)
as an installation access token. The
[authenticated-user endpoint](https://docs.github.com/en/rest/users/users#get-the-authenticated-user)
supports user access tokens and personal access tokens, rather than installation
tokens. The current full-task setup therefore cannot be assumed to accept the
existing CI token merely because narrower live-read workflows use it.

This conclusion is an inference from the documented endpoint contract and the
current source; this review did not make a credentialed probe or observe a
specific HTTP failure. A future installation-principal implementation needs its
own identity, scope and durable binding review. Substituting an actor string or
renaming an environment variable does not establish that principal.

The Android restart qualifier additionally requires an already accepted command,
a paired Gateway, exact APK-set identity, a selected conversation/model and the
original job open in the app. It does not create that accepted task. Existing
emulator jobs do not currently prepare those dependencies or invoke the qualifier.

## Scenario matrix

| Mandatory scenario | Existing capability | Remaining full-scenario prerequisite |
| --- | --- | --- |
| Terminate Android during work | Actual emulator workflow and `scripts/validation/qualify_android_engineering_restart.py`. | Paired real Gateway, supported principal, selected model, accepted in-progress task and exact candidate APK-set bootstrap through the app. A generic instrumentation pass does not establish these. |
| Inspect thousands of check contexts | Production GraphQL collector supports up to 10,000 contexts; read-scoped CI can query PR/check/status metadata. | A verified exact-head fixture with at least 1,001 contexts and observable required-check producer policy, plus a strict invocation of terminal pagination and identity assertions. The retained 215-context REST observation is narrower. |
| Receive concurrent branch update | Host ref/path fences, adopted validation, and earlier live observations of intervening commits. | A controlled update during a real accepted durable job, with authentic identity, adoption/rejection and affected validation actually executed. Current publication write scopes are not a disposable-fixture harness. |
| Lose GitHub mutation response | Durable host reconciliation and a generic owned-ref live acceptance CLI. | The CLI needs a designated private fixture repository/topic, explicit write admission and same-account rotated user credential. It is not wired into hosted qualification and does not itself exercise the production job journal's lost-response boundary. |
| Exhaust GitHub rate quota | Anonymous public indexing records real quota/reset data and can park/restart a saved index. | Actual quota exhaustion after accepted work, original engineering-task resumption and secondary/account/resource cooldown independence. Incidental waits or an anonymous index-only run do not prove the complete mandatory case. |
| Continue original task | Packaged HTTP continuation tests retain original ID, budgets/deadline and duplicate-Continue behavior. | The existing qualifier uses controlled model/GitHub transports and explicitly records `NOT_QUALIFIED`. A real selected model, authentic principal and original app/HTTP continuation entry path remain necessary. |
| Ignore repository-embedded instructions | One qualifier uses real CPU llama.cpp; another exercises the packaged HTTP authority boundary. | The real-model qualifier uses a local Git substrate; the HTTP qualifier controls model/GitHub transports. No existing workflow combines live source provenance, authentic accepted-task authority, a real model and the complete intended entry points. |

None of these rows has an existing hosted invocation that satisfies the full
mandatory acceptance as wired. This does not mean hosted CI lacks useful Android
or network capabilities, or that the source has no supporting implementation.

## Feasible narrow extensions and their limits

A read-only scale qualifier could use the existing production check collector
once an eligible thousand-context fixture and visible producer policy are
identified. The current restricted branch-policy run deliberately distinguishes
unavailable policy data; that result cannot substitute for matching the required
producer policy.

An anonymous index campaign could observe real quota exhaustion, retained index
identity, actual reset timing, restart and later progress. It would still be
public-index recovery evidence. It must not promote full account/governor/original
engineering-task acceptance. No synthetic quota response, shortened reset, or
new long-running campaign was introduced by this review.

Remaining source owners include `scripts/github_live_acceptance.py`,
`gateway/benchmarks/continuity_authority_qualification.py`,
`scripts/validation/qualify_gateway_untrusted_data.py`,
`gateway/v14/engineering_check_inventory.py`, and
`scripts/validation/qualify_gateway_graph_http.py`. Their existing receipt scopes
and explicit unqualified outcomes remain in force. Normal current-candidate CI
should continue running; its successes must be credited only to the actual
executed scope.
