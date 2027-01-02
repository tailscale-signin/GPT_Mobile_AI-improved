# Nexus AI 3D Studio Alpha

Start with a static prop such as a ceramic mug. You can inspect an existing GLB on Android, generate one from a description or photo through Tripo or OpenRouter, or keep a single-photo job on a Windows Gateway PC. Blender on the PC can then produce renders, lighter meshes and exports. Image Studio remains available to make reference images.

| Goal | Where it runs | What to install or connect |
| --- | --- | --- |
| [Send to Unreal and compare a placement](nexus-link.md) | Paired Windows Gateway and Unreal Editor 5.9 | Nexus Link in Plugins & Tools, Gateway and the Editor project |
| Open and inspect a GLB | Android | Nexus AI with 3D Studio and OpenGL ES 3.0 for the preview |
| Create from text or one to four pictures | Tripo H3.5 | A separate Tripo API key and API credits |
| Create from text or supported pictures | OpenRouter Global | An enabled Android profile or a key entered in the Windows panel, with credits and 3D model access |
| Generate a textured GLB from one image | Windows Gateway | Local GPU, ComfyUI and five model files |
| Render, convert or process an existing GLB | Windows Gateway | Blender with the required importer, exporter or Cycles support |

The four stages work independently. To try the viewer without any provider charges or PC setup, start at stage 1. For an existing prop and a local render, use stages 1 and 4.

## Turn a finished Image Studio picture into a model

In a regular chat, tap a finished image and then the **3D Studio** button on its toolbar. The cube uses the selected image, including when several pictures were generated together. The picture stays in place during conversion, even if you have scrolled back several turns. The action sends a resized PNG to Gateway and leaves your text draft and attachments alone.

- For an image made on Gateway, one-tap creation checks only that computer. Tap **Cancel connection** to stop discovery before a job starts. A saved 3D Gateway model takes priority. With no saved choice, one eligible model must be identifiable. If the model needs a GPU test, settings need attention or a choice is ambiguous, the photo opens in 3D Studio for review. A missing Android local-network permission also takes you through review. Choosing a compatible local model in review keeps the result with the same photo. Replacing the input creates a separate result.
- Gateway waits for active work, releases the previous idle model and runs the chosen 3D workflow. The picture shows progress from the Gateway, including loading, geometry and texture baking when the renderer reports those stages. A repeat submission cannot start a second active conversion of the same photo. **More image actions → Make 3D** still gives you manual review, including paid options. The cube never automatically starts a paid request.
- Progress and **Cancel** stay above the photo. If you disable either studio before upload, the app keeps the staged photo for **Retry**. Once the Gateway accepts the job, the app checks the same job ID for up to 50 rounds of 24 checks, normally three seconds apart. If a status check fails, **Last update** shows the last confirmed step and percentage. The app retries after 2, 4, 8 and 15 seconds, then every 30 seconds. Tap **Check now** to skip a wait. The check only reads the original job on the same PC. After 20 retries the app pauses tracking. Android scheduling and network timeouts can delay background checks. Tap **Resume** after a pause to check the existing job without sending another photo. During download, **Pause** stops the transfer and leaves the finished model on the Gateway.
- The photo stays visible while the saved GLB loads, then fades out as the first 3D frame appears in the same card. Drag to orbit, pinch or use the zoom buttons, move the light, spin the model or switch between **PBR**, **Clay** and **Wireframe**. Use **View full screen** to inspect details. Zoom, orbit or spin the model and use **Fit model** to recenter it. Back returns to the same view in chat. Tap **Photo** to release the viewer and restore the original, then **3D** to reopen the saved model with the same angle, lighting and surface settings. Switching views never sends a new request. The three-dot menu beside the switch contains model actions, including export. Older versions and models whose source image was removed keep a separate chat entry. **Open 3D Studio** gives you the full inspection tools. Only one inline viewer runs at a time. Starting from the standalone image library opens the result in 3D Studio.
- Both studios must be enabled. Private and temporary chats keep their on-device viewing restriction.

## Quick settings in chat

