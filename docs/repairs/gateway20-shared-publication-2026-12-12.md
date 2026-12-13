# Shared GitHub publication control

PR #2651 started this change at `1f6bda526b7ba2bf86af184d0c50ba2a33f50378` on `feature/windows-native-benchmark-kit` against main `6435462ac6f306d63b720205a9f2aafc33de1e4d`. H02 covers native Android GitHub writes and engineering jobs using one configured Gateway.

## What changes

The Gateway now serializes phone reservations and engineering publication through the same SQLite write transaction. Each reservation covers the GitHub host and repository. Accounts, chats, tokens and branches cannot bypass another phone's hold. This conservative choice can delay writes to unrelated branches within one repository. Existing branch-specific conflict checks between Gateway jobs remain in place.

Android checks the configured route and permissions again before sending a mutation. The authenticated control request contains the hash of the target and a new random attempt digest. It does not send the GitHub credential or patch. The hash can be matched against known repository names. The shared check requires a compatible engineering Gateway. Upgrade the configured Gateway before using phone writes. Unconfigured Android sessions still run independently. Separate installations do not share a lock.

A definitive response retires only its matching reservation. Cancellation before sending can withdraw that attempt. Missing responses, 408, 499 and server errors retain the hold. A delayed acquire cannot resurrect a settled attempt. An acknowledgement retry repeats only the settlement. No timeout grants permission to repeat a write. The host stops admitting new attempts at 100,000 retained records.

## Operator recovery

Keep the original device and Gateway stopped during manual reconciliation. From a trusted checkout, inspect the original Gateway's database with the following command. Use the actual host for GitHub Enterprise.

```sh
python3 scripts/reconcile_gateway_publication.py /path/to/data/jobs.sqlite3 owner/repository --host github.com
```

Check the corresponding GitHub history, the original operation and its exact target. If the outcome is still uncertain, leave the hold intact. Absence of a visible object alone cannot establish that a write failed. After independently verifying the outcome, keep a local receipt and run the same command with `--attempt DIGEST --receipt PATH --observed applied` or `--observed absent`. A terminal confirmation is required. Only the receipt digest, attempt, scope, decision and review time are stored. The command never invokes GitHub or changes the original Android execution journal. Repeated review and changed attempts fail closed.

## Verification

The [host receipts](evidence/gateway20-shared-publication-2026-12-12/) cover two SQLite connections racing publication, held requests after restart, late withdrawal, identity and replay checks, plus Android JVM tests for target identity and response handling. Android transport, physical process death and live simultaneous GitHub writes remain outside these results.
