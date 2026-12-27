# Nexus Link for 3D Studio

Use a finished static GLB in [3D Studio](3d-studio.md) to propose a change in an open Unreal Editor level. The phone previews the plan. The artist on the PC controls import, placement and saving. The feature is opt-in on both devices. This source targets Windows x64 and Unreal Editor 5.9.

## Connect a workstation

1. Build [the editor plugin](../unreal/NexusLink/README.md) in a disposable project. Start the project, open a saved level, leave Play mode, focus a perspective viewport and start Unreal MCP on the loopback port. The default is 8000. Keep the MCP endpoint off the LAN.
2. Run this checkout's native Windows Gateway under the **same Windows account** as the Editor. Pair the phone as an owner, enable durable jobs and use full retention. Open **3D Studio → Nexus Link · Unreal Engine**. Enable **Allow paired owners to send models for review**, match the port, choose **Apply settings**, then **Check editor**. Confirm the project and level.
3. In Nexus AI, open **Plugins & Tools**. Enable **3D Studio** and **Nexus Link**. Use a regular chat with the paired Gateway profile. Private and temporary sessions remain local. Complete an import, generation or mesh processing job. Open the finished GLB, tap **Send to Unreal**, then select the PC.
4. Check the editor, target, dimensions and material options. Start with **Import only**. Use **Review changes** to inspect the destination and send the request for PC approval. The new folder uses the job UUID without hyphens. No previously imported package is overwritten.
5. Check the source preview and destination in the Editor. Decline an unexpected request. After approval, inspect the report and any warnings before deciding whether to save. Close the review panel when done. Only one Editor review can be active at a time.

## Work with the eight features

| Feature | How to use it | What to verify |
| --- | --- | --- |
| Send to Unreal | Choose one self-contained GLB up to 64 MiB, 500,000 vertices and 500,000 triangles. Use up to 16 embedded PNG or JPEG textures, each at most 4096 pixels per side and 20 MiB, with at most 64 × 1024² pixels in total. | Compare the hash, prop, level and selection. Interchange must produce exactly one static mesh for automatic placement. |
| Scene comparison | Frame the destination in the Editor. Request both images before sending, then drag the divider in Unreal or on the phone. Double-tap the phone comparison to centre it. | Both 1280 × 720 frames use the approved camera pose, lens and exposure. A moving scene can still change. The images show the scene, excluding desktop UI. |
| Intelligent optimization | Set the target, desired mesh height in centimetres and hull, box or no collision. | Desktop requests Nanite for eligible materials and renderer settings, with three conventional LODs otherwise. VR requests three LODs with a 2048 texture cap. Mobile requests four with a 1024 cap. Inspect read-back figures on the new revision. |
| Material intelligence | Preserve source values or request a roughness percentage on one zero-based slot or all slots. | The plugin reads compatible global roughness parameters and verifies overrides on new material instances. A missing scalar or incompatible actor override blocks the edit. Look for texture colour-space warnings. |
| AI scene editing | In **Scene direction**, try `VR, 80 cm, box collision, place on selection, rotate 30 degrees, dolly`. Use **Apply to plan** to review the parsed changes. | **Draft with AI** fills the empty chat composer. Send the text yourself, reopen the model and load the latest single-line `/nexus` response. Unknown, conflicting and out-of-range instructions fail together. A model cannot approve a job. |
| Bidirectional link | Reopen a transfer for its receipt. Choose **Bring frame to Studio** for either available image. | The PNG appears under **Related versions** on the source GLB. Repeated retrieval uses the same frame identity. The phone retains its original mesh. |
| Performance analysis | Check per-LOD triangles and vertices, section pressure from material slots, collision shapes, texture caps and estimated editor resource use. | Replace also compares old and new LOD0 triangles, material slots and mesh resource sizes. Read these as asset costs. Use Unreal Insights or device profiling to verify frame time, draw calls and runtime memory on the target. |
| Cinematic tools | Choose a placed subject and select **Turntable** or **Dolly**. Open the new Level Sequence and inspect the cut. | A 35 mm Cine Camera orbits or pushes in over six seconds at 24 fps. Inspect camera clearance. Use Movie Render Queue in Unreal to render a deliverable. |

