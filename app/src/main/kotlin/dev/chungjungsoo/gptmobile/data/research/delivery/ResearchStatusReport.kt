package dev.chungjungsoo.gptmobile.data.research.delivery

/** A zero-inference terminal answer. Unread leads never become findings. */
internal object ResearchStatusReport {
    fun render(packet: ResearchDeliveryPacket?, reason: String): String {
        if (packet?.studies?.isNotEmpty() == true) return ResearchReportRepair.evidenceFallback("", packet, listOf(reason))
        val explanation = when (reason) {
            "RESEARCH_FINISH_REQUESTED" -> "Collection ended at your request."
            "RESEARCH_DEADLINE_REACHED", "RESEARCH_COMPLETION_RESERVE_REACHED" -> "The accepted research time limit was reached."
            "RESEARCH_INTELLIGENCE_DISABLED" -> "Research intelligence is disabled for this accepted task."
            "RESEARCH_WRITER_UNAVAILABLE", "RESEARCH_ROLE_ROUTE_UNAVAILABLE" -> "The accepted report writer is unavailable. No substitute model was selected."
            "RESEARCH_PAGE_ATTEMPT_LIMIT" -> "The accepted page request limit was reached."
            "RESEARCH_CLOUD_PRICE_UNKNOWN" -> "A reliable cloud price was unavailable, so the request could not be admitted."
            else -> "Research could not produce a verified answer from the evidence retained for this task."
        }
        val retained = packet?.let(ResearchDeliveryValidator::fallback).orEmpty()
        return buildString {
            append("# Research status\n\n")
            append(explanation)
            append(" No verified conclusion is available.\n\n")
            if (retained.isNotBlank()) append(retained).append("\n\n")
            append("## What remains\n\n")
            append("Source collection, evidence checks or report delivery remain incomplete. Saved sources and checkpoints can be reviewed from this research task. Resume only the unfinished work after resolving its blocker; the accepted limits and prior charges remain in effect.")
        }.take(120_000)
    }
}
