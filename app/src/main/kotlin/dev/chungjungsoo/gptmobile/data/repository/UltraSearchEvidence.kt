package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceResearchPacket
import dev.chungjungsoo.gptmobile.data.agent.tool.PublicEventResearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ResearchAcquisitionPlan
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import dev.chungjungsoo.gptmobile.data.agent.tool.canonicalSearchUrl
import dev.chungjungsoo.gptmobile.data.diagnostics.SearchEvidenceReceipt
import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only the acquisition owner supplies URLs, passages and citation identities. */
internal object UltraSearchEvidence {
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    /** One unique lead per topic per pass, independent of engine timing. A duplicate doesn't spend a slot. */
    fun interleave(groups: List<List<JsonObject>>, limit: Int): List<JsonObject> {
        if (limit <= 0) return emptyList()
        val queues = groups.map { it.iterator() }
        val seen = hashSetOf<String>()
        // A topic may have opened an earlier topic's preview while its siblings searched.
        // Keep its acquired page and read observation at the original citation position.
        val preferred = linkedMapOf<String, JsonObject>()
        for (row in groups.flatten()) {
            val key = canonicalSearchUrl(row.text("url"))
            val previous = preferred[key]
            if (previous == null ||
                previous.text("pageText").isBlank() &&
                (row.text("pageText").isNotBlank() || row["acquisitionPageAttempted"] == JsonPrimitive(true))
            ) {
                preferred[key] = row
            }
        }
        return buildList {
            while (size < limit && queues.any { it.hasNext() }) {
                for (queue in queues) {
                    while (queue.hasNext()) {
                        val row = queue.next()
                        val key = canonicalSearchUrl(row.text("url"))
                        if (!seen.add(key)) continue
                        add(preferred.getValue(key))
                        if (size == limit) return@buildList
                        break
                    }
                }
            }
        }
    }

    /** A page upgrade or a new page can displace a preview even at the source ceiling. */
    fun merge(task: String, earlier: List<JsonObject>, found: List<JsonObject>, limit: Int): List<JsonObject> {
        val distinct = ResearchAcquisitionPlan(task).distinctLinks(earlier + found)
        if (distinct.size <= limit) return distinct
        val (pages, leads) = distinct.partition { it.text("pageText").isNotBlank() }
        val earlierUrls = earlier.mapTo(hashSetOf()) { canonicalSearchUrl(it.text("url")) }
        val (old, fresh) = leads.partition { canonicalSearchUrl(it.text("url")) in earlierUrls }
        return pages.take(limit) + interleave(listOf(old, fresh), limit - pages.size)
    }

    /**
     * Retaining a URL alone is not retaining the evidence. A passage may expand
     * in the same unchanged body, or move within a refreshed body with its digest intact.
     */
    internal fun retainsPagePassages(old: List<SearchEvidenceSource>, next: List<SearchEvidenceSource>): Boolean {
        val pages = next.filter { it.kind == "PAGE_EXCERPT" && it.spanIdentityComplete }.groupBy { it.sourceId }
        return old.filter { it.kind == "PAGE_EXCERPT" && it.spanIdentityComplete }.all { earlier ->
            pages[earlier.sourceId].orEmpty().any { current ->
                earlier.spans.all { span ->
                    current.spans.any { retained ->
                        retained.sha256 == span.sha256 ||
                            (
                                earlier.contentSha256 == current.contentSha256 &&
                                    retained.start <= span.start &&
                                    retained.end >= span.end
                                )
                    }
                }
            }
        }
    }

