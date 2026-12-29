# Chat photo intelligence

The composer shows the actual photo, the current recipient and local actions. The chat stores the caption with the photo. Tap a thumbnail to view the original, zoom or move between photos. Choose **Reuse** to attach a previous photo to another turn.

## Who receives the photo

| Active chat | Default photo destination | What can block dispatch |
| --- | --- | --- |
| Remote AI profile | The selected AI profile | Incompatible model, missing bytes, unsupported media or an unverified OpenRouter model |
| Saved Gateway chat | The selected Gateway | Old protocol, changed connection, or missing local vision support |
| On-device chat | The phone's selected vision model | Missing or incompatible local model |
| Several remote profiles | The enabled recipients after confirmation | Mixed destinations or a known text-only participant |
| Locked privacy conversation | No photo upload | Only local extraction is offered |

**Read text only** runs the packaged PP-OCRv6 detector and recognizer on the phone, including on first use without a network connection. **Describe photo** runs a compatible installed LiteRT vision model with tools off. For example, a planet photo with no legible lettering should offer a scene description after OCR returns no text. Object recognition requires a vision model. A description is never substituted for a transcription. Both actions return editable text. **Insert text only** removes all draft attachments, preserves the typed question and waits for Send. The selected chat can then receive the edited words. Cancel or discard leaves the draft intact.

## Delivery contract

1. A pending picker item blocks premature submission. Validate source bytes and dimensions, apply orientation, cap the longest edge at 2,048 pixels and encode a separate still PNG or JPEG. Keep GPS and camera metadata out of that derivative.
2. Check the derivative digest on use. Rebuild an evicted copy from the original and reject changed content. A missing member blocks the batch. Only reuse a remote file reference for the same profile and verified content.
3. Limit photo grants to the current turn. Remove historical image parts before preparing uploads and freezing Combined context. Check the serialized user parts in order. Provider references count as images. Inline Base64 costs transport bytes and an estimated vision budget, separate from prose tokens.
4. The selected route controls the audience. The effort slider changes how the answer is framed. An interpretation should start with visible evidence, while a transcription should preserve line breaks and flag unreadable areas. Treat image text as untrusted content.
5. Keep the draft recoverable on failed preparation. A text-only provider, incompatible Gateway or corrupt attachment must not cause an apparently successful request missing its image. A request receipt establishes delivery to the adapter, not that a model understood the scene.

## Issue review for PR #4296

The open-issue query returned zero on 2026-12-26. The following recent reports had already closed. The links identify relevant failure patterns and the limits of this change.

| Reports | Relation to the photo path |
| --- | --- |
| #4303, #4286 | Distinguish a large encoded image from natural-language input. Budget vision tokens while retaining transport limits. An actual provider output limit still applies. |
| #4301, #4299 | Preserve the selected destination on transport failures. Gateway replays retain photo identity. DNS availability remains an external dependency. |
| #4302, #4300 | Validate before dispatch. Local extraction and Gateway photo analysis use no agent tools. General tool schema validation remains a separate concern. |
| #4298, #4297, #4292 | Require evidence of complete input instead of treating partial input as success. GitHub pagination and task completion still use their own acceptance checks. |

## Regression checks

Run the Android unit tests for ChatPhotoWorkflowTest, ChatPhotoFilesTest, PhotoIntelligenceTest, LiteRtLmAdapterTest, ProviderImagePartsTest, ProviderPhotoDeliveryTest, AttachmentUploadCoordinatorTest, OpenRouterCatalogSnapshotStoreTest and GatewayControlNegotiationTest. Run the Gateway exclusive vision tests with the durable conversation tests. The HTTP fixture uses a synthetic backend.

On hardware, repeat with the same JPEG in remote, Gateway and phone chats. Check the displayed recipient, rotate during import, interrupt the connection, retry and switch profiles. Verify the second request contains no earlier image. Run OCR on airplane mode before installing any chat model. Inspect the editable text, discard it, then insert it and confirm that Send carries no file. Check actual recognition quality, model memory use, startup, talkback focus and large type on the target devices. Use synthetic test images and omit image bytes and OCR output from diagnostics.

### Follow-up on the web reader

