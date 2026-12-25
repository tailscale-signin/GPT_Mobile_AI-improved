# Voice receipt host qualification

`receipt.json`, `compile-command.json`, `compile.log`, and `tests.log` retain the
original continuation run. Their source and port hashes describe that historical
execution; they are not rewritten when later source or formatting changes land.

The first merged-source rerun is retained in `merged-rerun/`. Its formatted port
paths and hashes describe that earlier execution. The subsequent concurrent
follow-up packages the original boundary bytes in `../host-boundary-sources.json`
and removes the repository Kotlin fixtures. Before publication, the intermediate
merged receipt's dependency metadata was normalized to digest-first
`{sha256, name}` records. Every artifact name and digest, test/source datum and
historical harness binding is preserved. Its normalization record retains the
original receipt and dependency-map hashes; byte identity is not claimed for
that normalized intermediate file. The original published continuation receipt
remains unchanged.

The current packaged-input rerun is in `packaged-rerun/`. Its receipt binds the
complete production/test sources, archive and materializer, harness, dependencies,
compiler/JUnit commands and result. Port keys are archive-relative identities;
they are not claims that those Kotlin files remain in the checkout. Both earlier
receipts are linked by their actual current hashes, including the normalized
intermediate receipt. New dependency identities use digest-first records too.

## Reproduce

From the repository root, use a fresh scratch output directory:

```bash
python3 docs/repairs/evidence/intelligence-completion-2026-12-06/voice/build.py \
  --repo "$PWD" \
  --deps /path/to/verified/kotlin-junit-jars \
  --out /path/to/fresh/scratch/voice-receipts
```

The dependency directory needs Kotlin 2.4.20 compiler/runtime and serialization
plugin, kotlinx serialization 1.11.0, kotlinx coroutines 1.11.0, JUnit 4.13.2,
Hamcrest and their supporting JARs. The runner invokes the existing hash-verifying
`../materialize_host_sources.py` under the selected scratch output and compiles
only its `voice/ports/` inputs. It requires output outside the checkout, checks
all selected port identities against the archive, and refuses to reuse prior
boundary inputs or compiled classes.

The six test classes exercise the complete current `VoiceSession`, playback
receipt/progress/revision helpers, `ContextBuilder` and canonical history with
the actual `MessageV2` and `AssistantTimelineItem` sources. Android annotations
and unrelated metadata, diagnostic, recognition-model and native types remain
explicit boundary ports. This run does not establish Room DAO, Compose, native
inference, AudioTrack, device, service or human-hearing behavior.
