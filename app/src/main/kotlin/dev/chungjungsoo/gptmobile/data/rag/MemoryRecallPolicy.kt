package dev.chungjungsoo.gptmobile.data.rag

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.workspace.AssistPersonalizationPolicy
import java.util.Locale
import kotlin.math.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Bounded lexical retrieval with related vocabulary, relation intent and conversation continuity. */
internal object MemoryRecallPolicy {
    private val stop = setOf("the", "and", "that", "this", "with", "have", "what", "how", "for", "are", "was", "can", "you", "your", "please", "help", "user", "about", "from", "would", "could", "tell")

    // Generic task words cannot make an unrelated personal fact relevant by themselves.
    private val generic = setOf("answer", "response", "reply", "question", "topic", "project", "work", "working", "help", "information", "history", "research", "explain", "write", "create", "make", "use", "using", "thing", "time")

    // Only general questions ask for a profile overview.
    private val profileOverview = Regex("""(?i)(?:\b(?:remember|know|saved|facts|profile)\b.{0,80}\bme|\bmy (?:memories|preferences|profile|saved facts))\b(?:,?\s+please)?[.!?\s]*$""")
    private val priceIntent = Regex("""(?i)\b(?:prices?|priced|pricing|costs?|budget|affordable|how much|cheapest|deals?|currency)\b""")
    private val currencies = Regex("""(?i)\b(?:CAD|USD|EUR|GBP|AUD|NZD|INR|JPY|CHF|BRL|CNY|euros?|canadian dollars?|us dollars?|pounds? sterling)\b""")
    private val nearMe = Regex("""(?i)\b(?:near me|nearby|in my (?:area|city|neighbou?rhood)|where I live)\b""")
    private val myTime = Regex("""(?i)\b(?:my (?:local )?time|my time ?zone|local time for me|what time is it here)\b""")
    private val groups = listOf(
        setOf("concise", "brief", "short", "succinct", "brevity"),
        setOf("reply", "response", "answer", "replies"),
        setOf("code", "coding", "programming", "developer"),
        setOf("phone", "smartphone", "mobile", "android", "iphone"),
        setOf("computer", "laptop", "workstation", "desktop"),
        setOf("food", "diet", "eat", "meal", "vegetarian", "vegan", "allergic", "allergy"),
        setOf("location", "city", "live", "based", "where"),
        setOf("job", "occupation", "profession", "career", "work"),
        setOf("project", "building", "developing", "working"),
        setOf("preference", "prefer", "favorite", "like"),
        setOf("unified", "synthesize", "synthesis", "integrate", "merge", "combine", "combined", "stitch", "stitching", "concatenate", "aggregate"),
        setOf("repeat", "repeating", "duplicate", "duplicated", "redundant", "repetition"),
        setOf("model", "models", "multi-model", "ai", "assistant", "profile")
    )

