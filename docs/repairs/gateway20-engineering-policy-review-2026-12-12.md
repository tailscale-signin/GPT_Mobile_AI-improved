# Measured engineering policy review

This follow-up starts at `14b352390` on draft PR #2651. The [ledger](../architecture/gateway-20-intelligence-10.json) identifies implementations for 315 of 400 requirements, with 85 still partial. 265 requirements have at least one evidence link. The 775 host evidence records include 703 matching the current source and 72 historical records.

## Model qualification and coding outcomes

Q03 and AH06 use the existing production qualification reports. Run the offline check from the repository root with a report from a trusted Gateway capture.

```sh
python gateway/qualify_engineering.py --qualify-model observed.json --output model-gate.json
```

The gate checks the selected model, revision, evidence scan, complete scenario set, terminal evidence, observed failures and named behavior tests. The output separates first-attempt coding success and repair attempts for unfamiliar bugs and CI recovery. A report can fail even with a high aggregate score. These checks evaluate the supplied measurements. Hashes detect changed inputs within a report and provide no independent proof of the report producer.

## Sampling policy comparison

AN07 and AN08 support a matched baseline and candidate captured on the same build. Run the gate before selecting a new sampling policy.

```sh
python gateway/qualify_engineering.py --gate-sampling-policy baseline.json candidate.json --output policy-gate.json
```

Each trial needs distinct jobs and captures. The version 5 case contract separates the sampling policy from frozen task inputs. The model, selected route, source, host validation policy, capability grants, conversation, instructions, memory mode and budgets must match. Historical report schemas remain available for descriptive scores.

The command exits with status 2 on failure. A regression in any measured scenario, a lost first-attempt success, or additional repair attempts holds the baseline even when total points increase. A successful comparison means the candidate is eligible for review. The command has no authority to change a model, grant, running task or deployed policy.

## Subsystem ownership

AN02 adds ownership and handoff details to the existing architecture impact report.

```sh
python scripts/gateway_architecture_registry.py --staged --output build/reports/gateway-impact.json
```

The report groups all 400 requirements by subsystem and primary component. It distinguishes primary source files from supporting tests and shared evidence. Canonical Kotlin state owners and exclusive mutation methods come from the authority policy in the same Git tree. The impact report identifies transfers between components, including additions and retirements.

## Scope of verification

The [new checks](evidence/gateway20-policy-evaluation-2026-12-12/host.json) cover controlled model reports, simulated policy changes, CLI exit behavior and component ownership. The [refreshed checks](evidence/gateway20-policy-refresh-2026-12-12/) reran the five affected prior records. These fixtures do not qualify an actual model or release. The seven outstanding scenarios in the [branch review](gateway20-branch-revision-review-2026-12-12.md) remain open.
