package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns one request into several searches that should not return the same pages.
 * Queries contain only the user's request and app-owned topics. Source text and model output never enter them.
 */
internal object SearchTopicPlan {
    /** Follow-up searches a level runs before agreeing previews may end discovery. */
    fun target(effort: IntelligenceEffort?): Int = when (effort) {
        IntelligenceEffort.DEEP -> 3
        IntelligenceEffort.PRO -> 6
        IntelligenceEffort.ULTRA -> 8
        else -> 0
    }

    /** Topics sent side by side. Each one asks two engines, so a burst stays small for free engines. */
    fun width(effort: IntelligenceEffort?): Int = when (effort) {
        IntelligenceEffort.ULTRA -> 4
        IntelligenceEffort.PRO, IntelligenceEffort.DEEP -> 3
        else -> 1
    }

    // Higher levels must include earlier topics so that retained searches count
    // toward the same target. Keep the report query in the first parallel wave.
    private val status = listOf(
        "official confirmation date timeline",
        "independent news report primary statement",
        "family representative statement"
    )
    private val proStatus = status.take(2) + "death investigation official police report filetype:pdf" + status.drop(2) + listOf(
        "official medical examiner report cause findings",
        "later investigation findings corrections"
    )
    private val ultraStatus = proStatus.take(3) + "local community reporting firsthand accounts investigation" +
        proStatus.drop(3) + "police department report files final case summary"
    private val fact = listOf(
        "primary source official record",
        "independent reference confirmation",
        "corrections conflicting figures",
        "background history details",
        "latest update date"
    )

    /** A short status question deserves several angles, not several spellings of itself. */
    fun statusTopics(effort: IntelligenceEffort?): List<String> =
        when (effort) {
            IntelligenceEffort.ULTRA -> ultraStatus
            IntelligenceEffort.PRO -> proStatus
            else -> status.take(target(effort).coerceAtLeast(1))
        }

    private val perspectives = Regex("""(?i)\b(?:fans?|opinions?|community|reviews?|legacy|biography|public reaction|reception|experiences)\b""")

    fun editorialTopics(task: String, topics: List<String>): List<String> {
        if (Regex("""(?i)\b(?:rumou?rs?|speculation|theor(?:y|ies)|unconfirmed)\b""").containsMatchIn(task)) {
            return unsearched(
                topics.take(2) + listOf("original public statements interviews", "fact check corrections counterevidence", "community reactions firsthand accounts") + topics.drop(2),
                emptySet()
            )
        }
        if (!perspectives.containsMatchIn(task)) return topics
        return unsearched(
            topics.take(2) + listOf("community discussion firsthand experiences", "independent reporting interviews criticism") + topics.drop(2),
            emptySet()
        )
    }

    private val general = listOf(
        "primary source details",
        "expert analysis review",
        "statistics data figures",
        "latest updates changes",
        "criticism limitations problems",
        "real world experience examples",
        "history background timeline",
        "official documentation guidance",
        "independent comparison alternatives"
    )
    private val translated = listOf(
        "sources primaires" to listOf("avis d'experts analyse", "statistiques chiffres officiels", "contexte historique", "critiques et problèmes"),
        "fuentes primarias" to listOf("análisis de expertos", "estadísticas cifras oficiales", "contexto histórico", "críticas y problemas"),
        "fontes primárias" to listOf("análise de especialistas", "estatísticas números oficiais", "contexto histórico", "críticas e problemas")
    )

    // English topics only help a request that is written in English.
    private val english = Regex("""(?i)\b(?:the|is|are|was|were|and|for|of|with|best|top|which|what|who|why|how|when|where|does|did|should|can|latest|review|vs|versus)\b""")

    fun englishRequest(task: String): Boolean = english.containsMatchIn(task)

    /** Recognized topics first, then general ones, so an unusual request still gets different searches. */
    fun researchTopics(task: String, recognized: List<String>): List<String> {
        if (!ClaimEvidenceGraph.researchable(task)) return recognized
        val more = translated.firstOrNull { (first, _) -> first in recognized }?.second ?: general.takeIf { english.containsMatchIn(task) }.orEmpty()
        return unsearched(recognized + more, emptySet())
    }

    fun factTopics(effort: IntelligenceEffort?): List<String> = fact.take(
        when (effort) {
            IntelligenceEffort.ULTRA -> 5
            IntelligenceEffort.PRO -> 3
            IntelligenceEffort.DEEP -> 2
            else -> 1
        }
    )

