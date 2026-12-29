# Nexus Link · Unreal Editor 5.9 for Windows x64

Nexus Link brings a static prop from Nexus AI 3D Studio into an open Unreal project. Review the exact request on the artist’s PC, compare scene images, inspect mesh and material results and decide what to save. This is C++ source. Compile and qualify it against your engine installation before production use.

## Set up the Editor

1. Use a disposable C++ project with a working **Development Editor / Win64** toolchain. Close the Editor. Copy the entire folder to the project so the descriptor is at PROJECT/Plugins/NexusLink/NexusLink.uplugin.
2. Enable **Nexus Link** in the project. Either use the Editor’s Plugins panel and restart after rebuilding, or add the entry below to the existing Plugins array in the project descriptor. Keep existing entries. The plugin requests the Interchange Framework, Interchange Editor, Toolset Registry and experimental Unreal MCP. It loads only in the interactive Windows Editor.
3. Regenerate project files and build the project’s Editor target. The example uses a project named ArtLab. Adjust the paths and target for your machine.

~~~json
{ "Name": "NexusLink", "Enabled": true }
~~~

~~~powershell
$engineRoot = 'C:\Program Files\Epic Games\UE_5.9'
$project = 'D:\Projects\ArtLab\ArtLab.uproject'
& "$engineRoot\Engine\Build\BatchFiles\Build.bat" ArtLabEditor Win64 Development "-Project=$project" -WaitMutex
~~~

4. Open a saved, visible, unlocked test level. Exit Play or Simulate. Use a perspective viewport and compose the intended shot before approval. Select exactly one target for **Surface** or **Replace**.
5. Run **ModelContextProtocol.StartServer 8000** in the Editor console. Keep the endpoint on the PC at **127.0.0.1** with the **/mcp** path. In Windows Gateway, enable Nexus Link and select the same port. Run both programs under the same Windows user. Use the paired owner device from 3D Studio.
6. If discovery fails after a plugin change, restart the Editor, start the server, and reconnect. The Toolset Registry is sufficient for Nexus Link. Avoid loading unrelated toolsets. Stop the listener with **ModelContextProtocol.StopServer** when done.

Epic’s Unreal MCP has no authentication layer. Do not publish it on a LAN or to the internet. Only use a trusted workstation. Other local applications can reach enabled tools. The registered status tool returns project, level and selected actor labels to local MCP clients. The Windows Gateway authenticates its own phone connections.

## Review a request

- Send a completed GLB from 3D Studio. **Tools → Nexus Link → 3D Studio review...** reopens the current job. One Editor request is active at a time. Close the previous review before submitting another.
- **Orbit** rotates a bounded local sample of up to 2,048 source vertices for standard float position layouts. This inspection does not create a package or capture the scene. The preview omits node transforms and materials. The counts include repeated mesh nodes. Sparse accessors are unsupported.
- Check the revision name, source size and counts, SHA-256, destination, platform, materials, collision, placement and capture setting. **Decline** or close the pending window to refuse. Changes to level or actor selection invalidate approval. The countdown shows the remaining time in the ten-minute approval window. Approval rechecks the staged request and file. An import that exceeds its own ten-minute deadline can leave unsaved assets but cannot trigger late placement. Cancel a pending job from the phone before approval.
- **Allow once** authorizes the displayed import and listed changes. The approved source is retained under Saved/NexusLink/Sources in the project. Interchange imports into /Game/Nexus/Imports followed by the job ID without hyphens. The plugin disables replacement and redirect following. A failed import can leave unsaved assets. Inspect **LogNexusStudio** and Interchange diagnostics before retrying. Never replay an uncertain request.
- If frame return is enabled, approval permits two 1280 × 720 PNGs from the same level viewport pose with a fixed 35 mm full-frame equivalent lens and manual exposure at 0 EV compensation. These are new scene renders, independent of desktop UI. **Original**, **Compare** and **Result** change the wipe position. If frame return is disabled, the job sends only status and report data. The Editor comparison shows the state at capture time. Gateway permits frame downloads while the receipt is in review or saved.
- **Undo placement** attempts to reverse the most recent unchanged placement or replacement. Imported assets and any generated camera or sequence remain. Changes to the actor transform, material overrides, component set, visibility flag or tags block both placement undo and saving through this review. A separate **Review save** lists the actual packages. Saving a map or actor package includes all its other edits. Select **No** to leave everything unsaved. Inspect partial saves in Unreal, especially with source control or external actors. Existing Editor autosave and project import scripts remain under project control.
- The local fallback under **Tools → Nexus Link → Import 3D Studio GLB...** uses the file chooser and standard Interchange settings. **Place selected mesh at origin...** acts on a selected imported static mesh after a second confirmation. These actions run independently of remote jobs.

## What the options do

