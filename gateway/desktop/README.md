# Gateway 18 for Windows

Optional [Gateway CUDA voice synthesis](../VOICE-CUDA.md) is available through
the bundled setup helper and a separate pinned GPU environment. It uses the
existing phone connection and starts only after actual CUDA execution qualifies.

Gateway connects Nexus AI to your model backend and approved PC tools. The Windows x64 installer bundles Python, the pinned gateway dependencies and the self-contained .NET 10 native Windows workspace. The model server is a separate prerequisite. No Tailscale installation is needed.

## Install and connect

1. Run Windows x64 setup. Choose **Only this PC** for local use or **My phone and this PC** to connect Nexus AI. The installer selects your active Tailscale address or an IPv4 interface marked Private in Windows. An offline PC starts on loopback. **Advanced settings** lets you specify a model backend, listener, capacity or update schedule. The default model backend is `http://127.0.0.1:8080` and the Gateway port is 8090.
2. Leave **Allow phone connections** selected if you want Setup to request a Windows Private-profile, local-subnet firewall rule. Setup opens the inference port and, on a private LAN, the device-settings TLS port on the selected interface. Repairs retain the saved settings, jobs and access choices.
3. Keep the Windows Gateway app open or minimized to the tray. On the same private Wi-Fi, open **Settings → Gateway** in Nexus AI and select this computer under **Nearby PCs**. If it is missing, select **Enter PC address**, use the address in **Devices** on Windows and tap **Send pairing request**. Compare the three groups on your phone and in the Windows popup. Choose **Approve and remember** only when all three match. Keep Nexus AI open until the phone appears in **Trusted devices**. You can also choose **Continue on this PC** during setup to pair later.
4. Engineering starts enabled for new owner connections. Android can change worker and chat limits, batch mode, validation workers, approved routes and models, public maps, startup, updates and diagnostics. Windows and Android show the same committed revision, effective settings and pending changes. Configure the GitHub account and allowed repositories on the PC for jobs that use them. Private LAN owners follow this PC's configured repository list. A bare LAN address also supports ordinary shared model access.
5. **Home** opens even when the model is offline. Opening the installed dashboard starts the supervisor when needed. Start menu shortcuts and the installed executables resolve the active version. If the native window cannot start, its launcher can open the compatibility dashboard. Logs and retained work are in the installation folder.

### Pairing help

A request lasts up to three minutes. Select **Decline** for a request you did not send. If you close the popup, the request stays under **Devices** until it expires or you cancel it on the phone. Select **Check for requests** there to refresh the list. If the app has fully exited, open Windows Gateway again and send a fresh request. The popup requires the updated Android and Windows apps, **Automatic** enabled, and a private network connection.

If the phone shows **Approved on Windows**, it already has permission. Leave Gateway running and reconnect to the same Wi-Fi. Nexus AI retries the settings download automatically. **Retry now** checks the same PC. **Back to connections** stops setup and keeps the approval on Windows. To finish later, select the same PC again.

If an approval or decline takes longer than expected, let Windows check its status before trying again. No new pairing request is needed while the original request is still pending.

For an older version, select **Devices → Show pairing code** on Windows and **Use a pairing code instead** beneath the matching PC or the manual address on your phone. Enter the four characters. The code lasts three minutes, accepts either case and excludes I, O, 0 and 1. Five wrong attempts lock it. Select **New code** on the PC to replace it. You can also use a private QR invitation.

New owners can change Gateway settings and use approved repositories. Use **Devices → Revoke access** to disconnect a trusted phone. Previously trusted phones keep their device keys.

### Use the plugin marketplace

Windows **Home → Starter packs** opens collections. On an authorized phone, open **Gateway settings → Gateway Marketplace → Browse plugins and packs**. Select **Packs → Quick start**, check the included tools and install the pack. This enables the bundled tools on that PC. The tools need no model, API key, Docker or separate download.

The catalog includes 109 offline utilities and 26 public connections. On Windows or a compatible phone, choose **Install** for an offline tool. For a public connection choose **Install & enable** to activate it, or **Install only** to keep it off. A connected owner can run enabled tools in the Gateway Marketplace.

To find a texture, install and enable **Poly Haven**, enter `oak floor` and choose **Search provider**. Nine bundled catalogs accept search terms. USGS accepts latitude and longitude. Installing a connection, typing in a field and listing operations keep the query local. A search sends those fields to the provider through your PC. Review the result and its source before sharing it. For other operations use the JSON editor. Its default example lists operations without making a public lookup.

The first eligible automatic Nexus AI owner can link an enabled public connection when the corresponding phone plugin is active for that profile. Removing the linked phone plugin removes its managed PC entry too. Manual enable or disable on the PC ends that management. If you remove a public connection in Gateway Marketplace, reconnecting a phone will leave it removed. Choose **Install & enable** to restore it. Chat still requires the relevant tool permissions. New Android builds keep the two-step flow for older Gateways.

In Windows, press **Ctrl+K**, search for **Word counter** and press Enter. Install it if needed and try its example. Run it to see the word, character, line and byte counts. Choose **Add to chat draft** to append the result to your current Windows conversation. Check the text and model before sending. For game assets, search for **Texture memory**, install the tool and try `4096 4096 4`. The result includes each uncompressed mip level. To reuse output on Android, choose **Use in another tool** and pick an enabled offline tool. Review the input before running it.

