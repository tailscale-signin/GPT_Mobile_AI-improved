# Intelligence Engine 29: answer first, check second

**Status:** first part of stage 1 implemented, 29 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 28](intelligence-engine-28.md) and the
[recovery of GitHub reports](github-review-report-recovery.md).
**Source:** one diagnostic bundle with six GitHub runs on a phone.

## 1. What went wrong

In one PRO run the model finished a review of more than 10,000 characters. The app then asked a model to list the
statements of that review, so that it could compare them with the saved GitHub results. The list came back in a
format that the app could not read, twice. The app replaced the review with a notice of about 1,100 characters.
Continue printed the same notice again, two times, without a new request.

The cause was one condition with 16 parts in `GitHubVerifiedSession`. Four of them described the check and not the
answer: the check failed, the report used its fallback, the report code had a fault, or a receipt could not be kept.

## 2. Rules

1. **The check never decides whether the person sees the answer.** It adds marks and gaps below the answer.
2. **Only a reason outside the check holds an answer back.** `GitHubDraftDelivery.Hold` lists every such reason.
3. **Continue shows a finished answer only if the person has not seen it.** A small record holds the digest of the
   answer and its state, `FINISHED` or `SHOWN`. It is written when the model finishes and again after delivery.
   Text that the app wrote and replies that were cut off use the same checkpoint but never get this record. An
   answer that an earlier version hid appears on the first Continue.
4. **A shown draft is not proof.** It keeps the heading "Unverified AI draft", it never enters the claims, and it
   never completes a task. A sentence that reports finished work, or a line that contains a credential, is still removed. The draft
   says how many were left out. A sentence that only asks, proposes, warns or states a condition stays.

| Hold | Reason |
|---|---|
| `NO_FINISHED_DRAFT` | The model was interrupted, or the text comes from the app |
| `ALREADY_SHOWN` | Continue has this exact answer above it |
| `REQUESTED_FORMAT` | The person asked for an exact output format with its own delivery |
| `SEPARATE_REPORT` | Tool test, issue checkpoint and package repair print their own report |
| `UNSETTLED_WORK` | A child task, an uncertain write or an open approval can still change the facts |
| `PENDING_DECISION` | The task is blocked, rejected or waits for an approval |
| `UNTRUSTED_EVIDENCE` | No successful read, or a read that is revoked, foreign or not eligible |

## 3. What did not change

- The task still ends as unfinished when the check failed. Retry, resume and approval rules are the same.
- The correction of an unreadable list is still limited to one attempt. Continue does not start a new one.
- The answer appears after the check ends. It is not yet visible while the check runs.

## 4. Not done yet

| Stage | Content |
|---|---|
| 1, rest | Keep the answer as its own record, show it before the check starts, and mark single sentences instead of the whole draft |
| 2 | Read the changed lines first in every review |
| 3 | Match the reading and the check to the chosen level, stream the text, and let Continue always add something new |
| 4 | Order CI facts and test whether a model is ready before a task starts |
| 5 | Parallel work for PRO and Ultra |
| 6 | Remove the conditions that these stages replace |