| Choice | Editor behaviour |
| --- | --- |
| Desktop, VR, mobile | Desktop requests Nanite on eligible materials and renderer, otherwise conventional LODs. VR and mobile request conventional LODs with 2K and 1K texture caps respectively. |
| Scale and collision | Rebuilds to the requested height in centimetres, checks the result and applies box, convex or no simple collision to the new mesh. |
| Materials | Reports scalar roughness support by slot. An approved override creates new material instances and verifies the scalar. Keep source roughness if the parent has no matching parameter. |
| Scene placement | Content Browser only leaves the scene alone. Origin uses the world origin. Surface requires a clear visibility trace on the selected actor. Replace keeps an eligible, unlocked static mesh actor and changes its mesh. |
| Performance | Compares LOD0 triangles, slots and resource sizes on replacement. Reports Editor geometry counts, material and texture observations, and resource size estimates. Profile the cooked project on target hardware for performance decisions. |
| Cinema | A placed subject can receive a six-second, 24 fps orbit or dolly sequence with a new camera and camera cut. |
| Comparison and frame return | Requires capture approval and a working renderer. An unavailable original stops the import. A failed second image is reported alongside the actual import result. |

## Input and receipt boundaries

Use trusted static GLB 2.0 assets up to 64 MiB. The Editor expects one JSON chunk up to 4 MiB, one embedded binary buffer and embedded PNG or JPEG buffer views. Use triangle primitives with float positions, up to 500,000 vertices and 500,000 triangles. The reader checks every position and triangle index, including data outside the preview sample. At most 16 images can be embedded, each up to 4096 pixels per side and 20 MiB, with a combined limit of 67,108,864 pixels. Sparse accessors, compressed meshes, required extensions, URI dependencies, morph targets, skins and animation are excluded. Automatic preparation needs one resulting static mesh. Gateway has additional model checks. Metadata checks alone cannot validate every accessor, compressed image or resource cost. Review external models with the [Khronos validator](https://github.com/KhronosGroup/glTF-Validator) first.

The local Gateway uses **NexusLink.NexusStudioToolset.GetStudioStatus** and **SubmitStudioJob**. Submission accepts only the ID of an existing job. The Editor rechecks the plan, source size, SHA-256, session and target. The artist’s buttons own approval, save and undo. **GetLastImportSummary** is a separate read-only summary of the last file-chooser import.

The local Gateway handoff folder is under %LOCALAPPDATA%\NexusLink\Jobs. The Gateway manages expiring job artifacts. Keep original source files separately because cleaning the project’s Saved folder can break the Editor reimport source reference. The session review and placement inverse are transient. If the Editor closes unexpectedly during processing, inspect the project and retained receipt before deciding how to recover.

## Qualification

The host tests compile the geometry, approval, camera and optimization policies used by the plugin. Run them from the plugin folder with a C++17 compiler.

~~~sh
for test in NexusGeometry NexusHandoff NexusRecipe; do
    g++ -std=c++17 -Wall -Wextra -Werror -pedantic "Tests/$test.cpp" -o "/tmp/$test" && "/tmp/$test" || exit 1
done
~~~

In a Development Editor session, use **Automation RunTests NexusLink**. **NexusLink.Import.GlbProfile** checks the GLB container and input policy. **NexusLink.Studio.Handoff** checks the typed request, hash provider, limits and rejected tool input. These tests do not replace the following end-to-end checks.

| Exercise | Expected result |
| --- | --- |
| Decline, cancel and change the selected target while waiting | Each request terminates without project import, placement or images. |
| Change the staged plan after opening the panel, then approve | The changed plan is refused before import. |
| Revoke the owner while the review is pending and wait for the Gateway check | The Editor cancels the proposal. No approval or image is recorded. |
| Send an embedded textured prop twice with distinct IDs | Different folders, matching asset logs, no replacement. Reusing the first ID performs no second import. |
| Try all three profiles and inspect the resulting mesh | Height, LODs or Nanite eligibility, collision and texture caps match the report. |
| With a supported scalar, edit one slot and leave a second unchanged | Verify both values and confirm the parent remains unchanged. |
| Place, replace, change the actor after placement, try undo | A changed target blocks the inverse. In a fresh job, undo an untouched placement and inspect retained assets. |
| Alternate capture on and off, move the viewport during import | The enabled pair shares one pose. No images appear for the disabled revision. |
| Create both shot types, scrub the camera cut and inspect playback | Each spans 144 display frames. |
| Decline save, then approve selected packages in a disposable project | Verify exact package names, save receipt and persistence after restart. A write failure cannot produce a saved receipt. |

### Epic references

[Unreal MCP](https://dev.epicgames.com/documentation/unreal-engine/unreal-mcp-in-unreal-editor?application_version=5.9) · [Toolset Registry](https://dev.epicgames.com/documentation/unreal-engine/API/Plugins/ToolsetRegistry/UToolsetRegistry) · [Interchange](https://dev.epicgames.com/documentation/unreal-engine/importing-assets-using-interchange-in-unreal-engine) · [Async import](https://dev.epicgames.com/documentation/unreal-engine/API/Runtime/InterchangeEngine/UInterchangeManager/ImportAssetAsync) · [Frame capture](https://dev.epicgames.com/documentation/unreal-engine/API/Runtime/Engine/USceneCaptureComponent2D/CaptureScene) · [Package save](https://dev.epicgames.com/documentation/unreal-engine/API/Editor/UnrealEd/UEditorLoadingAndSavingUtils/SavePackages)
