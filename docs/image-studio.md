# Nexus AI Image Studio 2.0

In a normal Android chat, tap **+ → Create or edit image**, type `/image` followed by a description, or ask to generate a photo. Review the proposed operation, rendering destination, model and references before submitting. **Send as text** keeps a request such as “create an image editor” with the chat model. The chat model remains selected after a render.

The image icon appears beside **Send** for visual words and phrases such as “image”, “picture”, “photo”, “concept”, “portrait”, “3D render”, “pixel art” and “remove the background”. Deleting the last matching term hides it. Tap it to open **Image settings** above the input. Select a rendering model, style, quality from Instant to Pro, aspect ratio and resolution. **Done** or a tap outside keeps those choices for this draft. The icon alone never submits a request. A question about a picture can still go to the chat model. Use **+ → Create or edit image** to open the full controls manually.

Sending an image request opens a review of the destination and selected photos. Open the settings row for additional operations and model controls. In chat, tap the creation time for the receipt or the picture to zoom. **Edit** opens a focused editor with quick adjustments and an original comparison. Use the controls below the image to save, favourite, regenerate or open more actions. If a request fails, **Edit prompt** restores its settings for another review. If the composer is occupied or the request includes photos, it opens separately to protect the current draft.

Open **Images** from Home to browse or create outside a conversation. The plugin marketplace also opens the studio and manages the optional on-device engine. Tap a result to save the original, share a copy, favourite it, group it into a collection or see its rendering receipt. **Regenerate** reuses the original inputs. **Variations** and **Edit** start with the finished picture. Version history links related outputs. **Use in chat** makes an independent attachment.

## Rendering choices

- **Auto** considers local candidates only. It prefers an available configured Gateway with a compatible model. A local failure never uploads inputs to a cloud service. On Android 17 and later, choose Gateway explicitly to grant local network permission if required.
- **Gateway** uses your configured connection and the [optional Windows renderer](../gateway/IMAGE_STUDIO.md), without a separate Image Studio API key or pairing screen. The PC can use an existing ComfyUI instance or install a managed NVIDIA runtime. The Gateway model marketplace lets you search, filter, install, pause, resume, verify and remove supported model weights. Select an installed variant or use it as the saved default renderer. Check free VRAM alongside any loaded language model. Hardware, progress, estimated time and previews depend on backend evidence.
- **Device** includes CPU photo tools for lighting, sharpening, upscaling up to 2× and cutting out a near-solid border-connected background. For offline generation, install the Image Studio companion and import compatible single-file Stable Diffusion weights. The CPU engine generates one 512 × 512 image at a time. Chat model weights are unsuitable.
- **OpenRouter** uses an enabled OpenRouter profile. Model and endpoint capabilities govern available controls. Check usage-based pricing and the requested provider before sending. Some providers support streaming previews, others support recoverable job IDs.
- **Gemini** uses an enabled Google profile and supported Gemini image models. **AI Horde** sends text to community workers for one 512 × 512 result. Do not include sensitive material in public-worker prompts.

Quality starts from the composer setting. Explicit dimensions, steps, seed and other supported controls override presets. Distilled Klein keeps its four-step default. Actual detail varies by model. The editor stages orientation-corrected input copies and strips camera metadata. Model references are limited to 2048 pixels on the longest edge. CPU photo tools preserve the original image up to 16,777,216 pixels and 8192 pixels per side. Check the output dimensions before rendering. Upscale is unavailable if the result cannot gain pixels within those limits. Original user files remain unchanged. Mask editing uses native guidance when available and composites the selected area back onto the staged source. Other models can repaint the full scene internally. Expansion adds a border and retains the centre. Background removal by generative models depends on transparency support.

## Storage and recovery

Ordinary requests use WorkManager and app-private job directories outside lightweight backups. The journal associates images with the chat and preceding text turn. Follow-up edits select the latest image until the next text turn. A reference must be selected to include a picture in an ordinary text-model request. Deleting a conversation removes its local image jobs and outputs. Copies exported or shared separately remain independent.

Private and temporary chats are device-only. Their working files belong to an ephemeral session and have no persistent job manifest. Leaving the screen ends that session when its ViewModel is released. A fresh process clears abandoned private images, masks and 3D working files at startup. An explicit export leaves the session.

The library shows disk usage. Studio checks free space before rendering and downloading. If a manifest and its redundant copy are unreadable, use **Export files** on the damaged item to recover any completed images before deleting the item. This ZIP excludes the prompt, input photos and incomplete previews.

Cloud jobs wait for a connection. OpenRouter and Gemini paid image workers request foreground execution before submission. A notification shows rendering activity without including your prompt. After disconnection, available provider job IDs are polled again. An uncertain paid submission without a job ID is never submitted twice automatically. Stopping a cloud request on the phone cannot guarantee a remote cancellation or refund. Check the provider before repeating a request.

## Verification on release hardware

1. Start a normal and a private chat. Confirm private models stay on the device and the normal chat does not switch providers after an error.
2. Render and edit a labelled test photograph. Compare protected pixels after a brush edit, try a variation, then save, share, favourite and reopen the original and the new version.
3. Disconnect during an accepted Gateway render and reopen the chat. Confirm the same job is retrieved. Compare the receipt with the ComfyUI queue, Windows GPU activity and measured memory. Cancel one job while another waits.
4. Try the managed installer on clean Windows and the external ComfyUI option separately. Verify the companion on a physical Android device, including low-memory admission and cancellation. For paid models, check a small approved live request against the provider's own usage report.
