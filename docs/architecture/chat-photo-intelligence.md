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

**Read text only** runs the bundled Latin-script ML Kit recognizer on the phone. **Describe photo** runs a compatible installed LiteRT vision model with tools off. For example, a planet photo with no legible lettering should offer a scene description after OCR returns no text. Object recognition requires a vision model. A description is never substituted for a transcription. Both actions return editable text. **Insert text only** removes all draft attachments, preserves the typed question and waits for Send. The selected chat can then receive the edited words. Cancel or discard leaves the draft intact.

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
