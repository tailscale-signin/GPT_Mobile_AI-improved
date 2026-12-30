# Automatic local AI backend recovery

Android retains the original Gateway, credential revision and selected model for every accepted Send. A pending turn requests a fresh readiness check on reconnection with a bounded retry interval. The Windows supervisor and model backend have separate lifecycles.

## One-time local authorization (Windows)

Configure the existing local `data/llama-server.json` with the installed llama-server executable and a local model or router configuration. The backend origin in Gateway settings must be loopback HTTP with an explicit port. The existing `llama-check` command validates binary options without starting a model.

On the Windows Gateway AI engine page, select **Enable automatic backend recovery** and confirm the local authorization. Alternatively, from the Gateway installation directory:

```powershell
.\Start-Gateway.ps1 -Command llama-check
.\Start-Gateway.ps1 -Command llama-supervision-enable
```

This explicitly sets `supervise_backend: true` in the local profile. It is independent of `use_gateway_startup` (permission to apply resource preferences). The running supervisor observes the selection; after an upgrade, the new supervisor must be running. Once authorized, the Gateway starts the configured native backend in the background whenever its port is provably free and restores an exited owned child with bounded backoff. Router model loading continues through the accepted-Send preparation path, never from passive health reads.

Disable future automatic starts using `-Command llama-supervision-disable`. An already-running child is retained rather than killed in the middle of inference; stop/restart Gateway through its normal drained shutdown path if required.

An existing listener, including a separately started llama-server, is never adopted or killed. Remote backends are never started by the supervisor. A live process returning 503 or timing out on an occupied listener is observed, not force-killed. A formerly healthy managed process with a continuously unreachable, provably free listener for at least 120 seconds can request a normal idle supervisor restart. The authenticated maintenance fence must confirm no active or retained work; otherwise recovery remains deferred. Observation gaps over 15 seconds reset the failure window, and repair requests are spaced by at least 30 seconds. Independent health observations are recorded in `status.json` as `managedBackend`, not used as exact-model inference proof. A Windows job owns the managed launcher and descendants for supervisor shutdown. Windows sleep, network changes, and backend recovery leave the Android queue and exact-route admission rules intact.

## Qualification

Test opted-in cold launch, external listener conflict, process exit and bounded relaunch, router model preparation, Windows sleep/resume, Tailscale route interruption, and queue continuation with an actual Windows installation and Android device. Verify no duplicate native processes, no lost or duplicated prompts, and no false ready state. OS suspension, a powered-off host, a missing model, or a live hung process can prevent automatic completion; the user message must remain saved. Do not mark these device scenarios passed based on unit tests alone.

### Restart-loop protection
A full automatic supervisor restart requires a continuously free listener for the entire 120-second observation window. An occupied port or observation gap resets that proof. A local cooldown receipt is atomically reserved before the drained restart, survives supervisor and OS restarts, and permits no second automatic full restart for 10 minutes. A definite maintenance refusal releases the receipt; an unknown stop outcome retains it. A corrupt receipt or backwards wall clock disables automatic full restart until the record can be reviewed. Ordinary crashed-backend relaunch and Android reconnection are unaffected.
