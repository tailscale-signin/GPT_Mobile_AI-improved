package dev.chungjungsoo.gptmobile.data.research.delivery

/** A zero-inference terminal answer. Unread leads never become findings. */
internal object ResearchStatusReport {
    fun recoveryMessage(reason: String?): String? =
        when (reason) {
            "RESEARCH_FINISH_REQUESTED" -> "Collection ended at your request."
            "RESEARCH_DEADLINE_REACHED", "RESEARCH_COMPLETION_RESERVE_REACHED" -> "The accepted research time limit was reached."
            "RESEARCH_INTELLIGENCE_DISABLED", "RESEARCH_POLICY_DISABLED" -> "Research intelligence is disabled for this accepted task."
            "NO_ACQUISITION_PACKET" -> "Source collection did not save any evidence. Check the selected search tools, then resume collection."
            "NO_READABLE_SOURCES" -> "Check that a search tool is enabled and can reach the selected sources. Try a broader query or resume collection with another authorized source."
            "RESEARCH_ROOT_UNAVAILABLE", "RESEARCH_COMPLETION_ROOT_UNAVAILABLE", "RESEARCH_ROOT_STORAGE_UNAVAILABLE" ->
                "The app could not load this research task. Reopen it from Research history to check its saved progress before retrying."
            "RESEARCH_WORKER_PRICE_UNKNOWN" ->
                "The processing model has no verified price. Refresh model prices or select a priced or local profile in Processing."
            "RESEARCH_COMPLETION_PRICE_UNKNOWN", "RESEARCH_COMPLETION_PRICE_OVERFLOW" ->
                "The app could not verify the cost of writing or reviewing the report. Refresh model prices and check the writer and reviewer profiles."
            "RESEARCH_WORKER_UNAVAILABLE" -> "The processing profile is unavailable. Open Processing and choose Active chat or another available profile, then start a new research run."
            "RESEARCH_WRITER_UNAVAILABLE", "RESEARCH_ROLE_ROUTE_UNAVAILABLE" -> "The report writer is unavailable. Check Who answers and restore the selected profile before retrying."
            "RESEARCH_INDEPENDENT_REVIEWER_UNAVAILABLE" -> "This run requires independent review. Select an available reviewer with a different model."
            "RESEARCH_COMPLETION_BUDGET_UNFUNDED" -> "The budget cannot cover the final report. Check the research budget or choose a less expensive profile."
            "RESEARCH_COMPLETION_DEADLINE_UNFUNDED" -> "There is too little time left to write the report. Start a new run with a longer time limit."
            "RESEARCH_COMPLETION_CONTEXT_UNFUNDED" -> "The selected model cannot fit the task and the evidence. Choose a larger context window or narrow the question."
            "RESEARCH_PAGE_ATTEMPT_LIMIT" -> "The accepted page request limit was reached."
            "RESEARCH_CLOUD_PRICE_UNKNOWN", "RESEARCH_PRICE_CEILING_MISSING" ->
                "The app could not verify a price within the research budget. Refresh the model prices or set a current price for this profile."
            "RESEARCH_SEARCH_DISPATCH_LIMIT" -> "The search request limit was reached. Review the saved sources before starting a new run."
            "RESEARCH_CLOCK_RECONCILIATION_REQUIRED" -> "Check the device clock and reopen this task before resuming."
            "NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" -> "The cited passage did not support a number in the draft. The unsupported finding was withheld. Review the sources or retry writing."
            "RESEARCH_COMPLETION_BLOCKED" -> "Check the processing and writing profiles and the task limits before retrying."
            "RESEARCH_REMOTE_BUDGET_CONTRACT_UNAVAILABLE" -> "The connected service cannot account for this run. Choose the built-in reader or allow native fallback."
            "NO_WRITER_EVIDENCE" -> "The saved sources did not fit this report. Try a larger context window or focus the question."
            "QUESTION_EVIDENCE_EXCLUDED_BY_BUDGET" -> "The report could not fit all the evidence. Check the writer context before retrying."
            "QUESTION_EVIDENCE_UNCOVERED" -> "Some questions still need supporting passages. Continue collecting evidence to address them."
            "QUESTION_EVIDENCE_METADATA_REQUIRED" -> "Some sources need publication details. Continue collecting evidence for the unresolved questions."
            "RESEARCH_RETRY_WRITING_AVAILABLE" -> "Retry writing from the updated evidence."
            "SECTION_INCOMPLETE" -> "A section could not be completed. Retry writing to continue from saved sections."
            "CLAIM_DIRECTION_MISMATCH" -> "The draft reversed the meaning of a cited passage. Check the evidence before relying on that claim."
            "NUMERICAL_OUTCOME_UNIT_MISMATCH" -> "The cited measurement used a different unit. The value needs review."
            "CITATION_TARGET_MISMATCH" -> "A link did not match its cited source. Check the saved reference before using the claim."
            else -> null
        }

    fun explanation(reason: String): String =
        recoveryMessage(reason) ?: "Research could not produce a verified answer from the evidence retained for this task."

    fun render(packet: ResearchDeliveryPacket?, reason: String): String {
        val explanation = explanation(reason)
        if (packet?.studies?.isNotEmpty() == true) {
            val evidence = ResearchReportRepair.evidenceFallback("", packet, listOf(reason))
            return if (recoveryMessage(reason) == null) evidence else "$explanation\n\n$evidence"
        }
        if (packet == null || packet.unread.isEmpty() && packet.snapshot.sources.isEmpty()) {
            val progress = if (packet != null && packet.snapshot.phase != "No acquisition evidence retained" && packet.snapshot.searches == 0 && packet.snapshot.attempts == 0) {
                "No searches ran."
            } else {
                "No readable sources were saved."
            }
            return "# Research status\n\n$explanation\n\n$progress No verified conclusion is available."
        }
        val retained = ResearchDeliveryValidator.fallback(packet)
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