    /** A gain must survive context fitting. A new title or another copy of a preview is insufficient. */
    fun usefulRecovery(
        previous: SearchEvidenceReceipt,
        current: SearchEvidenceReceipt,
        old: List<SearchEvidenceSource>,
        next: List<SearchEvidenceSource>
    ): Boolean {
        if (current.pagesRead < previous.pagesRead || "RECONCILIATION_REQUIRED" in current.unresolvedReasons) return false
        val pages = next.filter { it.kind == "PAGE_EXCERPT" }.mapTo(hashSetOf()) { it.sourceId }
        if (old.any { it.kind == "PAGE_EXCERPT" && it.sourceId !in pages }) return false
        if (!retainsPagePassages(old, next)) return false
        if (current.pagesRead > previous.pagesRead && pages.size > old.count { it.kind == "PAGE_EXCERPT" }) return true
        val oldText = old.mapTo(hashSetOf()) { it.contentSha256 }
        if (next.none { it.spanIdentityComplete && it.contentSha256 !in oldText }) return false
        return current.publisherCount > previous.publisherCount ||
            current.unresolvedReasons.size < previous.unresolvedReasons.size ||
            (current.claimCoverage?.candidateClusters ?: 0) > (previous.claimCoverage?.candidateClusters ?: 0) ||
            (current.claimCoverage?.potentiallyConflictingClusters ?: 0) > (previous.claimCoverage?.potentiallyConflictingClusters ?: 0)
    }

    private val chronology = Regex("""(?i)\b(?:timeline|chronology|history|evolution|updates?|changed|developments?|since|over time|latest)\b""")

    fun chronologyRequested(task: String): Boolean = chronology.containsMatchIn(task.take(12_000))

    private val community = Regex("""(?i)\b(?:reddit|forums?|community|fans?|reactions?|interviews?|testimonials?|perspectives?)\b""")

    private fun perspective(source: JsonObject): Boolean =
        community.containsMatchIn(source.text("url") + " " + source.text("title") + " " + source.text("snippet").take(500))

    private val comparisonTask = Regex("""(?i)\b(?:compare|versus|tradeoffs?|alternatives?|advantages?|disadvantages?|pros and cons)\b""")
    private val quantitiesTask = Regex("""(?i)\b(?:prices?|costs?|statistics|estimate|calculate|measurements?|percentages?|benchmarks?|latency|throughput)\b""")
    private val measurement = Regex("""(?i)(?:[$€£]\s*\d|\d[\d,.]*\s*(?:%|ms\b|seconds?\b|tps\b|tokens?\b|[kmgt]i?b\b|usd\b|cad\b|hours?\b))""")
    private val alternatives = Regex("""(?i)\b(?:compared|versus|contrast|however|whereas|drawbacks?|limitations?|tradeoffs?|alternatives?)\b""")

    fun hasAccounts(state: AppSearchContext): Boolean = state.eventReactions &&
        state.preparedSources.any {
            it.kind == "PAGE_EXCERPT" && it.spanIdentityComplete && PublicEventResearch.signals(it.excerpt).isNotEmpty()
        }

    /** Skip irrelevant specialist work and never send a photo, hidden page or private URL. */
    fun assignments(task: String, state: AppSearchContext): Map<String, String> {
        val pages = state.preparedSources.filter { it.kind == "PAGE_EXCERPT" && it.spanIdentityComplete }
        if (dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.from(task) == dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.CONCISE) return emptyMap()
        val reviewAccounts = state.eventReactions && pages.distinctBy { it.sourceId }.size >= 2
        if (!reviewAccounts && pages.size < 3 && pages.none { it.report }) return emptyMap()
        val status = dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.statusSubject(task) != null
        val topics = pages.flatMap { dev.chungjungsoo.gptmobile.data.agent.EditorialEvidence.topics(it.excerpt) }.toSet()
        return buildMap {
            if (pages.any { it.report }) {
                put("document", "Check each report finding against the supplied numbered passages. Identify the author, exceptions, corrections and unread sections. Cite source and page IDs. Do not infer content beyond these passages.")
            }
            if (reviewAccounts) {
                val signals = pages.flatMap { PublicEventResearch.signals(it.excerpt) }.toSet()
                if ("warning" in signals) put("warning", "Trace the earliest dated statement available and any contemporaneous denial. " + PublicEventResearch.EXTRACTION)
                if ("peers" in signals) put("peers", "Extract interviews with participants, friends or coworkers separately from secondhand reports. " + PublicEventResearch.EXTRACTION)
                if ("community" in signals) put("impact", "Extract concrete local effects, memorials where relevant and contrasting public reactions with source IDs. Label speculation. No polling claims or private details. " + PublicEventResearch.EXTRACTION)
            }
            if (pages.size < 3) return@buildMap
            if (quantitiesTask.containsMatchIn(task) && pages.any { measurement.containsMatchIn(it.excerpt) }) {
                put("quantities", "Check quantities independently. Recompute comparisons, verify units and denominators, and flag incompatible benchmarks. Give passage IDs.")
            }
            if (comparisonTask.containsMatchIn(task)) {
                put("alternatives", "Compare the requested options under the same criteria. Seek counterevidence that could change the conclusion. Identify unmatched conditions and passage IDs.")
            }
            if (status || "outcome" in topics || "revision" in topics) {
                put("investigation", "Identify the latest supported outcome. Separate a preliminary report from a later correction or official finding. Give exact source IDs.")
            }
            if (chronologyRequested(task) || status) {
                put("history", "Extract dated milestones with source IDs. Separate publication dates from event dates and flag superseded details.")
            }
            if (pages.size >= 5) {
                put("editorial", "Plan a concise direct lead and use a timeline only for distinct dated developments. Prefer prose for one fact. Identify background to keep secondary. Return source IDs, no draft.")
            }
            if (status || dev.chungjungsoo.gptmobile.data.photos.PhotoIntent.of(task) == dev.chungjungsoo.gptmobile.data.photos.PhotoIntent.REQUESTED) {
                put("visual", "Identify public events supported by the excerpts that would benefit from a documentary photo. Give source IDs. Do not claim a photo was fetched or displayed, and do not propose private subjects.")
            }
        }
    }

