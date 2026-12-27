# Device review before signing

The signed release job checks the repository variable `NEXUS_DEVICE_SIGNOFF` against the exact release commit. PRs and unsigned test builds do not need this variable. A maintainer who reviewed the physical tests should record their GitHub login, device models, OS versions and a reference to the test record. Keep credentials, serial numbers, prompts and personal data out of the variable. This is a human attestation. CI verifies its form and revision but cannot verify a physical observation.

Use a test account and an approved spending limit. Use existing paid jobs for recovery checks where possible. Record the provider job ID privately and compare billing before and after recovery.

| Field | Evidence the reviewer should record |
| --- | --- |
| windowsSetup | Install the candidate on Windows. Restart the PC and confirm readiness. |
| pairingReconnect | Approve the phone, interrupt Wi-Fi, reconnect and confirm ownership. Reject a different phone. |
| localGpu | Finish a local render and confirm GPU use on the host. |
| liveProviders | Send a prompt and a photo through the intended live routes. Confirm results and account ownership. |
| paidImageRecovery | Background the phone during a paid render and recover the result without a duplicate submission. |
| paidTripoRecovery | Reopen an existing paid job after updating the app and saving the same key. Verify the result and one charge. |
| phonePerformance | Record peak memory, responsiveness, thermal behavior and any crashes during chat, OCR and Studio use. |
| restoreWithDebugOff | With debug off, restore a protected backup made with debug on. Check opted-in Studio files and highlights, and confirm private media is absent. |

Start with this incomplete template. Set each check to true only after observing it on the candidate. Rerun the failed publication job on that same commit after recording the review.

```json
{
  "sha": "",
  "reviewer": "",
  "phone": "",
  "pc": "",
  "evidence": "",
  "checks": {
    "windowsSetup": false,
    "pairingReconnect": false,
    "localGpu": false,
    "liveProviders": false,
    "paidImageRecovery": false,
    "paidTripoRecovery": false,
    "phonePerformance": false,
    "restoreWithDebugOff": false
  }
}
```
