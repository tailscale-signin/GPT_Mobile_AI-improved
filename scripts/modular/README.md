# Modular Lite distribution

The default GitHub download is the signed remote-first base. The full build
remains available by explicit version. Only a physically qualified Modular Lite
publication may become Latest. Companion releases are never marked Latest.

Install each engine through Plugin Marketplace. Six separately versioned apps
provide local inference, offline speech, semantic embeddings, image generation,
document processing and maps. Each has its own package and update channel.
The advanced menu still supports the six version-matched Android feature splits.
Local AI and Voice share the compute split. Voice and Offline Memory share the
speech split. Android requires all installed splits to share the base package,
version code and signing certificate. Their lifecycles can be managed separately
within that release, and upgrading the app requires matching splits.

## Build and verify

Use JDK 21, Android SDK 37, build tools 37.0.0, NDK 29.0.14206865, CMake 3.22.1,
SDK command-line tools with profgen, and Python 3.10 or later. The build downloads
hash-pinned stable-diffusion.cpp and ggml source archives. The image engine uses
CPU inference with the native CPU backend. GPU execution is unqualified and is
currently disabled.

    python3 scripts/provision_memory_model.py
    ./gradlew :app:assembleRelease -PmodularStaging=true -PenableAbiSplits=false
    ./gradlew -p scripts/modular/gradle-tools writePartitionerClasspath
    export DEXLIB_CLASSPATH="$(cat scripts/modular/gradle-tools/build/partitioner-classpath.txt)"
    python3 scripts/modular/build.py path/to/staging.apk out/modular
    python3 scripts/modular/audit.py out/modular
    python3 -m unittest discover -s scripts/modular -v

Use a new output directory. The staging APK must contain the exact-source
baseline profile. The partitioner recompiles the obfuscated profile against the
rewritten base DEX and verifies the result with profgen. The APKs are aligned
and unsigned until the authorized signing step. The catalog used by the ADB
installer records unsigned sizes.

## Install and manage

Install the signed base APK for remote-first use. The Marketplace Plugins tab
can download a matching plugin and its dependencies from the versioned Modular
Lite release. Android asks for installation permission and confirmation. Downloads
are stored privately, checked against the catalog and APK signing identity, and
can resume after interruption. Repair downloads the matching files again.
Manual installation of matching APKs remains available.

    python3 scripts/modular/install.py out/modular --dry-run
    python3 scripts/modular/install.py out/modular
    python3 scripts/modular/install.py out/modular --add voice --add memory
    python3 scripts/modular/install.py out/modular --remove voice

An in-place installation retains app data. A monolithic-to-modular migration
requires the same package and signer and an acceptable version code. Install
local plugins before using saved local profiles. No local prompt is redirected
to a remote provider. Removing a plugin retains imported models and chats.
The Marketplace can clear downloaded APK caches. Image Studio separately imports,
replaces and deletes its own model copy. Existing model managers retain their
normal ownership and deletion protections.

Image Studio accepts compatible Stable Diffusion model files in safetensors or
GGUF format. The user supplies the model and must follow its license. Generate,
Edit and Enhance run locally at 512 × 512. Edit and Enhance use an input image
and a prompt with different denoising strengths. Large models require substantial
RAM and storage. The private worker contains native failures and can be stopped
on cancellation. Compatibility and output quality require device qualification.

## Benchmark and migration

On a dedicated device, compare the same source, signer, ABI, account setup,
thermal conditions and model configuration. Export a storage report from the
Plugins tab to include private data, model files, external app data and extracted
native libraries. The report contains aggregate sizes only.

    python3 scripts/modular/benchmark.py --runs 10 --sample-seconds 60 --storage-report modular-storage.json
    python3 scripts/modular/benchmark.py --answer-receipt delivery-receipt.json

The optional answer receipt must be an engine21 delivery receipt. Its device
and route provenance must be checked separately. Battery counters are affected
by other device activity. Without a storage export, private data is measurable
only for debuggable installations via run-as. Unknown totals remain null.

Verify remote chat and Gateway, local model loading, speech, memory retrieval,
documents, maps, image generation and removal on the target device. Test
migration with existing conversations, encrypted profiles and downloaded models.
Record actual startup, memory, storage, first-answer and battery results.
The original targets remain unverified until measurements are collected.

## Signing and publication

The Modular Lite qualification workflow builds unsigned packages. The physical
qualification workflow runs installation and launch smoke tests on a dedicated,
initially clean self-hosted device labelled `android-modular`. It removes only
the installation it created. Configure that runner with adb, aapt2, apksigner,
JDK 21 and a connected physical device. The smoke receipt covers installation,
launch and removal. It does not establish model inference or migration quality.

The signed release workflow runs on main and uses the existing release keystore
secrets plus the approved `RELEASE_CERT_SHA256` repository variable. A dry run
retains a signed artifact. Publishing requires a successful physical smoke run
for the exact same main commit. The workflow creates a new versioned
`vVERSION-modular` release, verifies downloaded asset checksums, then publishes.
The catalog is generated after signing. Existing releases are never overwritten.

