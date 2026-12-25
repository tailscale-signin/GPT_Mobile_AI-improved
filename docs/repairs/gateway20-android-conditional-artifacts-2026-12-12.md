# Conditional Android artifact reads

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651. Base:
`dc0b3042739d6b890a689312b11084d201264abe`. Working branch:
`android-conditional-artifacts-20261212`.

## Production path

The Android `GatewayEngineeringClient.artifactPage` previously downloaded each
requested page in full. It now uses a bounded private in-memory validator cache
through its existing signed request/response owner. Each reuse still makes an
authenticated HTTP request. The cache cannot satisfy an offline or failed read.

The cache binds the existing route/token digest, paired connection/account
identity, profile identity and revision, permission revision, and network epoch.
The resource key retains the job, artifact, expected digest, offset and length.
Raw credentials are not retained in cache keys or diagnostic output. Authority
is checked again after the response, including HTTP 304; changing authority
invalidates the prior generation instead of delivering its old page.

Independent review found that the existing paired request identity did not
distinguish grant replacements retaining the same installation, principal and
device identifiers. `GatewayControlRepository.identity` now uses the existing
read-route authority digest, including the actual paired token digest, signing
key alias, connected-account state, role and Engineering confirmation, and keeps
the explicit handoff identity. This also invalidates capability caches when the
paired grant changes. It does not depend on a first response's runtime observation
or keep another plaintext copy of paired credentials.

At most eight entries and 1 MiB of UTF-8 payload bytes are retained, with a 128 KiB
entry limit and 60-second reuse lifetime. Entries are dropped on eviction,
authority changes and failed reads. These limits do not claim an exact heap size.
An absent, expired, evicted or differently validated body cannot satisfy a 304.
The client retries that safe GET once without a validator; a second 304 fails.
Malformed JSON cannot become an eligible cached response.

The Gateway artifact route creates a strong validator only after the existing
`EngineeringService.artifact_page` call completes. That owner checks current
repository access before and after reading the encrypted page, verifies the
artifact's original job/principal scope and digest, and checks the requested
range. The validator includes Gateway installation/runtime identity, principal,
job, artifact, requested range, and complete returned representation. Matching
requests then return an empty 304 response with private revalidation headers.
No authorization or integrity check is skipped for a conditional request.

The existing encrypted, resumable output-download store remains the durable
owner. This change adds no delayed polling, control debounce, mutation retry,
or alternate authority. Gateway stop and pause paths do not use this cache.

## Verification and limits

`scripts/validation/gateway_artifact_conditionals_host.py` compiles the complete
portable production cache and its nine JUnit cases. It also executes four new
HTTP route cases against the real engineering service and encrypted artifact
store, plus thirteen existing artifact-resume cases. The runner binds source and
dependency hashes and distinguishes caller files that were not compiled.

The new cases cover 304 revalidation, absent/evicted bodies, one unconditional
fallback, authority changes during ordinary and 304 responses, revocation,
expiry/byte bounds, digest/range separation, cancellation, post-read server
revocation and runtime changes. Three additional Ktor MockEngine tests exercise
the actual `GatewayEngineeringClient` integration when the Android test target
is available; this portable host runner does not execute those tests.

`scripts/validation/gateway_connections_host.py` additionally compiles the whole
production connection, repository, transport and artifact-cache owners. Five new
cases use the actual repository identity and signed loopback TLS responses.
They cover same-device token, signing-key and role replacement, withdrawn
Engineering confirmation, and connected-account/revocation eligibility. The
in-flight cases receive a real 304 after the original connection is retired,
reject its cached body, and require a fresh body without the old validator after
the original grant is restored. Android services and storage remain explicit
boundary ports; this does not execute the full EngineeringClient caller.

Full Android compilation, Ktor caller execution, device/runtime qualification,
and measured network performance remain outstanding. No architecture ledger or
qualification status is changed here. AF09 is left to the concurrently integrated
progress-rendering owner; this commit changes only AF06's artifact read path.

The final host run passed all nine Kotlin cases and all seventeen Python cases.
Kotlin formatting passed for the two production/caller files and two test files.
The canonical fast check was invoked and stopped at the stale generated
architecture-index gate. Integration owns regeneration of those shared files.

The paired-authority follow-up passed all 47 connection/authority cases, including
the five new regressions, and reran the nine portable cache plus seventeen Python
artifact cases successfully. Both runners recorded unchanged source inputs.
Formatting passed for the changed repository and connection-test files; the
follow-up canonical fast check reached the same stale architecture-index gate.
