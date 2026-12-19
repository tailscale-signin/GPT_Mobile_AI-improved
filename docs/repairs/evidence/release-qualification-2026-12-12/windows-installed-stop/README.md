# Installed Windows launch stop repair

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. PR #2651 targets `main`
at `6435462ac6f306d63b720205a9f2aafc33de1e4d`. The isolated repair branch is
`repair/windows-installed-stop-20261213`, based on the latest fetched PR head
`65f6f5a98e7c847a895f1412c69b4119af2dc812`. Its intent is to apply the existing
bounded smoke-stop protocol to the installed double-click launch phase.

## Observed hosted failure

[Gateway Windows installer run 49065737618](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49065737618)
belongs to PR head `17cf8a4acb94cf2bacd31db069490fd68070a18e`.
[Job 150927523222](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49065737618/job/150927523222)
failed in `gateway/desktop/smoke_windows.py` while the workflow still appeared
queued because another job had not started. The retained `ci-failure.log` is the
relevant traceback excerpt from that actual job, with trailing whitespace removed.

The traceback reaches the final stop in `check_installed_launch`, after its
dashboard launch and close checks. Its direct `request(root, 'stop')` received the
definite refusal `Active work must finish before restarting`. The subsequent
Windows sharing violation on `data/.gateway-v14.lock` occurred during temporary
directory cleanup while the refused supervisor was still running. This does not
establish which background operation was active or how long it would remain busy.

Other smoke phases already use `request_stop_when_idle`. The repaired caller
passes that same helper into the installed-launch phase. The existing 50-second
command budget, two-second refusal window and 250 ms spacing remain unchanged.
Only the exact busy `ManagerRequestError` is eligible for retry. Timeout, I/O
failure and another refusal propagate without a second dispatch. Persistent
busy work remains a failure. The installed phase also requires an accepted
control receipt with an identity; an absent-supervisor observation cannot qualify
the stop.

The manager, shutdown/drain protocol, real dashboard identity checks, launcher
commands, installation, repair, rollback and uninstall assertions are unchanged.
No process termination or admission bypass was added.

## Controlled host regression

The tests substitute only the Windows window API, executable launch response,
clock and manager response transport. They execute the actual installed-launch
function and the existing idle-stop helper. They do not run a Windows installer,
native dashboard or Windows process tree.

`baseline.log` and `baseline.json` record one failing test against the unchanged
original function at the repair base. A signature adapter discards the new
callback argument and invokes that original function with the same three
arguments supplied by its old caller. It does not replace the original stop
behavior. The test fails at the original line 165 with the same
`ManagerRequestError` as hosted CI.

The fixed source passes all five new tests, covering busy-then-idle, persistent
busy, unknown outcomes, receipt requirements and the existing prohibition on a
replacement dashboard. The source hashes in `focused.json` were captured before
and after execution and are identical.

The focused command uses the unchanged canonical per-file Gateway runner:

```python
from pathlib import Path
import sys

sys.path.insert(0, 'gateway')
from check_gateway import run_suite, suite_timeout

root = Path('gateway').resolve()
for pattern in ('test_gateway_windows_setup_smoke.py', 'test_gateway_desktop.py'):
    assert run_suite(root, pattern, timeout=suite_timeout(pattern))
```

`focused.log` records **66 tests run, 64 passed, two conditional skips**, and no
failures. The skips require actual Windows Credential Manager and Windows file
sharing semantics. These populations overlap the direct five-test run and must
not be added together.

The initial broader desktop execution refused the intentionally changed package
hashes. The first `bash scripts/validate-local.sh fast` attempt then stopped at
the stale generated app-audit inventory, as recorded in `canonical-fast.log`.
`python3 gateway/build_v14_package.py --manifest-only` and
`python3 scripts/generate_app_audit_inventory.py` refreshed those derived outputs
locally before the retained focused run. The integrated root task owns their
final regeneration and canonical validation; no canonical pass is claimed here.

The required current-candidate hosted Windows installer run remains outstanding.
These host controls do not qualify native Windows installation or release
publication.