For a release campaign, use a dedicated physical lab with the same base payload.
On a separate fixture installation, update in place from a compatible build.
Record only counts and digests of synthetic fixture data before and after the
upgrade. Verify each same-signer companion independently, including execution,
service restart, removal and fallback. Test remote chat and Gateway without
optional libraries loaded. Keep test credentials and private prompts out of CI.

The lab supplies a summary at `MODULAR_QUALIFICATION_DIR/<commit>.json` on
the dedicated runner. The repository variable points to that directory.
Use schema `nexus.modular.qualification.v1` from `qualification.py`.
The device fingerprint and uncompressed base identity must match the smoke
receipt. The four tasks in `qualification-v1.json` run five times each on
warm sessions with one model, policy and route. Use the existing recovery
trial format with the workload file digest as corpus identity. Include the
unique retained run digest, verified and required counts, discovery count,
operation count and task-specific observations. The tests illustrate the
schema with synthetic inputs. Never submit test fixtures as lab results.

Publish all six companion versions from the Gradle manifests before qualifying
the default download. The lab records the SHA-256 of each original signed APK in
`companions.<name>.apkSha256`. Set `qualify_release` on the physical workflow to
validate the lab report. The runner needs GitHub CLI, `ANDROID_HOME`, build tools
37.0.0 and an initially empty dedicated device. It verifies package identifiers,
version codes, digests and the pinned release signer. It signs test copies with
the same temporary key as the test base and checks for unchanged payloads. The
runner installs each plugin alone and checks host launch before and after removal.
These checks supplement the lab's actual execution and restart results.
Publication downloads the signed assets again and requires matching hashes.
The qualified outcomes artifact includes aggregate metrics by workload. To
record progress per 1,000 input tokens, supply `newly_verified` (exclude
previously verified criteria) and `input_tokens` for every repetition. Include
`model_calls`, `deterministic_calls`, `cached_input_tokens`, `output_tokens`,
`rendered_frames`, `janky_frames`, `first_answer_ms`, `final_draw_ms` and
`peak_pss_kib` where measured. Draw times share a common start. Missing usage
remains unknown. Timings include their sample count. No raw prompts are uploaded.
Publishing requires the same successful run and at least 19 verified outcomes.
Unanswered decisions and partial reports stay in the denominator. A smoke-only
run remains useful for signing dry runs. The full and Play builds remain
separate options.

## Local AI, Voice and Offline Memory companions

The Independent runtime companions workflow builds all three apps and tests
their contracts. Its manual publication input selects one independently
versioned APK. The host owns model files, profiles and encrypted data. Local AI
receives read-only descriptors for GGUF or LiteRT. GenieX uses the existing
separate preview build because its native distribution conflicts with QAIRT.
Voice supports Kokoro and Moonshine in the companion. Specialized voice backends
still use the matching feature splits. Offline Memory accepts bounded text on
a signature-protected service and returns vectors in the pinned encoder space.
The base keeps exact recall and local conversation history without the encoder.

## Independently versioned Image Studio companion

The optional `:image-plugin` application has its own package and version code.
Install or update its signed APK from Marketplace.
The host checks the signing identity, service permission and protocol before
binding. The companion checks the caller identity and signature. Model and
image data are passed as file descriptors, and native inference runs in the
companion's private process. The companion copies the model into its private
temporary directory for each request, which requires additional free storage.
The existing image split remains available as a fallback when no companion is
installed.

The Image companion qualification workflow builds and tests the independent
APK. A manual run on main can sign with the approved host identity and optionally
publish a new `image-plugin-vVERSION` release. Increment the companion version
code and name before publishing. Android installation and real inference still
require device qualification.

## Document Studio companion

Marketplace accepts a separately versioned Document Studio APK signed with
the host identity. When present on a Modular Lite install, the companion
extracts PDF and legacy Office text and checks PDF extraction permissions for
scanned pages. It receives only the selected document through a read-only file
descriptor. Chat, attachments, knowledge ingestion and web document reading
use the same parser as the split. The host uses the existing document split
when the compatible companion is absent. The companion qualification workflow
builds an APK and supports a signed release from main.

## Maps companion

The optional `:maps-plugin` APK opens a full-screen MapLibre map when the Maps
split is absent. The host launches it only when the user opens a location preview.
The companion receives bounded coordinates and labels over a signature-protected
activity, and renders tiles from the same provider as the embedded map. The
existing Maps split continues to provide embedded maps and route controls.

## Companion updates

Marketplace checks stable releases for all six companions.
Each companion keeps its own version. Downloads use the release asset's size
and SHA-256 digest. The installer checks the APK package, version, signer and
companion entry point before asking Android to confirm. Automatic preparation is optional
and runs when Marketplace is open. A manual download or APK file can also be used.