On Android, choose **Review in chat** above a result to open Nexus AI’s conversation picker. Review the text, choose a new or existing conversation, then open the draft. The result is appended to any existing draft. Sending is a separate step. For a public search, both **Review in chat** and **Use in another tool** use the displayed summary with its sources. Choose **View JSON** first to use the full reply. If the result and its title exceed 16,000 characters, select a shorter passage to copy.

- Installation, disable, enable and removal apply across the PC and its authorized phones. Installing a pack preserves your disabled tools.
- In Marketplace, choose **Run** or **Search provider** to send your input to Gateway. Keep inputs within 16 KiB and results within 64 KiB.
- The open marketplace checks for changes from the other device. If an install reply is interrupted, Gateway checks the saved state without repeating the change. Use **Refresh** to check immediately. Disabling or removing a tool clears its editor and result. Existing Docker downloads remain under **Marketplace → Web & PDF**.

### Automatic Gateway and web tools

**Automatic** starts on by default. To change it, open **Models → Automatic Gateway** on the PC and select **Save and restart when idle**. Your choice survives restarts. A local-only installation stays local until you allow a private network connection.

If the PC does not appear, check that both devices use the same private Wi-Fi and that Windows allows the private network connection. Use **Devices → QR code and connection options** on Windows for the PC address or a short-lived QR invitation. In Nexus AI you can also connect by address, using `IP:port` if the port differs from 8090. On the same Tailscale account, the PC’s Tailscale address is sufficient. Keep invitations private.

**Web Search** lets supported chats request public web content automatically. Turn it off separately to keep automatic discovery without web requests. **Advanced read permissions** initially contains no external tools. Add only exact names of read tools you have reviewed. Services you enable may charge for requests.

For additional extraction options, start Docker Desktop on the PC. In Windows, select **Marketplace → Web & PDF**. On an authorized phone, open **Settings → Gateway → Gateway Marketplace → Browse downloads**. Choose **Install** beside Page reader, Offline browser or PDF and OCR. The PC downloads dependencies, builds locally and tests the isolated image before switching to it. Keep the PC running during setup. A missing Docker installation or unsuccessful test leaves a previous working image in place.

Use **Test installed tools** on Windows or **Test** next to a tool on the phone to check it again without downloading anything. Only a recent successful test of that exact image shows **Ready**. You can check the installation from either device while it runs. After a lost connection, reconnect and refresh the existing status before retrying.

### Find a page or start a render

**Ctrl+K** searches pages, plugins and packs on this PC. Enter a name such as *Models*, *Schedules*, *GitHub*, *Reports* or *Appearance*. Use the arrow keys and Enter to open a result. **Settings → Appearance → Reduce motion** turns off page transitions. Home reports model readiness separately from Gateway connectivity. An unavailable reading means the PC has no current measurement.

- **Image Studio** checks the managed renderer or your local ComfyUI installation. Review the download and disk requirements before enabling the managed renderer. Once the PC reports a compatible model, open Nexus AI on your phone, choose Gateway in Image Studio and send the prompt.
- **3D Studio** shows only the tools supported by the local engines. With Blender installed, select **Render**, choose a still or turntable and open a GLB. For PNG-to-GLB generation, start ComfyUI with TRELLIS.2 and run the sample GPU test first. Select a completed job and choose **Save result** within 24 hours. Copies in Documents / NexusAI-3D survive job removal.
  - **Turntable** shows how many frames Blender has packed. After saving, press **Play** or drag the frame slider to inspect the model from any rendered angle. The arrow keys move one frame at a time. With reduced motion enabled, the preview starts paused. The original PNG frames stay inside the ZIP.
  - If the connection drops, Gateway checks for the same job three times without repeating your command. Choose **Check engines and jobs** to check again. After an interrupted stop, check the local ComfyUI queue before starting another job.
  - If the queue reports a storage pause, check free space and write access on the PC. Gateway retries saving the job status automatically. If the render failed, start it again after storage recovers.
- **Marketplace → Starter packs → Rendering** adds eight local calculators and checks. Try *Missing frame finder* to find gaps and duplicates in a sequence, or *VR pixel budget* to compare per-eye resolutions.

### Add Image Studio models and save a renderer

