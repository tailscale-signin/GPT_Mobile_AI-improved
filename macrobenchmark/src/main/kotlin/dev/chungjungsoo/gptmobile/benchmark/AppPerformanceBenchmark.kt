package dev.chungjungsoo.gptmobile.benchmark

import android.content.ComponentName
import android.content.Intent
import android.os.Trace
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private val PACKAGE get() = benchmarkTargetPackage()
private fun fixture(stream: Boolean = false) = Intent().setComponent(ComponentName(PACKAGE, "dev.chungjungsoo.gptmobile.presentation.ui.benchmark.ChatBenchmarkActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("stream", stream)

/** Keep the trace open through the real launch controls, including on a fresh installation. */
@OptIn(ExperimentalMetricApi::class)
internal fun MacrobenchmarkRule.measureLauncherStart(start: StartupMode, compilation: CompilationMode) {
    val target = PACKAGE
    val ready = By.res(Pattern.compile("introduction_continue|chat_message_input")).pkg(target).enabled(true)
    val picker = By.res("chat_startup_profile_picker").pkg(target).enabled(true)
    var firstControl: String? = null
    measureRepeated(
        packageName = target,
        // The runner observes the destination. Keep its label separate from Android's frame timings.
        metrics = listOf(
            StartupTimingMetric(),
            TraceSectionMetric("NexusIntroReady", TraceSectionMetric.Mode.Count, targetPackageOnly = false),
            TraceSectionMetric("NexusChatReady", TraceSectionMetric.Mode.Count, targetPackageOnly = false)
        ),
        compilationMode = compilation,
        startupMode = start,
        iterations = 10,
        setupBlock = { pressHome() }
    ) {
        startActivityAndWait()
        val control = checkNotNull(device.wait(Until.findObject(ready), 15_000)?.resourceName) {
            "Launcher did not reach an enabled introduction or chat input. Check recovery, setup and migration."
        }
        check(firstControl == null || firstControl == control) { "Launcher destination changed during sampling." }
        firstControl = control
        if (control == "chat_message_input") {
            check(device.wait(Until.hasObject(picker), 10_000)) { "Startup profile selection never became interactive." }
        }
        Trace.beginSection(if (control == "chat_message_input") "NexusChatReady" else "NexusIntroReady")
        Trace.endSection()
    }
}

@RunWith(AndroidJUnit4::class)
class AppPerformanceBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test fun coldStart() = benchmark.measureLauncherStart(StartupMode.COLD, CompilationMode.None())

    @Test fun warmStart() = benchmark.measureLauncherStart(StartupMode.WARM, CompilationMode.None())

    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun exportWorkspaceAndJournal() = benchmark.measureRepeated(
        PACKAGE,
        listOf(FrameTimingMetric(), androidx.benchmark.macro.TraceSectionMetric("conversation.export")),
        CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 2),
        iterations = 5,
        setupBlock = {
            pressHome()
            startActivityAndWait(fixture().addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("screen", "diagnostic-export"))
            check(device.wait(Until.hasObject(By.res("export_ready")), 30_000))
        }
    ) {
        device.findObject(By.res("export_ready")).click()
        check(device.wait(Until.hasObject(By.res("export_complete")), 60_000))
    }

    @Test fun longChatScroll() = benchmark.measureRepeated(PACKAGE, listOf(FrameTimingMetric()), CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3), iterations = 8, setupBlock = { startActivityAndWait(fixture()) }) {
        check(device.wait(Until.hasObject(By.res("benchmark_chat")), 10000))
        val list = device.findObject(By.res("benchmark_chat"))
        list.setGestureMargin(device.displayWidth / 5)
        repeat(4) {
            list.fling(Direction.DOWN)
            device.waitForIdle()
        }
    }

    @Test fun settledMarkdownRevisitWithFontAndThemeChanges() = benchmark.measureRepeated(
        PACKAGE,
        listOf(FrameTimingMetric()),
        CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3),
        iterations = 8,
        setupBlock = {
            startActivityAndWait(fixture().putExtra("screen", "settled-markdown"))
            check(device.wait(Until.hasObject(By.res("settled_ready")), 30_000))
        }
    ) {
        repeat(3) {
            device.findObject(By.res("settled_toggle")).click()
            check(device.wait(Until.hasObject(By.res("settled_closed")), 10_000))
            device.findObject(By.res("settled_toggle")).click()
            check(device.wait(Until.hasObject(By.res("settled_ready")), 30_000))
            device.findObject(By.res("settled_font")).click()
            device.waitForIdle()
            device.findObject(By.res("settled_theme")).click()
            device.waitForIdle()
            val document = device.findObject(By.res("settled_document"))
            document.setGestureMargin(device.displayWidth / 5)
            document.fling(Direction.DOWN)
            device.waitForIdle()
        }
    }

    @Test fun keyboardDuringStreaming() = benchmark.measureRepeated(PACKAGE, listOf(FrameTimingMetric()), CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3), iterations = 8, setupBlock = { startActivityAndWait(fixture(true)) }) {
        check(device.wait(Until.hasObject(By.res("benchmark_input")), 10000))
        repeat(4) {
            device.findObject(By.res("benchmark_input")).click()
            device.findObject(By.res("benchmark_input")).text = "Continue the saved task"
            device.pressBack()
            device.waitForIdle()
        }
    }

    @Test fun richMarkdownStreamingWhileTypingAndChangingLayout() = benchmark.measureRepeated(
        PACKAGE,
        listOf(FrameTimingMetric()),
        CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3),
        iterations = 8,
        setupBlock = { pressHome() }
    ) {
        startActivityAndWait(fixture().addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("screen", "streaming-markdown"))
        check(device.wait(Until.hasObject(By.res("streaming_markdown_input")), 10_000))
        repeat(3) {
            device.findObject(By.res("streaming_markdown_input")).click()
            device.findObject(By.res("streaming_markdown_input")).text = "Continue the current evidence review $it"
            device.pressBack()
            device.findObject(By.res("settled_font")).click()
            device.findObject(By.res("settled_theme")).click()
            val document = device.findObject(By.res("settled_document"))
            document.setGestureMargin(device.displayWidth / 5)
            document.scroll(Direction.DOWN, 0.6f)
        }
    }

    @Test fun settingsDiscovery() = benchmark.measureRepeated(PACKAGE, listOf(FrameTimingMetric()), CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3), iterations = 8, setupBlock = { startActivityAndWait(fixture().putExtra("screen", "settings")) }) {
        check(device.wait(Until.hasObject(By.res("settings_search")), 10000))
        val field = device.findObject(By.res("settings_search"))
        field.click()
        field.text = "local"
        device.pressBack()
        val list = device.findObject(By.res("benchmark_settings"))
        list.setGestureMargin(device.displayWidth / 5)
        repeat(2) {
            list.fling(Direction.DOWN)
            device.waitForIdle()
        }
    }

    @Test fun liveLogFilteringAndScroll() = benchmark.measureRepeated(
        PACKAGE,
        listOf(FrameTimingMetric()),
        CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3),
        iterations = 8,
        setupBlock = {
            startActivityAndWait(fixture().putExtra("screen", "logs"))
            check(device.wait(Until.hasObject(By.res("benchmark_logs_ready")), 10000))
        }
    ) {
        check(device.wait(Until.hasObject(By.res("app_log_filter")), 10000))
        val field = device.findObject(By.res("app_log_filter"))
        listOf("checkpoint", "continuation", "streaming").forEach { query ->
            field.click()
            field.text = query
            device.pressBack()
            device.waitForIdle()
        }
        device.findObject(By.res("benchmark_logs")).scroll(Direction.DOWN, 0.8f)
        val rows = device.findObject(By.res("app_log_rows"))
        checkNotNull(rows) { "Production log rows did not appear" }
        rows.setGestureMargin(device.displayWidth / 5)
        repeat(4) {
            rows.fling(Direction.DOWN)
            device.waitForIdle()
        }
    }

    @Test fun foregroundServiceStartupRace() = benchmark.measureRepeated(PACKAGE, listOf(FrameTimingMetric()), CompilationMode.None(), iterations = 5, setupBlock = { pressHome() }) {
        startActivityAndWait(fixture().putExtra("serviceRace", true))
        check(device.wait(Until.hasObject(By.res("benchmark_service_done")), 15000)) { "Service start/cancel/restart fixture did not finish; inspect process crash logs." }
        pressHome()
        startActivityAndWait(fixture())
        check(device.wait(Until.hasObject(By.res("benchmark_chat")), 10000))
    }

    @Test fun fiveProfileCombinedStreaming() = benchmark.measureRepeated(PACKAGE, listOf(FrameTimingMetric()), CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3), iterations = 8, setupBlock = { pressHome() }) {
        startActivityAndWait(fixture(true).putExtra("screen", "combined"))
        check(device.wait(Until.hasObject(By.res("benchmark_combined_streams")), 10000))
        device.findObject(By.res("benchmark_input")).click()
        device.findObject(By.res("benchmark_input")).text = "Next shared question"
        device.pressBack()
        val list = device.findObject(By.res("benchmark_combined_streams"))
        list.setGestureMargin(device.displayWidth / 5)
        list.fling(Direction.DOWN)
        Thread.sleep(4500)
    }

    @Test fun interactiveAnswer() = benchmark.measureRepeated(PACKAGE, listOf(FrameTimingMetric()), CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3), iterations = 8, setupBlock = { pressHome() }) {
        startActivityAndWait(fixture().putExtra("screen", "interactive-answer"))
        check(device.wait(Until.hasObject(By.text("View table")), 10_000))
        device.findObject(By.text("View table")).click()
        check(device.wait(Until.hasObject(By.text("Seconds")), 10_000))
        device.findObject(By.text("Seconds")).click()
        check(device.wait(Until.hasObject(By.text("Seconds ↑")), 10_000))
        val warm = device.findObject(By.text("Warm")).visibleBounds
        val cold = device.findObject(By.text("Cold")).visibleBounds
        check(warm.top < cold.top)
        device.findObject(By.text("View chart")).click()
        check(device.wait(Until.hasObject(By.text("View table")), 10_000))
    }

    @Test fun streamedResponse() = benchmark.measureRepeated(PACKAGE, listOf(FrameTimingMetric()), CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3), iterations = 8, setupBlock = { pressHome() }) {
        startActivityAndWait(fixture(true))
        // Deliberate device benchmark sampling interval, never an application delay.
        Thread.sleep(4500)
    }

    @Test fun gatewayReconnectRendering() = benchmark.measureRepeated(
        PACKAGE,
        listOf(FrameTimingMetric()),
        CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3),
        iterations = 8,
        setupBlock = {
            startActivityAndWait(fixture().putExtra("screen", "gateway-reconnect"))
            check(device.wait(Until.hasObject(By.res("benchmark_gateway_cycle")), 10_000))
        }
    ) {
        repeat(3) { index ->
            device.findObject(By.res("benchmark_gateway_cycle")).click()
            check(device.wait(Until.hasObject(By.text("Cycles: ${index + 1}")), 10_000))
        }
    }

    @Test fun voiceColdEntry() = benchmark.measureRepeated(
        PACKAGE,
        listOf(StartupTimingMetric(), FrameTimingMetric()),
        CompilationMode.None(),
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = { pressHome() }
    ) {
        startActivityAndWait(voiceFixture())
        check(device.wait(Until.hasObject(By.res("voice_benchmark_listen")), 10_000))
    }

    @Test fun voiceWaveformStreamingCaptionsAndTranscript() = benchmark.measureRepeated(
        PACKAGE,
        listOf(FrameTimingMetric()),
        CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3),
        iterations = 8,
        setupBlock = { startActivityAndWait(voiceFixture()) }
    ) {
        voiceRenderingJourney()
    }

    @Test fun savedCombinedTenProfiles100k() = savedCombined(10, 100_000)

    @Test fun savedCombinedTenProfiles1m() = savedCombined(10, 1_000_000)

    @Test fun savedCombinedFiftyProfiles100k() = savedCombined(50, 100_000)

    @Test fun savedCombinedFiftyProfiles1m() = savedCombined(50, 1_000_000)

    @Test fun savedCombinedHundredProfiles100k() = savedCombined(100, 100_000)

    @Test fun savedCombinedHundredProfiles1m() = savedCombined(100, 1_000_000)

    private fun savedCombined(profiles: Int, characters: Int) = benchmark.measureRepeated(
        PACKAGE,
        listOf(FrameTimingMetric()),
        CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3),
        iterations = 10,
        setupBlock = {
            startActivityAndWait(fixture().putExtra("screen", "saved-combined").putExtra("profiles", profiles).putExtra("characters", characters))
            check(device.wait(Until.hasObject(By.res("benchmark_saved_ready")), 30_000))
        }
    ) {
        repeat(3) {
            device.findObject(By.res("benchmark_open_final")).click()
            check(device.wait(Until.hasObject(By.res("combined_document")), 10_000))
            device.waitForIdle()
            val document = device.findObject(By.res("combined_document"))
            document.setGestureMargin(device.displayWidth / 5)
            repeat(4) {
                document.fling(Direction.DOWN)
                device.waitForIdle()
            }
            device.findObject(By.res("benchmark_contributor_tab")).click()
            check(device.wait(Until.hasObject(By.text("Original reply · Profile 0")), 10_000))
            check(device.wait(Until.hasObject(By.textStartsWith("## Profile 0")), 10_000))
            device.waitForIdle()
            device.findObject(By.text("Next page"))?.takeIf { it.isEnabled }?.let {
                it.click()
                check(device.wait(Until.hasObject(By.descStartsWith("Original reply page 2 of ")), 10_000))
            }
            device.waitForIdle()
            device.findObject(By.text("Close")).click()
            check(device.wait(Until.hasObject(By.res("combined_document")), 10_000))
            device.findObject(By.res("benchmark_final_tab")).click()
            check(device.wait(Until.hasObject(By.res("combined_document")), 10_000))
            device.findObject(By.res("benchmark_close_final")).click()
            check(device.wait(Until.hasObject(By.res("benchmark_saved_ready")), 10_000))
        }
    }
}

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val profile = BaselineProfileRule()

    @Test fun startup() = profile.collect(PACKAGE, includeInStartupProfile = true) {
        pressHome()
        startActivityAndWait()
    }

    @Test fun criticalJourneys() = profile.collect(PACKAGE, includeInStartupProfile = false) {
        pressHome()
        startActivityAndWait(fixture())
        check(device.wait(Until.hasObject(By.res("benchmark_chat")), 10000))
        val list = device.findObject(By.res("benchmark_chat"))
        list.setGestureMargin(device.displayWidth / 5)
        repeat(3) {
            list.fling(Direction.DOWN)
            device.waitForIdle()
        }
        startActivityAndWait(voiceFixture())
        // Uncompiled collection must observe every reply update, whose main-thread
        // rendering can extend the nominal 25 ms schedule. This is a bounded
        // completion wait, not a change to the separate performance measurements.
        voiceRenderingJourney(completionTimeoutMillis = 30_000)
    }
}
