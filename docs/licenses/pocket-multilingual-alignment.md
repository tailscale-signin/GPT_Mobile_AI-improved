# Pocket multilingual alignment: attribution and pinned inputs

## Acoustic model

The separately downloaded model is Meta's **Omnilingual ASR CTC 300M v2**, exported to ONNX through the sherpa-onnx model tooling and dynamically quantized to INT8 by the Hugging Face publisher **clairemcw**. The publisher declares **Apache-2.0** for this model. The application downloads the exact model and vocabulary only on an explicit installation request; they are not embedded in the APK.

Primary sources:

- [Meta Omnilingual ASR model and code](https://github.com/facebookresearch/omnilingual-asr)
- [Meta model card](https://huggingface.co/facebook/omniASR-CTC-300M)
- [Original v2 ONNX export](https://huggingface.co/csukuangfj2/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-2026-02-05)
- [Pinned INT8 model card](https://huggingface.co/clairemcw/omnilingual-asr-300M-ctc-v2-int8/blob/2f9e1a61183194f4902b340bc70cac619977dea7/README.md)
- [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0)

Model revision: `2f9e1a61183194f4902b340bc70cac619977dea7`.

| File | Bytes | SHA-256 |
| --- | ---: | --- |
| model.int8.onnx | 328,094,351 | `41c9f319e8e157514be67a3d06e16a16bbae8d4fef5dc94849e4aec395b3bd82` |
| tokens.txt | 90,630 | `7d99997ef207ff14c2cfe825f2aa037528ea250113cc3c6392bfe49326884ba6` |

The pinned model-card bytes were independently retrieved and have SHA-256 `ed8ee00b24f4760bd7d1c43b0227c7b7a4dc4602cd388d977f76f277ce9f1f00`. All downloaded model bytes are used unmodified. Application-specific known-text alignment, normalization, bounds, lifecycle handling and rejection logic are implemented in this repository. The model license does not supply an acoustic-accuracy or device-performance warranty.

## Public host audio references

The host regression inputs are **FLEURS**, published by Google, under **CC BY 4.0**. The source dataset is [google/fleurs](https://huggingface.co/datasets/google/fleurs), revision `70bb2e84b976b7e960aa89f1c648e09c59f894dd`; the [license text](https://creativecommons.org/licenses/by/4.0/legalcode) requires attribution and an indication of changes. The dataset describes its construction and contributors in its [model card](https://huggingface.co/datasets/google/fleurs/blob/70bb2e84b976b7e960aa89f1c648e09c59f894dd/README.md).

Two test-split recordings per language are selected from English, French, German, Latin American Spanish, Italian, Brazilian Portuguese and Dutch. The original mono 16 kHz IEEE float WAV bytes and publisher raw/normalized transcripts are retained without modification. Each selected member and transcript file has an independent immutable hash in `scripts/testdata/pocket-forced-alignment-inputs.json`. The dataset-card SHA-256 is `688f79f2a5c731af3796e9f683eb02f9b3f09d040decd8c5625d0f37098e71c6`.

Only explicit test controls modify copies in memory: added silence, a test-only 24 kHz interpolation, deliberately incorrect transcripts, constant audio, seeded noise and non-finite sample rejection. Those controls are identified separately from the publisher reference cases. Audio is fetched for host qualification and is not shipped to app users. Publisher transcripts are independent references; no generated recognition output is relabeled as ground truth. These recordings do not contain manual word-boundary annotations.