**Placement** uses the active level. Surface casts down onto the selected actor and rejects obstructed or steep hits. Origin uses the file pivot. Replace swaps the mesh on one unlocked, unparented static mesh actor and keeps compatible overrides. Mesh height is measured before existing actor scale. Inspect the final transform in the scene.

**Undo placement** reverses the last unchanged actor edit. It leaves imported packages, cameras and sequences available for review. **Save** is a separate Editor decision. Saving a map package also saves unrelated edits within that package. Inspect the listed packages and source control first. A failed import may leave unsaved partial assets. Inspect them in the Content Browser.

## Transfer and recovery

The signed Gateway route is `/gateway/3d/unreal` with a `/v1` alias. The client checks the owner profile, asset digest, editor session, map and selection. It posts a typed plan to `/jobs`, sends chunks up to 256 KiB, then calls `/submit`. The PC verifies the assembled bytes and hands a job ID to the local Editor. No arbitrary console, Python or editor tool forwarding is exposed. The Gateway uses only `GetStudioStatus` and `SubmitStudioJob` on the Nexus toolset. The Epic server may have other tools enabled for local clients.

- Reopen an unfinished transfer to read its latest receipt. Upload progress is checkpointed every 4 MiB and at completion. Resume uses the PC's confirmed offset. If the first create acknowledgement was lost and the PC has no matching job, Resume rechecks the file and destination before retrying the same ID. Opening the sheet alone never uploads a file.
- After eleven minutes without a fresh pending or importing receipt, the Gateway reports an unknown outcome. Refresh for a late receipt. A submit with uncertain outcome must be reconciled in the Editor before another send. Never interpret a dropped connection as rejection.
- Reselect and review again if the target changes. Pending jobs can be declined or cancelled. The review window expires after ten minutes. While running, Gateway checks pending approvals every two seconds and requests cancellation if owner access is revoked, the PC opts out or the MCP port changes. Closing the phone sheet or disabling the plugin cannot roll back a job already approved.
- The Gateway keeps encrypted upload chunks in its journal. The local handoff under `%LOCALAPPDATA%\NexusLink\Jobs` contains plain GLB bytes, the request, receipt and any consented frames. Access expires after 24 hours. Stale files are cleaned during Gateway maintenance on subsequent job activity. The approved source copy under the project's `Saved/NexusLink/Sources` is retained for reimport separately.
- Keep original GLBs and any required frames independently. Avoid capturing confidential material elsewhere in the level. A scene frame can contain objects beyond the selected prop.

## Qualification

From the repository root, run the focused Android tests with the normal project toolchain.

~~~sh
./gradlew :app:testDebugUnitTest --tests '*NexusLink*'
cd gateway
PYTHONPATH=tests python -m unittest test_gateway_unreal_link test_gateway_control_tls test_gateway_desktop_3d_studio test_gateway_package_runtime test_gateway_desktop_native_bridge
~~~

The Gateway tests include a simulated Epic server. The portable tests compile the editor's actual policy and camera math.

~~~sh
g++ -std=c++17 -Wall -Wextra -Werror -pedantic unreal/NexusLink/Tests/NexusGeometry.cpp -o /tmp/nexus-geometry && /tmp/nexus-geometry
g++ -std=c++17 -Wall -Wextra -Werror -pedantic unreal/NexusLink/Tests/NexusRecipe.cpp -o /tmp/nexus-recipe && /tmp/nexus-recipe
g++ -std=c++17 -Wall -Wextra -Werror -pedantic unreal/NexusLink/Tests/NexusHandoff.cpp -o /tmp/nexus-handoff && /tmp/nexus-handoff
~~~

Use [Verify-NexusLink.ps1](../unreal/Verify-NexusLink.ps1) on Windows with a UE 5.9 toolchain. It builds the plugin into a fresh temporary project and checks the automation report for both required tests. Keep the output directory for diagnostics. The null renderer skips interactive viewport testing.

~~~powershell
.\unreal\Verify-NexusLink.ps1 -EngineRoot 'C:\Program Files\Epic Games\UE_5.9'
~~~

Before using production content, complete the [interactive qualification checklist](../unreal/NexusLink/README.md#qualification) with a paired device. Include an interrupted upload, a stale selection, a refused job, both capture settings, undo and a separate save followed by reopening the map.
