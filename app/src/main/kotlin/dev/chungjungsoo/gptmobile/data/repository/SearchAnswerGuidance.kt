package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.agent.SubjectContext
import dev.chungjungsoo.gptmobile.data.agent.tool.PublicEventResearch
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract

/**
 * How the final writer should shape an answer from collected sources. This text is for
 * the writer only: helpers that check or map the evidence receive the packet without it.
 */
internal object SearchAnswerGuidance {
    // The app shows how each source was read. Repeating that in prose displaced the answer itself.
    private const val SOURCES = "Include the year in event dates when the evidence establishes it. Cite each factual table row. " +
        "Use inline Markdown links with numeric labels and exact supplied URLs for claims. Keep meaningful attribution in the sentence. Omit standalone publisher labels and closing source lists. " +
        "The app shows how many sources were found, which pages were opened and which are previews. " +
        "Do not describe previews, page reads, retained evidence, publisher counts or shared ownership in the answer. Summarize document coverage only if the report review instructions call for it. " +
        "State a limitation only when the sources conflict on, or cannot support, something the user asked. " +
        "Never call a claim independently verified unless the passages establish it.\n"

    private const val SHORT = "Answer directly in one to three sentences. Link the strongest supporting sources inline. " +
        "Omit unrelated details, technical codes and generic confidence labels. "

    // The reasoning switch alone changed nothing: a model with prepared sources wrote its answer after a handful
    // of hidden tokens. Naming the comparison gives that hidden step something to do.
    private const val WORK_THROUGH = "Before writing, work through the sources privately: note what each one establishes, compare their dates, figures and places, " +
        "decide which source supports each claim, and find what is still open or disputed. Keep that work out of the answer. "

    private const val VISUAL = "Prioritize clear presentation. Use a table for comparisons, a chart or graph for supported numeric patterns, a map for locations, or relevant images when these help. Use supported inline formats only. Never invent data or add action labels like View table or Save CSV. "
    private const val FACT_DEPTH = "For a short factual question, preserve the full supported event date (including year), age or other decisive quantities, and relevant cause or outcome. Lead with the answer; add distinct supported context appropriate to the intelligence level. Do not downgrade an established fact merely because a different source is incomplete. Never fill missing dates from publication dates. "

    private const val HIGH = "Lead with the direct answer. Then add one or two short paragraphs with the most relevant supported context, " +
        "such as dates, causes, earlier events and later findings. Cite each distinct finding. Leave out trivia and repetition. "

    private const val DEEP = "Lead with the direct answer. Then include the relevant background, chronology, later findings and disagreements " +
        "supported by the collected passages. Give specific dates and quantities, and cite distinct findings from different publishers where available. "

    private const val COMPREHENSIVE = "Distinguish initial reports, later findings and the final outcome. Recheck every limitation against all cited and uncited passages. " +
        "Prefer original statements plus independent follow-up reporting over repeated links to one report. Cover every part of the question supported by the sources. After the direct answer, explain documented background, " +
        "earlier events, chronology, contributing factors, later findings and uncertainties when supported. Include specific dates, quantities and source attribution. " +
        "Distinguish reported history from established causes. Cite each distinct finding, using different publishers where available, and respect explicit requests for brevity. " +
        "Preserve already supported material facts while adding genuinely new findings; do not replace relevant history with repetitive coverage. " +
        "Distinguish documented facts from reported allegations or theories, identify their sources, and use a table or timeline only when supported and useful. "