For **FLUX 3 Image Klein**, open **Image Studio → FLUX 3 access** on Windows.
Review the [publisher terms](https://huggingface.co/black-forest-labs/flux-3-image-klein-comfy),
then save a Hugging Face read token for that repository on the PC. Choose
**Install ComfyUI and FLUX 3** for direct setup or **Download** for an existing
managed renderer. The [model guide](../IMAGE_STUDIO.md#flux-3-image-klein)
lists the files, space requirements and Android instructions.

1. On Windows, open **Image Studio** and choose **Install and enable** for the managed renderer, or **Connect ComfyUI** for an installation you already run on this PC. Keep the PC running during model downloads and rendering.
2. On the phone, open **Images → Create** (or **Open Image Studio** in an empty library). Choose **Render with → Gateway → Gateway model marketplace**.
3. Use **Search models** and the **All**, **Installed**, **FLUX**, **Fast**, **Quality** and **Editing** filters. Choose **Install** and confirm the download. The marketplace retains progress and offers the appropriate pause or resume action when a download is interrupted.
4. When a compatible installed model is available, choose **Use model** for this draft or **Use as default** to save it for later prompts. If several installed variants match, choose the exact variant from the list.

Marketplace browsing is available outside private sessions. Private rendering uses the managed renderer. The marketplace can still show local files and retained download progress while the renderer is waiting or unavailable.

To send image prompts directly to the saved renderer, open **Settings → Behavior → Image Studio**. In **Renderer**, choose **Connection → Gateway**, select **Check profiles and models**, and choose the **Profile and model**. In **Automatic rendering**, enable **Send image prompts automatically**, then choose **Save defaults**. Saving a default model and enabling automatic sending are separate choices. Editing-only models are selected for an editing draft.

For an existing ComfyUI library, keep supported weights, encoders and VAEs in their normal `models` subfolders. Nested folders are supported, and Gateway checks the required dependencies and renderer nodes before rendering a detected model.

For other installed local engines, expand **Other local image tools** on Windows. Select the services and their distinct local ports. LocalAI-compatible services and Diffusers GMS each accept up to 16 exact, comma-separated model or pipeline IDs. Choose **Use selected tools**, then refresh the phone's models. This changes the active renderer from ComfyUI to those selected services. For stable-diffusion.cpp's compatibility API, use `sd-cpp-local`; choose the actual weights in `sd-server` and refresh after changing them.

## Use llama.cpp with Android and Windows

### Set reasoning per profile

In GPT Mobile, open the llama.cpp profile and choose **Auto**, **Always on** or **Always off**.
Then open **Llama reasoning options** to set effort, a thinking-token budget, an optional
one-line instruction for ending thinking, and history preservation. Restore server defaults
to clear these overrides. Existing profiles keep their saved behavior.

Choose **Follow Instant–Pro** with a blank budget to scale the thinking allowance.
These are requested ceilings. The app and Gateway leave space for the answer when the
server or a repair attempt has a smaller output limit.

| Slider | Requested effort | Thinking tokens |
| --- | --- | ---: |
| Instant | Template default, or minimal with Always on | 0, or 128 with Always on |
| Fast | low | 256 |
| High | medium | 1,024 |
| Extra High | high | 3,072 |
| Pro | xhigh | 8,192 |

- A fixed effort can also be `max`. Ordinary chat selects an advertised level no higher
  than the request when the template lists supported levels. The app omits rejected levels.
  A verified Off toggle takes priority. Automatic helpers can prefer a verified Off toggle.
- A manual budget overrides slider scaling. Use `0` to request an immediate end to thinking.
  Use `-1` to inherit the running server budget. At server startup, `-1` means unrestricted.
  Positive budgets leave one quarter of the output allowance for the answer, with a
  minimum reserve of one token and a maximum reserve of 1,024. A transition message
  requires a template with thinking end tags. Keep secrets out of it.
- **Preserve** lets a compatible template use prior reasoning. For regular saved chats,
  the app can include existing reasoning only when the template declares support, the
  prior question and answer match, and the profile, model and privacy checks pass.
  Private chats, Combined responses and ambiguous history are excluded from this replay.
  This adds no new chat history store. Turning preservation off leaves saved messages intact.
- A saved GitHub engineering job binds its generation settings at admission. A template
  that rejects a bound setting requires a compatible selection. If you change those
  settings, restore the original ones to continue the job or start a new conversation.
- Generation receipts show the controls sent. A model may ignore them. The app keeps
  transition text out of the receipts.

### Launch a local server from Windows Gateway

Use this optional launcher when Windows Gateway and llama.cpp run on the same PC.
If you already start llama.cpp elsewhere, you can keep that arrangement. Android sends
generation controls per request. It cannot restart the PC's server through a chat.

1. Set the Gateway backend to a loopback address such as `http://127.0.0.1:8080`.
2. Save the following example as `data\llama-server.json` under the Gateway installation
   folder. Replace the local paths with your own. The example lets authorized owners
   choose the four resource settings for the next launch from Android. Omit
   `use_gateway_startup` or set it to `false` to keep all startup settings local.

```json
{
  "executable": "D:/llama.cpp/build-ninja-final/bin/llama-server.exe",
  "models_dir": "D:/AI Models",
  "models_preset": "D:/llama.cpp/models-optimized.ini",
  "models_max": 1,
  "models_autoload": true,
  "jinja": true,
  "flash_attn": "on",
  "sleep_idle_seconds": 300,
  "reasoning": "auto",
  "reasoning_effort": "default",
  "reasoning_budget": -1,
  "reasoning_budget_message": "Give the final answer now.",
  "reasoning_preserve": false,
  "use_gateway_startup": true,
  "kv_unified_per_slot": 32768,
  "gpu_layers": "auto",
  "fit_target": 1024,
  "parallel": 1
}
```

For a single GGUF, replace all four `models_*` keys with `"model": "D:/AI Models/model.gguf"`.
Remove optional keys to keep the corresponding binary or router preset defaults.
Command-line settings can override model presets and can be visible in process listings.

3. To adjust the next launch from Android, refresh **Gateway settings** using an
   owner connection with permission to edit `llama_startup`. Choose the GPU layers,
   memory margin, slots and optional context per slot, then save. This replaces the
   four resource settings together. Clearing the override restores the PC file's
   values. Neither action changes a running model or restarts a process.
   Older paired devices may need a new owner grant. You can also copy the four
   values from **Windows Gateway startup** and merge them into the file manually.
   Keep one copy of each key. The PC alone chooses executable and model paths.

4. In PowerShell, run the following commands from the installation folder. The first
   command checks paths, types and flags against the installed binary's help. Once that
   succeeds, make sure another server is not using the same port and run the second.
   The second runs in the foreground. Leave the terminal open while using it.

```powershell
.\Start-Gateway.ps1 -Command llama-check
.\Start-Gateway.ps1 -Command llama-server
```

With the source checkout, invoke `python gateway/desktop/entry.py llama-check --root <install-folder>`
and then replace `llama-check` with `llama-server`. Restart the server to apply changes
to this file. Older installations can run the updated release's `Gateway.exe` directly
with the same command and `--root` arguments.

| Resource setting | llama.cpp flag | Effect |
| --- | --- | --- |
| `kv_unified_per_slot` | `--kv-unified-per-slot` | Limits context per slot. Without an explicit total context, two 32,768-token slots can require a 65,536-token pool. |
| `gpu_layers` | `--gpu-layers` | Accepts `"auto"`, `"all"` or a nonnegative layer count. |
| `fit_target` | `--fit-target` | Enables `--fit on` and requests a free-memory margin in MiB. Use one number or an array for several devices. |
| `parallel` | `--parallel` | Requests 1 to 64 simultaneous slots, or `-1` for automatic selection. The Gateway worker limit is independent. |

The example requests one slot and a 1,024 MiB memory margin. Check the loaded model's
reported context and slot count before increasing concurrency. A model with an
8,192-token training context can cap a 32,768-token request at 8,192 tokens even if
the larger cache fits. Lower the per-slot setting in that case to avoid reserving
unused memory. See the [llama.cpp server options](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md)
for template and version details.

## Updates and recovery

The manager checks the official `tailscale-signin/GPT_Mobile_AI-improved` GitHub Releases feed, at most once per configured interval (24 hours by default). Gateway 18 accepts newer stable numeric Gateway releases with an exact `Gateway-<version>-windows-x64.zip` asset and a GitHub-provided SHA-256 digest. Downloads use HTTPS with an explicit redirect-host allowlist. Metadata/download/extraction limits, per-file hashes, path checks, and isolated runtime preflight apply before staging. These are integrity checks anchored in the official GitHub account and TLS, **not Authenticode code signing**.

Auto activation refuses in-flight uploads, chats, workers and unfinished engineering jobs, including paused approvals. It quiesces admission without cancelling work, stops cleanly, backs up SQLite, and atomically records a pending version. The stable launcher starts the new supervisor and runtime. It checks the journal and version before resuming admission; an unavailable model backend is reported separately. A failed or interrupted trial returns to the previous version. A failed version is excluded from automatic retries; explicit Install Update can retry it. The staged release must support the installed bootstrap and state schema.

In **Settings → Gateway updates**, check the installed version, check for stable releases or install when idle. Paired Android owners with update permission can perform the same actions. A v17 installation first discovers the 17.0.2 transition release. After it restarts, check again to install v18, or let automatic updates continue.

If startup fails, inspect `logs/gateway.log` and `status.json`. Logs rotate at 5 MiB with four backups. Do not publish raw logs without reviewing them for model/tool content. The startup shortcut is idempotent, uses a state-directory lock and binds the engine process tree to the supervisor lifetime on Windows. Repeated unexpected exits use a restart backoff of up to five minutes while the per-user supervisor is running. The latest recovery attempt and retry time are recorded in `status.json`. If a job is waiting for input/merge approval, finish or cancel it before updating or uninstalling.

## Compare native products

Open **Settings → Advanced → Diagnostics → Benchmarks → Native products** to
compare GPT Mobile AI, ChatGPT, Codex and Claude Code using the existing
independent grader. The installed app exports configuration templates, freezes
Quick or Comprehensive matched campaigns, imports original native captures,
grades supplied answers and recovers original request receipts after interruption.
It does not generate product answers. Its scoreboard keeps missing results and
costs unknown; synthetic demos remain separate from measured campaigns.

The native UI includes configuration and measurement editors, separate signing
key controls, next-task packets, schedule export and HTML/JSON/CSV/Markdown
scoreboards. Campaigns survive app restarts under `data/native-product-campaigns`.
The setup export also includes an optional PowerShell interface to the same
installed controller. See [the full workflow](../benchmarks/NATIVE_CAMPAIGNS.md).
The existing Gateway model **Compare** tab and compatibility dashboard remain
available.

## Build and release

On Windows x64 with Python 3.12, the .NET 10 SDK and Inno Setup 6.6 or later:

```powershell
python -m pip install --require-hashes -r gateway/requirements.txt
python -m pip install --require-hashes -r gateway/desktop/requirements-build.txt
python gateway/build_v14_package.py --manifest-only
dotnet run --project gateway/desktop/native/tests/Gateway.Native.Contracts.csproj -c Release
python gateway/desktop/build_windows.py
python gateway/desktop/smoke_windows.py
```

CI produces the unsigned setup EXE, update ZIP, SHA256SUMS and Windows smoke results. A newly reviewed `publicationRequest` in `release-scope.json` can request the matching Android and Windows versions together. After merge, the signed Android workflow waits for the independent main checks, publishes Android and retrieves the Windows package from the verified main run. The Windows publisher checks the tag and downloads all four public assets for byte comparison. For a Windows-only release, run **Gateway Windows installer** on `main` with **publish** enabled. An interrupted publication can resume its matching draft with the original package. Published files are immutable.

The installer cannot guarantee a flawless installation on every PC. Interactive wizard accessibility, corporate policies, antivirus/SmartScreen, code signing, LAN/firewall behavior under corporate policies, and physical Android-device interoperability require separate acceptance testing. Windows CI validates fresh/repair installs, frozen startup, offline-backend behavior, failed-candidate rollback, and data-preserving uninstall. The Android build and its required checks must pass independently.

## Desktop dashboard and taskbar icon

The native dashboard opens **Home**, **Devices**, **AI**, **Activity** and
**Settings**. Home shows observed Gateway state, resource history and current
work. Devices shows requests from new phones and manages trusted devices. AI
opens the configured model route, Automatic settings, web tools and chat.
Activity opens retained jobs.
Technical controls remain available under **Settings → Advanced options**.

Use **Guided setup** on Home to review the detected computer and private
connection, authorize the scoped firewall rule if needed, and approve a new
phone after comparing the groups in the popup. Other connection options include a short-lived QR
invitation rendered locally. Existing settings remain in place until you
approve a change. Windows policy may require administrator approval for the
firewall rule. A model server remains a separate prerequisite.

Settings → Appearance offers Midnight, AMOLED, Aurora, Glacier, Crimson,
Daylight, Royal, Graphite and Sunset, plus Windows theme synchronization,
custom accents, panel transparency and reduced motion. High contrast follows
Windows accessibility settings. Closing the window hides it by default while
the supervisor continues. Pausing requests a safe stop and is refused while
work is active. The notification-area icon belongs to the supervisor.

Chat uses the exact selected model and principal-bound Gateway conversation API. **Save draft** retains the composer on this PC; a send persists its original command before dispatch. **Check send** reads that command after an interruption without resubmitting it. Saved provides conversation search, favorites, archive and message bookmarks. Benchmark runs and evidence use the existing Gateway-owned service, so closing the window does not transfer execution into the desktop. Copilot cloud tasks retain their GitHub URL and report when remote cancellation is unsupported.

Host resource approval and advanced Engineering workflows open their existing validated utilities from Tools, Jobs or Settings. Repository validation, GitHub credentials, MCP configuration, checkpoint review, schedules and detailed benchmark comparisons remain available. These utilities share the installed runtime and retained state. Their shared settings fields are read-only; revisioned settings are changed through the native Settings page. Source checkouts retain the existing Python UI, and `--legacy-ui` is available for Windows compatibility diagnostics.

The Windows build packages the self-contained dashboard beside the runtime and compiles the installer as a single native wizard. Windows smoke exercises its interactive controls and checks unattended install and repair. Frozen smoke testing opens every native page at 900 × 600 and saves screenshots alongside the existing installation, offline-backend, rollback, legacy utility and uninstall checks. A successful cross-build does not establish physical Windows, screen-reader or Android-device acceptance.

Device observations are grouped by socket address, not authenticated identity. “Connected” includes active requests and addresses seen in the last 60 seconds; NAT or a proxy can combine clients. Offline/stale snapshots never claim live connections. Connection and request counters reset when the engine restarts; measured token totals persist. The latest 300 tool/request activities persist locally; interrupted activities are marked on restart. Saved chat and engineering views each show up to 100 jobs. Search entries represent tool operations, including operations inside chats, rather than a separate search scheduler.

Only the local supervisor can retrieve desktop observations. The desktop reads local metadata snapshots, with no API credential required from the phone and no prompts, tool arguments or result bodies added to activity history. Repair/uninstall asks desktop windows to close before replacing their executable; saved activity and jobs remain in `data/`.

## GitHub

The native **Tools → GitHub connection and maps** button opens the existing host
GitHub settings utility. References below to the GitHub or Advanced tabs identify
tabs in that utility. Shared route, capacity, startup, update, debug and public-map
choices are changed in native Settings; the host utility displays them read-only.

Public repository maps are enabled by default. Once your phone connects to this gateway, open **GitHub Mode → Status → Repository map** and choose **Build repository index**. GitHub's anonymous rate limits apply. Change **Public repository maps** in native Settings and observe its effective value before relying on the new preference.

For private maps or saved GitHub jobs, select **Open GitHub settings for private repositories or saved jobs** when the installer finishes, or open **Gateway Settings → GitHub** later. The gateway reuses one eligible GitHub add-on automatically. To connect a different account, use **Create GitHub token**, grant access to the repositories you need, and paste the token into the masked field. For mapping, grant **Contents → Read-only**. Enter a repository to check its source access, then click **Connect**. The gateway stores the token in Windows Credential Manager after GitHub confirms it. **Test connection** checks the current configuration, and **Remove saved token** restores automatic selection.

On a LAN listener, **Allow network devices to run GitHub engineering tasks** grants connected devices access to private maps and saved engineering operations through this PC's GitHub connection. Enable it only for your intended network, save settings, and restart after active work finishes.

### Guided engineering prerequisites

Windows installation offers **Standard Gateway** (Docker not required) or **Full GitHub Engineering**. Selecting Full opens the opt-in **Engineering Setup** wizard after installation. It is also available from the Windows Start menu and the **Guided Docker / WSL setup** button under Gateway Settings → GitHub → Repository Validation. Existing installations are not silently enrolled during upgrades.

The wizard separately checks Git, WSL 2, the local Docker Linux engine and Docker CLI credentials. Missing Git can be installed through the wizard with explicit approval. WSL status is checked by process exit code rather than decoding locale-dependent output. A saved policy with a failed image smoke is clearly marked **prepared, unverified**, never falsely presented as completely ready. Install WSL, Install Docker and Repair Docker PATH require explicit confirmation. Installer actions use Windows Package Manager or the Windows WSL command; Windows may ask for elevation, license acceptance or a reboot, which Gateway never bypasses or forces. No Docker factory reset, credential deletion, WSL distribution removal or unapproved network exposure is performed. If the official Docker credential helper exists but is missing from PATH, the optional repair adds only that installed directory to the *user* PATH; if it is missing entirely, the user is directed to the official Docker repair installer.

**Prepare & verify** uses the existing revision-locked Repository Validation setup: prepare/refresh the approved bare mirror and immutable Linux image, retain existing custom mappings, save the host-approved validation policy, check the prepared resources, and run a disposable offline Python 3.12 image smoke test. The UI is asynchronous and cancellable; reopening it after a reboot reprobes actual machine state. Docker CLI credential warnings remain separate from the Gateway validator's isolated local/default Docker context. A successful smoke test is **not** a full Android build, source behavior test, GitHub mutation or merge permission.

### Repository Validation tab

Open **Gateway Settings → GitHub → Repository Validation**. Connection and
Repository Validation are separate tabs. No external policy file, hand-written
JSON file, Docker digest lookup or terminal command is required for the normal
setup path.

The normal form shows **Enable repository validation**, the repository and the
validation profile. The default repository is
`tailscale-signin/gpt_mobile_ai-improved`; URLs and uppercase GitHub names are
normalized automatically. Its default mirror retains the existing
`data/mirrors/GPT_Mobile_AI-improved.git` location. Other repositories use
`data/mirrors/<owner>/<repository>.git`. Existing selected locations are retained.
In **Advanced validation settings**, Browse can select an existing bare mirror or
a new destination. A working checkout, a mirror of another repository, filesystem
links and folders with unrelated contents are not overwritten.

**Prepare & save** confirms the local host's approval, then checks installed Git
and Docker Desktop, creates or refreshes the mirror, prepares the official
`docker.io/library/python:3.12-slim-bookworm` image by default and resolves its actual registry
SHA-256 digest. It saves the approved commands and settings internally. Git and
Docker Desktop with Linux containers are prerequisites; missing prerequisites get
a specific explanation. Downloads need connectivity. Existing approved digests
remain pinned until **Refresh image pin** or a different image is selected. Setup
and validation address the same local/default Docker daemon, not a saved remote
context. Private GitHub access uses the PC-selected credential only in the Git
child environment, never in a URL, saved policy or displayed subprocess output.

**Save policy** applies an already prepared contract without downloading again.
The enable choice is explicit: preparing and saving while disabled retains a
draft without enabling execution. **Check setup** verifies the existing mirror and pinned local image without
fetching, pulling, saving or executing repository commands. Setup runs off the
UI thread; Cancel and closing the settings window stop its pending subprocess
work. A failure or cancellation observed before the atomic selector replacement
leaves the previous selection in place; a concurrent edit is reported as a
conflict. Once that replacement commits, the completed save is reported as saved
even if cancellation arrives afterward. Successfully fetched mirrors or images
can remain cached after cancellation.

Recommended source checks need only the standard library in that Python image:
Python syntax, diagnostic-schema consistency and checked-in CI policy. The
600-second per-command timeout is editable. These checks are **not** full Android
builds, Gateway behavior tests, Windows qualification or permission to merge.
Per-task implementation admission still requires explicit acceptance requirements
and genuine behavior-test mappings. The default includes the repository's exact
`Required verification` and `Analyze (java-kotlin)` CI names, but does not invent
acceptance cases or claim those remote checks ran.

Advanced validation settings expose the image source, custom argument-array
commands, exact CI check names, behavior acceptance mappings, parallel groups,
objective templates and draft-repair requirements. Existing mappings and unknown
host policy fields are preserved on migration; a generic repository must use its
own Custom commands. No model-selected shell command is run on the host. Custom
images must already provide their commands' offline dependencies; registry
credentials are not inherited by the isolated validation Docker client.

Existing external selections remain readable until Save policy or Prepare & save
migrates their entries into managed internal snapshots. The original file is not
changed. Internal immutable snapshots under `data/validation-policies/` and the
schema-1 selector under `data/validation-settings.json` survive updates and both
launcher stages. A valid first-generation managed policy remains selected until
an explicit selection is saved; it cannot override an explicit external choice
or disable. A failed save preserves the previous active policy, and another
window's changes produce a conflict instead of being overwritten. **Reload**
explicitly discards local edits and reads the current settings. Active jobs retain
their original policy approval; keep prior files needed by saved work or rollback.
**Restart** applies the new selection through the existing guarded restart flow;
setup never cancels engineering jobs. Refresh the mirror with Prepare & save when
newer source commits are needed.

Clear **Enable repository validation** and save, or choose **Disable validation…**
in Advanced, to disable the selection without deleting mirrors, images, old
snapshots or the original external policy. A corrupt saved selection stays visible
and never silently inherits a different policy. The old Advanced-tab file picker
is no longer required.

## General, Advanced and Add-ons

Open **Settings → Host connection settings** for General, Add-ons and GitHub;
select Show advanced settings for benchmark setup and host recovery utilities.
Repository validation lives in its own GitHub subtab. General retains the listener,
hostnames and explicit firewall actions. Native Settings is authoritative for
shared backend, model, worker/chat capacity, batch mode, startup and update
preferences. Add-ons shows the enabled services in the selected MCP JSON
configuration. Saving add-ons preserves commands, arguments and credentials, and
refuses a save if the configuration changed externally. Save the selected file
path and restart when work finishes to apply it. The Gateway service allowlist
remains authoritative.

The token graph uses provider completion usage or llama.cpp timing receipts, including reasoning when counted by the backend. Missing measurements remain unavailable and partial coverage is disclosed. Counters start with this update, persist in `data/usage.sqlite3`, and exclude cached deliveries. These are measurements for this installation, without inferred per-phone attribution. Old logs are not estimated. A single background observer delivers both usage and activity without blocking generation; stale data is visibly marked.


### Export gateway debug logs

Open **Settings → Advanced**, enable **Debug mode**, save and restart after active work finishes. The gateway keeps at most **5,000** sanitized diagnostic lines in `logs/gateway-debug.jsonl`; **Export debug log…** writes the retained history to a file you choose. Enable Debug mode in Android as well to include the selected profile/model digests, app build, Android SDK and network revision. When local log tracking is enabled, the phone records the gateway acknowledgement and runtime instance ID. Temporary conversations suppress client diagnostic metadata. Prompts, response bodies, code, credentials and device identifiers are excluded. Disabling the option stops new records; saved diagnostic history remains available for export. This setting does not change the selected model, backend or transport permissions.

### Benchmarks

In the dashboard, open **Benchmarks**, select an advertised model and choose a suite. **Quick check** uses five tool-free fixtures. **Batch comparison** measures matched serial and concurrent HTTP requests, with warm-up excluded; it does not establish native inference batching. **Repository coding** evaluates 12 repair problems and four integration capstones in disposable, isolated Python repositories. Deep mode runs 100 trials across those 16 problems, including repeated seeded variants. It requires a locally approved, digest-pinned sandbox image and does not modify a live GitHub repository. Choose **Setup coding sandbox…** from Benchmarks, or **Settings → Show advanced settings → Advanced → Benchmark settings…**. **Prepare sandbox** explicitly downloads the official Python image, verifies its registry digest and restricted offline startup, and saves the pin. **Check setup (offline)** verifies an existing image without downloads. Missing Docker or an image is reported before a coding run is submitted. Quick check and batch comparison do not need Docker. The Windows installer offers an optional **Coding Benchmark Setup** shortcut after installation; installing Gateway does not silently install Docker Desktop.

Overview, Breakdown, Evidence and History provide charts, criterion scores, solved counts, first-submission and repair results, and saved comparisons. Latency views show time to first text, total time, stream gaps and provider-reported throughput where available. The coding score uses declared functional, regression, testing, diagnosis, design, workflow, recovery, scope and evidence criteria; missing required grading evidence leaves it incomplete. Results describe the tested fixtures, with unavailable measurements shown explicitly. See [Gateway 18 contracts](../V17_DESKTOP.md) for the complete benchmark scope and recovery rules.

## Headless startup on Windows

The installed launcher accepts `-Headless` and suppresses tray windows, update pop-ups and startup dialogs. It still serves the dashboard and records status and recovery diagnostics. For startup before you sign in, use Windows Task Scheduler to run the same launcher under the same Windows account that configured Gateway and saved its GitHub credential. Select **Run whether user is logged on or not**, leave **Do not store password** and **Run with highest privileges** unchecked, and enter the account password only in Windows Task Scheduler.

Use an **At startup** trigger and set the program to Windows PowerShell. Set the arguments to `-NoProfile -File "<installed Gateway folder>\Start-Gateway.ps1" -Headless`. Disable the task's execution time limit, allow Task Scheduler to restart failed launches, and select **Do not start a new instance**. Turn off Gateway's **Start when I sign in** setting when using the scheduled task. Use Gateway's normal Stop or update controls so active work can checkpoint. Gateway records startup failures in its installed logs and status when the supervisor can initialize.

## Continuous engineering qualification

Generate a ten-case manifest with `python gateway/qualify_engineering.py --continuous-template OWNER/TEST-REPO --output continuous.json`. Add the saved Gateway job ID for each exercised scenario. In the desktop Benchmarks view, open the qualification manifest to read and export the results. The CLI can also read the manifest with `--root`, `--manifest`, and `--output`.

Each scenario uses an authorized job in the designated test repository. The runner reports missing jobs as unexecuted and leaves cases unverified when durable evidence is incomplete. Induce outages and throttling in the designated test environment. Windows restart, phone disconnect, provider isolation, and concurrent publication require verified behavior evidence on the corresponding job. Merge still requires normal exact-head approval.

## Chat, saved messages and benchmarks

Chat opens the selected-model composer. Ctrl+Enter sends. Saved offers
history search, bookmarks, favorites and archiving. Advanced setup is optional.
See [Gateway 18 contracts](../V17_DESKTOP.md) for conversation identity, benchmark
scope, safe recovery and upgrade behavior.

## Additional device permissions

Open **Settings → Advanced → Device access** on the PC, deliberately choose a reachable LAN or VPN
interface, and enable the separate TLS settings endpoint. The default loopback
interface is for this PC only and cannot create a phone invitation. Create a
short-lived invitation with the intended fields and repository scope; copy its
`gptmobile://` link to the phone and compare the displayed endpoint certificate
fingerprint. Approve the claimed device on the PC after comparing its device-key
fingerprint. Invitation expiry and device revocation remain visible.

The invitation QR is rendered locally from that same one-time link. **Allow
private control-port access** explicitly adds the separate installation-specific
TLS rule for the Windows Private profile and LocalSubnet; it can prompt for
administrator approval. **Remove control-port rule** removes only that rule.
The ordinary model listener has its own firewall rule. Uninstall removes both
installation-specific rules while retaining settings and saved work.

Settings has an explicit **Owner** selector. **This desktop** and each paired
phone are separate owners. Select the phone to change that phone's Engineering
gate; both clients then observe the same installation, owner and revision. Turning
the gate off blocks new work for that owner while existing accepted jobs retain
their identifiers. Host-wide settings show their desired and effective values;
pending changes name the blocking job count. A lost settings reply retains its
original command for **Read original receipt**, and cannot silently replay a
change or overwrite it with another window. **Review / retry original change**
first reads the existing receipt. Only an explicit, typed not-found result on the
same installation and owner allows the exact saved command, revision and changes
to be retried. A timeout or unknown response retains the reference. Older pending
records that did not save the original payload support receipt lookup only.

**Approved validation profiles** opens the existing Repository Validation utility
and lets the PC operator approve its saved, immutable policy for phone selection.
The Settings selector retains the exact requested profile and shows its effective
profile separately. It offers approved profiles; disabled or invalid policies are
shown only when they are the current observation. Change host approval or disable
validation through the existing Repository Validation utility.

**Approved model backends** checks and approves exact backend origins for phone
selection. Approval adds an origin to the bounded host catalog without switching
the active route. **Allow shared controls** explicitly grants approved backend and
profile selection and PC review requests in addition to the listed shared settings. A phone cannot
create its own host policy or supply validation commands.

**Phone requests for PC review** lists the requesting owner and retained command
for network-access review, engineering setup and pending-restart review. **Mark
reviewed** records the PC operator's acknowledgement; it does not change the
network, install software or restart Gateway. The phone sees the same retained
request change from waiting for PC review to reviewed. An acknowledged request
awaiting review does not block unrelated settings changes.

Windows protects the pairing authority with account-bound DPAPI. The TLS private
key is encrypted with that protected secret. Updates retain this installation's
keys and paired devices.

See [Owner controls](../OWNER_CONTROLS.md)
for authority, pairing and recovery details.

### Optional Windows service

Use a dedicated standard user with the Log on as a service right. Keep the installation and data writable only by that user and trusted administrators. Configure credentials as that user, disable login startup and stop the desktop supervisor first. In an elevated PowerShell session, run `./Register-GatewayService.ps1 -Credential (Get-Credential)` from the reviewed installation, then `Start-Service GPTMobileGateway`. Registration does not copy credentials from another profile.

The SCM reports the supervisor state. Check `status.json` for runtime health. The first healthy startup establishes a baseline in `service-startup.json`. A later OS boot and a different healthy engine must both be observed for `rebootVerified`. A normal service restart does not qualify. Stop with `Stop-Service GPTMobileGateway` after active work drains. The service executable is versioned. Before removing its version or uninstalling, stop the service and remove its registration with `sc.exe delete GPTMobileGateway`. Register the reviewed replacement after upgrading.

When Gateway opens its managed Windows MCP configuration, it migrates the file to encrypted storage bound to the current account and file location. Keep an operator-controlled copy of the original configuration for account or installation changes. External MCP configurations are managed by their owners. Use **Suspend and remove token** to stop local GitHub credential use before clearing the saved token. Revoke the token at the provider separately if needed.

For Gateway 20 releases, configure the SHA-256 certificate fingerprint in the repository variable `GATEWAY_WINDOWS_SIGNER_SHA256` and the approved Windows signing inputs in `GATEWAY_WINDOWS_SIGNING_PFX_BASE64` and `GATEWAY_WINDOWS_SIGNING_PASSWORD`. Pull requests build unsigned candidates. Only the main signing job receives signing inputs, after the installer smoke tests. Both publishers check the resulting signature receipt against the final file, revision and configured identity.

### Engineering data protection

Managed Windows installations protect new engineering database keys with the Windows account. The first write that needs an existing raw engineering key upgrades its storage only after verifying the protected copy. Read-only access to a legacy key leaves it unchanged. Keep a verified password-encrypted Gateway backup before upgrading. An older build may be unable to read account-protected keys. Restore a verified encrypted archive under the intended Windows account to move data between accounts. A copy of the database alone is insufficient, and the original protected key cannot be used under another account.
