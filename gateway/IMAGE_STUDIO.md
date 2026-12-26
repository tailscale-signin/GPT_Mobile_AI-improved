# Image Studio on Windows Gateway

Open **Marketplace → Image Studio** on the PC. Choose a renderer and confirm that your model and GPU are listed. On Android, use an owner-paired Gateway profile in Image Studio, select the same model and send a prompt. A shared LAN address alone cannot identify the owner of a photograph.

## Choose the renderer

- **Install and enable** downloads the [NVIDIA portable package](https://github.com/Comfy-Org/ComfyUI/releases/tag/v0.43.0) and [FLUX.2 Klein 4B files](https://huggingface.co/Comfy-Org/Flux-2-Klein-4B). Allow about 14 GB of downloads and at least 26 GB free for setup. The installer verifies all four SHA-256 digests before enabling the renderer. If Windows cannot unpack the archive, install 7-Zip and retry.
- **Connect local ComfyUI** uses a running installation at `127.0.0.1:8188`. Use a current release supporting caller-assigned prompt UUIDs and cancellation by job ID. Enable previews with `--preview-method auto`. External installations retain control of their input and temporary files. Use only a trusted local installation.
- **Turn off** disables rendering and stops the managed process. It keeps downloaded files for future use. The managed process listens only at `127.0.0.1:8198` and disables custom nodes, asset indexing, metadata and partner APIs. The Windows supervisor starts it automatically while enabled. The standalone Python Gateway can opt into an existing local installation with `GATEWAY_IMAGE_STUDIO=1`.

For masked editing, place a compatible self-contained Stable Diffusion or SDXL `.safetensors` checkpoint directly in ComfyUI's `models/checkpoints` folder. The managed installation is under `image-studio/ComfyUI_windows_portable/ComfyUI` in the Gateway data root. File discovery cannot guarantee that every checkpoint contains a compatible text encoder and VAE. FLUX.2 accepts up to three references. Checkpoint workflows accept one reference, an optional aligned mask and a negative prompt. A white mask selects pixels to edit. Output sides range from 256 to 1536 pixels in multiples of 16 for FLUX or 8 for checkpoints.

## Progress and recovery

A job uses the shared inference scheduler. Check the active model and free GPU memory if it remains queued. The sampler reports progress and optional previews for that prompt only. Once two timed samples are available, the remaining sampling time can be estimated. VRAM usage is the highest sampled **device-wide** usage, including other applications. The device label comes from ComfyUI. Neither reading proves the GPU attribution of an individual kernel.

If the phone disconnects, reconnect with the same owner and job ID. Gateway retains ordinary jobs and PNG results encrypted for 24 hours after completion. A recoverable prompt is observed by its original ComfyUI identifier. If the backend loses its history, Gateway cannot reconstruct the output. It does not repeat the rendering request. Only queued work with no recorded dispatch may start after recovery. Cancelling targets the selected prompt and never interrupts unrelated ComfyUI work. A separate API-only private job requires the managed renderer, keeps the Gateway result in memory for ten minutes and uses temporary ComfyUI files. Android private sessions use the phone renderer.

## API and verification

The owner-bound API is under `/gateway/images`. The direct engine also accepts the `/v1` prefix. `GET /models` returns schema version 1, available profiles and device information. `POST /jobs` accepts a stable client ID, selected model ID, prompt, dimensions and optional generation controls. The maximum JSON size is 12 MiB with at most 8 MiB of decoded PNG references and mask combined. Use `GET /jobs/{id}` to observe, `GET /jobs/{id}/preview` for optional sampler frames, and `GET /jobs/{id}/results/{index}` for zero-based PNG results. Use `POST /jobs/{id}/cancel` to request cancellation and `POST /jobs/{id}/forget` to delete a terminal record. No route accepts arbitrary workflow nodes, model paths, commands or download URLs.

Run `python -m unittest discover -s gateway/tests -p test_gateway_desktop_image_studio.py` after installing the pinned Gateway requirements. The tests simulate the renderer. On Windows, verify the downloaded package, generate a photo, edit a reference, compare masked and unmasked regions, reconnect during rendering, cancel an active image and compare the receipt against GPU telemetry while a language model is loaded.