    /** A narrow search limits acquisition. It does not impose a short reply on its own. */
    fun forTurn(contract: SearchEvidenceContract, accepted: ResponseDetail?, capacity: Int = Int.MAX_VALUE): String {
        val task = contract.task
        if (SubjectContext.constrained(task)) return SOURCES
        val requested = ResponseDetail.from(task)
        val detail = requested.takeUnless { it == ResponseDetail.NORMAL } ?: accepted
        val effort = contract.effort
        if (effort == IntelligenceEffort.INSTANT && detail != ResponseDetail.DETAILED) {
            return SHORT + "Lead with the decisive supported fact and add the single most useful supporting detail if available. Skip optional background and headings, and stop when the question is answered. " + SOURCES
        }
        val layout = if (detail == ResponseDetail.CONCISE || capacity < 6_000) {
            ""
        } else {
            when (effort) {
                IntelligenceEffort.DEEP ->
                    "Lead with one bold finding. Use linked Fact | Detail rows only to compare short values. Explain disagreements in short paragraphs with citations. "
                IntelligenceEffort.PRO ->
                    "Start with the answer in a short paragraph. Write an executive brief. Use a # headline only for a longer report, without repeating the lead. " +
                        "Use ## headings for distinct findings and Date | Event rows only for several meaningful dates. Prefer prose for a single event. " +
                        "Keep comparison tables narrow and put long explanations in prose. Skip repeated summaries and generic confidence labels. "
                IntelligenceEffort.ULTRA ->
                    "Start with the answer in a short paragraph. Reserve a # headline for a longer report. Use short ## headings for distinct findings and uncertainties. Put background last. " +
                        "Choose Fact | Detail to compare short values or Date | Event for several meaningful dates. Prefer paragraphs for one event. Keep tables narrow and put long explanations in prose. " +
                        "Do not repeat the same findings in tables and prose. Skip generic confidence labels and introduce each visual subject in the relevant passage. "
                else -> ""
            }
        }
        if (contract.eventReactions && detail != ResponseDetail.CONCISE) {
            if (contract.publicDevelopment) {
                val scope = if (effort == IntelligenceEffort.ULTRA) {
                    "Build a reference article with a direct lead, dated developments, firsthand interviews, conflicting accounts, documented consequences and unresolved questions where supported. "
                } else {
                    "Compare the official account with independent reporting and firsthand accounts. Explain the practical consequences. "
                }
                return layout + scope + "Identify who said what and when. Describe concrete local effects and contrasting community views. " +
                    "Label speculation, include corrections, and never treat a few posts as a poll. " + SOURCES
            }
            val depth = if (effort == IntelligenceEffort.ULTRA) {
                "Build a reference article from independent reporting and primary material. Use short sections for the timeline, direct accounts, findings, public reaction and documented consequences where supported. " +
                    "Use a dated account of early warnings, rebuttals, confirmation, tributes and local impact. Preserve what each person knew then. Never claim someone was first without comparative evidence. "
            } else {
                "Summarize the strongest dated account alongside an independent response. Include a contemporaneous warning and any rebuttal when documented. Explain what changed for those affected. "
            }
            return layout + depth + PublicEventResearch.REACTIONS + " " + SOURCES
        }
        if ((contract.narrowLookup || contract.focusedFact) &&
            requested == ResponseDetail.NORMAL &&
            detail != ResponseDetail.CONCISE &&
            effort != null &&
            effort.rank >= IntelligenceEffort.MEDIUM.rank &&
            !Regex("""(?i)\b(table|timeline|chronology|compare|list)\b""").containsMatchIn(task)
        ) {
            val depth = when (effort) {
                IntelligenceEffort.MEDIUM -> "Give one useful piece of context."
                IntelligenceEffort.BALANCED -> "Check event and publication dates. Add only the most useful context."
                IntelligenceEffort.DEEP -> "Reconcile distinct accounts. Explain only material differences."
                IntelligenceEffort.PRO -> "Summarize the decisive finding and the scope of any primary-source review."
                else -> "Separate the initial event from the final investigation. Attribute each finding to its actual author. Make the evidence and limitations easy to scan."
            }
            return layout + "For this single fact use prose. No table, repeated headline, biography or generic confidence footer. " +
                "Start with a direct, respectful sentence. Keep the verified date, including year, and decisive quantities. " +
                "$depth Keep optional background brief. Place a citation beside each material claim. " + SOURCES
        }
        val editorial = effort == IntelligenceEffort.ULTRA && !contract.focusedFact && detail != ResponseDetail.CONCISE
        if (editorial) {
            return layout + workThrough(contract, capacity) + COMPREHENSIVE +
                "Build a reference article with a direct answer and context that explains why it matters. Use short headings. Link each finding to the exact article. Keep later findings ahead of biography. " +
                "For public figures, connect defining events to their significance. When supported, include a separate section on community perspectives. " +
                "Attribute each view inline. Include relevant public statements by friends or witnesses when supported. Label rumours and theories as unverified, trace their origin and include corrections. Distinguish interviews from forum posts. Never infer consensus or percentages from anecdotes. " +
                "Keep opinions out of factual findings. Skip empty sections, duplicate summaries and unsupported details. " + VISUAL + SOURCES
        }
        // A saved neutral preference can be an older turn or an automatic voice retry.
        // The primary writer owns its presentation. Do not add new length constraints.
        if (detail == ResponseDetail.NORMAL && effort == null) return SOURCES
        if (effort == IntelligenceEffort.MEDIUM && (detail == null || detail == ResponseDetail.NORMAL)) {
            return "Lead with the answer, explain the relevant background, and add a practical example or distinction when supported. " + SOURCES
        }
        if (detail == ResponseDetail.DETAILED && (effort == IntelligenceEffort.INSTANT || effort == IntelligenceEffort.FAST || effort == IntelligenceEffort.MEDIUM)) {
            return "Explain the requested details using the available evidence. Attribute each finding inline. " + SOURCES
        }
        val guidance = layout + forAnswer(contract.focusedFact, effort, detail)
        if (detail == ResponseDetail.CONCISE || contract.focusedFact) return guidance
        return workThrough(contract, capacity) + when (effort) {
            IntelligenceEffort.ULTRA -> "Compare the evidence behind each account. Explain changes over time and unresolved differences only when the passages support them. " + guidance
            IntelligenceEffort.PRO -> "Explain the practical consequences and material limitations of the findings. For public events, compare original accounts with independent reporting and documented community responses. Label speculation and include corrections. " + guidance
            else -> guidance
        }
    }

    /** In a small packet every character belongs to the sources. */
    private fun workThrough(contract: SearchEvidenceContract, capacity: Int): String =
        if (capacity >= 8_000 && !contract.focusedFact && (contract.effort == IntelligenceEffort.DEEP || contract.effort?.isProOrUltra == true)) WORK_THROUGH else ""

    fun forAnswer(focusedFact: Boolean, effort: IntelligenceEffort?, detail: ResponseDetail? = null): String {
        val shape = when {
            detail == ResponseDetail.CONCISE && effort != IntelligenceEffort.FAST -> SHORT
            effort == IntelligenceEffort.FAST && detail != ResponseDetail.DETAILED -> SHORT + "Add one useful supporting fact when available. "
            focusedFact && detail != ResponseDetail.DETAILED && (effort == null || effort == IntelligenceEffort.INSTANT) -> SHORT
            effort?.isProOrUltra == true -> COMPREHENSIVE
            effort == IntelligenceEffort.DEEP -> DEEP
            effort == IntelligenceEffort.BALANCED -> HIGH
            else -> return ""
        }
        val visual = !focusedFact &&
            detail != ResponseDetail.CONCISE &&
            (effort == IntelligenceEffort.BALANCED || effort == IntelligenceEffort.DEEP || effort?.isProOrUltra == true)
        return shape + (if (focusedFact && detail != ResponseDetail.CONCISE && (effort == IntelligenceEffort.DEEP || effort?.isProOrUltra == true)) FACT_DEPTH else "") + (if (visual) VISUAL else "") + SOURCES
    }
}
