# Image Studio on Windows Gateway

Open **Marketplace → Image Studio** on the PC. Choose a renderer and confirm that your model and GPU are listed. On Android, use your configured Gateway connection in Image Studio, select the model and send a prompt. Local image rendering uses the existing connection identity; it has no separate Image Studio API key or pairing screen.

A direct connection from a trusted private network to a Gateway in open network mode needs no cloud key or pairing for Image Studio or 3D Studio. Only enable this mode on a network you trust. Jobs are scoped to the connecting IP address, which may change or be shared by several devices. Reconnect from the same address to recover jobs. A public relay, browser or forwarding proxy does not qualify for this access. Protected Gateways and Unreal controls keep their separate authorization requirements.

## Choose the renderer

- **Install and enable** downloads the [NVIDIA portable package](https://github.com/Comfy-Org/ComfyUI/releases/tag/v0.43.0) and [FLUX.2 Klein 4B files](https://huggingface.co/Comfy-Org/Flux-2-Klein-4B). Allow about 14 GB of downloads and at least 26 GB free for setup. The installer verifies all four SHA-256 digests before enabling the renderer. If Windows cannot unpack the archive, install 7-Zip and retry.
- **Connect local ComfyUI** uses a running installation at `127.0.0.1:8188`. Use a current release supporting caller-assigned prompt UUIDs and cancellation by job ID. Enable previews with `--preview-method auto`. External installations retain control of their input and temporary files. Use only a trusted local installation.
- **Turn off** disables rendering and stops the managed process. It keeps downloaded files for future use. The managed process listens only at `127.0.0.1:8198` and disables custom nodes, asset indexing, metadata and partner APIs. The Windows supervisor starts it automatically while enabled. The standalone Python Gateway can opt into an existing local installation with `GATEWAY_IMAGE_STUDIO=1`.

For masked editing, place a compatible self-contained Stable Diffusion or SDXL `.safetensors` checkpoint in ComfyUI's `models/checkpoints` folder or one of its subfolders. The managed installation is under `image-studio/ComfyUI_windows_portable/ComfyUI` in the Gateway data root. File discovery cannot guarantee that every checkpoint contains a compatible text encoder and VAE. FLUX.2 accepts up to three references. Checkpoint workflows accept one reference, an optional aligned mask and a negative prompt when the renderer provides those nodes. A white mask selects pixels to edit. Output sides start at 256 pixels and follow the selected model's advertised maximum and latent grid. Most profiles allow up to 1536 pixels; Ming supports up to 2048. FLUX uses multiples of 16 and checkpoints use multiples of 8. A local profile may narrow these limits; Android chooses a fitting size even when the maximum is below its usual presets.

## Choose a reference and a 3D model

1. In **3D Studio**, select **Text** and enter your description. Tap **Choose a Gateway image model**. Search the installed text-to-image models and select the exact file and PC. Use **Review reference in Image Studio** to render the reference. Return with one image for the 3D step.
2. For self-contained image checkpoints, use `models/checkpoints`. For supported split models, install the known weights in `models/diffusion_models` and their encoder and VAE in `models/text_encoders` and `models/vae`. These components can share the same relative subfolder across the three directories or use the root of each directory. Refresh the list after adding files. Editing and upscaling tools need an existing image and do not appear as text-to-image choices.
3. The **Gateway 3D model** list shows compatible TRELLIS.2 weights from `models/diffusion_models`, including subfolders. Install both TRELLIS.2 VAEs, the supported DINO encoder in `models/clip_vision` and `birefnet.safetensors` in `models/background_removal`. The ComfyUI build must support the TRELLIS.2 and GLB export nodes. Run the sample GPU test for each selected weight before sending a photo.
4. 3D Studio uses the managed renderer on port 8198 when enabled. Otherwise it uses local ComfyUI on port 8188. For a separate 3D installation, set `NEXUS_COMFYUI_URL` to a loopback URL such as `http://127.0.0.1:8188` on the PC before starting Gateway. After changing servers, refresh and test the selected model again. External ComfyUI can retain input images. The managed renderer removes each uploaded input after confirmed terminal history. ComfyUI may retain exported GLBs.

## Upscale and use other local tools

For 2× upscaling with either ComfyUI profile, place the trusted [Real-ESRGAN x2plus weight](https://github.com/xinntao/Real-ESRGAN/blob/master/docs/model_zoo.md) named `RealESRGAN_x2plus.pth` directly under `models/upscale_models`. Refresh and select **Real-ESRGAN 2x** on your phone. Provide one PNG up to 2048 pixels on each side and four megapixels total. Gateway doubles both dimensions, preserves transparency and checks the resulting PNG against its size limits.

For other services, start the desired tools yourself. In **Other local image tools**, select each running tool, set its port and confirm **Use selected tools**. This switches the active renderer away from ComfyUI. Gateway only probes selected ports on `127.0.0.1`. Keep them bound to loopback. Only select trusted services configured to use local models. A service can retain inputs or forward them elsewhere, so disable cloud and paid fallbacks first. Private jobs require the managed renderer.

| Tool | What to enable | Limits |
| --- | --- | --- |
| [rembg](https://github.com/danielgatis/rembg) | HTTP server with OpenAPI discovery and `/api/remove` | One PNG in, transparent PNG at original dimensions out |
| [withoutBG](https://withoutbg.com/docs/open-model/docker) | Local open model service with `/health`, `/ready` and `/v1/remove-background` | Same cutout limits as rembg |
| [AUTOMATIC1111](https://github.com/AUTOMATIC1111/stable-diffusion-webui/wiki/API) | Start with `--api`, install checkpoints and set the sample format to PNG. Gateway discovers its checkpoint catalog and binds each request to the selected checkpoint | One text-to-image result with seed, steps, guidance and negative prompt |
| [LocalAI](https://localai.io/docs/models/capabilities/vision/image-generation/) or compatible image server | Enter up to 16 exact local IDs from `/v1/models`, separated by commas. Require base64 PNG via `/v1/images/generations` | Only explicitly selected IDs advertised by the server are offered. One text-to-image result at the requested dimensions. No URL downloads, API keys or advanced controls |
| [stable-diffusion.cpp](https://github.com/leejet/stable-diffusion.cpp/blob/master/examples/server/api.md) | Start `sd-server` with a local image checkpoint. Choose the LocalAI / stable-diffusion.cpp option, set the port (usually 1234) and enter `sd-cpp-local` | Uses the server’s current model and OpenAI-compatible API. One PNG, no embedded server arguments. Shares the LocalAI slot |
| [Hugging Face Diffusers](https://huggingface.co/docs/diffusers/main/en/using-diffusers/serve) | Run `diffusers serve` with locally available models. Enter up to 16 exact pipeline IDs, separated by commas. The default port is 8000, so give withoutBG a different port if using both | Requires a GMS 0.1 build with a text-to-image manifest, width and height controls and one inline PNG. Older example servers returning URLs are unsupported |

These services return one final image with no intermediate previews. Diffusers jobs can run for up to three minutes and the server may retain results for an hour. Cancellation discards a late result. The service may continue processing until it finishes. Check the PC if the connection fails. Gateway never resends a dispatched request after a restart.

## Optional cloud profiles with keys held on the PC

Cloud forwarding is disabled by default. These profiles send content outside the PC and can spend paid credits. Use a separate provider account with no paid balance or automatic top-up. Keep keys in the Gateway process environment, away from phone settings, logs and source control. Set both variables in the appropriate row and restart Gateway. To disable a profile, remove its enable flag and restart. Turning off a local renderer does not change these independent cloud settings.

| Provider | PC environment variables | Local limits |
| --- | --- | --- |
| [Toshiv](https://toshiv.com/api-access) | `GATEWAY_TOSHIV_ENABLED=1` and `GATEWAY_TOSHIV_API_KEY` | One text prompt up to 2,000 characters, sides 256–1024 in multiples of 16, optional seed 0–2147483647. Maximum 50 requests per installation. One credit per image at these dimensions. |
| [Removal.AI](https://removal.ai/api-documentation/) | `GATEWAY_REMOVALAI_ENABLED=1` and `GATEWAY_REMOVALAI_API_KEY` | One PNG up to 8 MiB. Maximum ten requests per UTC calendar month. Only transparent previews up to 262,144 pixels are accepted. The API has no documented preview-only switch. Account settings determine charges even for rejected results. |

Check the provider dashboard before using either profile. Gateway enforces a seven-second interval per provider and records a one-way request ID hash, service, time and allowance period in `gateway-image-cloud.sqlite`. Failed and interrupted calls consume a local slot. These counters cannot track provider usage elsewhere, account resets or billing. Gateway never automatically retries or falls back to a cloud profile.

Owner clients discover configured names via the optional `cloudProfiles` field of `GET /gateway/images/models`, separate from the local `models` list. Send one authenticated `POST /gateway/images/cloud` after review with a unique `id`, `provider`, `consent: true` and `private: false`. For `toshiv`, include `prompt`, `width`, `height` and optional `seed`. For `removalai`, include only `image` as bare base64 PNG alongside the four common fields. The response is a PNG or JPEG. Private and local-only requests are refused. No cloud image, prompt or provider link is saved in the Gateway image journal. The providers have their own retention policies.

## Progress and recovery

Gateway waits for active users of the previous model before switching between local chat, Image Studio and 3D Studio. It checks ComfyUI queues and memory, verifies idle llama.cpp router slots or checks the identity of local Ollama weights before requesting an unload. A busy queue or an unconfirmed release can block a switch. Check for active work on the PC. Gateway does not kill processes or cancel another user's job. External image services manage their own model memory.

Image Studio and 3D Studio request an automatic switch on compatible Gateways. The model catalog advertises `supportsIdleModelSwitch`. Android includes `unloadIdle` with the selected model and job ID when submitting an image, a 3D generation or a local GPU test. Older Gateways receive the original request format.

When VRAM is low, Gateway waits up to five minutes for the configured local ComfyUI queue to clear. It then requests cache release and checks memory again before uploading. The separate wait for memory lasts up to 320 seconds depending on the PC's idle timer. The job yields its scheduler slot between checks. Progress shows available memory and the minimum needed to start. The model can need more memory during generation.

The phone shows the remaining wait limit while a standalone chat model goes to sleep. This timer measures how long Gateway can wait for sleep. Rendering time depends on the selected model and output size. Cancelling leaves the active chat alone.

For automatic switching, Gateway checks VRAM again before requesting an idle cache release and skips that command if memory has recovered. After model discovery, it makes a fresh check before sending any reference image or prompt to ComfyUI. If memory falls or the reading is lost, the same job can return to the queue twice before its first upload. Each return releases the scheduling slot and checks the selected model again. The original job deadline stays in effect. A change in the identified GPU stops the transfer. An explicitly CPU-only image renderer can still work without a VRAM reading.

Gateway records the release attempt before sending the command. If the reply is lost or Gateway restarts, it checks memory again before starting the queued render. After a restart, it can also reclaim a single idle llama.cpp model if desktop supervision is enabled and the local weights match the configured model directory. Standalone text servers use their idle timer.

For local Image Studio jobs with `unloadIdle` enabled and a side longer than 512 pixels, Gateway can reduce peak memory during image conversion. When free VRAM is below twice the minimum needed to start, it uses compatible built-in ComfyUI VAE nodes to process 256-pixel tiles with 64 pixels of overlap. This keeps the selected weights, seed, image count and resolution. Tiling can take longer and produce small pixel differences.

If a full-image VAE conversion runs out of GPU memory, Gateway can make one attempt with tiles under the same phone job ID. It requires GPU readings, an exact match for the submitted workflow, a final out-of-memory error from that node and an empty output record. Gateway records the new attempt before dispatch and rechecks the model, memory and renderer support. It skips this retry for private jobs, failures during sampling, interrupted or uncertain attempts and jobs that already used tiles for that step. Cloud services never take part. A model that still exceeds available memory may require a smaller image or lighter weights.

When you return to chat, Gateway waits for active ComfyUI work within the chat request's deadline. It then checks the release and prepares the selected text model. You can cancel while waiting without stopping the active render. During PC maintenance, accepted Studio jobs remain queued until Gateway resumes, you cancel, or the job expires.

A job uses the shared inference scheduler. Check the active model and free GPU memory if it remains queued. The sampler reports progress and optional previews for that prompt only. Once two timed samples are available, the remaining sampling time can be estimated. VRAM usage is the highest sampled **device-wide** usage, including other applications. The device label comes from ComfyUI. Neither reading proves the GPU attribution of an individual kernel.

If the phone disconnects, reconnect with the same owner and job ID. Gateway retains ordinary jobs and PNG results encrypted for 24 hours after completion. After a restart, Gateway observes a dispatched attempt by its stored ComfyUI identifier. If the backend loses its history, Gateway cannot reconstruct the output and will never resubmit an uncertain attempt. Only a queued attempt with no recorded dispatch may start after recovery. Cancelling targets the selected prompt and never interrupts unrelated ComfyUI work. A separate API-only private job requires the managed renderer, keeps the Gateway result in memory for ten minutes and uses temporary ComfyUI files. Android private sessions use the phone renderer.

## API and verification

The owner-bound API is under `/gateway/images`. The direct engine also accepts the `/v1` prefix. `GET /models` returns schema version 1, available profiles and device information. `POST /jobs` accepts a stable client ID, selected model ID, prompt, dimensions and optional generation controls. The maximum JSON size is 12 MiB with at most 8 MiB of decoded PNG references and mask combined. Use `GET /jobs/{id}` to observe, `GET /jobs/{id}/preview` for optional sampler frames, and `GET /jobs/{id}/results/{index}` for zero-based PNG results. Use `POST /jobs/{id}/cancel` to request cancellation and `POST /jobs/{id}/forget` to delete a terminal record. No route accepts arbitrary workflow nodes, model paths, commands or download URLs.

Run `python -m unittest discover -s gateway/tests -p test_gateway_desktop_image_studio.py` after installing the pinned Gateway requirements. The tests simulate the renderer. On Windows, verify the downloaded package, generate a photo, edit a reference, compare masked and unmasked regions, reconnect during rendering, cancel an active image and compare the receipt against GPU telemetry while a language model is loaded.


## Gateway Image Engine 2.0 marketplace

Open Image Studio on Android and choose **Gateway model marketplace** under
Render with. Search by name or choose All, Installed, FLUX, Fast, Quality or Editing.
Install or resume a curated model, pause a download, verify existing curated
files, or remove installed weights. The managed ComfyUI renderer must already
be enabled on the PC. FLUX 3 downloads require publisher access on the PC.

When installation finishes, choose the model or a discovered variant on that
same Gateway. **Use as default** also saves that renderer for later image
requests. Older Gateways without exact model selection metadata use the normal
model picker. A disconnected Gateway keeps its last status visible and disables
changes until it reconnects; another Gateway can continue reporting progress.

The catalog includes SD 1.5, SDXL, SDXL Turbo, FLUX.1 Schnell, FLUX.1 Dev,
FLUX.2 Klein 4B, FLUX 3 Image Klein and Klein Base, Z-Image Turbo, Qwen Image and Qwen Image
Edit 2509, plus Ming-Image-0.2-Design. The existing Real-ESRGAN integration remains available. Split models are shown only when all required components are
present. Checkpoint discovery continues to support compatible community
safetensors. Download sizes and memory ratings are estimates. The marketplace
shows available storage and renderer GPU information when available.

Downloads use pinned SHA-256 hashes, resumable partial files and atomic
activation. Storage is checked against the actual response size, and progress
reports the current file and its position in the bundle. Pause is acknowledged
after the worker stops. Per-model receipts survive restart and retain failures
when another model is installed. A failed or interrupted installation can be
resumed from the marketplace. Removal waits for Gateway work to finish and
deletes only unchanged weights installed by this installer. Reusable encoders
and VAEs are kept for other variants, including manually added models. Manage
imported or modified files on the PC. Model licenses apply to their weights. Some repositories may
require acceptance of their terms on Hugging Face before a download succeeds.
The Gateway does not accept arbitrary download URLs or executable workflows.

Installed files, verified files, supported workflow nodes and successful image
generation are separate observations. A verified download does not certify the
model's output quality or that it fits in 16 GB of VRAM. Known unsupported
workflows are disabled before submission; unavailable capability metadata is
shown as unverified. Family-specific batch and resolution limits are retained.

## FLUX 3 Image Klein

1. Open **Marketplace → Image Studio → FLUX 3 access** in Windows Gateway.
   Use **Review model terms** to request access to the
   [official ComfyUI repository](https://huggingface.co/black-forest-labs/flux-3-image-klein-comfy).
   The FLUX Kommunity License applies. Use the same account to create a
   fine-grained Hugging Face token with read access to this repository.
2. Choose **Save token**. Windows Credential Manager stores the token for this
   Gateway and Windows user. Only the initial request for a pinned publisher
   file uses it. The phone sends the model ID. **Remove token** clears the
   local credential and leaves the installed files usable.
3. Choose the variant on Windows. For a new setup, **Install ComfyUI and FLUX 3**
   includes the NVIDIA portable runtime (about 2.1 GB extra) and skips the
   FLUX.2 starter model. Allow 46 GB free for setup. On a managed installation
   choose **Download**, or use **Image Studio → Render with → Gateway →
   Gateway model marketplace → FLUX** on Android. Keep the PC running.
4. Refresh the marketplace after installation and choose **Use model**.
   If access fails, check the account, repository grant and token, then retry.
   Previously verified files can be reused across installations.

| Variant | Distilled bundle | Base bundle | Hardware guidance |
| --- | ---: | ---: | --- |
| INT8 | 20.8 GB | 20.8 GB | Start here for 16 GB VRAM |
| BF16 | 30.1 GB | 30.0 GB | Higher memory use, may need offloading |
| NVFP4 | 20.2 GB | 20.2 GB | Requires NVIDIA Blackwell |

Sizes include the selected transformer, matching Qwen3-VL encoder, shared
FLUX.2 VAE and local INT8 prompt upsampler. The catalog pins all four files to
[publisher revision 09192d1](https://huggingface.co/black-forest-labs/flux-3-image-klein-comfy/tree/09192d1abae1e57e1a2fcbc5b701cd1d9e2abd51)
and verifies each SHA-256. Disk size and VRAM use differ. The managed ComfyUI
workflow generates one image per request and supports one optional reference
with the local captioner, up to 1536 pixels per side in multiples of 16.
Distilled defaults to 16 steps and fixed guidance 1. Base defaults to 50 steps
and guidance 3.5. A successful installation does not certify a GPU render.
[FLUX 3.1 Image](https://bfl.ai/models/) is a hosted API offering.

## Add local variants and adapters

Community checkpoints in nested folders retain their exact ComfyUI paths.
Recognized split bundles also find their matching encoder and VAE in subfolders;
ambiguous dependencies are not guessed. Additional variants of existing workflows
can be registered in `<Gateway data root>/image-studio/model-profiles.json`.
This is a local data file, not a download or executable workflow. Paths below are
relative to `models/checkpoints` for a checkpoint, `models/diffusion_models` for
split weights, `models/text_encoders` for an encoder and `models/vae` for a VAE.

```json
{
  "schemaVersion": 1,
  "models": [
    {
      "name": "My SDXL checkpoint",
      "family": "checkpoint",
      "architecture": "sdxl",
      "weights": "community/my-sdxl.safetensors",
      "maxCount": 1,
      "maxSize": 1024
    },
    {
      "name": "My Qwen Image variant",
      "family": "qwen",
      "weights": "community/my-qwen.safetensors",
      "encoder": "qwen_2.5_vl_7b_fp8_scaled.safetensors",
      "vae": "qwen_image_vae.safetensors",
      "maxCount": 1,
      "maxSize": 1024
    }
  ],
  "adapters": [
    {
      "kind": "lora",
      "file": "styles/my-sdxl-style.safetensors",
      "architecture": "sdxl"
    }
  ]
}
```

Replace the example names with files actually installed on the PC, then refresh
the model list. Supported profile families are `checkpoint`, `flux1`, `flux2`,
`zimage`, `qwen`, `qwen-edit` and `ming`. Checkpoints require `sd15` or `sdxl`
architecture; split families require their exact encoder and VAE. FLUX.1 profiles
use the supported self-contained checkpoint layout, with `variant` set to
`schnell` or `dev` when needed. This registry does not add a new architecture,
GGUF loader or custom node. Invalid profiles are skipped with a diagnostic.

For a renamed Qwen Image Edit checkpoint, set `family` to `qwen-edit` and
`variant` to `original` or `2509` to match the actual weights. The 2509 workflow
uses both positive and empty-negative image conditioning, with a source-image
latent. It defaults to 20 steps and guidance 4 for the base weights; a Lightning
LoRA is not applied implicitly. For SDXL Turbo, set `family` to `checkpoint`,
`architecture` to `sdxl` and `variant` to `turbo`. Its scheduler permits 1–10
steps; the default is four. Ordinary workflows allow up to 50 steps.

Gateway applies these sampling defaults when the phone leaves the step or
guidance control blank. Explicit supported controls still take precedence.
Changing the intelligence slider does not replace a distilled model's sampling
schedule. Mask and expansion tools require the selected model's current mask
capability; a changed renderer or a missing prepared mask stops the job before
submission instead of dropping the selected area.

In **Other local image tools**, LocalAI model IDs and Diffusers pipeline IDs
are separate lists, each limited to 16 exact IDs. A Diffusers ID may have the
form `owner/model`. The selected pipeline is checked individually and bound to
the render request. An unavailable pipeline is identified without hiding other
configured pipelines. Existing single-model settings continue to work.

For checkpoint LoRAs and ControlNets, declare the matching architecture in
`adapters`, or list exact compatible files in a model profile's `loras` or
`controlNets`. Their paths are relative to `models/loras` or `models/controlnet`.
Unknown adapter compatibility is not offered. A ControlNet request requires one
reference image as its control map. The installed renderer must provide the
needed nodes and loaders.

## Automatically use the selected renderer

In Android **Settings → Image Studio**, enable **Send image prompts
automatically** to dispatch explicit image requests using the saved default
renderer. This setting is off by default. Ambiguous question-and-image requests
still use the review flow. A selected cloud renderer may receive prompts and
photos and incur charges. Private chats remain device-only. If the default
renderer is unavailable, the draft is preserved and an error is displayed.
