# Retained public verification bytes

These archives and headers are retained unchanged, encoded in
`portable-preimages.json`, so the closed metadata proofs can run offline. Their
original archive entries and header comments remain intact. Decoding reproduces
the exact bytes whose fingerprints are compared with immutable evidence.

| Component | Retained material | License and upstream reference |
|---|---|---|
| MockK 1.14.11 | `mockk-agent-api-jvm-1.14.11.jar` | Apache 2.0; [MockK project](https://github.com/mockk/mockk) |
| SLF4J 2.0.19 | `slf4j-api-2.0.19.jar` | The archive's `META-INF/LICENSE.txt` is reproduced in `SLF4J-LICENSE.txt` with LF line endings and one final newline; [SLF4J project](https://www.slf4j.org/) |
| Kotlin 2.4.20 | `kotlin-build-tools-api-2.4.20.jar` | Apache 2.0; [Kotlin license](https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt) and [copyright notice](https://github.com/JetBrains/kotlin/blob/master/license/COPYRIGHT.txt) |
| ONNX Runtime 1.31.0 | `onnxruntime_ep_c_api.h`, `onnxruntime_c_api.h`, `onnxruntime_cxx_api.h` | Microsoft MIT license, retained in `ONNX-RUNTIME-NOTICE.txt`; [upstream headers](https://github.com/microsoft/onnxruntime/tree/v1.31.0/include/onnxruntime/core/session) |

The archive publication locations are the exact versioned Maven artifact URLs
recorded alongside each asset. The header publication locations are the exact
versioned Microsoft ONNX Runtime URLs recorded alongside each asset. The retained
downloads were checked again against the historical declaration bytes. This
work did not perform a new download of those artifacts or headers. Current
upstream license references do not substitute for the immutable byte checks.

The public Portuguese recipes are derived from the repository's existing public
integration sentences and receipt-pinned frontend/resource owners. Their source
paths and immutable Git object identities are retained in `phoneme-recipes.json`.
They contain numeric token/stress sequences, not model weights or audio. Existing
Portuguese frontend and lexicon notices remain in the repository's
`app/src/main/assets/licenses` files.

The separate text notices normalize line endings and final blank lines for repository display. The license wording is preserved; the retained archives and headers still contain their exact original bytes.
