# Pocket caption repair host evidence

`caption-host.py` compiles the current production Pocket capture, worker, source preparation,
aligner wrapper, PCM mapping, caption queue, playback clock, speech-text projection and
`VoiceCaption` reader. It runs the repository tests against those files. The receipt records
SHA-256 identities before compilation and verifies that the inputs remained unchanged.
Compiler and test jars must match `gradle/verification-metadata.xml`; the harness never downloads them.

Run with `POCKET_HOST_TOOLS` pointing to the verified jar cache and
`POCKET_HOST_WORKSPACE` pointing to a scratch output directory. The repository defaults to
the harness's containing checkout; `POCKET_HOST_REPOSITORY` can override it.

The explicit ports are Android model-store acquisition, legacy Moonshine JNI loading,
unused native speech types, and the optional recognition fields in the exact `VoiceState`
excerpt. Forced-alignment tests use controlled native API callbacks, not generated acoustic
measurements. The harness compiles the production Java forced-alignment contract; it does
not run the CTC model, AudioTrack, Android lifecycle or a physical phone. The full
`PocketCaptionFactoryTest` Robolectric suite is a separate hosted-Android gate.

Set `POCKET_BEHAVIOR_CONTROL=1` to restore the defective display suppression,
multilingual phrase replacement and discarded terminal-window behavior in scratch copies.
Those controls compile and are expected to fail the repaired behavior regressions. They do
not mutate the checkout. Passing fallback cases retain `ESTIMATED` provenance; phrase spans
remain `SYNTHESIS_SEGMENT`. Neither constitutes acoustic word-timing qualification.

The executed scenarios include missing/rejected/failing/cold optional timing, a twelve-word
incremental UTF-8 reply through repeated playback and captions off/on, phrase-only compiled
speech, pause/resume, acoustic replacement of a visible estimate, raw-PCM preservation,
trim/pause mapping, bounded terminal retry, fresher-window precedence, explicit cancellation,
privacy propagation, model ownership and confirmed retirement.
