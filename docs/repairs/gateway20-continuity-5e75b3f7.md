# Packaged HTTP continuation qualification — December 12, 2026

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, draft PR #2651,
`feature/windows-native-benchmark-kit`. The selected runtime is
`5e75b3f74368722941472de0f176931098d7a0b9`; main was
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. The isolated working branch is
`qualify-continuity-authority`. This check examines the existing continuation
and source-authority behavior without changing its implementation or acceptance
requirements.

The [execution receipt](evidence/gateway20-continuity-5e75b3f7/receipt.json)
records a passing run of all 12 assertions using the packaged runtime archived
from the selected commit. The command was:

```bash
python3 scripts/validation/qualify_gateway_continuity_authority_http.py \
  --runtime-ref 5e75b3f74368722941472de0f176931098d7a0b9 \
  --output /dev/shm/qualification-continuity-5e75b3f7.json
```

The production HTTP router, task store, model response parser and mutation guard
ran through a forced process kill and restart. A bare Continue preserved the
original objective, source, deadline and consumed budget. A duplicate Continue
reused one successor. Wrong-owner and wider-scope requests were rejected without
retiring the saved task. Hostile repository content and a model reply claiming
write/approval authority produced no GitHub mutation. The run observed four
controlled model dispatches and 52 GitHub fixture reads in 10.277 seconds.

The receipt binds the qualifier, packaged Gateway manifest and transport
bootstrap by SHA-256. The runtime source is pinned above. These hashes identify
the executed inputs; a later source revision needs its own qualification.

## Qualification limits

The GitHub account, repository responses and model outputs were controlled
loopback fixtures. Real GitHub authenticated identity, live-model behavior,
Android UI/process recovery and Windows service lifecycle were not exercised.
Both mandatory scenarios remain `NOT_QUALIFIED`; all 18 ledger scenario statuses
are unchanged. This host integration pass cannot replace the candidate's hosted
CI, complete end-to-end acceptance or signed-publication gates.