Type `/3d` or mention a 3D asset, mesh or GLB. Tap the cube beside Send to open **3D settings**. Pick a target face count using the four detail previews. **Texture size** controls the Windows Gateway output. **PBR materials** applies to Tripo and supported OpenRouter models. The illustrations compare mesh density and do not preview your result.

- **Done**, Back or tapping outside keeps the settings for this draft. Clearing the composer resets them.
- **Open 3D Studio** takes the current text and up to four eligible photos to review. The attachment menu still opens the full workspace directly.
- **Gateway** and **OpenRouter** open the same review and check the chosen connection once. You can review pricing, choose a profile or supply a reference before you start a job. Opening the popup never uploads a file or submits a paid request.
- **Tripo** opens a remote profile on this device. It checks your balance only after you choose the paid action.
- In a private chat, the popup opens only the local library. The original message stays in the composer.

## 1. Import, inspect and organize on Android

1. Open the chat attachment menu and choose **3D Studio Alpha**, or choose **Open 3D Studio Alpha** from Studio. Use `/3d` in the composer, including the Research start screen.
2. Select **Open sample** to try the Orbit knot on your device, or select **Import GLB** and pick a self-contained binary glTF 2.0 file. Drag to orbit, pinch to zoom, adjust **Light**, or tap **Spin** and **Reset**. Switch between **Material**, **Clay** and **Wireframe**. Use the seven camera positions, including **Isometric**, to check the silhouette and underside. The coloured axes rotate with the model.
3. Check the triangle and vertex counts, materials, textures and dimensions in metres. Dimensions describe the file. A single picture cannot establish real-world scale.
4. In **Library**, edit the name and collection, add favourites and search titles, collections or extensions. Narrow the list to Models, Renders, Exports or Jobs. A turntable ZIP appears under Renders and an OBJ ZIP under Exports. Jobs includes active work, resumable downloads and failures. Processed copies link back to the source through **Related versions**. Use **Save GLB** or **Share** to keep an independent copy before deleting the chat or clearing app data.

To compare surfaces, choose an inspection mode and switch on **Compare**. Drag the handle across the model to compare the selected view with Material. When Material is selected, the second view is Clay. Both sides use the same camera, so you can orbit, zoom or spin without losing alignment. **Reset** restores the initial view.

For a material check, choose **Base colour** to see the surface without scene lighting. **Normals** includes the normal map in view space. In **Roughness**, lighter areas are rougher. In **Metallic**, white means metal. **Occlusion** darkens recessed areas where the map specifies it. Switch to **UV checker** to find stretched squares. Orange marks parts without UV coordinates.

Use static triangles, the first UV set and embedded PNG or JPEG textures. The phone accepts GLBs up to 64 MiB, 500,000 vertices and 500,000 triangles, with additional limits on materials, textures and scene complexity. Export without animation, skinning, morph targets, sparse accessors, Draco, Meshopt or external resources. The interactive preview approximates materials. Check important assets in the target application under fresh lighting.

Private and temporary chats allow local viewing only. Their session library is separate. Photos imported for local extraction stay out of both Studio forms when you switch chats. Private models have no Save, Share or PC processing actions. To export an original file, open it separately in a regular chat.

## Choose output settings

**Quick**, **Balanced** and **Detail** update the output summary before you start a job. Use the individual controls for a custom target. Changing presets leaves the render device and generation seed alone. The faceted sphere illustrates the requested detail level.

| Preset | Generation target | PC texture or still image | Cycles samples | Turntable |
| --- | --- | --- | --- | --- |
| Quick | 3,000 faces | 512 px | 4 | 8 frames at 512 px |
| Balanced | 20,000 faces | 1,024 px | 16 | 24 frames at 1,024 px |
| Detail | 100,000 faces | 2,048 px | 32 | 48 frames at 1,024 px |

Only settings used by the selected tool change. Tripo and OpenRouter presets change the face target within the selected model’s limits. On Android, visiting **Library** and returning to **Create** restores the draft, including reference order, until you close Studio. Recheck the connection before submitting. Closing Studio clears its draft and leaves the original chat message intact.

## 2. Create with a remote profile on Android

### Tripo 3D plugin

