# Concurrent branch publication

The Gateway operation journal now checks for competing publications in the same SQLite write transaction that records a dispatch. The operation ID still prevents replay by the original job. The additional check covers different jobs with different request IDs, including workers with separate connections to the same database.

The target combines GitHub host, repository and case-sensitive branch. Ref creation and updates, opening a pull request and marking it ready reserve the working branch. Merge reserves both the working branch and base. A different branch can still proceed. Preparing an immutable tree or commit does not move a branch.

A worker encountering a pending publication receives `EXECUTION_PUBLICATION_PENDING` before dispatch. An acknowledged result or definitive rejection retires the reservation. A timeout or interrupted write keeps the branch reserved across lease changes. An independent observation of the original operation must match the job, operation, revision, binding and request reference and be durably recorded before it can release an uncertain publication. A competing worker still needs the normal fresh branch and permission checks.

The [five host cases](evidence/gateway20-publication-ownership-2026-12-12/host.json) use separate database connections, simulated responses and real Gateway recovery and checkpoint logic. Two older multi-case tests use separate branches for deliberately unresolved writes so each case reaches its intended failure. The new equivalent-branch tests explicitly verify contention. Independent Gateway journals and outside Git clients still rely on remote branch checks. The live concurrent-update and lost-response qualification scenarios remain open.
