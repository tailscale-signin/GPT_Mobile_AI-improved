# GitHub checklist schema recovery

## Observed failure

The attached diagnostics show a read-only conformance run with two accepted GitHub CI reads that remained unexecuted after successful local schema discovery: `runs` and the next `workflows` page. Both were classified `TOOL_NOT_ADVERTISED_AFTER_DISCOVERY`. A subsequent continuation retained the same blockers and made no new progress before its time window ended. The capture is partial and does not establish broader history or a provider-side failure.

## Change

When a successful name-only discovery is followed by an authorized, still-hidden GitHub read action, the checklist scheduler now issues one exact action-scoped discovery. It retains the existing terminal `TOOL_NOT_ADVERTISED_AFTER_DISCOVERY` result if that targeted acquisition also fails to make the schema executable. The retry remains within normal discovery, authorization, and accepted-task budget controls; it does not execute the read itself or grant additional authority.

The scheduler regression now covers both the one-retry path and the terminal second miss. The existing explicit schema-budget recovery behavior remains intact.

## Revision and qualification

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`
- PR: #2651, `feature/windows-native-benchmark-kit` into `main`
- PR head before this change: `c8a41bf0b50f0af0c918fa6e0781181efa4db7e5`
- The preceding PR commit restores the complete `ChatRepositoryImpl` after an incomplete local rebase artifact; this repair is based on that restored head.
- Scope: checklist scheduling and its source-bound regression
- Provider, hosted CI, and installed-device qualification are not implied.