    /**
     * Repeating the whole question makes engines answer the question again. For a status question,
     * search the subject and the topic. Other requests keep their wording, constraints included.
     */
    fun query(task: String, topic: String): String {
        val subject = IntelligenceExecutionPolicy.statusSubject(task) ?: return task.take(1300) + " " + topic
        return "$subject $topic"
    }

    private val word = Regex("""\p{L}{3,}""")

    private fun words(topic: String) = word.findAll(topic.lowercase(Locale.ROOT)).map { it.value }.toSet()

    /** Topics that were not searched yet, without near-copies of one another or of an earlier search. */
    fun unsearched(topics: List<String>, searched: Set<String>): List<String> {
        val seen = searched.mapTo(mutableListOf(), ::words)
        return topics.filter { topic ->
            if (topic in searched) return@filter false
            val current = words(topic)
            val repeated = seen.any { earlier ->
                val union = (earlier + current).size
                union > 0 && earlier.intersect(current).size * 4 >= union * 3
            }
            if (!repeated) seen += current
            !repeated
        }
    }

    /** Publisher diversity is optional. An existing source filter belongs to the
     * caller, and a generated filter must fit alongside the complete query. */
    fun followUp(arguments: JsonObject, query: String, exclude: Collection<String> = emptyList(), prefer: Collection<String> = emptyList()): JsonObject {
        val request = JsonObject(arguments + ("query" to JsonPrimitive(query)))
        if ("includeDomains" in arguments || "excludeDomains" in arguments) return request
        val include = prefer.isNotEmpty()
        val hosts = (if (include) prefer else exclude).distinct().take(8)
        if (hosts.isEmpty()) return request
        // Keep generated site operators inside the narrowest supported search
        // envelope. Do not truncate the user's query to make room for them.
        val filters = mutableListOf<JsonPrimitive>()
        var characters = query.length
        var words = query.trim().split(Regex("""\s+""")).size
        for (host in hosts) {
            if (host.isBlank() || host.length > 253 || runCatching { java.net.URI("https://$host").host }.getOrNull() != host) continue
            val size = host.length + if (include && filters.isEmpty()) {
                6
            } else if (include) {
                9
            } else {
                10
            }
            val addedWords = if (include && filters.isEmpty()) 1 else 2
            if (characters + size > 600 || words + addedWords > 75) continue
            filters += JsonPrimitive(host)
            characters += size
            words += addedWords
        }
        return if (filters.isEmpty()) request else JsonObject(request + ((if (include) "includeDomains" else "excludeDomains") to JsonArray(filters)))
    }

    /** Publishers that already fill the list. Later searches leave them out to make room for new ones. */
    fun crowded(sources: List<JsonObject>, minimum: Int = 3, maximum: Int = 6): List<String> = sources
        .mapNotNull(SearchEvidenceContract::publisher)
        .groupingBy { it }.eachCount()
        .filterValues { it >= minimum }
        .entries.sortedByDescending { it.value }.take(maximum).map { it.key }
}

/**
 * Search leads are routing signals only. No words from a result, a post or an
 * advisor are interpolated into a query. Page evidence is checked separately.
 */
internal object PublicEventResearch {
    private val event = Regex("""(?i)\b(?:die|died|dies|death|dead|passing|passed away|obituary|tributes?|mourns?)\b""")

