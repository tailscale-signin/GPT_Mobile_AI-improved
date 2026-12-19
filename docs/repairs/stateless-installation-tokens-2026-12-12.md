# Stateless installation-token compatibility and privacy

## Revision and qualification scope

This repair is based on `972effd5a88c02410ee5779c61ab37c98b5f6c17` in
`tailscale-signin/GPT_Mobile_AI-improved`, isolated branch
`work/stateless-installation-token-compat`, for draft PR 2651. The retained
[scope receipt](evidence/stateless-installation-tokens-2026-12-12/scope.json)
binds the changed source and tests by SHA-256. Parent integration and canonical
release validation are separate.

This is a scoped credential-format, privacy and generated-publication admission
repair. It does not complete any remaining AC or AK criterion.

## Published compatibility contract

GitHub's [installation-token format guidance](https://blog.github.com/changelog/2026-05-15-github-app-installation-tokens-per-request-override-header/),
including its May 26, 2026 regex update, describes approximately 520-character
`ghs_` tokens with two dots. Its recommended recognizer accepts letters, digits,
dots, underscores and hyphens after the prefix, with at least 36 characters.
GitHub requires consumers to treat these credentials as opaque strings.

Microsoft's [CREDENTIALW documentation](https://learn.microsoft.com/en-us/windows/win32/api/wincred/ns-wincred-credentialw)
limits the native credential blob to 5 × 512 bytes. The desktop's existing
printable-ASCII validation makes the byte and character limits equal.
Both primary sources were reviewed on December 12, 2026 before changing code.

## Changed boundaries

| Boundary | Production owners | Result |
| --- | --- | --- |
| Desktop storage and native entry | `gateway/desktop/github_credentials.py`, `gateway/desktop/native/MainWindow.Tools.cs` | Accept opaque credentials up to the native 2,560-byte limit. Empty, non-string, whitespace, control-character, non-ASCII and oversized values remain rejected by the storage validator. |
| Generated publication | `gateway/v14/engineering_secret_scan.py` | Recognize the full documented `ghs_` alphabet before generated file content, filenames or commit prose can reach Git writes. The repository scanner imports these same rules. |
| GitHub CI evidence | `gateway/v14/engineering_ci_failure.py` | Remove the entire token before bounded excerpts and retained evidence are produced, including tokens delivered across HTTP chunks. |
| Public issue reports | `authentication/issue_reports.py` | Remove all token segments from user-supplied report fields before public issue projection. |
| Host CI and capability receipts | `scripts/collect_ci_diagnostics.py`, `scripts/github_conformance_core.py` | Redact complete tokens before diagnostic truncation and nested receipt/path projection. |
| Android diagnostics | `ChatDebugRedactor.kt`, `DiagnosticPrivacy.kt` | Remove complete tokens in exported JSON, embedded JSON and persisted diagnostic text without requiring a secret-named field. |
| Android privacy and memory | `PrivateTextDetection.kt`, `MemoryLearning.kt` | Produce complete local masking ranges and exclude token-bearing observations from explicit, model-selected and recurring-topic memory capture. The recognizer revision advances to `contextual-private-spans-v3`. |
| Android patch admission | `GitHubPatchValidation.kt`, `GitHubEngineeringAuthorization.kt` | Reject newly added token-bearing lines while allowing removal or unchanged existing lines under the established patch policy. |

The redaction alternatives precede the legacy `gh[pousr]_` alternatives so a
legacy prefix match cannot leave dotted segments exposed. Existing classic
installation tokens and personal access tokens keep their previous handling.
The detector does not parse JWT contents or infer credential authority.

The account-pairing restrictions and Copilot installation-token exclusion remain
unchanged. In particular, desktop connection setup still checks `/user`; this
repair does not establish installation-principal support for that account flow.
It adds no installation-token minting, renewal, fallback or permission expansion.

## Executed validation

The six new Python regression methods were first run against the unpatched
Python owners at the base revision. All six exposed the original defects:
generated commit/filename admission, streamed CI evidence, desktop storage,
public issue-report HTTP projection, CI summaries, and conformance receipts.

The following focused command then discovered 56 tests: **55 passed and one
was skipped** because it requires native Windows Credential Manager:

```sh
/tmp/gateway20-venv/bin/python -m unittest \
  gateway.tests.test_gateway_generated_secret_scan \
  gateway.tests.test_gateway_engineering_rest_evidence \
  gateway.tests.test_gateway_desktop.SettingsTests \
  scripts.tests.test_ci_modernization.DiagnosticsTest \
  scripts.tests.test_github_capability_acceptance.TransportTests \
  authentication.test_app.IssueReportHttpTest.test_manual_report_redacts_complete_stateless_installation_tokens \
  authentication.test_app.IssueReportHttpTest.test_manual_report_and_retry_return_the_same_issue_after_restart
```

These checks include a 520-character dotted token, legacy formats, exact 2,560-
and 2,561-byte storage boundaries, malformed storage inputs, full-token removal
before truncation, oversized token-like text, and unchanged secret-removal and
placeholder publication behavior. The Linux WinCred adapter test verifies the
full bytes supplied to `CredWriteW` and zeroing of the retained backing buffer;
it is not a native credential-store qualification.

The pinned Kotlin JVM harness compiled five complete changed production owners
and their dependencies with four complete owner test classes. **20 tests passed**.
The same current tests against base-revision production had exactly **four
expected failures**. The harness uses 512 MiB for compilation and 256 MiB for
tests. It replaces only the explicit unused Android/DI boundaries and records
the source hashes and exact declaration slices; credential logic is not replaced.

```sh
python3 scripts/validation/stateless_installation_tokens_host.py \
  --repo . \
  --dependencies /workspace/scratch/25f390abe3e3/validation/pinned-jvm-dependencies \
  --out /tmp/stateless-installation-fixed
```

Add `--production-ref 972effd5a88c02410ee5779c61ab37c98b5f6c17` with another
output directory to reproduce the expected baseline failures. Dependency hashes,
source hashes, commands and boundary limitations are retained in
[the fixed receipt](evidence/stateless-installation-tokens-2026-12-12/android-fixed.json)
and [the baseline receipt](evidence/stateless-installation-tokens-2026-12-12/android-baseline.json).

## Not executed

- `GitHubEngineeringAuthorizationTest` has a new behavior regression but its
  Robolectric/Android JSON runtime was unavailable, so that suite was not run.
- Full Android Gradle compilation, instrumentation, device ICU, Keystore and Room
  integration were not run. The Android memory qualification gate remains unmet.
- Native Windows credential-store roundtrip, WPF compilation and UI interaction
  were not run.
- Live GitHub issuance, renewal and installation/account principal behavior were
  not exercised.
- Canonical full Gateway validation is owned by parent integration and is not
  implied by these focused receipts.
