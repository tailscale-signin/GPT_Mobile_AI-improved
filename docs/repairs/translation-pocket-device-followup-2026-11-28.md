# Translation and Pocket caption device follow-up

## Source and observed failure

This work targets PR #2651, `feature/windows-native-benchmark-kit`, with main at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. Investigation began at
`af47042702433fd7b667d7f4b6f42976a8227fd4` and preserved the concurrent
`10a7d789423525627fc798229a9a4c85fff5c10b` and
`08a32dd915e0db0a3da59e03ad7224f04dc2a71a` changes. The latter adds microphone
retirement and replay admission repairs. The recognizer conflict preserves both
its retirement guards and local automatic-pair validation. The task checkpoint records
the publication parent and exact validation receipts when finalized.

The supplied English/French translation screenshot shows an Android recognition
quota cooldown before capture. Its build identity is unknown. Repository issues
[#2857](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/2857)
and [#2858](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/2858)
separately identify build 153 at `059ba19df004d6463df16cdf30fbd5a649bc4293`.
That merge includes the preceding `78c717167` voice repair, so those reports
cannot be dismissed as simply predating it. The reports identify SYSTEM capture,
precheck failure, no dispatch and local retry delays; they provide no successful
microphone or acoustic caption measurement.

## Translation correction

Automatic paired translation previously selected Android unconditionally. A local
Nemotron configuration now keeps the local recognizer when both distinct language
families are supported. The capture snapshots the pair and sends the native `auto`
prompt. Explicit-source capture keeps its selected locale; monolingual Moonshine
and Zipformer models do not acquire bilingual capabilities.

The translation dialog and Android recovery screen provide an explicit local
recognition setup action. It selects Nemotron CPU, installs only that recognition
pack when needed, stops the previous capture, clears its displayed recovery state,
and preserves the translation pair, output voices and reviewed draft. It does not
automatically open the microphone or remove Android's own service cooldown.

Actual pinned Nemotron CPU inference recognizes the public English and French
fixtures under automatic prompting. The decoded stream does not expose a confirmed
language tag. Translation therefore retains the existing local text-language
detector and manual-source recovery for ambiguous text. A configured locale is
never substituted for detected language evidence.

## Caption correction

The pinned Pocket SDK's word metadata is estimated timing. Correct UTF-8 offsets,
seconds-to-frame conversion and complete word coverage do not establish acoustic
word alignment. The compiled English engine has a separate optional ASR alignment
path, which CPU Pocket previously did not use.

All Pocket engines now use the same caption owner. With captions enabled, it
synthesizes bounded source phrases and follows their actual post-tempo PCM. A
phrase's open cue extends only with observed audio and closes at the actual end.
The playback queue and presented-audio clock retain their pause, trimming, route,
cancel and source-identity rules. Multilingual output and missing/rejected English
alignment use a whole-phrase highlight; no distribution of guessed word durations
is presented as alignment.

CPU English can use the existing attention-model pack for the same source-matching
word alignment as compiled Pocket. The optional pack is available in CPU settings.
English word alignment buffers a bounded phrase and adds preparation time; ordinary
phrase fallback streams PCM as it arrives. The English aligner is not applied to
the multilingual engine. Caption-disabled playback retains incremental input.

`SYNTHESIS_SEGMENT` records phrase timing separately from native, SDK-estimated and
ASR word cues. Segment observations do not fill per-word benchmark coverage or
qualify independent acoustic accuracy. Legacy reports retain unknown new counts.

## Validation and remaining qualification

The task checkpoint records source/receipt hashes, the actual native fixture
results and the following independently scoped checks. Counts overlap between
supporting fixtures and are not a full-application test total.

| Executed check | Result and boundary |
| --- | --- |
| Recognition, capture, routing and session regressions | 202 passed against the combined capture/retirement source, including both incoming interruption test classes; injected decoder boundaries remain separate from native inference. |
| Native input and admission regressions | 20 passed. |
| Actual production C++/JNI Nemotron CPU inference | English → French → English → French passed under the native `auto` prompt with checked JNI. Both fixture chunk sizes produced identical decoded text, tokens and emission timestamps; this checks recognition/reset behavior, not word-ending accuracy. |
| Pocket caption, tempo, presentation and cancellation regressions | 133 passed, including actual Sonic transforms at 0.5×, 1×, 1.5× and 2×. Native synthesis/alignment calls are injected. |
| Pocket factory, pack-store and compiled-route regressions | 33 passed. The predecessor control reproduces three failures in eight cases: CPU bypasses the wrapper; unavailable or rejected alignment loses timing. |
| Caption measurement, protocol and export regressions | 47 passed; phrase observations cannot qualify individual-word coverage. |
| Translation recovery and model-card Compose interactions | 10 passed under Robolectric SDK 34. The full production `VoiceChatScreen` action body and real downloads are not executed by this UI fixture. |
| Complete backend ViewModel test family | 17 passed. A predecessor control reproduces the cancelled-but-retiring installation restart. Its linked factory/caption jars are frozen by hash; the later input-wait locking correction is separately covered by the final 133/33 suites. |
| Canonical `validate-local.sh fast` | 892 tests run, 891 passed and one expected skip; generated references, resources, regex and provenance checks passed. |
| Changed Kotlin formatting | All 35 changed Kotlin files passed ktlint 1.3.1. |

The final recognition suite recompiles the combined capture source after concurrent
reconciliation; all 95 recorded source hashes match. Both the 47-case metrics suite
and 10-case UI suite were rebuilt and passed against this reconciled support jar. The original actual native
CPU receipt retains all 47 unchanged native/build/test inputs. The complete backend
file is separately compiled and tested in the 17-case suite. No source-slice receipt
is presented as full Android compilation.

The local production Android compile preflight returned UNKNOWN with less than
the required 8960 MiB of verified RAM/cgroup headroom. No full app compilation was
started and no memory gate was weakened. Native CPU execution, bounded JVM tests
and real Compose/Robolectric interactions are separate from a complete Android
build and physical handset execution.

Pocket multilingual and unmatched or unaligned English output use audio-timed
phrase captions, not individual word timestamps. Optional English word alignment
adds preparation time. Synthesizing bounded phrases can change cadence compared
with incremental-input playback. Native host and regression results do not qualify
physical handset microphone capture, audible synchronization, or GPU/NPU execution.
The full required GitHub checks must qualify the published revision independently.
