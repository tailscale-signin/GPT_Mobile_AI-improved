# Modular Lite sideload qualification

This experimental distribution uses Android feature split APKs. The usual release remains the staging input. The default fresh installation from this installer is base only. Java runtime wrappers, some resources and ObjectBox remain in base. The code partitioner moves PDFBox, POI, MapLibre and the offline landscape renderer. Native and asset routing is in build.py. Image Studio produces procedural landscapes. Gemini image output stays remote.

## Build

Use JDK 21, Android SDK 37, build tools 37.0.0 and Python 3.10+. Put build tools and platform-tools on PATH. Set DEXLIB_CLASSPATH to the classpath for org.smali:dexlib2:2.5.2 and its runtime dependencies, including Guava. Run the usual model provisioning and native audit for the staging variant.

    ./gradlew :app:assembleRelease -PmodularStaging=true
    python3 scripts/modular/build.py path/to/staging.apk out/modular
    python3 -m unittest discover -s scripts/modular

Use a new output directory. Only use an APK built with the staging rules. The partitioner rewrites dex offsets, so it omits the obsolete baseline profiles. Sign every aligned output APK with the same authorized application key using apksigner before installation. Keep catalog.json alongside them. It records unsigned sizes. The installer checks package, version and signing consistency. Only use trusted release artifacts.

## Test on a disposable device

    python3 scripts/modular/install.py out/modular --dry-run
    python3 scripts/modular/install.py out/modular
    python3 scripts/modular/benchmark.py
    python3 scripts/modular/install.py out/modular --add voice --add memory
    python3 scripts/modular/install.py out/modular --remove voice

Updates reselect installed feature splits and recompute shared modules. On first migration from a monolithic APK explicitly add desired plugins with repeated --add arguments. Android replaces the package in place. The installer never uninstalls the app, deletes model files, changes saved profiles or sends local prompts to remote providers. An existing local profile requires its engine to be reinstalled. The Marketplace Plugins tab shows current availability. The modular Marketplace also supports selecting matching signed split APKs through Android’s document picker and confirming installation or removal. Android may require permission to install unknown apps. The ADB installer remains available for qualification.

Before promotion compare identical signing, ABI, version, device, thermal state and account setup for staging and base. The benchmark force-stops the test app on each run and reports installed APK bytes and cold activity launch times. It excludes extracted native storage, model data and time to first answer. The optional --sample-seconds argument records battery charge counters during an idle interval where the device exposes them. These samples are affected by other device activity. Check remote chat and Gateway after every change. Exercise local model load, landscape export, speech playback and recognition, embedding retrieval, PDF and legacy Office extraction and interactive maps independently, together and after removal. Verify existing chats and profiles after an upgrade. Do not publish until split installation, missing-class handling, shared JNI dependencies, native audits, performance and regression tests pass on device.
