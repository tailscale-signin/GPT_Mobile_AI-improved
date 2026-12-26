package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics

internal val LocalDrawProfile = staticCompositionLocalOf<String?> { null }

internal class AnswerDrawCallback(val bounds: Modifier, private val afterDraw: () -> Unit) {
    operator fun invoke() = afterDraw()
}

/** Drawing, window visibility and GPU submission are separate observations. None proves human perception. */
internal class AnswerViewport {
    var intersects: Boolean? = null
    private var first = true
    private var measured = false

    fun observe(active: Boolean, selected: Boolean?, focused: Boolean, shown: Boolean): String? {
        if (measured) return null
        val visible = active && selected != false && focused && shown && intersects == true
        if (!visible && !first) return null
        first = false
        measured = visible
        return if (visible) "IN_VIEW" else "DRAW_ONLY"
    }
}

@Composable
internal fun rememberAnswerDrawCallback(owner: OutputTraceOwner?, afterDraw: () -> Unit): AnswerDrawCallback {
    if (owner == null) return AnswerDrawCallback(Modifier, afterDraw)
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val selected = LocalDrawProfile.current?.let { profile -> owner.profileUid?.let { it == profile } }
    val viewport = remember(owner, selected) { AnswerViewport() }
    val bounds = remember(viewport) {
        Modifier.onGloballyPositioned { coordinates ->
            viewport.intersects = coordinates.isAttached && !coordinates.boundsInWindow().isEmpty
        }
    }
    return AnswerDrawCallback(bounds) {
        afterDraw()
        val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val focused = view.hasWindowFocus()
        val shown = view.isShown
        viewport.observe(foreground, selected, focused, shown)?.let { observation ->
            if (observation == "IN_VIEW") RunDiagnostics.journal?.firstVisibleDraw(owner)
            val epoch = AppLogRecorder.operationCaptureEpoch() ?: return@let
            val fields = mapOf(
                "runId" to owner.runId,
                "invocationId" to owner.invocationId,
                "fence" to owner.fence,
                "stage" to observation,
                "profileSelected" to selected,
                "inViewport" to viewport.intersects,
                "resumed" to foreground,
                "focused" to focused,
                "shown" to shown,
                "presentationMeasured" to false
            )
            AppLogRecorder.recordCapturedEvent(epoch, "Agent", "ANSWER_DRAW", fields)
            if (observation == "IN_VIEW" && Build.VERSION.SDK_INT >= 29 && view.isHardwareAccelerated && view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.registerFrameCommitCallback {
                    AppLogRecorder.recordCapturedEvent(epoch, "Agent", "ANSWER_FRAME_COMMITTED", fields)
                }
            }
        }
    }
}
