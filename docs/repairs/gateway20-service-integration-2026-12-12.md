# Gateway 20 and Intelligence Engine 10 integration on December 12

The starting point was 8ecfec57. The unrelated objective ranking test fix from fb4a613b is included. The runtime remains 18.1.6 until qualification. No signed product or release is claimed.

## Changes and verification boundaries

| Requirement | Behavior | Remaining verification |
| --- | --- | --- |
| A07 | Startup observes persisted accepted work independently of periodic worker registration. | Kill and restart the Android process with accepted work on a device. |
| AF01, AF10 | The shared engineering coordinator dispatches work on I/O threads and limits queued reads. Low heap defers optional observation. | Measure control latency and frame timing on a constrained phone. |
| Y09 | The queue submission binds the approved PR, head, base and supported method. A queue entry only starts observation. A merge requires a stable result on the destination. | Exercise an actual protected GitHub queue. Unsupported or unobserved policy stays blocked. |
| Z04 | Group issues by a single explicit root cause assigned in repository labels. Similar error signatures remain candidates. | Validate label conventions against project maintainers' usage. |
| AA07 | Main-only Authenticode signing verifies the certificate, timestamp and final binary before provenance. Both publishers verify the receipt. APK signing stays in the existing signed workflow. | Run with approved keys on eligible main and verify the downloaded assets. |
| AE01, AE02 | An optional Windows service uses the existing supervisor and persists healthy startup observations across boots. | Register under a standard user, start, drain, reboot, check the new boot and engine, and uninstall on Windows. |

The Gateway also checks saved merge approval at dispatch, retains queue prohibitions, seals its managed Windows MCP file, expands credential masking, suspends access before local token removal and samples checkout usage during validation. These changes leave cross-surface authorization, broader credential coverage and hard storage quotas open. Service setup and signing configuration are documented in the [desktop guide](../../gateway/desktop/README.md).

## Host evidence

The [receipts](evidence/gateway20-service-integration-2026-12-12/) retain their source bindings. The Gateway runner executed 527 cases for 547 evidence entries. Several entries exercise the same test. Separate script runs cover signing, revision and publisher checks. Kotlin host runs exercised 107 observation and control cases, 72 workspace cases, 31 passive sync cases, nine conditional artifact cases, 21 issue cases and 24 remaining-work cases. The two intent compilers agreed on 47 inputs. Individually replayed cases overlap the complete suites and do not count as extra coverage.

The compatibility run covered 61 portable cases on Linux with Python 3.12. Controlled GitHub, model, credential and service responses cannot establish live account, real inference, Windows reboot, Android device or release behavior. No mandatory scenario was promoted on that basis.

## Package and CI follow-up

Run `python3 scripts/github_package_admin.py OWNER/REPO container NAME` from the checkout with the Gateway Python dependencies and the operator's configured engineering credential. Inspection is the default. A private package must identify the same private, active repository and its owner. The signed-in operator needs repository administration rights as well as the package permissions enforced by GitHub. An operator can select `--action delete-version` or `--action restore-version` with a numeric `--version-id`. The last version cannot be removed by a version request. Whole-package removal requires a distinct `delete-package` review. A `restore-package` review requires the corresponding local acknowledgment. Recovery also depends on the provider's retention and namespace rules.

The command displays the exact plan before any mutation. It accepts approval only from a local terminal and rechecks the account and inventory. Preserve the operator's private `~/.gateway-package-receipts` directory. An uncertain version operation permits only readback until resolved. An unacknowledged whole-package deletion requires investigation at GitHub. A missing package by itself cannot prove deletion. The operator command is unavailable to model tools.

Android preserves each reported job attempt before validating the jobs page. It suggests failures or timeouts eligible for an individual retry on that page. A suggestion grants no permission. Existing dispatch rechecks the job, commit, attempt and run. Provider-scheduled dependents and separately requested workflow-wide reruns remain distinct. The JVM runner compiles the actual page and retry owners, with the owned-ref predicate extracted from the fixture coordinator. The Ktor write transport and live GitHub account remain outside this test.

## Retained prohibitions

For B04, “implement but do not merge or publish” previously treated the last action as a request. Both parsers now carry a later prohibition through the rest of a joined command and reset it at an explicit contrast. They also recognize common negative forms and gerunds such as “without merging.” They matched on 58 inputs. The Gateway test reopened SQLite and continued the accepted objective with four prohibitions intact. Android ran 21 intent tests and 24 remaining-work tests. This checks the supported literal English grammar. If recompilation disagrees with an older retained contract, recovery stops for review.

## Windows record keys

Managed Windows installations protect the engineering database key with the account's DPAPI identity. Existing raw keys upgrade on write. The new representation must round-trip before atomic replacement. Portable password-encrypted archives keep their format, and Windows restore protects the key under the destination account before publishing the restored directory.

A host run passed 135 tests covering encryption, backup and associated owners. The nine conditional artifact tests also passed after recompilation. Substituted account protection covered re-opening, changed accounts, failed replacement, truncated data and recovery from an encrypted archive. The desktop suite includes a Windows-only test invoking DPAPI directly. It did not run on Linux. Standalone operating-system key storage outside managed Windows remains separate.