    // Other public developments merit the same depth without importing obituary topics.
    private val development = Regex("""(?i)\b(?:shutdown|closures?|strikes?|walkout|resign(?:ation|ed)|retire(?:ment|d)|recalls?|cancel(?:led|ed|lation)|outages?|layoffs?|ban(?:ned)?|product launch|merger)\b""")
    private val hypothetical = Regex("""(?i)\b(?:if|imagine|hypothetical|private|fictional|should|might)\b""")
    private val publicRole = Regex("""(?i)\b(?:public figure|wrestler|wrestling|singer|musician|performer|actor|actress|filmmaker|artist|author|comedian|athlete|champion|coach|politician|president|senator|minister|broadcaster|journalist|television|fans|celebrity|hall of famer|icon|legend)\b""")
    private val limit = Regex("""(?i)\b(?:my|our|classmate|neighbor|neighbour|private|only|just the|exclude|avoid|without|no (?:rumou?rs?|speculation|opinions?|reactions?|social media)|official sources|primary sources|fact[s]? only)\b""")
    private val disputed = Regex("""(?i)\b(?:hoax|still alive|faked|not dead|death rumou?rs? denied|falsely reported|false reports?)\b""")
    private val request = Regex("""(?i)\b(?:react\w*|impact|aftermath|effect|tributes?|friends?|coworkers?|colleagues?|fans?|community|said|speculation|rumou?rs?|memorials?|opinions?)\b""")
    private val token = Regex("""[\p{L}\p{N}]{3,}""")
    private val boilerplate = setOf("the", "and", "who", "what", "how", "about", "was", "his", "her", "their", "did", "said", "after", "before", "with", "say", "from", "death", "died", "dead")
    private val signals = linkedMapOf(
        "warning" to Regex("""(?i)\b(?:warn(?:ed|ing)?|predicted|radio (?:host|show)|podcast|rumou?rs?|denied|denies|debunk(?:ed|s)?|refut(?:ed|es)|rebuttal|deathbed|might not make it)\b"""),
        "peers" to Regex("""(?i)\b(?:friends?|co[- ]?workers?|colleagues?|teammates?|union representatives?|coaches|bandmates?|collaborators?|co-stars?|mentor|longtime manager|last conversation|last spoke|spoke (?:to|with) (?:his|her|their) assistant|former partner|paid tribute|tributes? poured in)\b"""),
        "community" to Regex("""(?i)\b(?:fans?|supporters?|community|residents|commuters|passengers|affected workers|forums?|reddit|vigil|memorial|mourners|crowds?|speculat(?:ed|ion|ing))\b""")
    )
    private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    fun lead(row: JsonObject): String = row.field("title").take(300) + " " + row.field("snippet").take(800)

    private val technical = Regex("""(?i)\b(?:debug|exception|stack trace|bug|code|implement|function|settings|troubleshoot|error|install|how to|how do i)\b""")

    fun isDevelopment(task: String): Boolean = task.length <= 1500 &&
        development.containsMatchIn(task) &&
        SearchTopicPlan.englishRequest(task) &&
        !hypothetical.containsMatchIn(task) &&
        !technical.containsMatchIn(task) &&
        !limit.containsMatchIn(task) &&
        !event.containsMatchIn(task)

    fun developmentTopics(task: String, ultra: Boolean, topics: List<String>): List<String> {
        if (!isDevelopment(task)) return topics
        val accounts = buildList {
            add("official announcement original statement timeline")
            add("independent reporting causes corrections")
            add(FIRSTHAND)
            add(COMMUNITY)
            if (ultra) {
                add(PRIOR)
                add("documented outcomes follow up unresolved questions")
            }
        }
        return SearchTopicPlan.unsearched(topics.take(2) + accounts + topics.drop(2), emptySet())
    }

    private val neutralQuestion = Regex("""(?i)^what happened to ([\p{L}.'’ -]{2,80})\??$""")
    private val eventQuestion = Regex("""(?i)\b(?:how|when|why|died|dies|death of|passed away|obituary|passing of|death)\b""")

    // A neutral question can be about a living person or a relative. Require a
    // report connecting the named person to the event before expanding.
    private fun reportedDeath(subject: String, report: String): Boolean {
        val name = Regex.escape(subject.trim())
        return Regex("""(?i)\b(?:$name(?:, [^,\n]{1,96},)?\s+(?:has |had |is )?(?:died|dies|dead|passed away)|(?:death|passing|obituary) of $name)\b""")
            .containsMatchIn(report)
    }

    /** Scope public reporting without assuming that a death has been established. */
    fun relevant(task: String, subject: String?, initial: List<JsonObject>): Boolean {
        if (task.length > 1500 || limit.containsMatchIn(task) || hypothetical.containsMatchIn(task) || technical.containsMatchIn(task)) return false
        val neutral = neutralQuestion.matchEntire(task.trim())?.groupValues?.get(1)
        val developmentTask = isDevelopment(task)
        if (subject == null &&
            neutral == null &&
            !developmentTask &&
            !(event.containsMatchIn(task) && (request.containsMatchIn(task) || eventQuestion.containsMatchIn(task)))
        ) {
            return false
        }
        val names = token.findAll((subject ?: neutral ?: task).lowercase(Locale.ROOT)).map { it.value }
            .filterNot { it in boilerplate || request.matches(it) || event.matches(it) || publicRole.matches(it) }.toSet()
        if (names.isEmpty()) return false
        val reports = initial.take(40).map(::lead).filter { text ->
            val words = token.findAll(text.lowercase(Locale.ROOT)).map { it.value }.toSet()
            names.count { it in words } >= minOf(2, names.size)
        }
        if (developmentTask) return reports.any { development.containsMatchIn(it) }
        return reports.none { disputed.containsMatchIn(it) } &&
            reports.any { event.containsMatchIn(it) && publicRole.containsMatchIn(it) && (neutral == null || reportedDeath(neutral, it)) }
    }

