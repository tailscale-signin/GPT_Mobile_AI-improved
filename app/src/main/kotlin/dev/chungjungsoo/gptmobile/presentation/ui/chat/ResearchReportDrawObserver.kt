package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.staticCompositionLocalOf
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner

/** The exact Markdown input that reached drawContent; model provenance is a separate observation. */
internal data class ResearchReportDrawObservation(val owner: OutputTraceOwner, val contentDigest: String) {
    fun matchesReport(messageId: Int, runId: String?, fence: Long, reportDigest: String?, historical: Boolean): Boolean =
        owner.origin != OutputOrigin.SYSTEM_ERROR &&
            owner.origin != OutputOrigin.PROGRESS_NOTICE &&
            !historical &&
            !reportDigest.isNullOrBlank() &&
            contentDigest == reportDigest &&
            owner.messageId == messageId &&
            owner.runId == runId &&
            owner.fence == fence
}

/** Functional delivery observation, independent of optional diagnostic collection. */
internal val LocalResearchReportDrawObserver = staticCompositionLocalOf<((ResearchReportDrawObservation) -> Unit)?> { null }
