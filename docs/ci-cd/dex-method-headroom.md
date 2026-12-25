# DEX method headroom and regression evidence

The early gate measures compiled D8 `code_item.insns_size` before native builds
and APK compression. It remains in `build-apk.yml`, `ui-review-apk.yml` and
`pr-validation.yml`. Final packaged and R8 method audits remain necessary because
packaging and optimization can change the measured methods.

## Thresholds

| Measured code units | Tier | Result |
| --- | --- | --- |
| Below 12,000 | Healthy | Pass |
| 12,000–13,999 | Refactor | Pass with advisory headroom evidence |
| 14,000–16,382 | Critical | Pass with critical headroom evidence |
| 16,383 and above | Oversized | Fail |

The existing rejection boundary is unchanged. The lower tiers provide a target
for decomposition; they do not waive the gate or newly reject unmeasured work.
`code_units_before_warning` now means distance to **14,000**. The separate
`code_units_before_rejection` means distance to **16,383**. Zero means the
boundary has been reached, and negative values mean it has been exceeded.

`check_chat_method_size.py` exposes these same tiers in packaged reports.
`check_research_dispatch_size.py` measures every Combined planner method and
generated continuation, so moving logic into a new planner helper cannot remove
it from either the early or packaged audit. Existing required entry-point checks
continue to reject missing production wrappers and coroutines.

## Review an individual build

The early checker appends a bounded table to `GITHUB_STEP_SUMMARY` automatically.
It shows the source revision, largest methods, tier, warning/rejection headroom,
and descriptor-derived source filename candidates. Source candidates are navigation
hints. They do not establish a source-map match or identify a responsible commit.

Version-two JSON reports retain the complete measured method inventory, including
the exact class, method name and DEX prototype. This distinguishes overloaded
methods and allows comparison even when a method was previously outside the
largest 25. Console output omits the full inventory; the retained JSON artifact
contains it. Reports remain under `build/reports/project-dex/` and are already
included by the existing workflow artifact retention steps.

The report source revision is the checkout revision, including a GitHub synthetic
merge commit when the workflow uses one. It must not be substituted with a
different pull-request head SHA.

## Compare with a qualified baseline

No historical baseline is fabricated or automatically selected. First select the
version-two DEX report from a revision whose applicable checks have actually
succeeded. Verify its source SHA and artifact digest. A passing DEX report alone
does not establish that the revision passed full Android, security or device
qualification.

The checker supports an explicit comparison against those immutable inputs:

```bash
python3 scripts/check_project_dex.py \
  app/build/intermediates/dex/debug/mergeProjectDexDebug \
  --source-commit "$CANDIDATE_SOURCE_SHA" \
  --report build/reports/project-dex/debug.json \
  --baseline "$QUALIFIED_DEX_REPORT" \
  --baseline-commit "$QUALIFIED_SOURCE_SHA" \
  --baseline-sha256 "$QUALIFIED_REPORT_SHA256"
```

The baseline requires a successful version-two report, both immutable pins, the
same debug measurement and scope fingerprint, and a complete, unique inventory
with valid prototypes and sub-limit measurements. Missing, altered, failed,
ambiguous, truncated or incompatible inputs fail the requested comparison. The
current measured sizes remain in the error report, including any actual
oversized findings; an invalid baseline cannot hide them.

Matching class/name/prototype identities report signed changes in code units,
the largest increases, and counts of increases and decreases. New or renamed
compiler identities retain **unknown** prior sizes. Removed identities are
counted separately. Neither renames nor absent methods are converted to a
zero-byte baseline or claimed as a measured improvement. Compiler changes can
also affect sizes, so review the actual source diff before attributing a change.

When no qualified baseline is supplied, CI still enforces the absolute DEX gate
and explicitly reports growth as **unknown**. It does not turn an arbitrary
earlier run, a failed report or a partial method list into a regression baseline.
Version-one reports remain useful historical evidence but cannot serve as exact
overload-aware baselines.

## Focused regression checks

```bash
python3 -m unittest \
  scripts.tests.test_project_dex \
  scripts.tests.test_chat_method_size \
  scripts.tests.test_combined_dispatch_size \
  scripts.tests.test_build_stability
```

These checks exercise executable DEX fixtures, overloaded prototypes, exact
threshold boundaries, malformed and stale baselines, actual extracted planner
helper detection, and the production workflow commands that must stop before
native compilation when DEX is oversized. They do not replace compilation and
packaged qualification of the actual application revision.
