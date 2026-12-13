package dev.chungjungsoo.gptmobile.benchmark

import android.content.ComponentName
import android.content.Intent
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Measures real startup UI rendering with a synthetic accepted turn, never provider latency. */
@RunWith(AndroidJUnit4::class)
class StartupChatPerformanceBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test
    fun modeSelectionAndFirstAcceptedTurnRendering() = benchmark.measureRepeated(
        packageName = benchmarkTargetPackage(),
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3),
        iterations = 8,
        setupBlock = {
            pressHome()
            val intent = Intent()
                .setComponent(ComponentName(benchmarkTargetPackage(), "dev.chungjungsoo.gptmobile.presentation.ui.benchmark.ChatBenchmarkActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("screen", "startup-chat")
            startActivityAndWait(intent)
            check(device.wait(Until.hasObject(By.res("startup_benchmark_ready")), 10_000))
        }
    ) {
        // Actual mode and profile controls, then the standard composer's actual Send action.
        // Only its acceptance callback is synthetic; the production transition renders normally.
        check(device.wait(Until.hasObject(By.res("chat_startup_mode_MULTI_CHAT")), 10_000))
        device.findObject(By.res("chat_startup_mode_MULTI_CHAT")).click()
        device.waitForIdle()
        device.findObject(By.res("chat_startup_mode_COMBINED")).click()
        device.waitForIdle()
        device.findObject(By.res("chat_startup_profile_picker")).click()
        check(device.wait(Until.hasObject(By.text("Benchmark cloud profile")), 10_000))
        device.findObject(By.text("Benchmark cloud profile")).click()
        device.pressBack()
        device.waitForIdle()
        val send = checkNotNull(device.findObject(By.res("chat_send")))
        check(send.isEnabled) { "Fixture profiles were not selected; do not record a rejected send as a transition." }
        send.click()
        check(device.wait(Until.hasObject(By.res("startup_benchmark_complete")), 10_000)) {
            "The synthetic accepted-turn rendering transition did not finish."
        }
        device.waitForIdle()
    }
}
