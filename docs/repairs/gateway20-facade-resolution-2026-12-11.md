# Gateway 20 tool-facade name resolution

The existing progressive catalog resolved case-insensitive names with the first
matching inventory row. It also normalized
`github_pull_request__github_api` to an unscoped `github_pr` alias, allowing a
single differently scoped facade to replace the explicitly selected connection.

`AuthorizedToolNames` now resolves only against the current model-visible
inventory. Exact names take precedence. A spelling or unscoped alias needs one
candidate; multiple candidates remain ambiguous. An explicit connection suffix
must remain present after alias normalization. Similar action names, identical
schemas and matching name prefixes do not prove account or capability equivalence.

The progressive catalog checks for ambiguous selectors before cold acquisition
and again before selection after any completed acquisition. It returns bounded
exact-name alternatives without changing the active schema window or granting
permissions. Repeating the same ambiguous selector cannot open another
connection merely to rediscover the same choices. Executors retain their existing
independent authorization checks.

## Executed scope

`scripts/validation/tool_facade_names_host.py` compiles the entire production
name-resolution owner and the complete five-case JUnit class with pinned
dependencies. All five cases passed. Reintroducing connection-suffix fallthrough
in a scratch-only negative control compiled successfully and caused exactly the
two expected scope-isolation tests to fail. The receipt binds source, tests,
runner and dependency hashes.

The full `ProgressiveToolCatalog` integration test was added but is not executed
by this small host runner. Its source hash is explicitly recorded as an
uncompiled integration dependency. Kotlin formatting passed for the changed
owners and tests. Full Android compilation and the complete catalog test remain
required by the integrated candidate's existing gates.

E09 remains **PARTIAL**. This closes concrete alias ambiguity and scope-retention
defects; the existing catalog does not yet carry a common verified operation,
account and transport identity capable of safely coalescing arbitrary equivalent
facades across providers. The implementation deliberately preserves those
alternatives instead of inventing equivalence from tool descriptions.

Evidence: `docs/repairs/evidence/gateway20-facade-names-2026-12-11/receipt.json`,
`production-junit.log` and `negative-control-junit.log`.
