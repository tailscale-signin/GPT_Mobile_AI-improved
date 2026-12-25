# Research and intelligence diagnostic review

## Scope

Reviewed the supplied partial diagnostic export and the open GitHub issue search
for GPT Mobile AI against PR 2651, initially at `abe7cd0fc28c`. The exported
build is 153 at `99a008ded3cd`. These observations do not establish behavior
on the newer branch or the overall success rate. The archive is one part of
a capture, with 50 dropped log records and no dropped critical records reported.
The retained tool-events table is empty. This does not prove no tools ran.

## Observations

The three retained run rows are failed, lasting approximately 31, 281 and
232 seconds. The 18 retained model invocation rows comprise 10 canceled,
5 failed and 3 not dispatched. Research logs record repeated 30-second planning
deadlines, approximately 120-second extraction deadlines, superseded queued
requests rejected before dispatch, and unavailable Gateway capability discovery.
The latest failure summary lacks a retained causal invocation. No native execution
qualification follows from the successful QNN library hash checks.

## Open issue triage

Issue numbers refer to the repository's open issue search at review time.
Batch reports may overlap individual reports. The following groupings describe
reported symptoms and investigation needs, without asserting a common root cause.

| Issues | Evidence and next verification |
| --- | --- |
| 4122 | Research partial with two read sources and one unread. Verify coverage and delivery receipts before marking complete. |
| 4121, 4119, 4106, 4104 | Replay and GitHub acceptance gaps. In 4121, CI evidence was missing despite 35 remaining calls. Verify revision-bound CI reads and criterion linkage. |
| 4120, 4100 | Generic chat failures with unavailable causal attribution. Capture typed failure and invocation identity. |
| 4118 | Tool policy changed at delivery. Verify the changed grant and checkpoint revalidation; preserve revocation enforcement. |
| 4117 | Selected profile matches but model identity differs. Verify saved profile and prepared route identity before dispatch. |
| 4116, 4107, 4105 | Provider unavailable, HTTP 502, timeout or payload failures. Reproduce with typed transport receipts and pinned routes. |
| 4115 | Provider reported 4096 reasoning tokens and zero visible bytes at the output limit. Verify visible-output recovery within the configured budget. |
| 4114, 4113, 4112, 4109, 4108, 4102 | Batched source, capacity, budget, head-change and combined failures. Inspect individual receipts and reproduce each class independently. |
| 4111, 4096 | Search reported unavailable, including attempts rejected before dispatch. Verify configured engine readiness and distinguish admission from provider failure. |
| 4110 | Combined synthesis failed topic and other local checks with zero repair rounds. Verify a funded repair or clearly qualified partial output. |
| 4103 | Admission rejected a 16384-token context with substantial safety and schema reservations. Verify measured capacity and compact request planning. |
| 4101 | PR head changed during inspection. Rebind evidence to the new SHA before evaluating checks. |
| 4099, 4097, 4098 | HTTP 402, HTTP 401 and network timeouts in source retrieval. Respect access restrictions and verify alternate authorized sources and timeout bounds. |

## Changes and remaining qualification

Research now stops additional route attempts after a superseded attempt is
observed, avoids poisoning model health for that local ownership rejection,
and checks the stop flag again after suspending preparation. Generation
deadlines remain stage-local so repeated planning timeouts do not by themselves
disable extraction on the same route. Regression tests cover these behaviors.

These changes do not qualify every issue above. Run the Android unit tests
and full validation with SDK 37, then exercise a real Research attempt with
queue supersession and stage-specific timeouts. Verify GitHub CI pagination,
current head identity, permission changes, and source access against the actual
configured services. Retain open issues until the relevant behavior is verified.
