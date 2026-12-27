package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import dev.chungjungsoo.gptmobile.data.diagnostics.AndroidLogState
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupAction
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupTrace
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h480dp")
class DebugCoveragePanelTest {
    @get:Rule val compose = createComposeRule()

    @Before @After
    fun reset() {
        LocalDiagnosticsPolicy.setEnabled(false)
    }

    private fun show() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DebugCoveragePanel(LocalDiagnosticsPolicy::setEnabled)
                }
            }
        }
    }

    @Test fun debugDoesNotEnableFileTracking() {
        show()
        compose.onNodeWithTag("debug_mode_logs").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Tracking off").assertExists()
        compose.onNodeWithText("No supported app events yet.").performScrollTo()
        assertFalse(AppLogRecorder.enabled.value)
    }

    @Test fun waitingAndCancellationAreNeverShownAsSuccessAndOffHidesTheHistory() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val trace = requireNotNull(BackupTrace.begin(BackupAction.RESTORE))
        trace.progress(RestoreProgress(RestorePhase.WAITING))
        trace.quiet()
        trace.finish(dev.chungjungsoo.gptmobile.data.diagnostics.BackupSignal.CANCELLED)
        show()
        compose.onNodeWithText("Waiting for the app database · Cancelled", substring = true).performScrollTo()
        compose.onNodeWithText("No progress for 15 s", substring = true).assertExists()
        compose.onNodeWithText("Show all 4 steps").performScrollTo().performClick()
        compose.onNodeWithText("Started ·", substring = true).assertExists()
        compose.onNodeWithTag("debug_mode_logs").performScrollTo().performClick()
        compose.onNodeWithText("Cancelled", substring = true).assertDoesNotExist()
    }

    @Test fun sourceStatesAreDistinguishable() {
        assertEquals(6, AndroidLogState.entries.map { it.label() }.distinct().size)
    }
}
