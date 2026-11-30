# Sopro LiteRT Portuguese candidate (not enabled)

The currently shipped Portuguese engine is Tiny Voca. For higher-quality Portuguese
speech, evaluate the publisher's Sopro V2 Turbo GGUF CLI and the separately published
LiteRT CompiledModel Android conversion. The latter includes a complete reference
Android sample and a measured mixed CPU/GPU pipeline. It is not a drop-in ONNX
replacement for the app's token/duration-based Tiny Voca session.

Source: https://huggingface.co/litert-community/sopro-v2-turbo/tree/a92f0dda86b17e3976756743af3a60fa81f7acc2/android
Model card: https://huggingface.co/litert-community/sopro-v2-turbo
Upstream source: https://github.com/samuel-vitorino/sopro

## Candidate assets

Run from repository root:

    python scripts/validation/prepare_sopro_litert_android.py --asset-dir /path/to/sopro --download
    python scripts/validation/prepare_sopro_litert_android.py --asset-dir /path/to/sopro

The manifest selects the publisher's Android graph/contract/host-table set and
retains its Apache-2.0 license. It omits the demo voice deliberately; do not
download or clone the user's earlier public recordings. Use a synthetic or
explicitly authorized reference with a documented accent, consent, hash and
transcript. The fixed LiteRT conditioning path expects ten seconds at 24 kHz.
The verification receipt describes only asset integrity, not execution.
Existing corrupt files must be removed or repaired explicitly.

## Integration and acceptance boundary

- Start with all CPU on device; then separately qualify the mixed placement.
  Publisher results on Galaxy S26 are not evidence for SM8750. The publisher
  observed unusable GPU vocoder output and non-finite/default-precision encoder
  output; keep the vocoder on CPU and qualify FP32 encoder precision before
  adopting any GPU acceleration. No NPU claim.
- Do not feed Tiny Voca phoneme IDs, guessed durations or dialect respellings
  into Sopro. The model consumes Portuguese text and authorized reference audio.
  The host must own segmentation, SentencePiece, reference mel preprocessing,
  AR cache, acoustic solve and iSTFT. Preserve native graph signatures and
  long/short bucket constraints.
- Adapt PCM output to the existing phrase-engine queue and pitch-preserving
  tempo stage, not a separate AudioTrack. Keep cancellation and verified model
  retirement, memory admission and explicit engine identity.
- Run actual 24 kHz WAV quality, native listener blind matched Portuguese
  comparisons (mainland, Sao Miguel and Terceira separately), translation
  lexical fidelity, start latency, sustained output and caption alignment.
  Sopro has no demonstrated app-level word timestamp contract; use a separately
  qualified pt-PT aligner or honest phrase timing instead of inventing words.
- Do not make Sopro the default until real device playback, caption/translation
  regressions, permissions, and native accent listening pass. Tiny Voca remains
  available with explicit engine identity.
