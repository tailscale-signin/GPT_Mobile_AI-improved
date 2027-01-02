package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AdaptiveIntelligenceController
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy
import dev.chungjungsoo.gptmobile.data.agent.StatusAnswerPolicy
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
    val automaticReview: Boolean,
    /** The user asked this turn to save searches. */
    val conserve: Boolean = false,
    val eventReactions: Boolean = false
) {
    companion object {
        fun resolve(task: String, policy: AdaptiveWebSearch?, initial: List<JsonObject>): SearchEvidenceContract {
            val effort = policy?.effort
            val deep = effort in setOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)
            val pro = effort?.isProOrUltra == true
            val material = pro && materialClaim.containsMatchIn(task)
            val focused = AuthoritativeSearchEvidence.focusedLookup(task)
            val explicit = AuthoritativeSearchEvidence.verificationRequested(task)
            val conflict = AuthoritativeSearchEvidence.conflicts(task, initial)
            val sufficient = AuthoritativeSearchEvidence.sufficient(task, initial)
            val corroboratedLookup = focused &&
                !explicit &&
                !conflict &&
                AuthoritativeSearchEvidence.corroboratedStatus(task, initial) != null
            val broad = Regex("\\b(?:compare|comparison|research|investigate|analysis|analyze|analyse|alternatives|comprehensive)\\b", RegexOption.IGNORE_CASE).containsMatchIn(task)
            val discover = effort in setOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA) &&
                ClaimEvidenceGraph.directions(task).isNotEmpty()
            val elevated = Regex("""(?i)\b(?:dosage|contraindication|treatment|medical|legal|financial|investment)\b""").containsMatchIn(task)
            val target = when {
                effort == IntelligenceEffort.INSTANT -> if (sufficient && !explicit && !conflict && !elevated) 0 else 1
                // A High answer about an event reads a second page for its background.
                discover && !broad -> if (deep || focused) 2 else 1
                elevated && !deep -> 1
                effort == IntelligenceEffort.FAST && dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.atomicLookup(task) -> 1
                effort == IntelligenceEffort.MEDIUM && IntelligenceExecutionPolicy.atomicLookup(task) -> 2
                corroboratedLookup -> 0
                deep && broad -> if (pro) 3 else 2
                material || deep && (explicit || conflict) -> if (pro) 2 else 1
                sufficient && !explicit && !conflict && (!deep || focused) -> 0
                effort == IntelligenceEffort.BALANCED && broad -> 2
                else -> 1
            }
            val usefulLimit = effort?.budget?.pages ?: 2
            return SearchEvidenceContract(
                task,
                effort,
                minOf(policy?.pages ?: 2, usefulLimit),
                policy?.sources ?: 5,
                if (dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.briefLookup(task) &&
                    !explicit &&
                    !conflict &&
                    !AuthoritativeSearchEvidence.contextual(effort, task)
                ) {
                    2400
                } else {
                    when (effort) {
                        IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> 2400
                        IntelligenceEffort.DEEP -> 6000
                        IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 20000
                        else -> 1600
                    }
                },
                maxOf(target, if (PrimaryReport.wantsAll(task)) 0 else requestedCount(task, pageCount)),
                pro && discover || elevated || !corroboratedLookup && (explicit || conflict || material || deep && broad),
                discover || elevated || conflict || explicit || !corroboratedLookup && (deep || effort == IntelligenceEffort.BALANCED || effort == IntelligenceEffort.FAST && (explicit || conflict)),
                policy?.rules?.conserve == true,
                eventReactions = pro &&
                    policy.searchAllowed &&
                    policy.pagesAllowed &&
                    !policy.rules.conserve &&
                    policy.rules.publicQuery == null &&
                    policy.rules.allowedLinks == null &&
                    policy.answerDetail != dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.CONCISE &&
                    dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.from(task) != dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.CONCISE &&
                    !dev.chungjungsoo.gptmobile.data.agent.SubjectContext.constrained(task) &&
                    (
                        PublicEventResearch.relevant(task, IntelligenceExecutionPolicy.statusSubject(task), initial) ||
                            initial.isEmpty() &&
                            ClaimEvidenceGraph.researchable(task) &&
                            PublicEventResearch.isDevelopment(task)
                        )
            )
        }

        private val pageCount = Regex("""(?i)\b(\d{1,4})\s+(?:(?:independent|different|distinct|separate)\s+)?pages?\b""")
        private val sourceCount = Regex("""(?i)\b(\d{1,4})\s+(?:(?:independent|different|distinct|separate)\s+)?(?:sources?|publishers?|articles?|papers?)\b""")
        private val independentCount = Regex("""(?i)\b(\d{1,4})\s+(?:independent|different|separate)\s+(?:sources?|publishers?)\b""")
        private fun requestedCount(task: String, pattern: Regex) =
            pattern.findAll(task.take(4000).replace(Regex("""(?i)\btwo\b"""), "2")).maxOfOrNull { it.groupValues[1].toInt() } ?: 0

        fun needsSecondPublisher(task: String, sources: List<JsonObject>): Boolean =
            requestedCount(task, sourceCount) >= 2 ||
                AuthoritativeSearchEvidence.verificationRequested(task) ||
                AuthoritativeSearchEvidence.conflicts(task, sources)

        private val materialClaim = Regex("""(?i)\b(?:dead|die|died|alive|passed away|death|disputed|controversial|retracted|safety|recall|medical|treatment|dosage|legal|financial|investment|election)\b""")

        /** Collapse wire copies across query variants as well as within one search.
         * Preserve distinct or conflicting reports even when they share a topic. */
        fun distinctEvidence(task: String, sources: List<JsonObject>): List<JsonObject> {
            // Keep the original discovery position but upgrade a preview to
            // its fetched page. Never splice one URL's text into another URL.
            val urls = linkedMapOf<String, JsonObject>()
            fun quality(source: JsonObject): Int = when {
                source.text("pageText").isNotBlank() -> 2
                source.text("snippet").isNotBlank() -> 1
                else -> 0
            }
            for (source in sources) {
                val key = canonicalSearchUrl(source.text("url"))
                val prior = urls[key]
                if (prior == null || quality(source) > quality(prior)) urls[key] = source
            }
            val reports = mutableListOf<Pair<JsonObject, SnippetFingerprint>>()
            val comparison = SearchMergePolicy()
            for (source in urls.values) {
                val snippet = source.text("snippet")
                val fingerprint = SnippetFingerprint.create(snippet, source.text("title"), source.text("publishedDate").ifBlank { null })
                if (reports.any { (other, prior) ->
                        val passage = source.text("pageText")
                        val priorPassage = other.text("pageText")
                        val duplicate = if (passage.isNotBlank() || priorPassage.isNotBlank()) {
                            // Matching previews cannot erase divergent retrieved text.
                            passage.length >= 80 && passage.equals(priorPassage, ignoreCase = true)
                        } else {
                            snippet.length >= 80 &&
                                snippet.equals(other.text("snippet"), ignoreCase = true) ||
                                !fingerprint.truncated &&
                                !prior.truncated &&
                                fingerprint.match(prior, comparison) != null
                        }
                        duplicate && !AuthoritativeSearchEvidence.conflicts(task, listOf(other, source))
                    }
                ) {
                    continue
                }
                reports += source to fingerprint
            }
            return reports.map { it.first }
        }

        /** Titles alone and duplicate reports cannot satisfy substantive coverage. */
        fun substantiveEvidence(task: String, sources: List<JsonObject>): List<JsonObject> =
            distinctEvidence(task, sources).filter { it.text("snippet").isNotBlank() || it.text("pageText").isNotBlank() }

        // Android installs the OkHttp suffix database without opening it at startup.
        // Portable workers without that database retain a conservative fallback.
        @Volatile internal var registrableDomain: ((String) -> String?)? = null

        /** Conservative publisher grouping. A count of groups is never a claim of independent reporting. */
        fun publisher(source: JsonObject): String? {
            val original = listOf("originalUrl", "syndicatedFrom", "canonicalUrl").firstNotNullOfOrNull { key -> host(source.text(key)) }
            val domain = original ?: host(source.text("url")) ?: return null
            registrableDomain?.invoke(domain)?.let { return it }
            if (domain.contains(':') || domain.all { it.isDigit() || it == '.' }) return domain
            val labels = domain.split('.')
            val sharedCountrySuffix = labels.last().length == 2 && labels.getOrNull(labels.lastIndex - 1) in setOf("ac", "co", "com", "edu", "gov", "net", "org")
            return labels.takeLast(if (sharedCountrySuffix) 3 else 2).joinToString(".")
        }

        private fun host(value: String): String? = runCatching {
            if (value.length > 2048) return@runCatching null
            val uri = URI(value)
            uri.host?.lowercase(Locale.ROOT)?.removeSuffix(".")?.takeIf { uri.scheme in setOf("https", "http") && uri.userInfo == null }
        }.getOrNull()

        private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    }

    val requestedSources = requestedCount(task, sourceCount)
    val requestedPublishers = requestedCount(task, independentCount)

    // Scope and answer length are separate. A one-fact question can merit a page check
    // and a reviewer even when no additional research topics are useful.
    private val demand = AdaptiveIntelligenceController.classify(task)
    private val status = IntelligenceExecutionPolicy.atomicLookup(task)
    val narrowLookup = effort != null &&
        !AuthoritativeSearchEvidence.verificationRequested(task) &&
        requestedSources == 0 &&
        requestedPublishers == 0 &&
        requestedCount(task, pageCount) == 0 &&
        !demand.explicitDepth &&
        !demand.ambiguous &&
        demand.objectives == 1 &&
        (status || demand.simple && (IntelligenceExecutionPolicy.briefLookup(task) || AuthoritativeSearchEvidence.focusedLookup(task)))

    // A soft ceiling only for optional acquisition. Explicit scope, contradictory
    // reports, missing required evidence and higher-risk work retain their budgets.
    val lookup = effort?.takeIf { narrowLookup }?.let { AdaptiveIntelligenceController.lookupWindow(it.name) }

    fun enoughLeads(sources: List<JsonObject>): Boolean {
        if (!narrowLookup || sources.size < 2 || AuthoritativeSearchEvidence.conflicts(task, sources)) return false
        val origins = mutableSetOf<String>()
        val texts = mutableSetOf<Set<String>>()
        for (source in sources.take(100)) {
            val origin = publisher(source) ?: continue
            if (origin in origins || !AuthoritativeSearchEvidence.sufficient(task, listOf(source))) continue
            val words = PassageSelection.words(source.text("snippet"))
            if (words.size < 4 || !texts.add(words)) continue
            origins.add(origin)
            if (origins.size >= 2) return true
        }
        return false
    }

    /** Only passages from different publishers can end the optional reading wave.
     * A title, even one from a preferred publisher, cannot stand in for the page. */
    fun enoughForAnswer(sources: List<JsonObject>): Boolean {
        if (!narrowLookup || !acquisitionReady(sources)) return false
        val pages = sources.filter { it.text("pageText").isNotBlank() }
        if (pages.size < 2 || ResearchAcquisitionPlan(task).allDatedPagesStale(pages)) return false
        val passages = pages.map { page ->
            JsonObject(page + mapOf("title" to JsonPrimitive(""), "snippet" to page.getValue("pageText")))
        }
        if (status || AuthoritativeSearchEvidence.preferredDomains(task).isNotEmpty()) return enoughLeads(passages)
        return AuthoritativeSearchEvidence.reusable(task, distinctEvidence(task, passages))
    }

    val focusedFact = IntelligenceExecutionPolicy.briefLookup(task) &&
        !AuthoritativeSearchEvidence.verificationRequested(task) &&
        requestedSources == 0 &&
        requestedPublishers == 0 &&
        !AuthoritativeSearchEvidence.contextual(effort, task)
    val publicDevelopment = eventReactions && PublicEventResearch.isDevelopment(task)
    val discoveryDirections: List<String> = when {
        publicDevelopment -> PublicEventResearch.developmentTopics(task, effort == IntelligenceEffort.ULTRA, ClaimEvidenceGraph.directions(task))
        eventReactions -> PublicEventResearch.topics(effort == IntelligenceEffort.ULTRA)
        focusedFact -> emptyList()
        narrowLookup && status -> SearchTopicPlan.statusTopics(if (conserve && effort == IntelligenceEffort.ULTRA) IntelligenceEffort.PRO else effort)
        narrowLookup -> if (effort != null && effort.rank > IntelligenceEffort.FAST.rank) SearchTopicPlan.factTopics(effort) else emptyList()
        else -> when (effort) {
            IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> {
                val topics = SearchTopicPlan.researchTopics(task, ProResearchPresentation.directions(task, ClaimEvidenceGraph.directions(task)))
                val ultra = effort == IntelligenceEffort.ULTRA && !conserve
                if (ultra) SearchTopicPlan.editorialTopics(task, topics) else topics
            }
            IntelligenceEffort.DEEP -> SearchTopicPlan.researchTopics(task, ClaimEvidenceGraph.directions(task)).take(3)
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> ClaimEvidenceGraph.directions(task).take(1)
            else -> emptyList()
        }
    }

    /**
     * Different searches that Extra High, PRO and Ultra still owe this request. Two agreeing previews
     * settle one fact, but they cannot show what the other publishers reported.
     */
    val distinctSearches: Int = if (conserve) 0 else minOf(SearchTopicPlan.target(effort), discoveryDirections.size)

    fun shouldSeekCorroboration(sources: List<JsonObject>): Boolean =
        sources.isNotEmpty() &&
            (requiresCorroboration || automaticReview && !AuthoritativeSearchEvidence.sufficient(task, sources)) &&
            (AuthoritativeSearchEvidence.conflicts(task, sources) || supportedPublishers(sources) < 2)

    /** Discovery titles are leads, not substantive source coverage. Use the
     * same deduplicated evidence set for expansion and final assessment. */
    private fun substantiveEvidence(sources: List<JsonObject>): List<JsonObject> = substantiveEvidence(task, sources)

    private fun supportedPublishers(sources: List<JsonObject>): Int = substantiveEvidence(sources)
        .mapNotNull(::publisher).distinct().size

    fun assess(
        sources: List<JsonObject>,
        attemptedReads: Int = 0,
        verificationSearches: Int = 0,
        stopReason: String = "ACQUISITION_FINISHED"
    ): SearchEvidenceReceipt {
        val pages = sources.count { it.text("pageText").isNotBlank() }
        val distinctPages = distinctEvidence(task, sources.filter { it.text("pageText").isNotBlank() }).size
        val publishers = sources.mapNotNull(::publisher).distinct().size
        val titleOnly = sources.count { it.text("snippet").isBlank() && it.text("pageText").isBlank() }
        val reasons = buildList {
            if (sources.isEmpty()) add("NO_SOURCES")
            if (distinctPages < minimumPageReads) add("PAGE_EVIDENCE_MISSING")
            if (requestedSources > 0 &&
                substantiveEvidence(sources).size < requestedSources
            ) {
                add("REQUESTED_SOURCE_COUNT_UNMET")
            }
            if (requestedPublishers > 0 && supportedPublishers(sources) < requestedPublishers) add("CORROBORATING_PUBLISHER_MISSING")
            if (effort == IntelligenceEffort.INSTANT && distinctPages > 0 && !InstantSourceSelection.enough(task, sources)) {
                add("RELEVANT_PAGE_EVIDENCE_MISSING")
            }
            if (requiresCorroboration && requestedPublishers < 2 && supportedPublishers(sources) < 2) add("CORROBORATING_PUBLISHER_MISSING")
            if (requiresCorroboration &&
                minimumPageReads >= 2 &&
                supportedPublishers(sources.filter { it.text("pageText").isNotBlank() }) < 2
            ) {
                add("INDEPENDENT_PAGE_EVIDENCE_MISSING")
            }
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

    /** Retained previews can settle the lead without satisfying this run's discovery objective. */
    fun shouldExpandSearch(sources: List<JsonObject>, reusedEvidence: Boolean, reusedDiscovery: Boolean): Boolean =
        shouldSeekCorroboration(sources) ||
            requestedSources > 0 &&
            substantiveEvidence(sources).size < requestedSources ||
            requestedPublishers > 0 &&
            supportedPublishers(sources) < requestedPublishers ||
            discoveryDirections.isNotEmpty() &&
            !reusedDiscovery &&
            (reusedEvidence || !acquisitionReady(sources))

    fun acquisitionReady(sources: List<JsonObject>): Boolean = assess(sources).unresolvedReasons.isEmpty()

    fun guidance(receipt: SearchEvidenceReceipt): String = buildString {
        if (!focusedFact && !narrowLookup && effort?.isProOrUltra == true) append(ProResearchPresentation.guidance(task))
        if (IntelligenceExecutionPolicy.atomicLookup(task)) {
            append(StatusAnswerPolicy(System.currentTimeMillis()).guidance).append(' ')
            append("Lead with the direct answer in a short paragraph. Include only distinct, relevant context. Cite each source once near its claim. Avoid repeated links, long biographies and duplicate source lists. ")
            append("Identify the exact fact in dispute. A disagreement about a secondary detail does not invalidate a supported answer. Omit unnecessary disputed details. ")
        } else if (narrowLookup) {
            append("Answer the single question directly. Include the applicable date or unit and cite its supporting passage. ")
        } else if (discoveryDirections.isNotEmpty() && ClaimEvidenceGraph.directions(task).isNotEmpty()) {
            append("Lead with the direct answer. Develop all material, distinct findings supported by the retained passages. Include documented prior history, dated events, relevant symptoms or conditions, later investigations, corrections, consequences and remaining questions when applicable. Attribute reported claims to their sources. Separate observed history from proven causes. Do not infer warning signs or causation from a later outcome. Respect explicit brevity. Never count syndicated versions, translations or the same statement as independent confirmation. ")
        }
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

/** Keep quick lookups narrow. A specific comparison or a conflict may use a second
 * publisher from authorized results, without adding page slots or extending the deadline.
 */
internal object InstantSourceSelection {
    private val news = Regex("""(?i)\b(?:news|breaking|today|latest|died|dead|alive|election)\b""")
    private val newsHosts = setOf("reuters.com", "apnews.com", "bbc.com", "cbc.ca")
    private val terms = Regex("""[\p{L}\p{N}]{3,}""")
    private val stop = setOf("what", "when", "where", "which", "how", "why", "the", "and", "for", "does", "is", "are", "about", "latest", "current", "today", "verify", "whether")

    fun host(source: JsonObject): String? = runCatching {
        val uri = URI((source["url"] as? JsonPrimitive)?.content.orEmpty())
        uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.removeSuffix(".")
            ?.takeIf { uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && uri.userInfo == null }
    }.getOrNull()

    fun enough(task: String, sources: List<JsonObject>): Boolean {
        val query = terms.findAll(task.lowercase(Locale.ROOT)).map { it.value }.filterNot { it in stop }.toSet()
        if (query.isEmpty() || AuthoritativeSearchEvidence.conflicts(task, sources)) return false
        return sources.any { source ->
            val page = (source["pageText"] as? JsonPrimitive)?.content.orEmpty()
            if (AuthoritativeSearchEvidence.focusedLookup(task)) {
                return@any AuthoritativeSearchEvidence.sufficient(task, listOf(JsonObject(source + ("snippet" to JsonPrimitive(page)))))
            }
            val words = terms.findAll(page.lowercase(Locale.ROOT)).map { it.value }.toSet()
            page.length >= 40 && query.count { it in words } >= minOf(2, query.size)
        }
    }

    fun select(task: String, sources: List<JsonObject>, pagePairPolicy: AdaptiveWebSearch? = null): List<JsonObject> {
        val query = terms.findAll(task.lowercase(Locale.ROOT)).map { it.value }.filterNot { it in stop }.toSet()
        val official = AuthoritativeSearchEvidence.preferredDomains(task)
        fun matches(host: String, domain: String) = host == domain || host.endsWith(".$domain")
        fun score(source: JsonObject): Int {
            val host = host(source) ?: return Int.MIN_VALUE
            val text = listOf("title", "snippet").joinToString(" ") { (source[it] as? JsonPrimitive)?.content.orEmpty() }
            val words = terms.findAll(text.lowercase(Locale.ROOT)).map { it.value }.toSet()
            val relevance = query.count { it in words }
            if (relevance == 0 && query.isNotEmpty()) return 0
            val authority = when {
                official.any { matches(host, it) } -> 30
                news.containsMatchIn(task) && newsHosts.any { matches(host, it) } -> 25
                matches(host, "wikipedia.org") && !news.containsMatchIn(task) -> 20
                else -> 0
            }
            return relevance * 10 + authority + if (text.length >= 64) 2 else 0
        }
        val ranked = sources.take(100).filter { host(it) != null }.sortedByDescending(::score)
        val selected = ranked.firstOrNull() ?: return emptyList()
        val primary = ranked.filter { host(it) == host(selected) }
        val requiredSecond = SearchEvidenceContract.needsSecondPublisher(task, ranked)
        // Keep the single-publisher default when the primary preview is already
        // sufficient. A missing page may instead use one existing backup lead.
        val optionalSecond = if (pagePairPolicy?.instant == true &&
            !pagePairPolicy.rules.conserve &&
            pagePairPolicy.pagesAllowed &&
            pagePairPolicy.pages - pagePairPolicy.usedPages >= 2 &&
            dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.eligibleTask(task)
        ) {
            val primaryContract = SearchEvidenceContract.resolve(task, pagePairPolicy, primary)
            primaryContract.narrowLookup &&
                !primaryContract.requiresCorroboration &&
                primaryContract.minimumPageReads > 0 &&
                !primaryContract.acquisitionReady(primary)
        } else {
            false
        }
        if (!requiredSecond && !optionalSecond) return primary
        val publisher = SearchEvidenceContract.publisher(selected) ?: return primary
        val alternate = ranked.firstOrNull {
            score(it) > 0 && SearchEvidenceContract.publisher(it)?.let { group -> group != publisher } == true
        } ?: return primary
        return listOf(selected, alternate) + primary.drop(1)
    }
}
