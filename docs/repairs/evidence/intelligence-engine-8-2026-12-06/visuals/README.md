# Visual response and speech qualification

The receipts bind each executed source file to its SHA-256. Logs are host results,
not Android compilation or device screenshots.

| Scope | Executed result | Boundary |
| --- | --- | --- |
| `AnswerDatasetTest`, `AnswerVisualDataTest`, `AnswerDatasetProjectionTest` | 19 passed | Complete actual contract/projection sources and production serialization plugin; no production ports |
| `VoiceSpeechTextTest` | 35 passed | Complete actual projection, buffer, pronunciation and phrase helpers; exact source slices for chunking, locale identity and feedback declarations; two unused native metadata type ports |
| Existing Gateway prefix-cache protocol fixtures | 12 passed | Local HTTP fixture service, with qualified/cold/warm cache protocol cases; no real backend or cloud cache qualification |

The speech run compiles current source rather than reusing previously compiled
voice classes. Its slices and ports are recorded separately. It does not execute
the full `VoiceSession` lifecycle, native synthesis, AudioTrack or human hearing.

Three `AnswerVisualRenderTest` Compose/Robolectric cases were added for card
columns, large-font stacking and exact numeric labels. They were **not run in this
host environment**. ChatMarkdown integration, copy/select provenance, export
wiring and final Android/device rendering remain hosted integration gates.

Run from the repository root with a directory containing Kotlin 2.4.20 compiler,
stdlib and serialization compiler plugin; kotlinx-serialization 1.11.0; JUnit
4.13.2; and their compiler/runtime dependencies:

```sh
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/visuals/run.py --repo . --deps /path/to/kotlin-host-dependencies --out /tmp/visual-contracts
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/visuals/run-speech.py --repo . --deps /path/to/kotlin-host-dependencies --out /tmp/visual-speech
PYTHONPATH=/path/to/gateway-dependencies:gateway:gateway/tests python -m unittest discover -s gateway/tests -p test_gateway_prefix_cache.py -v
```

The scripts write compiler outputs to their output directories. No dependency
JARs or generated binaries are included in this evidence directory. The prefix
fixture result documents existing supported reuse for requirement 104; it is not
a newly implemented provider-independent cache.
