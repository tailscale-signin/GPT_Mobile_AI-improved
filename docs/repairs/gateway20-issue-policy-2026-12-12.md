# Issue actions and outstanding verification

The Android GitHub planner recognizes an explicit request such as “Fix all issues and close them after action is taken.” The accepted task fixes the policy for the issue cohort. The stricter default ordering remains in place for ordinary repair requests. A keep-open instruction excludes closure. Saved cohorts without policy metadata retain their original obligations.

For this policy, the planner calls for a published repair or targeted diagnostic change before considering closure. The policy does not grant write permission. Existing actor, task, repository and issue guards still apply. The assessment checks the live report, linked source diagnosis and a published commit naming the issue in its message. A commit for #10 cannot establish action for #1. The action must precede the guarded close. A subsequent live readback must verify the resulting state.

The saved issue resolution preserves the disposition, linked action receipts and outstanding work. The integration report lists the remaining checks. Closing an issue does not complete a missing revision test or verify an installed runtime. An earlier closure without a qualifying action fails the action criterion.

The host tests use synthetic observations. No real issues were changed. The tests cover intent, planning dependencies, restoration, exact issue matching, event ordering, readback, missing tests and outstanding runtime verification. They do not exercise Android rendering, physical transport or a live GitHub write.
