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

Concurrent PR commits through `f5caaa35a4fefb23f515a72d331ab1c9eb28687a` were merged, retaining shared managed ComfyUI, safe GPU switching, private inference and unrelated intelligence changes. Conflicting Python discovery changes were reviewed together and tested.

- Integrated Gateway run: **203 tests, 199 passed, four skipped**, in 33.281 seconds. Suites: `test_image_model_discovery`, `test_image_install_recovery`, `test_image_market_routes`, `test_image_marketplace`, `test_image_tool_catalog`, `test_image_dispatch_binding`, `test_gateway_desktop_image_studio`, `test_gateway_desktop_3d_studio`, `test_gateway_model_lifecycle`, `test_network_image_access`, `test_private_inference`. The four skipped tests require explicitly opted-in real Blender.
- New Android marketplace host suite: **11 focused JVM tests passed** using complete `GatewayImageMarketModels.kt`, complete `StudioModels.kt` and source-exact Gateway protocol declarations. This is a narrow host compilation, not full Android qualification. Changed Kotlin files passed ktlint 1.3.1.
- Full Android focused build reached resource generation and `:app:kspDebugKotlin`, then its Gradle daemon disappeared without source diagnostics. The cause was not established. The repository's large-production compiler memory check could not establish the required 11008 MiB budget and refused a further local attempt. No memory gate, dependency verification or test was disabled. Compose, manager, persistence and the added Ktor dispatch regression still require the Android CI build.
- No `dotnet` executable was available for the native WPF change. No Windows/GPU generation, physical Android session or model weight download was performed. No quality, speed or 16 GB VRAM fit claim follows from these host tests.

The image-specific test modules and network image access suite are included in the canonical Gateway suite inventory, including its CI shards. Required checks are evaluated against the final integrated head; no merge, publication or installed-version success is implied by this ledger.

## Release policy

Preserve concurrent work; integrate by fast-forward or non-destructive merge after refreshing the PR head. Never force-push or write directly to `main`. Merge/publication remain conditional on the repository's applicable required checks and release evidence. Missing, pending, skipped, cancelled or failed required checks are not success.
