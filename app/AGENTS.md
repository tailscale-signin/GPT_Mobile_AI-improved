# Android implementation instructions

Inherit root AGENTS.md. Trace UI actions through state, persistence and backend effects. Preserve existing settings, migrations, accessibility and navigation. Test process death, rotation, cancellation, reconnect, concurrent requests and permission denial. Avoid main-thread I/O, unbounded queues, leaked resources and excessive recomposition. Measure startup, memory, jank and battery against comparable baselines; report unmeasured device behavior. Add focused regression tests and run applicable Gradle/CI gates without weakening them.

Verify all chat modes, streaming, queue terminal states, privacy boundaries and missing-plugin fallback. Preserve usable partial answers and user cancellation.
