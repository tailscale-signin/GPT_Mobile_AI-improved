# Interactive GitHub design decisions

Repository tailscale-signin/GPT_Mobile_AI-improved, parent PR #2651.
Base main at 6435462ac6f306d63b720205a9f2aafc33de1e4d.
Working branch feature/windows-native-benchmark-kit at 9b1bfb08a5d466bbc6af72ce9248fdab69cca21c.
The concurrent branch update was preserved before publication.

Intent: add native structured design selection in GitHub conversations, persist
choices, and hand approved selections to the existing execution path. Preserve
the independent recorded-check table and existing workflow controls.

## Implementation

GitHub request instructions emit a bounded structured design block for design
requests. The native card replaces the block when valid, and retains ordinary
Markdown for invalid or incomplete output. Selection supports mandatory items,
dependencies, conflicts, alternatives, search, grouped selection, custom
requirements, undo/redo, preview, copying and compatible implementation.
Selections and revision history use the existing encrypted workspace draft
store, scoped to the chat and GitHub workspace. Temporary and privacy-locked
chats keep selections in memory.

Implementation requests go through the existing chat execution and permission
path with selected criteria and exclusions. The card links to observed run
status when the corresponding user turn and run are available. Feature verification uses the protected run acceptance receipt. Each approved
criterion is bound to its design revision and feature, and requires accepted
change and validation obligations with linked receipts. The UI checks the run,
ownership fence, message and response identity. Missing, incomplete or mismatched
evidence leaves the feature pending. A run status alone does not establish acceptance.

An optional workspace preference setting remembers choices for matching design
and feature identifiers. Turning it off clears the stored preferences. Revision
comparison shows added, removed and changed features.

The workflow button remains visible during generation and allows a follow-up
when the composer is available. Recorded-check tables are unchanged.

## Qualification

Focused Kotlin tests cover selection constraints, revisions, commands, large
designs and incomplete output. Android compilation and tests require hosted
qualification because this environment cannot download the Gradle distribution.
Host validation is recorded separately from Android qualification.

## Feature verification follow-up

Repository tailscale-signin/GPT_Mobile_AI-improved, base main
6435462ac6f306d63b720205a9f2aafc33de1e4d, parent PR #2651,
branch feature/windows-native-benchmark-kit at
30ac18d13313e6e4d070c0db16d43f086a8f0931.

Intent: project existing run-owned acceptance evidence onto exact approved
feature criteria, retain proof with the protected run receipt, and render
verified features only after checking ownership and response identity.
