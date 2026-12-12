# Gateway update settings backup and rollback

Repository: `tailscale-signin/GPT_Mobile_AI-improved`  
Base branch: `main` at `6435462ac6f306d63b720205a9f2aafc33de1e4d`  
Working branch: `feature/windows-native-benchmark-kit`  
Integrated parent: `1cca3f682a007738075be71432fb52be8f819cb2`  
Product revision: `090554718ca52263b09fb5a671844ea9efa7964d`

## Intent

Advance Gateway 20 requirement AE09 through the existing Windows supervisor update entry point. Preserve the last validated Gateway configuration with the update snapshot and restore it before a failed candidate returns to the previous runtime.

## Implemented behavior

- Update snapshots include the validated, bounded, ordinary `settings.json` bytes and their SHA-256 digest even when no SQLite database exists.
- A completed snapshot requires an exact regular-file inventory. Symlinks, malformed manifests, unexpected files, invalid settings and digest or size changes remain unusable and are not silently pruned as valid recovery points.
- Legacy database-only snapshots remain readable retention points but cannot claim configuration recovery.
- Failed-start and interrupted-trial rollback select only the newest complete configuration snapshot for the exact previous Gateway version.
- Restore validates the saved settings again and replaces the live file atomically under the existing settings write lock.
- GitHub credentials retain their existing Windows credential owner and are not copied into this snapshot.

## Observed qualification

The exact product revision ran 77 focused desktop, update, maintenance and profile-check cases: 75 passed, two Windows-environment cases skipped, and none failed. The source-bound receipt is [targeted-v1.json](evidence/gateway20-update-settings-2026-12-12/targeted-v1.json).

The complete Gateway gate then passed 3,101 Python cases with 40 declared environment skips, plus seven browser bridge cases. After rebasing the concurrently added benchmark readiness regression, the canonical fast gate passed 1,441 cases with seven declared skips. Counts overlap and are not an additive distinct-test total.

This is host evidence for implemented backup/rollback behavior, not a physical Windows installation, reboot or Credential Manager qualification. AE09 may advance from `PARTIAL` to `IMPLEMENTATION_IDENTIFIED`; Windows runtime qualification remains separately required.
