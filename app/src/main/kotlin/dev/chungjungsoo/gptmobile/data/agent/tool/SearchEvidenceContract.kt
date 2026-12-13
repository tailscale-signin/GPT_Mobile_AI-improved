package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.diagnostics.SearchEvidenceReceipt
import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Task-sensitive acquisition requirements; semantic verification remains with the answer/review owner. */
internal data class SearchEvidenceContract(
    val task: String,
    val effort: IntelligenceEffort?,
    val pageLimit: Int,
    val sourceLimit: Int,
    val pageExcerptCharacters: Int,
    val minimumPageReads: Int,
    val requiresCorroboration: Boolean,
    val automaticReview: Boolean
) {
    companion object {
        fun resolve(task: String, policy: AdaptiveWebSearch?, initial: List<JsonObject>): SearchEvidenceContract {
            val effort = policy?.effort
            val deep = effort in setOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO)
            val focused = AuthoritativeSearchEvidence.focusedLookup(task)
            val explicit = AuthoritativeSearchEvidence.verificationRequested(task)
            val conflict = AuthoritativeSearchEvidence.conflicts(task, initial)
            val sufficient = AuthoritativeSearchEvidence.sufficient(task, initial)
            val broad = Regex("\\b(?:compare|comparison|research|investigate|analysis|analyze|analyse|alternatives|comprehensive)\\b", RegexOption.IGNORE_CASE).containsMatchIn(task)
            val target = when {
                sufficient && !explicit && !conflict && (!deep || focused) -> 0
                deep && broad -> if (effort == IntelligenceEffort.PRO) 3 else 2
                else -> 1
            }
            val usefulLimit = when (effort) {
                IntelligenceEffort.INSTANT -> 1
                IntelligenceEffort.FAST -> 2
                IntelligenceEffort.BALANCED -> 2
                IntelligenceEffort.DEEP -> 4
                IntelligenceEffort.PRO -> 8
                null -> 2
            }
            return SearchEvidenceContract(
                task,
                effort,
                minOf(policy?.pages ?: 2, usefulLimit),
                policy?.sources ?: 8,
                when (effort) {
                    IntelligenceEffort.DEEP -> 2400
                    IntelligenceEffort.PRO -> 3600
                    else -> 1600
                },
                target,
                explicit || conflict,
                deep
            )
        }

        /** Conservative publisher grouping. A count of groups is never a claim of independent reporting. */
        fun publisher(source: JsonObject): String? {
            val original = listOf("originalUrl", "syndicatedFrom", "canonicalUrl").firstNotNullOfOrNull { key -> host(source.text(key)) }
            val domain = original ?: host(source.text("url")) ?: return null
            val labels = domain.split('.')
            val sharedCountrySuffix = labels.takeLast(2).joinToString(".") in setOf("co.uk", "com.au", "co.nz", "co.jp", "co.in", "com.br", "com.mx", "com.cn")
            return labels.takeLast(if (sharedCountrySuffix) 3 else 2).joinToString(".")
        }

        private fun host(value: String): String? = runCatching {
            if (value.length > 2048) return@runCatching null
            val uri = URI(value)
            uri.host?.lowercase(Locale.ROOT)?.removeSuffix(".")?.takeIf { uri.scheme in setOf("https", "http") && uri.userInfo == null }
        }.getOrNull()

        private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.content.orEmpty()
    }

    fun shouldSeekCorroboration(sources: List<JsonObject>): Boolean =
        sources.isNotEmpty() &&
            (requiresCorroboration || automaticReview && !AuthoritativeSearchEvidence.sufficient(task, sources)) &&
            (AuthoritativeSearchEvidence.conflicts(task, sources) || sources.mapNotNull(::publisher).distinct().size < 2)

    fun assess(
        sources: List<JsonObject>,
        attemptedReads: Int = 0,
        verificationSearches: Int = 0,
        stopReason: String = "ACQUISITION_FINISHED"
    ): SearchEvidenceReceipt {
        val pages = sources.count { it.text("pageText").isNotBlank() }
        val publishers = sources.mapNotNull(::publisher).distinct().size
        val titleOnly = sources.count { it.text("snippet").isBlank() && it.text("pageText").isBlank() }
        val reasons = buildList {
            if (sources.isEmpty()) add("NO_SOURCES")
            if (pages < minimumPageReads) add("PAGE_EVIDENCE_MISSING")
            if (requiresCorroboration && publishers < 2) add("CORROBORATING_PUBLISHER_MISSING")
            if (AuthoritativeSearchEvidence.conflicts(task, sources)) add("SOURCE_CONFLICT_UNRESOLVED")
            if (sources.isNotEmpty() && titleOnly == sources.size) add("TITLE_ONLY_EVIDENCE")
        }
        return SearchEvidenceReceipt(
            if (sources.isEmpty()) {
                "BLOCKED"
            } else if (reasons.isEmpty()) {
                "EVIDENCE_READY_FOR_REVIEW"
            } else {
                "SOURCE_GAPS"
            },
            sources.size,
            publishers,
            titleOnly,
            attemptedReads,
            pages,
            minimumPageReads,
            verificationSearches,
            reasons,
            stopReason
        )
    }

    fun acquisitionReady(sources: List<JsonObject>): Boolean = assess(sources).unresolvedReasons.isEmpty()

    fun guidance(receipt: SearchEvidenceReceipt): String = buildString {
        append("Acquired evidence before context fitting: ").append(receipt.sourceCount).append(" URLs, ")
            .append(receipt.publisherCount).append(" publisher groups, ").append(receipt.pagesRead).append(" pages read. ")
        append("Different URLs and publisher groups do not establish independent reporting; check shared origins and syndication. ")
        append("Only use the source records retained below for answer claims. ")
        append("Check the passages supporting each relevant claim, event dates versus publication dates, and conflicting claims. ")
        if (receipt.unresolvedReasons.isNotEmpty()) {
            append("Unresolved acquisition limits: ").append(receipt.unresolvedReasons.joinToString()).append("; stop reason: ").append(receipt.completionReason).append(". ")
            append("State a relevant limitation when the retained evidence cannot support the requested fact; do not describe the answer as independently verified. ")
        }
        append("Acquisition completion is not factual verification.\n")
    }
}
