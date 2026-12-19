# Status dashboard model composition repair

The Android build at shared PR head `134d312518ac611117708ff3e2454f3e2b62efb7`
failed compilation because both the new Status dashboard and the existing chat
narrator declared `GitHubProgressSnapshot` in the same package. The duplicate
declaration also caused misleading missing-property and constructor errors in
chat progress and summary rendering. Observed failed job:
https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49036962319/job/150834081458

The dashboard now uses `GitHubStatusProgressSnapshot` in its model, loader,
history, composables and tests. The existing chat narrator type and behavior stay
intact. The portable progress compiler now includes the exact hash-bound chat
snapshot declaration alongside the complete dashboard models. This composes the
two package-level types that previously compiled in isolated suites.

All **38 parser/history/loader tests passed**. The complete Status dashboard,
widgets and existing status tiles also compiled with pinned real Compose APIs
and the Compose compiler. This is API/compiler evidence, not runtime rendering.
The declaration receipt explicitly limits chat coverage to the snapshot type;
narration/provider code is not executed by this runner. Full Android/Hilt and
hosted exact-current revision checks remain required. Existing host cases were
refreshed rather than counted as new tests.

A concurrent worker fixed the same collision in `873d5a750`. During integration,
all six incoming model/caller/test files were compared after normalizing only the
new type name and matched this implementation exactly. The merged branch retains
one consistent Status type name and both workers' intended fix. Import formatting
was then checked; the earlier compiler receipt remains an observation of its exact
recorded input bytes rather than being relabeled after formatting.
