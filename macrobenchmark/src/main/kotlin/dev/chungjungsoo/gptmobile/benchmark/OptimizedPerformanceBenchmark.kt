package dev.chungjungsoo.gptmobile.benchmark

import android.content.ComponentName
import android.content.Intent
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Same R8-optimized APK in both arms. Startup DEX layout is shared, not independently A/B tested. */
@RunWith(AndroidJUnit4::class)
class OptimizedPerformanceBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()
    private fun mode(profile: Boolean): CompilationMode = if (profile) CompilationMode.Partial(BaselineProfileMode.Require, warmupIterations = 0) else CompilationMode.None()

    @Test fun coldStartWithoutProfile() = coldStart(false)

    @Test fun coldStartWithProfile() = coldStart(true)
    private fun coldStart(profile: Boolean) = benchmark.measureRepeated(benchmarkTargetPackage(), listOf(StartupTimingMetric()), mode(profile), startupMode = StartupMode.COLD, iterations = 10, setupBlock = { pressHome() }) { startActivityAndWait() }

    @Test fun longChatWithoutProfile() = longChat(false)

    @Test fun longChatWithProfile() = longChat(true)
    private fun longChat(profile: Boolean) = benchmark.measureRepeated(
        benchmarkTargetPackage(),
        listOf(FrameTimingMetric()),
        mode(profile),
        iterations = 8,
        setupBlock = {
            startActivityAndWait(Intent().setComponent(ComponentName(benchmarkTargetPackage(), "dev.chungjungsoo.gptmobile.presentation.ui.benchmark.ChatBenchmarkActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            check(device.wait(Until.hasObject(By.res("benchmark_chat")), 10_000))
        }
    ) {
        val list = device.findObject(By.res("benchmark_chat"))
        list.setGestureMargin(device.displayWidth / 5)
        repeat(5) {
            list.fling(Direction.DOWN)
            device.waitForIdle()
        }
    }

    @Test fun voiceUiWithoutProfile() = voiceUi(false)

    @Test fun voiceUiWithProfile() = voiceUi(true)
    private fun voiceUi(profile: Boolean) = benchmark.measureRepeated(
        benchmarkTargetPackage(),
        listOf(FrameTimingMetric()),
        mode(profile),
        iterations = 8,
        setupBlock = { startActivityAndWait(voiceFixture()) }
    ) { voiceRenderingJourney() }
}
