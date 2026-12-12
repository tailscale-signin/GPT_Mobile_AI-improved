# Baseline/Startup Profile delivery and optimized measurements

Release packages now require profiles captured from the exact clean source revision and selected native runtime. The signed and unsigned release workflows call `baseline-profile-generation.yml` inside the same workflow run, collect both named generator tests on an Android 36 emulator for the standard runtime, and transfer their immutable capture artifact to packaging. GenieX ships ARM64 only; its manually requested production UI lane captures actual GenieX profiles on the existing trusted `self-hosted, android-device` worker after checking `arm64-v8a`. It shares the device-validation lock and never schedules PR/fork code there. No emulator translation or cross-runtime proof reuse is assumed. A failed or missing capture blocks packaging. No hand-written profile or artifact from an older source revision is substituted.

`benchmark` remains non-debuggable and **unminified** so the generator produces readable application rules. `BaselineProfileGenerator.startup` exercises only the actual app entry; `criticalJourneys` exercises long chat and voice rendering without expanding the Startup Profile. The collector filters benchmark-only fixture classes, retains application and library rules, validates actual instrumentation pass packets, and brackets collection with hashes of both installed APKs. Its manifest records the commit, Git tree, native runtime, target/runner APK hashes and the exact profile bytes. This is clean-source pipeline evidence, not independent reproducible-build attestation or a speedup claim.

`scripts/baseline_profiles.py stage` accepts only this exact source/runtime artifact. It installs `baseline-prof.txt` and `startup-prof.txt` into the AGP profile source for `release` or `benchmarkOptimized` and copies the capture manifest into assets. The Gradle merge, R8 and packaging tasks revalidate the source and the staged bytes. AGP/R8 rewrite the rules to match each variant's optimized DEX. Packaging verification requires a nonempty recognized binary Baseline Profile and metadata, plus the matching source manifest: APKs use `assets/dexopt`, while AABs use `BUNDLE-METADATA/com.android.tools.build.profiles`. Startup Profile rules affect DEX layout; there is no separate runtime `startup.prof` asset.

The new `benchmarkOptimized` target uses release minification, resource shrinking, native ABI configuration and DEX packaging. It is debug signed and shell-profileable and includes the fixture activity needed by UI journeys. These explicit differences mean it is production-equivalent for the measured code paths, rather than a byte-identical distribution APK. The existing unminified measurements and physical-device qualification remain separate.

`OptimizedPerformanceBenchmark` records cold launch, long-chat scrolling and voice UI in two arms on the **same** optimized APK: `CompilationMode.None` and `CompilationMode.Partial(BaselineProfileMode.Require, warmupIterations = 0)`. Requiring installation prevents a missing profile from becoming a silent “with profile” result. Both arms share the Startup Profile's DEX layout; this comparison isolates ART profile compilation, not the independent benefit of Startup Profile layout. Named pass packets and new measurement JSON are mandatory. The device workflow records these observations without promoting them to physical-device regression qualification or claiming an unmeasured percentage improvement.

## Local/device sequence

Use a clean committed checkout, JDK/SDK prerequisites and the existing compilation memory admission. The commands below do not bypass the fixed budget. Choose `--runtime geniex` consistently for a GenieX artifact.

```sh
python3 scripts/android_pipeline.py --variant benchmark --phase compile
python3 scripts/android_pipeline.py --variant benchmark --phase package
./gradlew :macrobenchmark:assembleBenchmark --no-daemon --max-workers=1
python3 scripts/baseline_profiles.py capture --output build/profile-capture
python3 scripts/baseline_profiles.py stage --delivery build/profile-capture/delivery --variant release
python3 scripts/android_pipeline.py --variant release --phase compile
python3 scripts/android_pipeline.py --variant release --phase shrink
python3 scripts/android_pipeline.py --variant release --phase package
python3 scripts/baseline_profiles.py verify-packages --output build/reports/baseline-packaging.json app/build/outputs/apk/release/*.apk
```

Use a previously absent capture output directory. For the optimized A/B, stage the same delivery artifact with `--variant benchmarkOptimized`, build that target with the same admitted phases, assemble `:macrobenchmark:assembleBenchmarkOptimized`, then run `measure-optimized --output build/profile-measurement` on a compatible device. Distribution generation can use an emulator; physical-device A/B observations remain a separate required input before any performance improvement is asserted.

No dependency or verification checksum update is needed. The existing locked AndroidX Macrobenchmark and ProfileInstaller implementations are reused. Debug builds, CodeQL debug compilation, nativeSmoke and the original unminified generator do not depend on a release profile artifact. The production UI qualification lane obtains its own same-run source/runtime artifact before release packaging.

References: [Android profile generation](https://developer.android.com/topic/performance/baselineprofiles/configure-baselineprofiles), [Startup Profile DEX layout](https://developer.android.com/topic/performance/startupprofiles/dex-layout-optimizations), [official package locations and verification](https://developer.android.com/topic/performance/baselineprofiles/debug-baseline-profiles).
