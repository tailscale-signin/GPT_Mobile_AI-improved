# Keep local publication review independent of the Gateway server

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. PR #2651 targets `main`
at `6435462ac6f306d63b720205a9f2aafc33de1e4d`. This isolated repair branch,
`repair/publication-review-import-20261213`, starts from the latest fetched PR
head `65f6f5a98e7c847a895f1412c69b4119af2dc812`. Its intent is to preserve the
local publication review tool's existing dependency boundary.

## Actual CI defect and current-source reproduction

[PR Validation run 49065553294](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49065553294)
tested predecessor `f4bf9f8937e3ac3b06e342fb984895645916b7aa`.
[Job 150927042001](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49065553294/job/150927042001)
reported one import error in the repository-contract step while its later Gateway
contract step was still running. The traceback retained in `ci-failure.log`
is an excerpt with trailing whitespace removed.

`test_gateway_publication_review` imported `reconcile_gateway_publication`, which
imports the pure `publication_scope` function from `engineering_operations`.
A module-level diagnostic import then loaded `v14.debug`, whose FastAPI dependency
was absent in this pre-Gateway-install stage. The failure was
`ModuleNotFoundError: No module named 'fastapi'`.

The same source edge remained present at `65f6f5a98`. A fresh Python 3.12.16 venv
created with `python3 -m venv --without-pip build/lean-publication-python` has no
installed FastAPI or other third-party packages. This actual interpreter, without
import mocks, reproduces the identical failure before the original review tests
can run. `lean-before.json` binds that observation to the original source hashes.

The before and after command is:

```bash
build/lean-publication-python/bin/python -I -m unittest discover -s scripts/tests -p test_gateway_publication_review.py -v
```

## Bounded dependency change

The sole production change moves `from v14.debug import diagnostic_execution_event`
to the beginning of `EngineeringOperations.save`. The import occurs before any
transaction or job projection. No dependency failure is caught or suppressed.
The runtime still imports and executes the identical diagnostic function at the
same post-transaction call site.

`publication_scope`, publication ownership, authorization, operation transitions,
hold reconciliation and the local review CLI remain unchanged. An AST comparison
in `qualification.json` confirms that the save body is unchanged after removing
the new initial import, and that `publication_scope` is unchanged. The only two
diagnostic symbol references remain this import and the original call in `save`.

## Executed regression scopes

| Scope | Tests | Result |
| --- | ---: | --- |
| Publication review in the real empty venv | 4 | All passed |
| Canonical Gateway runner: publication ownership and phone publication modules | 12 | All passed |
| Existing runtime diagnostic-context class | 5 | All passed |

There were no conditional skips or failures in these retained runs. They overlap
the preliminary direct executions and are not additional unique coverage.

The new lean controls confirm both that pure review imports do not load server
dependencies and that a runtime `save` with a missing diagnostic dependency fails
before entering a transaction or updating the retained job projection. Existing
review tests still enforce exact attempt identity, compare-and-set retirement and
preservation of unrelated or uncertain holds.

The new runtime case uses the actual engineering journal and `DebugLogStore`.
It dispatches the prepared operation, records its unknown outcome, and inspects
the exported diagnostic events for original operation/job identity, dispatch
state, error classification and trace identity. The durable journal and job
projection retain the same unknown outcome. Existing phone publication races,
owner identity, reconciliation, diagnostic revocation, expiry, storage and export
controls also pass. Provider responses and selected-profile inputs in these
fixtures remain controlled; this is not live GitHub or hosted qualification.

`qualification.json` records the exact commands, source hashes before and after,
and no input mismatches. `runtime.log` retains the canonical per-file summaries
and the named diagnostic-context results. Final generated inventories, the
integrated canonical gate and current-candidate hosted PR validation belong to
the root integration task. This repair does not change release or publication
holds.
