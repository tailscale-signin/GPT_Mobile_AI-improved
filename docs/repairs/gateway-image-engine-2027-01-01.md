# Gateway image model expansion — implementation ledger

## Scope and revision

- Request: review, improve and implement the Image Studio Gateway model expansion.
- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Target: existing draft PR #4432, `fix/gateway-sleep-aware-readiness-20261231`.
- Inspected starting head: `fbd1b5a306fc33988087d0edc3a6dbe30b8be1b1`.
- Inspected base: `main`, `654d0de2e860e0597dfd079f1f850698c5a9a6bc`.
- Local integration branch: `work/image-gateway-expansion-20270101`.
- Separate local worktrees own discovery/workflows, Android marketplace, and local engine/lifecycle changes. The integration owner alone updates the shared PR.

## Existing behavior retained

The starting revision already has ten curated model bundles, ComfyUI family-specific workflows, verified resumable downloads, install/pause routes, Android marketplace controls, LoRA/ControlNet controls, full chat image previews, and shared workload residency. This task extends those paths rather than creating parallel owners. Local inference continues to use the configured Gateway connection without a separate Image Studio API key or pairing flow.

## Acceptance and ownership

| Requirement | Source owners | Acceptance evidence |
| --- | --- | --- |
| Discover supported models and dependencies in nested folders; preserve exact selected files | `gateway/v14/image_catalog.py`, `image_comfy.py`, data-only model profiles | Real discovery-to-workflow regressions, missing/ambiguous dependency and unsafe-path cases |
| Preserve per-model limits and distinguish renderer compatibility from file presence | ComfyUI discovery and request admission; Android model controls | Batch/size refusal and node/loader compatibility cases |
| Reliable large model installation, pause/resume, verification and per-model retained state | `image_market.py`, `image_download.py`, `image_routes.py` | Interrupted/cancelled downloads, storage preflight, verified activation, state reconciliation and route tests |
| Search and filter the Android marketplace; select installed models on the same Gateway | `GatewayImageMarket.kt`, `GatewayImageMarketDialog.kt`, Studio session/persistence | Parsing/filter/action tests and selected-model binding checks |
| Expand exact local engine selection and preserve safe GPU handoff | `image_tools.py`, desktop setup, shared model lifecycle | Adapter dispatch and lifecycle regressions |
| Keep generated package/reference metadata current | Gateway manifest and repository generation scripts | Canonical generated checks and package validation |

## Validation status

Integrated changes include nested discovery, local workflow profiles, exact local service selections, family limits, live node/loader compatibility, per-model install recovery, storage preflight, verified-file receipts, safe removal admission, Android search/filter/progress/selection/default controls and verification of detected curated files. Local variants found outside the curated install paths remain selectable without downloading duplicate root files. Reusable encoders and VAEs remain installed after a model's weights are removed.

Concurrent PR commits through `459fb095c33aff8eeaa0992a3c3b8a5b3313536c` were merged, retaining shared managed ComfyUI, safe GPU switching, private inference, chat motion and unrelated intelligence changes. Conflicting Python discovery changes were reviewed together and tested. The full 203-case focused Gateway set was repeated after the final concurrent merge: 199 passed and four real-Blender opt-in cases were skipped in 32.484 seconds.

- Integrated Gateway run: **203 tests, 199 passed, four skipped**, in 33.281 seconds. Suites: `test_image_model_discovery`, `test_image_install_recovery`, `test_image_market_routes`, `test_image_marketplace`, `test_image_tool_catalog`, `test_image_dispatch_binding`, `test_gateway_desktop_image_studio`, `test_gateway_desktop_3d_studio`, `test_gateway_model_lifecycle`, `test_network_image_access`, `test_private_inference`. The four skipped tests require explicitly opted-in real Blender.
- New Android marketplace host suite: **11 focused JVM tests passed** using complete `GatewayImageMarketModels.kt`, complete `StudioModels.kt` and source-exact Gateway protocol declarations. This is a narrow host compilation, not full Android qualification. Changed Kotlin files passed ktlint 1.3.1.
- Full Android focused build reached resource generation and `:app:kspDebugKotlin`, then its Gradle daemon disappeared without source diagnostics. The cause was not established. The repository's large-production compiler memory check could not establish the required 11008 MiB budget and refused a further local attempt. No memory gate, dependency verification or test was disabled. Compose, manager, persistence and the added Ktor dispatch regression still require the Android CI build.
- During the first pass, no `dotnet` executable was available for the native WPF change; native qualification was added during the continuation below. No Windows/GPU generation, physical Android session or model weight download was performed. No quality, speed or 16 GB VRAM fit claim follows from these host tests.
- Canonical host checks passed for architecture ownership, intelligence inventories, generated metadata, dependency declarations, package integrity, secret scanning, Android regexes and resources. The repository script run executed 1,859 tests: 1,848 passed, ten were skipped and one audit test could not read a missing historical Git blob. After fetching its seven pinned historical inputs, all three tests in `test_engine20_coverage` passed; no test or source logic was changed to obtain that result. The remaining regex and resource steps passed separately. This was not a second full script-suite run.
- The exact release-scope check passed after registering the new image files and 27 previously omitted paths whose contents were identical to the concurrent PR head. Existing release requirements and limitations were retained; no wildcard allowance was added.

