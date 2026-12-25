# Pocket Streaming alignment on a Linux CPU

**Keep Omnilingual as the acoustic timing provider.** Mimia S6 was 16.9 times faster by median warm call time on this host. Under the app’s current alignment rules, S6 produced a complete accepted alignment for only one of nine spoken phrases. A fast prediction that the app must discard cannot supply live highlights.

## Measurements

Both models used exactly the same nine Pocket Streaming recordings, comprising 53 words in 17.68 seconds. There were three clips each for American English, French and Brazilian Portuguese. The test included repeated words and accented characters. The [measurement record](evidence/pocket-s6-comparison.json) preserves prompts, hashes, audio packet boundaries, timings, native decisions and accepted intervals.

| Measurement | Omnilingual 300M v2 | Mimia S6 r4fix |
| --- | ---: | ---: |
| Encoder bytes | 328,094,351 | 10,855,088 |
| Complete phrases accepted | 9/9 | 1/9 |
| Words in accepted complete phrases | 53/53 | 6/53 |
| Distinct words accepted before the final packet | 50/53 | 5/53 |
| Deliberately wrong transcripts accepted | 0/9 | 0/9 |
| Warm full call, median / 95th percentile | 413.4 / 846.2 ms | 24.4 / 165.5 ms |
| Partial audio call, median / 95th percentile | 226.0 / 396.0 ms | 17.1 / 30.1 ms |
| Peak resident memory, whole worker process | 690.3 MiB | 87.4 MiB |

All eight S6 rejections fell below the decoder’s 0.55 text-agreement threshold. One also exceeded the 0.50 path-gap limit. The only shared accepted phrase was Portuguese clip 3. Its six words had median absolute differences of 20 ms at the start and 10 ms at the end. The clips have no human boundary annotations, so agreement cannot establish which model was more accurate. S6 would need a separately calibrated decoder and independent validation on a larger corpus before any change to the shipping pack.

## Method and limitations

MediaPipe 1.2.3 synthesized the app’s pinned seven-language LiteRT Pocket pack using incremental text. The capture host needed a local CPU topology compatibility adjustment for MediaPipe. No timings from synthesis appear in the model comparison. The generator expects a normal Linux CPU topology. Each aligner received the same mono 24 kHz PCM16 samples. The host bridge used the pinned Kaldi resampler and the repository’s C++ `Align` and `AlignPrefix` implementations. The teacher received normalized 16 kHz audio through `x`. S6 received unnormalized 16 kHz audio through `samples` because its graph handles normalization.

A separate process ran each model sequentially with two CPU inference threads and one inter-op thread on an AMD EPYC 9V74 Linux x86-64 host. The benchmark uses ONNX Runtime 1.22.1 with telemetry disabled. The Android native runtime differs. Each model had one first call, seven timed full calls per clip and 47 partial audio probes. Total times include resampling, preprocessing, ONNX inference and CTC decoding. They exclude file access, session initialization, Android scheduling and playback. The host was shared, making wall times and especially tail latency sensitive to contention. A preliminary run under heavy build load had the same acceptance counts and was excluded from the table.

Partial audio probes use the full known phrase and successively longer prefixes of actual recorded audio, sampled at packet boundaries with at least 250 ms of additional sound. No future samples enter the resampler. These independent calls omit the app’s rolling source anchor and task cancellation. The JSON’s 500 ms lead calculation is a hypothetical 1× producer with zero scheduling delay. It does not measure missed captions on a phone. Measure display onset and first audio on an Android device with both speaker and Bluetooth before claiming on-device synchronization.

## Reproduce

Run from the repository root on Linux x86-64 with Python 3.12, a C++17 compiler and readable CPU topology in `/sys`. The generator verifies the [Kyutai Pocket TTS bundle packaged by LiteRT Community](https://huggingface.co/litert-community/pocket-tts/tree/00c866f2397788f514ab6bbcb931be22afc3b58f) (CC BY 4.0). The benchmark downloads the hash-pinned [Omnilingual](https://huggingface.co/clairemcw/omnilingual-asr-300M-ctc-v2-int8) and [Mimia](https://huggingface.co/clairemcw/mimia-student-aligner) models (Apache 2.0) and pinned native dependencies only when requested.

```bash
work="$(mktemp -d)"
python3.12 -m venv "$work/capture"
"$work/capture/bin/python" -m pip install --require-hashes --only-binary=:all: -r scripts/requirements-voice-mediapipe-smoke.txt
curl -fL https://huggingface.co/litert-community/pocket-tts/resolve/00c866f2397788f514ab6bbcb931be22afc3b58f/pocket_tts_int8.litertlm -o "$work/pocket.litertlm"
"$work/capture/bin/python" scripts/generate_pocket_samples.py "$work/pocket.litertlm" "$work/samples"
python3.12 -m venv "$work/align"
"$work/align/bin/python" -m pip install --require-hashes --only-binary=:all: -r scripts/requirements-pocket-alignment-benchmark.txt
"$work/align/bin/python" scripts/benchmark_pocket_alignment.py "$work/samples/manifest.json" \
  --download --cache "$work/models" --output "$work/results.json"
```

Reuse the same WAVs and manifest for repeat trials and omit `--download` once the cache is populated. Pocket can generate different audio on another synthesis pass. Compare models on matching recording hashes.