1. Open **Marketplace → Plugins → Tripo 3D** or **Settings → Plugins & Tools → Tripo 3D**. Enable the built-in plugin. Both switches control the same setting. It starts off, including for existing profiles. Turning it off blocks new Tripo requests and leaves downloaded GLBs available on the phone.
2. Use [Tripo API keys](https://developers.tripo3d.ai/en/keys) to obtain your own key. Enter it in the masked field in the plugin settings or in Studio and choose **Save key**. Keep it out of chat. Android stores one Tripo key in a separate encrypted vault on this device. Saving the key does not verify it online or start a job.
3. Type `/tripo a glazed ceramic mug` in a regular chat, use **Create with Tripo 3D** in an image’s actions, or open **Image Studio → Library → Tripo 3D · Select views**. Pick one to four views of one object, front first, then choose **Review in Tripo**. The review also accepts photos from your device. A chat review offers additional Image Studio results from that chat. The standalone library lets you select across saved public projects.
4. Check the [camera angles](https://developers.tripo3d.ai/en/docs/generation-multiview-to-model/standard). With a front and right image, choose **Right** on the second thumbnail. Selecting an occupied angle exchanges the labels. Move a photo to the front to change the primary view. A photo request keeps the original prompt and asset name on your phone. For H3.5, start at 20,000 faces or higher. Geometry and texture use standard quality with optional PBR.
5. Review the estimate and tap **Send to Tripo · Paid** only if you agree to remote storage and charges. Studio checks the API balance before sending the prompt or any photo. The estimate uses published [H3.5 pricing](https://developers.tripo3d.ai/en/docs/generation-text-to-model/standard). The result card shows actual usage when [Tripo reports it](https://developers.tripo3d.ai/en/docs/billing), even if the download fails.
6. In chat, the card tracks the job and opens the downloaded model. Drag to orbit, pinch to zoom or switch between Material, Clay and Wireframe. Choose **Save GLB** for a separate copy or **Open 3D Studio** for full inspection and export tools. Reopening a saved result never starts another paid job.
7. Keep the original key until downloads finish. The app can resume tracking a known task without repeating the paid submission. If there is no task ID after an interruption, check your Tripo activity first. **Stop tracking** pauses local tracking only. During submission, Studio waits for the task ID so you can resume later. Charges may still apply. Successful [task outputs](https://developers.tripo3d.ai/en/docs/task-query) normally expire after seven days. [Uploaded photos](https://developers.tripo3d.ai/en/docs/files) have separate retention rules.

When you use a saved Image Studio view, Studio rechecks that the source image and its original chat are still available before upload. If that chat was deleted, made temporary or switched to private, choose another view. Opening `/tripo` from an older page returns you to the latest messages for review.

**Replace key** and **Remove** require confirmation. Before submission, changing that record requires a fresh review. Once a task ID arrives, Studio checks the original key using a per-job salted fingerprint. Re-saving the same key retains access even if the advertised price or version has changed. With a different key, resume tracking after restoring the original key. Older receipts require a matching vault revision until Studio can bind them. Removing a local key does not revoke it at Tripo. Private chats allow local viewing only. Tripo is selected independently of chat credentials. Studio never switches to Tripo automatically or changes OpenRouter privacy rules.

### OpenRouter

In a regular chat, open **3D Studio → Create**, enter a prompt or choose references, then open **Choose provider → OpenRouter**. Studio requests compatible GLB models and prices from the enabled Global profiles. This check sends no prompt or photos. When you have several offers, choose a profile and model. Use **Refresh models** to check again. Tap **OpenRouter on** to switch it off.

The catalog controls the input types, prompt length, optional PBR materials and face targets. For example, Tencent Hunyuan3D 3.6 (`tencent/hy-3d-3.6`) can accept a prompt or one to four images. Availability depends on your account. Android caps adjustable targets at 200,000 faces for its mobile viewer. Models without face controls set their own detail. Large or complex outputs can exceed the viewer limits.

To remember a model, go to **Settings → Plugins & Tools → 3D Studio**, select **OpenRouter**, tap **Check profiles and models** and choose **Profile and 3D model**. Saving stores the two IDs. It gives no spending approval. Previous profile-only OpenRouter selections keep Hunyuan3D 3.6. If a saved model disappears, select another explicitly.

3D Studio checks enabled profiles for compatibility. A provider data collection rule of `deny` is sent as configured. OpenRouter 3D stores results for download, so profiles requiring zero data retention or blocking remote response storage stay excluded. If none qualify, keep your draft and choose **Use Gateway** to check your paired PC. Local generation requires one reference image. Checking the connection does not submit a job or upload a photo.

If you see **OpenRouter unavailable**, check whether your key can use the Global region and the 3D model. A 403 can also indicate a workspace restriction. If a profile becomes ineligible before the job enters the queue, Studio keeps the draft and clears the paid selection. Choose an eligible profile or use Gateway. You can leave your privacy settings unchanged.

- **Text** — Describe one object within the model’s limit, up to 1,024 characters on Android. For example, “A glazed blue ceramic mug with a wide handle and a plain cream interior.”
- **Images** — For a model that accepts multiple views, add front, back, left and right references in that order, keeping the subject and proportions consistent. Use the move controls to put a photo in the preceding slot. Check the view labels after removing an image. With pictures attached, the text field names the asset locally. Removing all photos restores the original text prompt and keeps the local label separate. Android resizes references to at most 1,024 pixels on the long side, requires at least 128 on the short side and encodes each as a PNG up to 4 MiB.

Choose a face target, enable PBR if offered and review the displayed base price in USD. Extra views and options can change the final charge. **Send to OpenRouter · Paid** sends the selected input to OpenRouter. Android checks the same profile, model ID, input limits and price again before uploading. If the base price or required options changed, review the new offer and start a new request. Local Gateway processing never switches to this paid route automatically. The alpha API uses the Global region and does not offer zero data retention. Profiles requiring it are blocked.

Keep the original profile available until the GLB downloads. **Stop waiting** stops local tracking. During submission, Studio waits to record the job ID. A submitted provider job may still complete and incur a charge. The job records the reported cost when generation completes, even if saving the GLB fails. **Resume tracking** checks an existing job ID. If submission was uncertain and there is no ID, check provider activity before creating a new job. See [OpenRouter 3D Generation Alpha](https://openrouter.ai/docs/guides/overview/multimodal/3d-generation) for current availability, charges and retention.

### OpenRouter on Windows

In the native Gateway app, open **Marketplace → 3D Studio → OpenRouter · Paid cloud generation**. Enter an OpenRouter inference key in the masked field and click **Check models and prices**. The key stays in this panel for the session. The PC does not use your phone’s key. Closing the page clears the key. Your local TRELLIS.2 and Blender jobs stay in the local queue. A paired device cannot submit paid work through this panel.

Choose the model and input type by base price. Enter the description or add a front view and any supported extra views in order. Use still PNG or JPEG images up to 4 MiB each. The panel re-encodes the pictures as PNGs and checks the model’s limits. Set supported face and PBR options, then review **Generate GLB · Paid**. The panel checks the price again before submitting.

Keep the page open to monitor progress. The panel tracks one OpenRouter job at a time. After closing or restarting, enter the original key and choose **Resume tracking**. If submission was interrupted without an ID, check provider activity before clearing tracking. Clearing or pausing tracking cannot reverse a charge. Completed downloads go to **Documents → NexusAI-3D**. Use the saved GLB as input for the local tools below.

## 3. Generate locally on Windows

Use matching Android and Windows Gateway builds containing 3D Studio. Start Gateway with durable jobs enabled. To submit from the phone, connect an authorized owner profile and choose **Check Gateway**. Open Network also supports a direct private connection to a trusted PC. On the PC use **Marketplace → 3D Studio → Check engines and jobs**. The PC and each paired device have separate job lists.

### Download 3D models for a 16 GB NVIDIA PC

On Windows, open **Marketplace → 3D Studio → Download 3D models**. On Android choose **3D Studio → Create → Check Gateway**, select the PC and tap **Download 3D models on this PC**. Select a model by name or choose **Install all 4 and test**. Windows downloads shared files once, installs ComfyUI and the required extensions, then runs a sample mug through each workflow. You can close the phone app while the PC works.

While open, the panel checks progress every three seconds. It shows the current model, the file or extension being installed and the percentage when the size is known. Gateway retries interrupted weight and archive transfers twice using the saved bytes when the server supports resuming. If the connection to Gateway drops, reopen the panel or choose **Refresh downloads** to check progress.

Use **Pause** on either device to stop the batch. **Resume** continues one model. **Finish setup** continues the remaining models and skips unchanged installations that passed their GPU test. After a restart, use the same controls. The installer checks for missing runtime files and preserves replaced folders under `mesh-studio/managed/previous-*`. Wait for any Image Studio downloads to finish before starting 3D setup.

| Model | Weights from scratch | Output |
| --- | --- | --- |
| [TRELLIS.2 INT8](https://huggingface.co/Comfy-Org/TRELLIS.2) | 8.95 GB | Textured GLB. Includes both VAEs, the vision encoder and BiRefNet. |
| [Direct3D-V3 1.1 INT8](https://huggingface.co/Comfy-Org/Direct3D-v3) | 13.80 GB | Native ComfyUI 512 and 1024 refinement plus TRELLIS.2 materials. |
| [Hi3D 1.0 FP16](https://huggingface.co/Aero-Ex/ComfyUI-Hi3D) | 19.61 GB | Refines a TRELLIS.2 mesh at 512, 1024 and 1536. Includes both Hi3D encoders and the [Hi3D nodes](https://github.com/Aero-Ex/ComfyUI-Hi3D/tree/d1ad696c461893e55e1069bcf956e488c80d2463). |
| [Kandinsky3D Geo](https://huggingface.co/ai-forever/Kandinsky3D-geo) | 18.48 GB | Untextured GLB with CPU offload. Allow 32 GB system RAM and about 14.7 GiB free VRAM. |

Allow about 43 GB for the combined weights plus additional disk space for ComfyUI, Python, CUDA wheels, build files and exports. Model data stays on this PC under `mesh-studio/models` in the Gateway directory. Review model licences before use, including the [Hi3D terms](https://huggingface.co/Aero-Ex/ComfyUI-Hi3D/blob/main/LICENSE).

**For Kandinsky only**, request [DINOv3 access](https://huggingface.co/facebook/dinov3-vith16plus-pretrain-lvd1689m). After approval, open **Kandinsky access and requirements** on Windows, enter a read token and select **Save token**. It stays in Windows Credential Manager, separate from FLUX access. The PC needs the CUDA 12.8 Toolkit and Visual Studio 2022 Build Tools with Desktop development with C++. Gateway builds the [Kandinsky extension](https://github.com/ai-forever/Kandinsky3D/tree/9e93523d15308afc4dfe6a247b8640a82958b531/comfyui) and FlexGEMM in a private Python 3.12 environment. If requirements are missing, complete them and resume Kandinsky. The other models run independently.

A successful sample validates the exact model and a visible GLB before personal images can be uploaded. Each managed render starts its own loopback process and shuts it down after the job. The managed environment enables only the required custom node folder. Image Studio and existing external ComfyUI installations keep their own settings. Use **Refresh Gateway models** if the newly tested model is missing.

**How the models were chosen.** In the [publisher’s geometry comparison](https://github.com/ai-forever/Kandinsky3D#geometry-benchmarks) on about 900 images, Kandinsky3D scored 0.23046 ULIP-2 and 0.34566 Uni3D, Hi3D scored 0.23042 and 0.33967, Direct3D-V3 1.1 scored 0.22570 and 0.34202, and TRELLIS.2 scored 0.21385 and 0.33029. These are model-family scores on geometry. The study did not compare these exact INT8 workflows, texture quality or overall speed on your PC. [Kandinsky’s Windows example](https://github.com/ai-forever/Kandinsky3D/tree/main/comfyui) ran on a 16 GB RTX 5080. For a different Direct3D implementation, the [external node author](https://github.com/visualbruno/ComfyUI-Direct3D-V3#performance-rtx-3080-laptop-16-gb-int8-tavern-example) measured 7.5 GB for a 1024 INT8 refinement on a 16 GB RTX 3080 Laptop. [Hi3D’s extension maintainer](https://github.com/Aero-Ex/ComfyUI-Hi3D#notes) ran the FP16 cascade on a 6 GB RTX 4050. Input complexity and other software can push memory use higher. Start with the sample, then try a single centred subject.

### Optional external ComfyUI for the original TRELLIS.2 workflow

Skip these manual steps when using **Install and test**. They apply to a separately maintained ComfyUI instance.

1. Download [ComfyUI Portable for Windows](https://docs.comfy.org/installation/comfyui_portable_windows). For a desktop RTX 5070 Ti, choose the modern NVIDIA build. Extract the complete archive to a writable local folder. Keep the included Python environment separate from Gateway and llama.cpp.
2. Use an up-to-date stable ComfyUI build. Native TRELLIS.2 [arrived in 0.34.0](https://blog.comfy.org/p/trellis2-and-pixal3d-are-now-native). This workflow also needs current mesh-processing nodes, client-assigned prompt IDs and per-job cancellation. The initial release number alone does not guarantee compatibility. Portable includes `update\update_comfyui_stable.bat`.
3. Download the five files below from the linked Comfy Org repositories. Place them directly in the indicated subfolders of `ComfyUI_windows_portable\ComfyUI\models\`. Create missing folders. Allow roughly 9 GB for weights, plus space for ComfyUI, its dependencies, working data and exports.
4. Start `run_nvidia_gpu.bat`. Keep that process running and verify [the local ComfyUI page](http://127.0.0.1:8188) opens on the PC. Restart ComfyUI after changing weights. Leave it bound to loopback. Only the authenticated Gateway needs to be reachable from the phone.

| Folder under `models` | Exact filename |
| --- | --- |
| [diffusion_models](https://huggingface.co/Comfy-Org/TRELLIS.2/tree/main/diffusion_models) | `trellis_2_int8_convrot.safetensors` |
| [vae](https://huggingface.co/Comfy-Org/TRELLIS.2/tree/main/vae) | `trellis_2_shape_vae_bf16.safetensors` |
| [vae](https://huggingface.co/Comfy-Org/TRELLIS.2/tree/main/vae) | `trellis_2_texture_vae_bf16.safetensors` |
| [clip_vision](https://huggingface.co/Comfy-Org/TRELLIS.2/tree/main/clip_vision) | `dino_v3_vit_l.safetensors` |
| [background_removal](https://huggingface.co/Comfy-Org/BiRefNet/tree/main/background_removal) | `birefnet.safetensors` |

The [alternative vision encoder](https://huggingface.co/Comfy-Org/Pixal3D/tree/main/clip_vision) is `dino_v3_L_naf_fp32.safetensors`. Install one encoder. Gateway submits its own fixed TRELLIS.2 graph, so the Pixal3D diffusion checkpoint in [ComfyUI’s combined tutorial](https://docs.comfy.org/tutorials/3d/trellis2) is unnecessary here. Review each model's terms, including the [DINOv3 licence](https://github.com/facebookresearch/dinov3/blob/main/LICENSE.md), before redistribution.

For a different port, set the Windows user environment variable `NEXUS_COMFYUI_URL` to the full loopback address, for example `http://127.0.0.1:8190`. The running server must use the same port. Restart the Gateway supervisor after environment changes. Remote endpoints, authentication details in URLs and extra URL paths are rejected.

### Run the local GPU test

Discovery checks for a GPU, the named model files and essential nodes. Generation from your own PNG stays disabled until an authorized user explicitly runs a test on that Gateway. Blender tools work independently.

1. On Android open **Create**, choose **Check Gateway**, select the PC if prompted, then choose **Run local GPU test**. On Windows choose **GPU test · sample mug** under **Tool**, press **Run local GPU test** and confirm. Run the test once on either device.
2. Gateway sends its built-in drawing of a blue mug to local ComfyUI. This test uses no personal photo and no OpenRouter credits. It runs the selected workflow with a 3,000-face target and seed 42. Textured workflows use a 512 px sample texture. Allow several minutes and keep the PC awake.
3. Windows refreshes active jobs automatically. Choose **Check engines and jobs** to reconnect. On Android wait for the test to finish or resume tracking. The sample GLB is available like any other result. Gateway checks the active scene, vertex data and phone preview limits. Textured workflows also require embedded base colour, valid material maps and UVs before enabling **PNG to GLB**. If you passed the older, less strict test, run the sample once again after upgrading. Refresh the other device to see the change.

The encrypted test result is shared by the Gateway installation and survives restarts and normal job expiry. Personal job lists stay separate. The check covers the reported GPU and VRAM capacity, local port, reported software versions and startup arguments, selected encoder and generation workflow. Gateway cannot detect a weight replacement that keeps the same filename. Run the test again after changing files or drivers. A new test suspends photo generation until it passes. If it fails or is cancelled, inspect the job message, free GPU memory, check the model folders and rerun. A successful small test cannot guarantee enough memory for every photo or texture size.

### Run the first generation

Use one centred, well-lit object on a simple background. On Android choose **Create → Add front image → Check Gateway → Run on Gateway**. On Windows choose the generation tool and **Choose PNG and generate**, then select a PNG. Local generation takes a picture. For a text concept, make a reference in Image Studio first and check where that reference will be processed.

For TRELLIS.2 start with **20,000 faces**, **1,024 px textures** and **seed 42**. The native INT8 workflow uses a 512-resolution shape stage, remeshing, triangle reduction, UV unwrapping and texture baking. The target face count is approximate. The final result is a textured GLB. The workflow does not use the high-resolution shape upsampling branch.

The 16 GB RTX 5070 Ti is a pilot target. [An independent Windows example](https://digitalgarden.si/blog/comfyui-3d-workflow/) demonstrates this reduced approach. [Microsoft’s reference implementation](https://github.com/microsoft/TRELLIS.2) specifies Linux testing and at least 24 GB. The two implementations have different requirements. Free VRAM depends on other workloads. Unload idle language models and try 512 px textures if memory is tight. A successful discovery check confirms basic prerequisites only.

## 4. Render, optimize and export with Blender

Install the [Blender 4.5 LTS Windows build](https://www.blender.org/releases/4-5/) or use a compatible installation. The worker rejects versions earlier than 4.2. The Windows UI recommends 4.3 or later. A portable build is fine if it includes the relevant import and export modules. Gateway checks `NEXUS_BLENDER` first, then `PATH`, then the Blender Foundation folders under Program Files.

For a custom install, open **Edit environment variables for your account**, add `NEXUS_BLENDER` with the full path to `blender.exe` and restart the Gateway supervisor. For example, use `C:\Program Files\Blender Foundation\Blender 4.5\blender.exe`. A stale override prevents auto-detection. Remove or correct it after moving Blender.

On Android open any eligible GLB and select a **Local Gateway tool**. On Windows refresh the engines, choose a tool and select a local GLB. The Gateway upload limit is 32 MiB decoded. A file that previews on Android can still need reduction before upload. Outputs are bounded to 96 MiB, subject to the phone’s smaller GLB limit.

| Tool | Result and checks |
| --- | --- |
| Render PNG | Cycles still. Try CPU, 512 px and 4 samples on Android first. Auto can retry on CPU if GPU rendering fails. Check the device and fallback reason in the result. An explicit GPU request fails if the GPU is unavailable. |
| Turntable | ZIP of numbered PNG frames, 8–48 frames and up to 1,024 px per frame. Open the result on Android to play, pause, scrub or step through the loop. The preview samples large frames to conserve memory. Save the ZIP for full resolution. |
| Reduce triangles | A lighter GLB. Compare the silhouette and UV seams to the original. |
| Retopologize | Geometry-only GLB. QuadriFlow may fall back to voxel remeshing. Inspect holes and edges before reuse. GLB exports triangles. |
| UV unwrap and bake | GLB with a new UV atlas and baked base colour. Keep the source for other material channels. |
| OBJ, FBX or Blender | OBJ ZIP with supporting material files, FBX or packed BLEND. Reopen in the destination tool and check materials. |
| USDZ | Blender USD export where available, with a geometry-only fallback when Blender lacks USD support. |
| STL or 3MF | Geometry in millimetres. Verify scale, watertightness and wall thickness in a slicer before printing. |

On Windows use **Check engines and jobs**, select a completed result and choose **Save result**. The desktop verifies the byte count and SHA-256 digest and writes a new file under `%USERPROFILE%\Documents\NexusAI-3D`. For a saved, eligible GLB of up to 32 MiB, **Continue in Blender** opens the available Render, Edit or Export tool group. Review the suggested file in the picker or select another model. Picking a group alone starts no job. On Android the result appears in the library after its verified download. Original assets stay separate from new derivatives.

## Privacy, recovery and verification

- Gateway stores job records and output chunks encrypted on disk. Terminal records expire after 24 hours. The external ComfyUI installation can retain uploads, history and output independently. Check its local folders when removing sensitive assets. Removing an Android library entry only removes that device’s copy.
- Cloud work waits for a network connection. Before submitting a Gateway job, Studio verifies that the PC is reachable. After repeated failures, an unsent job retains the input copies. Choose **Send when connected** to retry it or remove the job to delete the copies.
- The library shows storage usage and checks for free space before submission and download. A **Damaged item** can still contain a completed model. Choose **Export files** before deleting it. The recovery ZIP excludes prompts, input photos and unfinished downloads.
- On a lost connection, reconnect to the original Gateway and owner profile. If a downloaded result is missing, resume tracking to fetch it with the original job ID while it is available. Import missing local originals again. Gateway checks a dispatched ComfyUI job by prompt ID after restart. Interrupted Blender work must be started again if marked failed. **Cancel** targets the selected Gateway job. If cancellation is unconfirmed, check the ComfyUI queue on the PC.
- If generation is missing, check the server port, filenames, GPU driver and ComfyUI version. If Blender tools are missing, verify its executable path and restart Gateway. If preview fails, export a smaller static GLB with embedded textures. A generated mesh can contain invented hidden surfaces, intersecting triangles or poor edge flow. Check collision, scale, UVs and topology in the destination engine.
- A useful local acceptance test is to open a known GLB on the phone, render a CPU still, generate from a single PNG, disconnect and reconnect while tracking that same job, then open the exported GLB in Blender. Check materials under changed light and compare triangle count and dimensions. Finally cancel a second job and verify the first file stays usable.

### Developer checks

For offline model selection and upload checks, run the Android mesh and Studio settings unit tests, including `MeshRouterModelsTest`, `MeshDefaultsSessionTest`, `MeshQuickPopupTest`, `StudioControlsTest` and `StudioPreferencesTest`. From the repository root, run `dotnet run --project gateway/desktop/native/tests/Gateway.Native.Contracts.csproj` for the desktop HTTP fixtures. These tests do not contact a paid provider.

The API 34 and 36 acceptance jobs require a successful `MeshChatEntryInstrumentedTest` result for Single, Multi, Combined, GitHub, Research, the Research start screen, Gateway, private chat and Voice transcript. Inspect `mesh-chat-progress.txt` and the nine `mesh-chat-<route>-instrumentation.txt` files in each emulator artifact. Missing or skipped cases fail the receipt check.

Each case opens the chat's Studio, imports a GLB, checks the settings popup and reviews the command draft. Public cases also verify that the selected target, texture size and material option survive closing and reopening the popup. The test uses an isolated library and offline job responses to check Tripo request review, OpenRouter profile selection, a privacy change between price review and submission, GPU qualification, staged photo and GLB payloads, parent links and a returned PNG. Private chat verifies on-device import and rejects external processing. These tests do not charge a provider or measure physical GPU execution.

From `gateway` in a Python environment with the Gateway test dependencies and Blender installed, run these PowerShell commands. The Blender opt-in runs actual local processes. ComfyUI traffic in the automated tests uses fixtures.

```powershell
$env:NEXUS_TEST_BLENDER = '1'
python -m unittest discover -s tests -p test_gateway_desktop_3d_studio.py -v
python -m unittest discover -s tests -p test_mesh_blender.py -v
python -m unittest discover -s tests -p test_gateway_desktop_image_studio.py -v
```

A Linux host test exercised an authenticated Gateway CPU render with Blender 4.3.2. Windows installation, live GPU inference, physical Android performance and paid Tripo or OpenRouter jobs still require separate qualification.