The image-specific test modules and network image access suite are included in the canonical Gateway suite inventory, including its CI shards. Required checks are evaluated against the final integrated head; no merge, publication or installed-version success is implied by this ledger.

## Release policy

Preserve concurrent work; integrate by fast-forward or non-destructive merge after refreshing the PR head. Never force-push or write directly to `main`. Merge/publication remain conditional on the repository's applicable required checks and release evidence. Missing, pending, skipped, cancelled or failed required checks are not success.

## Continued implementation review

The continuation starts at PR head `9b47204c3d4e9da3267aa00a83458d48a2bc8189` with the same main base. It retains the prior implementation and concurrent emulator readiness fix. Review ownership remains split between Android controls, renderer/workflow contracts, installer/catalog recovery, and root integration/desktop/CI.

New acceptance checks cover preservation of model-specific default sampling, model size and mask capabilities, usable long variant lists, complete multi-pipeline Diffusers selection in desktop and server dispatch, and any reproduced installer state defects. These additions require regression evidence before integration; previous host results do not qualify newly changed sources.


### Continued implementation and verification

- Preserved concurrent PR work through `ae0f6626b59817d954a30636b38330a8689b953a`, including the seven-level Image Studio quality instrumentation. These changes do not replace the existing intelligence slider or device-renderer presets.
- Completed native desktop lists and exact backend binding for up to 16 explicitly configured Diffusers pipelines. An unavailable selected pipeline does not hide another available one. Existing singular settings remain compatible.
- Corrected desktop renderer readiness, exposed bounded local-profile warnings, and fixed the Ming setup path acquiring its own installation lock twice. The retained shared guard still excludes concurrent phone installs and removals.
- Corrected Qwen Edit 2509 conditioning and source latent, SDXL Turbo scheduler/step bounds, and ControlNet denoising. The managed ComfyUI node contracts and official workflow templates supplied the expected structures; this is not a GPU quality measurement.
- Fixed loss of partial downloads after ignored Range responses during low storage, a final removal observation race, and stale per-model installer ownership. Three regression controls fail on the previous implementations and pass on the changes.
- Integrated Gateway run: **222 tests, 218 passed, four real-Blender opt-in cases skipped**, in 30.830 seconds. This extends the previous 203-case set with desktop selection, Ming install and workflow contract coverage. After the final displayed-profile-warning fix, all eight desktop selection and Ming integration tests passed.
- Native contract suite: **919 assertions passed** on .NET SDK 10.0.405. The Windows WPF project cross-built with **zero warnings and zero errors**, using its configured Windows target and self-contained runtime. A first output-copy attempt ran out of temporary host storage; after removing only this task's generated output and duplicate package archives, the same build completed. No build setting or package verification was disabled.
- Independent reviews compared native ID parsing against Python validation, exact pipeline dispatch, readiness filtering and install exclusion. The discovered hidden-profile-warning issue was fixed and covered before publication.
- Actual Windows GUI operation, GPU model loading/generation, physical Android interactions and 16 GB VRAM suitability remain unverified. Android host and CI results are recorded separately; passing workflow schemas and host contracts do not establish visual quality.
- Continued Android validation: **36 scoped JVM tests passed** (11 marketplace, 10 model capability/payload/policy, 12 complete StudioForm tests and three source-exact Gateway dispatch declarations with an explicitly in-memory HTTP boundary). The earlier implementation fails all ten added capability regressions, and a prepared expansion-mask regression also failed before correction. All ten changed Kotlin files passed ktlint 1.3.1. Two real Ktor MockEngine regressions remain for the Android CI gate; this host harness does not qualify full Android, Compose or actual networking. Small host compiler retries were killed without diagnostics while temporary host memory was tight; after the completed .NET SDK/cache/output was removed, the scoped run passed. No full Android compiler memory gate was bypassed.
- The complete canonical `scripts/validate-local.sh fast` run passed on the continued integration: **1,860 script tests, 1,850 passed and ten skipped**, followed by Android regex checks (4,050 literal patterns, zero errors), resource checks (71 XML files), icon provenance and QNN provenance checks. Earlier historical-source hydration remained intact; the continuation run had no failing script test. The subsequent concurrent `bcd8907c036478846654ea11f8973358f067286b` change touches only the existing research-policy host harness and is preserved.
