# Portuguese Android app routing validation

These receipts cover the implementation working-tree snapshots identified by SHA-256, before publication. All listed source hashes were compared with the final files when this evidence was saved.

| Scope | Passing tests | Actual behavior exercised |
| --- | ---: | --- |
| Core/session/preferences | 190 | Locale separation, Portuguese profile/output persistence, translation direction, exact replay records, capture and automatic playback cancellation ownership |
| Full backend ViewModel | 22 | Dedicated Portuguese factory, settings supersession, ordinary/translation separation, rate ownership, selected speaker persistence, install cancellation before removal; existing backend regressions |
| Playback selection | 29 | Independent Portuguese preparation keys, accepted output restoration, missing-pack text output, strict local output, no Brazilian/system substitution |
| Compose settings/presentation | 59 | Mainland/Azores/island controls, three pronunciation coverage choices, both translation directions, explicit text-only output, independent Portuguese download/cancel/remove controls, captions-off text presentation |
| Queue and timeline persistence | 2 | Actual SendAttemptTrace, ChatMcpToolConfig, PendingPrompt payload, MessageV2/AssistantTimelineItem serialization and VoiceResponsePresentation; translation tool isolation and retry/regeneration receipt priority |
| Exact screen metadata functions | 3 | Unmodified VoiceChatScreen capture and accepted-receipt lookup functions, matching room/run/assistant/source ownership, immutable voice/profile and legacy unknown metadata |

The complete Kotlin tests remain under `app/src/test`. Build recipes, manifests and result logs are retained here. Recipes reuse the documented cached Kotlin/Android dependencies in their manifests; they are host validation recipes, not a replacement Android build system.

## Ownership and behavior review

Portuguese speech uses the separate CPU factory and verified model store. Ordinary previews and replies require that local factory; no Android/system or Brazilian voice may fulfill an explicit Portugal request. Factories infer at neutral speed, while the existing pitch-preserving playback path owns the user speed once.

The accepted request stores exact speaker, region, island, pronunciation coverage, output mode and (for translation) source language. Queues, timeline serialization, retries and regeneration preserve that record. Missing or malformed historical metadata remains unknown. A missing Portuguese pack consumes an automatic reply as readable text, including with captions off, while retaining its original record for later manual replay.

Automatic preparation is checked against VoiceSession generation, microphone/draft ownership and current foreground/settings/benchmark access after suspension and before queue consumption. Manual replay uses the existing explicit preparation owner. Removing the Portuguese pack cancels and joins its install owner; the store's native-use leases remain authoritative.

## Limits

These are scoped host tests with actual source and explicitly identified external ports. They do not compile the entire ChatViewModel, VoiceChatScreen or Android APK, execute Room dispatch transactions, or qualify physical-device speech performance or native-listener accent authenticity. The main-screen receipt compiles only the named exact metadata functions; its remaining lifecycle wiring received an independent source review. Separate native/frontend/adapter receipts cover actual ONNX generation and phonological behavior.