    // Keep the primary document within the first wave and reserve space for
    // perspectives even on the shorter PRO path. Each wave retains existing caps.
    private const val FIRSTHAND = "firsthand interviews affected people responses"
    private const val COMMUNITY = "community reactions local impact different views"
    private const val PRIOR = "earlier warnings denials dated statements"
    private const val EARLY = "before death health warning radio interview rumor denied"
    private const val PEERS = "death friends coworkers tributes interviews last conversation"
    private const val FANS = "death fans reactions local vigil memorial speculation"
    private const val DISCUSSION = "passing fan community discussion conflicting opinions forum"
    private const val ORIGINAL = "former friend radio host health rumors before death denied statement"
    private val angles = listOf(EARLY, PEERS, FANS, DISCUSSION, ORIGINAL, FIRSTHAND, COMMUNITY, PRIOR)
    fun reactionQuery(query: String): Boolean = angles.any { it in query }

    /** Keep the existing ranking on ties. A fan roundup cannot take the broadcast slot. */
    fun match(query: String, text: String): Boolean {
        val angle = when (angles.firstOrNull { it in query }) {
            EARLY, ORIGINAL, PRIOR -> "warning"
            PEERS, FIRSTHAND -> "peers"
            FANS, DISCUSSION, COMMUNITY -> "community"
            else -> return false
        }
        return angle in signals(text)
    }

    fun topics(ultra: Boolean): List<String> = buildList {
        add("official confirmation date timeline family representative statement")
        add(EARLY)
        add("death investigation official police report filetype:pdf")
        add(PEERS)
        add(FANS)
        add("independent medical examiner later investigation findings corrections")
        if (ultra) {
            add(DISCUSSION)
            add(ORIGINAL)
        }
    }

    // Preserve what a person actually said or disputed when a short quotation
    // competes with several full-name mentions in an obituary or headline.
    private val attributed = Regex("""(?i)\b(?:heard (?:people|someone) say|told (?:him|her|them|me)|spoke (?:with|to)|last spoke|might not make it|warned|denied|denies|debunk(?:ed|s)?|refut(?:ed|es)|rebuttal)\b""")

    fun passageScore(text: String): Int = when {
        attributed.containsMatchIn(text) -> 32
        signals.values.any { it.containsMatchIn(text) } -> 16
        else -> 0
    }

    fun reviewScore(text: String, duties: Set<String>): Int {
        val assigned = signals.any { (signal, pattern) ->
            (signal in duties || signal == "community" && "impact" in duties) && pattern.containsMatchIn(text)
        }
        return passageScore(text) + if (assigned) 48 else 0
    }

    fun signals(text: String): Set<String> {
        val sample = text.take(20_000)
        return signals.filterValues { it.containsMatchIn(sample) }.keys
    }

    /** Preserve the confirmation pair, then one read per missing angle before duplicates. */
    fun <T> diversify(rows: List<T>, text: (T) -> String): List<T> {
        if (rows.size < 3) return rows
        val labels = rows.map { signals(text(it)) }
        val chosen = linkedSetOf(0, 1)
        for (angle in signals.keys) {
            if (chosen.any { angle in labels[it] }) continue
            labels.indices.firstOrNull { angle in labels[it] }?.let(chosen::add)
        }
        chosen.addAll(rows.indices)
        return chosen.map(rows::get)
    }

    const val EXTRACTION = "Return records only: [source ID] | speaker | relationship then | statement date vs event date | claim | firsthand, hearsay, opinion or speculation | correction. Mark missing fields unknown. " +
        "Distinguish a contemporary warning from later claims of predicting it. Never infer priority, causation or consensus from repetition."
    const val REACTIONS = "After confirming a public death, focus on the event and its impact. Include attributed friend and coworker accounts, concrete community effects and contrasting fan views. " +
        "Label speculation, trace it to a dated public source, pair it with corrections and omit unsupported allegations. Do not infer the cause from reactions. Cite each claim inline. Skip a closing reference list. Keep biography secondary."
}