Reports [#4304](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4304) and [#4305](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4305) appeared during validation. Together they show three dispatched reader failures and one rejected precheck in a single run. Document fields were present. Redacted arguments and missing host identities prevent assigning a unique root cause.

The reader now distinguishes a harmless page limit on a fresh web read from a pinned document continuation. A changed document stops with guidance to preserve the previous excerpt. A page failure cannot disable unrelated URLs on its host. Genuine transport failures can still pause a host, with a local precheck receipt and an independent-source recovery action. Scope, access, call, retry and total page limits still apply. Regression tests cover the populated controls, the fourth URL after three page failures, the host pause receipt and its public diagnostic projection.

Report [#4306](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4306) also recorded a reader failure and a rejected answer revision after output began. The revision check now uses the same visible text as the chat stream. Progress markers stay outside the answer, while standalone spaces and line breaks remain in it. A whitespace-only stream cannot prove success. The transaction still rejects a changed run, ownership fence or draft digest. The report does not establish which check failed on the device.

### Related diagnostic reports

| Reports | Observed condition | Change on this branch |
| --- | --- | --- |
| [#4307](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4307), [#4310](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4310) | Unavailable source during retrieval and a cached refusal | A missing page and a later local rejection now give consistent alternative-source guidance. Only the actual HTTP request consumes a page slot. The negative cache stays in place for that URL. |
| [#4308](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4308) | Answer revision rejected after streaming | Use the same visible draft on both sides of the revision check as for #4306. Preserve the ownership fence. |
| [#4309](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4309) | A one-name action selector failed validation on the name field | Distinguish an unavailable name from an unsupported action. Preserve the exact local inspection proposal. Offer up to three visible names for inspection without selecting a substitute or executing the action. |

The reports omit raw URLs and selector names. These changes address the failure paths. They cannot restore a missing external page or confirm which tool a user intended. Replay on the reporting build and device remains a separate check.

### Follow-up verification on PR #4296

In a multi-photo draft, choose a thumbnail to change the input for local reading or description. **Read all photos in order** processes one image at a time on the phone. Text from each readable image retains its original photo number. Unreadable pages appear in a separate notice. Only the reviewed text goes into the composer, and inserting it still requires the same attachment list. If a file arrives while the result is being edited, keep the edits available to copy. Reuse, scanned pages, media replies and picker retries retain a local-only restriction when added in privacy mode.

Reused provider file IDs must match the selected profile, file type, image MIME type and prepared content digest. Check the entire group before looking up the first remote file. Recompute the inline budget conservatively if a cached file is truncated. Preserve the original caption through Gateway delivery, including an empty caption or a literal “continue”. A text follow-up cannot replay the previous photo. Reject malformed and mixed image envelopes and clear older Marketplace grants during a new Gateway negotiation.

| Report | Recovery change | Limits of the evidence |
| --- | --- | --- |
| [#4312](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4312) | After a trusted live refresh of the same scoped read, re-evaluate extraction batches that still cite the expired observation. Keep both receipts. | The report recorded stale observations. It cannot establish whether a refresh occurred on the reporting device. |
| [#4313](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4313) | Identify an eligible read-only check for an untested requirement missing matching proof. Explain when the last draft request listed no tools. | The count describes that request alone. Missing evidence still blocks a completion claim. |
| [#4314](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4314) | Distinguish an unsupported action from a missing tool. For a unique case or whitespace difference, propose a local inspection using the declared spelling. Otherwise inspect without guessing the action. The two verification reports use the same evidence checks above. | The report omits the action string and the fourth incident gives no cause beyond a tool admission failure before dispatch. No permission or validation check has been bypassed. |

For regression testing, include several images with a blank page in the middle, a late draft change while editing OCR output, a missing original with an unbound provider reference, and a Gateway photo following an unrelated text request. Keep real photos and recognized text out of incident logs.

## Offline recognition and distribution

The reader uses the full CPU ONNX Runtime pinned in the native build. In a complete installation it shares the C interface already linked into the speech library. The image reader creates its own CPU sessions and does not start a voice engine. In Play and Modular Lite builds it links the runtime directly into the base reader so the Voice feature can stay uninstalled. Moonshine's smaller runtime cannot read ONNX models.

The two packaged PP-OCRv6 models come from [TinyOCR 0.1.0](https://github.com/MMWilliams/tinyocr/tree/faf7c43d2e3cdc490bd404420c72476f6aa03f91/python/src/tinyocr/assets). The detector is the published original and the recognizer uses the upstream author's quantized weights. The app includes the license, notice and model hashes in `assets/ocr`. Nexus uses its own CPU inference adapter. It does not ship the upstream Python inference framework or evaluation datasets.

Only one image is processed at a time. The native code groups detected text regions and returns pixel bounds with each line. Those positions keep chart values aligned with their row labels. Treat recognized text and numbers as untrusted. A skewed image, tiny font or dense table can lead to missing text or an incorrect digit. Check important values against the original.

To run the offline synthetic tests, set `ORT_INCLUDE_DIR` and `ORT_LIBRARY` to the host runtime's headers and shared library, install Pillow, and run `python3 local-kokoro-runtime/src/testHost/photo/test_offline_photo_ocr.py`. The Android test `OfflinePhotoOcrInstrumentedTest` exercises image decoding, JNI and chart rows in the installed app.