    // A category may identify a decision whose evidence only names the selected product.
    // Never expand a named product into another product in the same category.
    private val decisionSubjects = mapOf(
        "database" to setOf("sqlite", "sqlcipher", "postgresql", "postgres", "mysql", "mariadb", "mongodb", "redis", "duckdb"),
        "browser" to setOf("firefox", "chromium", "chrome", "safari", "brave", "vivaldi"),
        "renderer" to setOf("cycles", "eevee", "arnold", "redshift", "renderman"),
        "language" to setOf("kotlin", "python", "typescript", "javascript", "java", "rust", "swift")
    )
    private val productNames = decisionSubjects.values.flatten().toSet()
    private val tokenPattern = Regex("""[\p{L}\p{N}]+""")
    private fun tokens(text: String): Set<String> = tokenPattern.findAll(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).lowercase(Locale.ROOT))
        .map { it.value }.filter { (it.length > 2 || it == "ai") && it !in stop }.map {
            when {
                it == "postgres" -> "postgresql"
                it in productNames -> it
                it.endsWith("s") && it.length > 4 -> it.dropLast(1)
                else -> it
            }
        }.toSet()

    /** A shared category, a high similarity score or a graph edge cannot substitute another choice.
     * Keep comparisons and multi-part evidence that actually mention a requested product. */
    private fun matchDecisions(queryTerms: Set<String>, facts: List<VaultFact>): List<VaultFact> {
        val named = queryTerms.intersect(productNames)
        if (named.isEmpty()) return facts
        val categories = decisionSubjects.values.filter { category -> named.any { it in category } }.flatten().toSet()
        return facts.filterNot { fact ->
            val meaning = fact.meaning ?: return@filterNot false
            if (meaning.kind != "DECISION" && !(meaning.kind == "CORRECTION" && meaning.intent != null)) return@filterNot false
            val evidence = tokens(listOfNotNull(fact.fact.target.name, meaning.intent, meaning.rationale).joinToString(" "))
            evidence.any { it in categories } && evidence.none { it in named }
        }
    }

    private fun expanded(text: String, document: Boolean = false): Set<String> {
        val terms = tokens(text + " " + RecurringTopicLearning.topics(text).joinToString(" ")).toMutableSet()
        if (document && terms.any { it in setOf("kotlin", "python", "typescript", "javascript", "java", "rust") }) terms += "programming"
        return terms + groups.filter { group -> group.any { it in terms } }.flatMap { tokens(it.joinToString(" ")) }
    }
    fun isFollowUp(query: String): Boolean = tokens(query).size <= 10 && Regex("(?i)\\b(?:it|that|those|them|continue|earlier|previous|again|why)\\b").containsMatchIn(query)

    private val historyRequest = Regex("""(?i)\b(?:previous|earlier|history|used to|what changed|why did .+ change)\b""")
    private val omitHistory = Regex("""(?i)\b(?:ignore|skip|exclude|disregard|omit|without|don['’]t use|do not use)\s+(?:(?:the|my|any|all)\s+){0,2}(?:previous|earlier|history)\b""")
    fun requestsHistory(query: String): Boolean = historyRequest.containsMatchIn(query) && !omitHistory.containsMatchIn(query)

    private val compareParts = Regex("""(?i)\s+(?:vs\.?|versus|compared (?:to|with)|contra|ou|or)\s+""")

    /** An ambiguous comparison can otherwise fill the whole context with variants of one side.
     * Parallel probes can only promote a record already admitted by the complete question. */
    suspend fun selectTurn(
        query: String,
        facts: List<VaultFact>,
        settings: FactVaultSettings,
        previousContext: String,
        now: Long,
        semanticScores: Map<String, Double>,
        effort: IntelligenceEffort?
    ): List<VaultFact> {
        val alternatives = if (effort == IntelligenceEffort.ULTRA && settings.recallEnabled && facts.size > 1 && query.length <= 1024) {
            compareParts.split(query, limit = 3).takeIf { it.size == 2 && it.all { part -> part.trim().length in 2..180 } }
        } else {
            null
        }
        val leads = if (alternatives == null) {
            emptyList()
        } else {
            coroutineScope {
                val probes = alternatives.map { part ->
                    async(Dispatchers.Default) {
                        rank(part, facts, useRecency = settings.rankByRecency, useFrequency = settings.rankByFrequency, now = now).firstOrNull()?.id
                    }
                }
                probes.mapNotNull { it.await() }.distinct()
            }
        }
        return select(query, facts, settings, previousContext, now, semanticScores, effort, leads)
    }

    /** One selection path for typing previews and dispatched requests. Privacy filtering stays upstream. */
    fun select(query: String, facts: List<VaultFact>, settings: FactVaultSettings, previousContext: String = "", now: Long = System.currentTimeMillis(), semanticScores: Map<String, Double> = emptyMap(), effort: IntelligenceEffort? = null, leadIds: List<String> = emptyList()): List<VaultFact> {
        val depth = effort?.let { MemoryDepth.forEffort(it) }
        val policy = depth?.constrain(settings.normalized()) ?: settings.normalized()
        if (!policy.recallEnabled) return emptyList()
        val history = requestsHistory(query)
        val currentStyle = MemoryInstructionPrecedence.requestedStyle(query)
        val eligible = facts.filter {
            (it.enabled || history && it.supersededBy != null) &&
                !it.awaitingReview &&
                (history || it.supersededBy == null) &&
                (it.validFromMillis == null || it.validFromMillis <= now) &&
                (it.validUntilMillis == null || it.validUntilMillis > now) &&
                !MemoryInstructionPrecedence.conflicts(currentStyle, it)
        }
        val scores = if (policy.semanticRecall && effort != IntelligenceEffort.INSTANT) semanticScores else emptyMap()
        val (styles, remaining) = AssistPersonalizationPolicy.forQuestion(query, eligible, policy.useInAssistant)
        // Retire explicitly corrected versions before ranking and graph expansion, even on Instant.
        val corrections = if (history) {
            emptySet()
        } else {
            buildSet {
                for (fact in remaining) {
                    val meaning = fact.meaning ?: continue
                    if (meaning.status == "ACTIVE") meaning.correctsRecordIds.forEach { add(fact.scope to it) }
                }
            }
        }
        val current = if (corrections.isEmpty()) remaining else remaining.filterNot { (it.scope to it.id) in corrections }
        val queryTerms = tokens(query)
        val candidates = matchDecisions(queryTerms, current)
        val ranked = rankMatches(query, queryTerms, candidates, previousContext, policy.rankByRecency, policy.rankByFrequency, now, scores)
        val limit = depth?.neighbors ?: 8
        val anchors = if (effort == IntelligenceEffort.ULTRA) {
            // Prefer distinct subjects for ambiguous follow-ups. Resolve only against this authorized set.
            ranked.take(12).distinctBy { it.scope to (it.meaning?.subject ?: it.fact.entity.name) }.take(5)
        } else {
            ranked.take(3)
        }
        val neighbors = if (policy.meaningAwareMemory && limit > 0) {
            MemoryGraphRecall.expand(anchors, candidates, limit).filterNot { neighbor -> ranked.any { it.id == neighbor.id } }
        } else {
            emptyList()
        }
        val comparison = leadIds.mapNotNull { id -> ranked.firstOrNull { it.id == id } }
        val prioritized = styles + comparison + (if (policy.alwaysRecallPinned) ranked.sortedByDescending { it.pinned } else ranked) + neighbors
        val selected = mutableListOf<VaultFact>()
        val seen = hashSetOf<List<String>>()
        fun canonical(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(Regex("[\\p{Z}\\s]+"), " ").trim()
        for (fact in prioritized) {
            if (selected.size >= policy.maxRecall) break
            // Preserve quantities, negations, relation, scope and entity; only duplicate wording is collapsed.
            val key = listOf(fact.scope, fact.fact.entity.name, fact.fact.relation.relationType, fact.fact.target.name).map { canonical(it) }
            if (key in seen) continue
            if (dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate.estimate(FactRecall(selected + fact).prefix()) <= policy.recallTokens) {
                selected += fact
                seen += key
            }
        }
        return selected
    }

    fun rank(query: String, facts: List<VaultFact>, previousContext: String = "", useRecency: Boolean = true, useFrequency: Boolean = true, now: Long = System.currentTimeMillis(), semanticScores: Map<String, Double> = emptyMap()): List<VaultFact> {
        val queryTerms = tokens(query)
        return rankMatches(query, queryTerms, matchDecisions(queryTerms, facts), previousContext, useRecency, useFrequency, now, semanticScores)
    }

    private fun rankMatches(
        query: String,
        queryTerms: Set<String>,
        facts: List<VaultFact>,
        previousContext: String,
        useRecency: Boolean,
        useFrequency: Boolean,
        now: Long,
        semanticScores: Map<String, Double>
    ): List<VaultFact> {
        val asksWhy = queryTerms.any { it in setOf("why", "reason", "rationale", "motivation", "motivated", "because", "porquê", "motivo") }
        val decisionTerms = if (asksWhy || queryTerms.any { it in setOf("choice", "chose", "choose", "selected", "decision", "decided") }) {
            decisionSubjects.filterKeys { it in queryTerms }.values.filter { products -> products.none { it in queryTerms } }.flatten().toSet()
        } else {
            emptySet()
        }
        val asksExpected = queryTerms.any { it in setOf("expect", "expected", "requirement", "supposed", "should") }
        val asksFailure = queryTerms.any { it in setOf("fail", "failed", "failure", "broken", "bug", "issue", "problem", "wrong") }
        val asksCorrection = queryTerms.any { it in setOf("correction", "corrected", "changed", "change", "updated", "instead") }
        val broad = profileOverview.containsMatchIn(query)
        val personal = Regex("(?i)\\b(?:I|me|my|mine)\\b").containsMatchIn(query)
        val useCurrency = priceIntent.containsMatchIn(query) && !currencies.containsMatchIn(query)
        val useLocation = nearMe.containsMatchIn(query)
        val useTimeZone = myTime.containsMatchIn(query)
        val expandedQuery = expanded(query)
        val continuity = if (isFollowUp(query)) expanded(previousContext.takeLast(2000)) else emptySet()
        val corpus = facts.associateWith { fact ->
            val meaning = fact.meaning
            tokens(
                listOfNotNull(
                    fact.fact.entity.name,
                    fact.fact.target.name,
                    meaning?.intent,
                    meaning?.rationale,
                    meaning?.expectedBehavior,
                    meaning?.failure
                ).joinToString(" ")
            )
        }
        val documentFrequency = corpus.values.flatten().groupingBy { it }.eachCount()
        return facts.map { fact ->
            val terms = corpus.getValue(fact)
            val exact = queryTerms.intersect(terms).filterNot { it in generic }.sumOf { term -> ln(1.0 + facts.size.toDouble() / (1 + documentFrequency.getOrDefault(term, 0))) * 4 }
            val specificSynonym = groups.any { group -> group.any { it in queryTerms && it !in generic } && group.any { it in terms && it !in generic } }
            val relation = fact.fact.relation.relationType
            val preference = when {
                fact.fact.entity.id != "user" -> 0.0
                useLocation && relation == "LOCATED_IN" -> 4.0
                useTimeZone && relation == "TIMEZONE" -> 4.0
                useCurrency &&
                    relation in setOf("PREFERS", "USES", "REMEMBERS") &&
                    currencies.containsMatchIn(fact.fact.target.name) &&
                    (currencies.matches(fact.fact.target.name) || terms.any { it in setOf("price", "cost", "currency", "pricing", "budget") }) -> 4.0
                else -> 0.0
            }
            val intent = if (preference > 0.0) {
                preference
            } else if (!personal) {
                0.0
            } else {
                when {
                    relation in setOf("PREFERS", "AVOIDS", "RESPONSE_LANGUAGE") && queryTerms.any { it in setOf("prefer", "preference", "like", "favorite") } -> 4.0
                    relation == "LOCATED_IN" && queryTerms.any { it in setOf("live", "where", "location", "city") } -> 5.0
                    relation == "NAMED" && "name" in queryTerms -> 5.0
                    relation == "OCCUPATION" && queryTerms.any { it in setOf("job", "work", "occupation", "profession") } -> 5.0
                    relation == "WORKING_ON" && queryTerms.any { it in setOf("project", "working", "building", "learning") } -> 4.0
                    relation == "GOAL" && queryTerms.any { it in setOf("goal", "trying", "plan", "planning", "objective") } -> 4.0
                    relation in setOf("OWNS", "USES") &&
                        queryTerms.any { it in setOf("phone", "computer", "laptop", "device", "tool", "tools", "use", "uses", "own", "owns") } -> 4.0
                    else -> 0.0
                }
            }
            val followUp = if (continuity.isNotEmpty()) continuity.intersect(terms).filterNot { it in generic }.size.coerceAtMost(3) * 0.6 else 0.0
            val broadProfile = if (broad && fact.fact.entity.id == "user") 3.0 else 0.0
            val meaning = fact.meaning
            // Callers may restore or supply scores without passing through the optional vector adapter.
            val similarity = semanticScores[fact.id]?.takeIf { it.isFinite() && it in 0.0..1.0 } ?: 0.0
            val semantic = if (similarity >= 0.55) (similarity - 0.45) * 10.0 else 0.0
            val categoryDecision = meaning?.kind == "DECISION" && decisionTerms.any { it in terms }
            val meaningAnchor = exact > 0.0 || specificSynonym || followUp > 0.0 || semantic > 0.0 || categoryDecision
            val meaningIntent = if (!meaningAnchor || meaning == null) {
                0.0
            } else {
                when {
                    asksWhy && !meaning.rationale.isNullOrBlank() -> 3.5
                    categoryDecision -> 2.0
                    asksExpected && meaning.kind == "REQUIREMENT" -> 3.0
                    asksFailure && meaning.kind in setOf("FAILURE", "REQUIREMENT", "CORRECTION") -> 2.5
                    asksCorrection && meaning.kind == "CORRECTION" -> 3.0
                    else -> 0.0
                }
            }
            // Synonyms boost an anchored match; a generic topic expansion alone is not evidence.
            val related = if (meaningAnchor || intent > 0.0) {
                expandedQuery.intersect(expanded(fact.fact.target.name, document = true)).count { it !in generic }.coerceAtMost(3) * 0.35
            } else {
                0.0
            }
            val relevance = exact + related + intent + followUp + broadProfile + meaningIntent + semantic
            val ageDays = ((now - fact.lastSeenMillis).coerceAtLeast(0) / 86_400_000.0)
            val recency = if (useRecency) 0.6 / (1.0 + ageDays / 30.0) else 0.0
            val frequency = if (useFrequency) ln(1.0 + fact.occurrences.coerceAtLeast(1)) * 0.4 else 0.0
            // Boost only relevant facts; repetition cannot force unrelated context into a prompt.
            val confidence = fact.confidence.takeIf { it.isFinite() && it in 0f..1f } ?: 0f
            val score = if (relevance > 0.0) relevance + recency + frequency + confidence * 0.2 else 0.0
            fact to score
        }.filter { it.second > 0.0 }
            .sortedWith(compareByDescending<Pair<VaultFact, Double>> { it.second }.thenByDescending { it.first.pinned }.thenByDescending { it.first.savedAtMillis })
            .map { it.first }
    }
}
