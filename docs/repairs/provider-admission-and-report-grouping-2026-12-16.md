# Provider admission and report grouping

Repository `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651,
base `main` at `6435462ac6f306d63b720205a9f2aafc33de1e4d`.
Working branch `feature/windows-native-benchmark-kit`. Initial inspection at
`0cc139c062336a2beb4f38f8dabd938050c0d810`; integrated concurrent source
changes through `49c9e02b8955032d289cdb0a2fd69a4c1cfc568a`.

## Changes

- Separate provider connection, credential reference, vault and configuration
  failures from OpenRouter privacy rejections. Preserve the existing privacy
  routing policy and mark local admission failures as undispatched.
- Write replacement credentials under a fresh vault reference. Retain the old
  binding on failed persistence and reconcile the saved reference before
  deleting a possibly adopted replacement.
- Search the fixed reporting repository for matching approved reports by the
  same account. Verify report identity and payload digest before grouping.
  Serialize submissions within the app and preserve the existing uncertain-write
  reconciliation fence. GitHub search indexing and other devices can still
  introduce duplicates.
- Add provider, credential rollback, reporting and failure-classification
  regression tests.

## Qualification and remaining work

The fast gate stops on two pre-existing source-evidence fingerprint mismatches
for the delegation contract. Android unit tests could not start because the
Gradle distribution download had no network route. The host suite ran 1,683
tests with one inventory mismatch and four errors involving unavailable Git
objects in the shallow checkout. The inventory was regenerated after that run.
Generated architecture, repository references and the updated inventory were
checked separately. No device, live-provider,
Gateway enrollment, Windows installer or release qualification is claimed.

Gateway-hosted remote provider enrollment and durable exclusive execution,
full capability qualification, context and network/voice follow-ups, and
exact-head hosted release qualification remain open. Existing local-only
Gateway authority restrictions remain in force.
