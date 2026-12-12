# Android release signing and evidence

The unsigned candidate job builds three APK variants and the bundle with read permissions. It records a digest over the four filenames, lengths, SHA-256 digests, source commit and workflow run ID. The transfer contains only those four packages. It expires after one day. If it expires before signing, run a new candidate build.

The release worker uses a fresh runner and downloads the exact artifact ID. It rechecks applicable main workflows and the candidate digest. The approved certificate comes from the configured release fingerprint or a single verified prior arm64 APK. A missing or ambiguous identity blocks signing.

Only the signing step receives private signing inputs. Its shell validates the keystore certificate before use, stores the key under the runner's temporary directory and removes the directory on shell exit. It does not write passwords into the Actions environment file. The separate verification step checks APK identities and verifies the signed content of every Android bundle payload against the approved certificate. Provenance records the verified bundle digest and payload count. The existing attestation, draft reconciliation and published asset readback gates still apply.

The host checks use temporary keys, JDK-signed fixture archives, a stand-in for the Android signer in the shell test and controlled provider responses. They do not establish Android installation, real workflow execution, Windows installer signing or actual publication. Production signing still needs the approved key in the authorized workflow.

## Publication checkpoints

The release worker retains five ordered records in its release evidence artifact. Preparation binds the repository, source, tag, provenance digest and a fresh attempt. The worker writes an intent before each change to GitHub. Upload verification checks draft status, attestations and every expected asset identity. Before publication the worker rechecks the exact upload receipt. Final verification requires the same release and asset IDs and a published state.

A missing acknowledgement leaves a recorded intent and starts readback of the existing release. A failed verification prevents the next transition. If the runner terminates, inspect the retained evidence and live release before recovery. The filesystem claim protects workers sharing the journal. Separate Actions runs continue to use the existing concurrency policy.
