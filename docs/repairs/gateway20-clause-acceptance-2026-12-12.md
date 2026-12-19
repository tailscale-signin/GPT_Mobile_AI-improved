# Acceptance criteria for compound engineering tasks

This review follows [local Git and CI resumption](gateway20-local-git-and-ci-wake-2026-12-12.md) on draft PR #2651. At this revision the [ledger](../architecture/gateway-20-intelligence-10.json) records 319 identified implementations and 81 partial requirements. 267 requirements have evidence links. The 793 host records include 721 matching source hashes and 72 historical records.

## Enabling and rolling back the change

For a repository with saved objective templates, set `"compound_acceptance": true` in its host validation policy to allow Gateway to combine templates for a new task. The default is off. Desktop policy edits retain this setting. The setting must be a JSON boolean. Set it to false to stop composition for new requests. A policy change also changes the policy fingerprint. Replaying an accepted request returns its existing job.

Explicit acceptance requirements, an approved draft repair contract and a unique template for the entire objective retain precedence. Combining templates cannot grant permission to write, promote, merge or publish.

## How matching works

Consider a repository whose host has approved two objectives, each with a distinct requirement ID, file mapping, exact check and named behavior test.

| Requested clause | Approved requirement | Named behavior test |
| --- | --- | --- |
| Repair the build | build-fix | Fixture.build |
| Fix login | login | Fixture.login |

With the setting enabled, the request “Repair the build and fix login” selects both contracts. The same two instructions can appear as a numbered list. The preflight links each recognized request to its original UTF-16 range and requirement IDs, and records prohibitions separately. The stored job retains these bindings. A completed mapping describes which tests must pass. It does not establish that they passed.

The supported English directives use exact host phrases after a list marker is removed. Matching ignores case on the initial verb and preserves case in its arguments. Explicit file targets must appear in the mapping. Unknown, quoted, conditional, conflicting or ambiguous clauses prevent automatic selection. Source-changing criteria cannot be assigned to an inspection or verification request. Missing test producers, ID collisions and invalid dependency graphs also block admission.

## Evidence limits

[Eight host tests](evidence/gateway20-acceptance-clauses-2026-12-12/host.json) cover B03 and AN05, including SQLite reopen and host policy rollback. [71 refreshed cases](evidence/gateway20-clauses-refresh-2026-12-12/group-0.json) cover earlier observations affected by these edits. Tests used a controlled image probe. This change does not validate free-form natural language, exercise an installed Windows desktop or qualify a Docker runtime. The seven outstanding [release scenarios](gateway20-branch-revision-review-2026-12-12.md) remain open.
