# Pocket Streaming captions in Voice Chat

This change covers the live AI reply reader for Pocket speech. It preserves the single incremental stream, audio focus handling, speech tempo and manual reading controls. The separate translation text view keeps its existing behavior.

## How the reader follows speech

1. The playback clock samples Android timestamps every 100 ms during acquisition. Two fresh, advancing readings must agree with the sample rate before the clock can back off to ten seconds. Repeated misses back off to one second. Route changes, focus interruptions and underruns invalidate stale coordinates. Paused or starving playback cannot drive new words.
2. The producer maps each packet through the existing tempo and silence transforms before offering display hints. It checks UTF-8 byte offsets against the submitted source and projects the result into the original UTF-16 text. It rejects mismatched, out-of-range or cross-segment hints. An empty metadata packet leaves earlier cues intact.
3. With a reliable clock, a verified acoustic word takes priority. A valid Pocket estimate can fill a gap with a lighter tint. Expired words do not animate in sequence. Only an open tail can grow, and a matching revision may shorten its unplayed end to release the next word. The display cannot use unwritten audio. A positive user offset delays the display without changing speech speed.
4. With only an advancing playback head, the reader can follow a known phrase. Fixed inputs own their phrase. An incremental stream can claim its initial phrase until another submission arrives. Thereafter, mapped cues must identify the source. Without a trustworthy range, the complete readable transcript remains available.
5. Re-enabling captions during a reply lets the acoustic worker restart at a future packet with the bounded source map and fresh audio. It rejects callbacks from the cancelled generation. The worker can reuse recent successful work costs for the same resident model for up to 30 seconds, subject to speech reserve. A usable hint ends the existing warm-only startup wait early.

The playback adapter, caption core, session cursor and Compose reader retain distinct word, estimated word, phrase and text states. Estimated words and phrase spans appear separately in caption health. They do not count as verified acoustic coverage, replay evidence or playback receipts. These counts track delivery to the reader. They cannot measure the delay between a physical speaker and the screen.

## Model decision

[Matched Pocket benchmark and reproduction commands](pocket-s6-comparison.md) cover the same nine synthetic clips for both models. Omnilingual passed the app's existing CTC checks for all nine phrases. Mimia S6 passed one. Keep Omnilingual as the optional acoustic provider. The S6 comparison runs only in the host benchmark and adds no weight files or network calls to the Android app.

## Regression checks

Run `./gradlew :caption-core:jvmTest :app:compileDebugKotlin` and the host harnesses in `scripts/validation/pocket_caption_{sync,renderer,session,benchmark}_host.py` with the verified dependencies documented in each harness. The focused tests exercise timestamp reacquisition, pause and refill, route changes, late and corrected cues, accented source text, silence trimming, replay isolation, mid-reply toggles and the delivery of an estimated word through the session and renderer. The host harnesses substitute platform boundaries.

## Android verification still required

Use the speaker and then Bluetooth with AI reply captions enabled. Play the same short reply and a 30–60 second reply cold and warm, including repeated words, numbers, apostrophes, “São Miguel” and “ação”. Repeat at changed speech rates, with the timing pack absent and installed, during a route switch, a focus interruption, caption off/on, manual scroll and Follow, and interrupted Replay.

Record first audible audio, time to a usable clock, longest uncovered spoken interval, early or skipped words, expired cues and underruns. Compare highlighted word onset to independently marked audio using a synchronized screen and audio recording. Check that no highlight advances during a pause, no stale highlight survives a replay and no queued words flash in a burst. Keep a denied audio start separate from an audible reply with missing cues.
