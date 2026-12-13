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