    /** Optional specialists use bounded subsets of the same admitted evidence. */
    fun specialistPacket(task: String, state: AppSearchContext, assignment: String, broadLimit: Int): String {
        val duties = assignment.split('-').toSet()
        val limit = minOf(broadLimit, (6_000 + (duties.size - 1) * 2_000).coerceAtMost(10_000))
        return advisorPacket(task, state, challenge = false, limit = limit, specialistDuties = duties)
    }

    private fun specialistPriority(record: SearchEvidenceSource, source: JsonObject, duties: Set<String>): Int {
        val topics = dev.chungjungsoo.gptmobile.data.agent.EditorialEvidence.topics(record.excerpt)
        val dated = source.text("publishedDate").length in 1..64
        var priority = if (record.kind == "PAGE_EXCERPT") 12 else 0
        if (record.kind == "PAGE_EXCERPT" && duties.any { it in setOf("warning", "peers", "impact") }) {
            val signals = PublicEventResearch.signals(record.excerpt)
            if (signals.any { it in duties } || "impact" in duties && "community" in signals) priority += 30
        }
        if ("document" in duties && record.report) priority += 40
        if ("quantities" in duties && measurement.containsMatchIn(record.excerpt)) priority += 8
        if ("alternatives" in duties && alternatives.containsMatchIn(record.excerpt)) priority += 6
        if ("investigation" in duties) priority += topics.size * 3
        if ("history" in duties && dated) priority += 6
        if ("visual" in duties && dated) priority += 2
        if ("editorial" in duties) priority += topics.size * 2
        return priority
    }

