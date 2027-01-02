# Android issue recovery on PR #4432

The intake covered 22 open issues and 20 follow-up reports. Work started on `e863708e562b62bbf53f248633256787d3076123` and integrated `17aa1ba282d0757abd3cf96272ca9b1215242e20` on `fix/gateway-sleep-aware-readiness-20261231`. The target base was `654d0de2e860e0597dfd079f1f850698c5a9a6bc`. The review used the action-taken closure criterion. Issue closure records the remediation work. Device qualification, release and proof of each historical cause remain separate.

## Actions by issue

| Reports | Change and regression coverage | Limits |
| --- | --- | --- |
| #4454, #4466, #4475 | SearchTopicPlan and AppAssistedSearch preserve explicit filters, bound generated publisher filters and keep a parallel query free of automatic restrictions when possible. SearchTopicPlanTest and AppSearchAcquisitionCases exercise these controls. The integrated parent also excludes a seed-based research job from text engines. | Access challenges remain in force. A particular upstream engine can still refuse a query. |
| #4455, #4456, #4457 | GitHubExecutionContinuation and GitHubIssueSourceOrder let an independent issue lookup proceed after specific trusted, local read refusals. GitHubIssueSourceOrderTest rejects dispatch, mutation, permission and reconciliation cases. | The rejected selector stays unchanged. Neither the missing selectors nor the two unsuccessful HTTP 200 response bodies can be recovered from these reports. |
| #4458, #4460 | GitHubAcceptanceWork can request a different source range or an existing CI job when a blocked informational claim has linked but insufficient evidence. GitHubVerificationExecutionTest exercises the original failure and denial, invalidation, malformed counts, dependency and write boundaries. | Rejected evidence cannot qualify the claim. The original assertions still require proof. |
| #4459 | OutputLimitRecoverySession handles finish-reason variants for a fully metered reasoning-only response. ChatRepositoryImpl includes the automatic profile setting and preserves explicit reasoning controls. OutputLimitRecoverySessionTest checks the metering and recovery boundaries. | No extra provider allowance is granted. |
| #4461, #4463 | GitHubPinnedPathResolver separates same-name candidates from unrelated directory hints. It offers bounded regular-file suggestions for directory reads. GitHubPinnedPathResolverTest covers moved and ambiguous paths, directories, links and submodules. The claim and answer suites also check downstream validation and rewrite paths. | A suggestion provides no proof of source content. A missing or ambiguous path can still need correction. |
| #4462 | An eligible Groq optional-tool refusal can trigger one text-only answer from already collected search evidence. OutputLimitRecoverySessionTest covers repeated refusal, output limits, uncertain dispatch, required tools, missing evidence, replay vetoes and partial text. | No tool call is replayed. The historical report lacks the exact rejected choice. |
| #4464, #4465 | GitHubVerificationExecution matches the scheduler's active criterion ID before older text digests and respects dependencies even when an assessment omits them. It surfaces independent work without changing completion or execution authority. GitHubVerificationExecutionTest covers conflicting text, blocked rows and partial assessments. | A saved checkpoint does not identify the cause of a prior foreground interruption. |
| #4467 | The integrated parent distinguishes an owned optional photo cancellation from a failed tool. IssueReportContext and the reporting service retain six public operation families. IssueReportContextTest and test_incident_report_contract verify the closed vocabulary and removal or rejection of private suffixes. | The original two generic failures do not establish a particular operation or remote outcome. No retry is inferred. |
| #4470, #4473 | PrimaryReportReader falls back to single-page extraction from the same PDF within the original call and time limits when a legacy extractor omits offsets. PrimaryReportTest rejects inferred boundaries for combined text. | Native PDF rendering, OCR and companion behavior still need Android qualification. |
| #4471, #4472 | ResearchAcquisitionPlan and AppAssistedSearch distinguish a missing URL from repeated transport failures, lower the priority of failing hosts and reduce the next read wave under congestion. AppSearchAcquisitionCases checks source ordering and recovery. | A removed page remains unavailable. Alternate sources need independent validation. |
| #4474, #4476, #4477 | ReadUrlTool rechecks time after waiting for parser memory and before spending page allowance. ReadUrlFailureReceiptTest checks the exact unsent receipt. AppAssistedSearch can move to a different lead under the same acquisition window. | A sent request or unknown outcome retains its original accounting and reconciliation rules. |

## Validation

The focused runners use repository-pinned dependencies. They exercise Kotlin owners and selected integration paths with controlled external services. Run the named scripts from `scripts/validation` with a fresh output directory and the pinned dependency directory.

| Runner | Passing cases |
| --- | ---: |
| `issue_source_recovery_host.py` | 30 |
| `verification_execution_host.py` | 39 |
| `verification_checkpoint_host.py` | 15 |
| `claim_repair_intelligence_host.py` | 76 |
| `intelligence_execution_host.py` | 379 |
| `instant_pro_search_host.py` | 375 |
| `read_url_crawler_host.py --split-compilation` | 59 |
| `app_search_dispatch_host.py` | 8 dispatch and 8 reservation |
| `python3 -m unittest discover -s authentication -t . -p 'test_*.py'` | 330 |

The listed runners exited successfully. The dispatch suite completed with a 380 MiB JVM heap. With full Git history available, `bash scripts/validate-local.sh fast` exited successfully with 1,872 tests run, 10 skipped. Kotlin lint on the changed files, the generated inventory checks and `python3 scripts/check_release_scope.py --staged` passed.

Two pinned-path regressions, the blocked unsupported-claim regression and the report-service vocabulary test failed before their fixes and passed afterwards. The non-generated Kotlin changes have file-list digest `fe1a0686fe80c985b38a92baa107afd3a12f8bb792be8ba5ba4b4ca80d5df4ef`, computed by sorting the changed Kotlin paths, excluding AppAuditSourceInventory.kt, then piping the per-file sha256sum output through sha256sum.

Gradle exited during local configuration. The production compilation memory check could not verify the required 8,960 MiB of headroom. No Android device was attached. The host results do not measure device performance, provider billing or live responses.
