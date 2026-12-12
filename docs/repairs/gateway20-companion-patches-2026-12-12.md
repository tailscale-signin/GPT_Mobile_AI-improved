# Adding tests and pinned dependencies to a retained patch

The engineering workspace can now extend a retained implementation with a related test or fixed dependency update in one new candidate. This covers the scoped U06 and U07 paths. The command, repository, source revision and worker scope remain subject to the existing checks.

1. Run an approved exploratory check to retain the implementation. Use its check ID with `affected_tests` to discover test candidates at that revision.
2. Inspect the relevant files. Existing edits require the exact source blob and exposed range. Dependency changes require the complete manifest.
3. Use `check` with the original `candidate_check_id`, an approved `check_index`, `extend_candidate` set to true and a `proposal.changes` list. Each entry must include `for_source` naming a non-deleted implementation path in the retained patch. Use a regular change for a test file. To change a pin, include `version_edit` with `name`, `old` and `new` alongside the manifest path and expected blob SHA.
4. Inspect the new check output and select the resulting check ID for complete review. The parent remains available for comparison. An identical candidate may reuse its own matching check. A changed patch cannot inherit the original verdict.

The operation supports simple exact Python requirement pins and string aliases under the Gradle version catalog's versions table. Hashed requirements, includes, conditional markers, ambiguous matches and unsupported manifests require separate handling. The operation does not fetch packages, change dependency verification metadata, resolve locks or establish behavior coverage. The combined candidate is limited to 20 files and 512 KiB of resulting text.

The [host cases](evidence/gateway20-companion-patches-2026-12-12/host.json) run the actual checkout and candidate logic. The fixture runs the approved Python command locally in place of Docker. It checks that an outdated assertion fails, the corrected assertion passes and the other Gradle pins and original line endings are preserved. No external package resolution or release qualification is claimed.