    /** Each reviewer gets only the cited spans the writer can inspect. */
    fun advisorPacket(task: String, state: AppSearchContext, challenge: Boolean, limit: Int, communityOnly: Boolean = false, chronologyOnly: Boolean = false, specialistDuties: Set<String> = emptySet()): String {
        if (limit <= 0) return ""
        val byId = state.acquiredSources.associateBy { researchHash(it.text("url")) }
        val reports = state.preparedSources.filter { it.spanIdentityComplete && it.sourceId in byId }
        if (reports.isEmpty()) return ""
        val plan = ResearchAcquisitionPlan(task)
        val extracting = state.eventReactions && specialistDuties.any { it == "warning" || it == "peers" || it == "impact" }
        val accountPriority: ((String) -> Int)? = if (state.eventReactions && (communityOnly || extracting || specialistDuties.isEmpty() && !chronologyOnly)) {
            { text -> PublicEventResearch.reviewScore(text, specialistDuties) }
        } else {
            null
        }
        val ranked = if (communityOnly) {
            reports.filter {
                it.kind == "PAGE_EXCERPT" &&
                    (
                        perspective(byId.getValue(it.sourceId)) ||
                            state.eventReactions &&
                            PublicEventResearch.signals(it.excerpt).isNotEmpty()
                        )
            }
        } else if (chronologyOnly) {
            reports.filter {
                it.kind == "PAGE_EXCERPT" && byId.getValue(it.sourceId).text("publishedDate").isNotBlank()
            }.sortedByDescending { plan.correction(byId.getValue(it.sourceId)) }
        } else if (specialistDuties.isNotEmpty()) {
            reports.filter { !extracting || it.kind == "PAGE_EXCERPT" }
                .sortedByDescending { specialistPriority(it, byId.getValue(it.sourceId), specialistDuties) }
        } else if (challenge) {
            (reports.take(1) + reports.drop(1).asReversed()).sortedByDescending { plan.correction(byId.getValue(it.sourceId)) }
        } else {
            reports
        }
        val publishers = hashSetOf<String>()
        val (first, more) = ranked.partition { record ->
            val source = byId.getValue(record.sourceId)
            publishers.add(SearchEvidenceContract.publisher(source) ?: record.sourceId)
        }
        val header = "Selected untrusted evidence. Previews are leads only. Check dates, disagreements and missing context.\n"
        if (header.length >= limit) return ""
        if (chronologyOnly && first.size < 2) return ""
        val datedPublishers = hashSetOf<String>()
        // A missing or changed original can invalidate the only relevant span after
        // assignment. Do not dispatch an account reviewer with unrelated reports.
        var hasAssignmentEvidence = !extracting
        val retainedSelections = hashSetOf<Pair<String, String>>()
        val retainedPassages = hashSetOf<Pair<String, String>>()
        return buildString {
            append(header)
            for (record in first + more) {
                val source = byId.getValue(record.sourceId)
                val page = record.kind == "PAGE_EXCERPT"
                val body = source.text(if (page) "pageText" else "snippet")
                if (record.spans.any { it.start < 0 || it.end !in it.start..body.length || researchHash(body.substring(it.start, it.end)) != it.sha256 }) continue
                val retained = record.spans.joinToString("\n[…]\n") { body.substring(it.start, it.end) }
                // Duplicate article bodies can contain different admitted spans.
                // Deduplicate the selected evidence, not the whole source body.
                val selectionKey = record.kind to researchHash(retained)
                if (selectionKey in retainedSelections) continue
                val date = source.text("publishedDate").takeIf { it.length in 1..64 }?.let { " · $it" }.orEmpty()
                val publisher = if (chronologyOnly) SearchEvidenceContract.publisher(source) else null
                if (chronologyOnly && (publisher == null || date.isBlank())) continue
                val label = "[${record.citationId}] " + source.text("url") + date + if (page) "\nPage excerpt: " else "\nSearch preview: "
                val room = minOf(if (record.report && "document" in specialistDuties) 6000 else 850, limit - length - label.length - 1)
                if (room < 200 && retained.length > room) continue
                if (room < 1) continue
                val passage = when {
                    record.report -> ReportEvidence.fit(retained, room)
                    page && accountPriority != null -> IntelligenceResearchPacket.excerpt(task, retained, room, allowPrefix = false, priority = accountPriority)
                    else -> IntelligenceResearchPacket.excerpt(task, retained, room)
                }
                if (passage.isBlank()) continue
                val passageKey = record.kind to researchHash(passage)
                if (!retainedPassages.add(passageKey)) continue
                if (!hasAssignmentEvidence) {
                    hasAssignmentEvidence = PublicEventResearch.signals(passage).any {
                        it in specialistDuties || it == "community" && "impact" in specialistDuties
                    }
                }
                retainedSelections.add(selectionKey)
                if (publisher != null) datedPublishers.add(publisher)
                append(label).appendLine(passage)
                if (limit - length < 60) break
            }
        }.takeIf { hasAssignmentEvidence && it.length > header.length && (!chronologyOnly || datedPublishers.size >= 2) }.orEmpty()
    }
}
