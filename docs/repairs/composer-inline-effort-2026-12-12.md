# Composer layout and inline intelligence range

## Requested behavior

Match the supplied reference's rounded, two-row input bar and keep the
Instant–Pro control inside that bar. This change belongs to draft PR #2651,
`feature/windows-native-benchmark-kit`, initially inspected at
`4c1f69311e5d4b7d1bca3c6d2d0dcd17da8da1ee`.

## Implementation

- `ChatInputBox` has a full-width message editor above a lower action row.
  A plus button opens the existing attachment menu; stop and send retain
  independent callbacks and 48 dp targets. The existing quick-workflow action
  remains available when its conversation is empty.
- `IntelligenceEffortControls` occupies the flexible space between the actions.
  Its selected-level label opens the five-stop Instant / Fast / Balanced / Deep /
  Pro range inside the same rounded surface. It no longer opens a separate dialog.
- The range has explicit Apply and Cancel. Opening, adjusting, collapsing or
  cancelling does not save a preference or send a message. An unset preference
  remains Profile default until Apply. Committed preference changes reset pending
  edits, and the existing conversation/admission key closes stale editors.
- The existing ViewModel callback still owns persistence and validates the
  conversation identity. Running and queued turns retain their accepted policy.
  The optional deeper follow-up remains a draft action under its existing guards.
- Attachments, text state, focus diagnostics, send preparation, Ctrl+Enter and
  lifecycle cleanup keep their existing owners. Toolbar controls sit outside
  the editable field's decorator. All chat modes using the shared screen receive
  the layout.
- Theme colors and the existing glass background remain supported. The bar uses
  a 28 dp radius and a subtle neutral outline. Long effort labels ellipsize while
  retaining their complete accessible name. The range reports its selected level.
- Expanded details scroll within the remaining height; Apply and Cancel reserve
  their space first, including at large font sizes and with a short viewport.

## Verification scope

- Pinned ktlint 1.3.1 passed for the two production Kotlin files and two changed
  instrumented test files.
- The integrated canonical `bash scripts/validate-local.sh fast` gate passed:
  1,499 tests ran, with 1,491 passing and eight conditional skips; Android regex
  checks reported zero errors, and resource/source-reference checks passed.
  Integration preserved the concurrent commits through
  `20c3e1400a49b80bd84a05bf34d0a27b96077c0c`, including the existing correction
  to the benchmark export qualification fixture that failed on the initial head.
- Two subsequent Gateway history/graph and qualification commits through
  `ab3e130741683c8b5a727150b105992a855de343` are preserved. The four compiled
  composer/effort/diagnostic source files are byte-identical to the passing
  compile receipt. Generated inventories, references and resource checks were
  repeated after that integration; the full host-test count above belongs to
  the earlier `20c3e140` integration. Current-head Android CI remains separate.
- A scoped Kotlin/Compose 2.4.20 compilation passed against the pinned Compose
  1.12.1, Material3 1.4.0 and lifecycle APIs. It included the complete effort
  control and input diagnostics, the exact `ChatInputBox` declaration and its
  nested composer-action caller. Unrelated application/resource/theme/activity
  boundaries used explicit fixtures. This is API/type verification, not a full
  Android build or an executed UI test.
- Existing device tests now cover the editor/toolbar placement, range containment,
  unchanged drafts and Profile default, Apply/Cancel behavior, and independent
  stop/send actions at 280 × 360 dp with 2× text. Existing visual review cases
  capture collapsed and expanded controls in light, dark, custom and large-font
  RTL configurations when run.
- Device instrumentation and visual captures were not run locally: no Android
  SDK/emulator is available, and the unchanged production compile-memory guard
  refused full Android compilation. Those results remain hosted verification.

Generated source references and app audit inventories match the integrated
source. Publication and unrelated architecture qualification are outside this
layout change.
