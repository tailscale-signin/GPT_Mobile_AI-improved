package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.MemoryEligibility
import dev.chungjungsoo.gptmobile.data.rag.MemoryLearning
import dev.chungjungsoo.gptmobile.data.rag.RecurringTopicLearning
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.serialization.Serializable

/** A reference and a small, fixed vocabulary. Never persist the user's question in the feed. */
@Serializable
data class AssistPatternEvent(
    val chat: Int,
    val message: Int,
    val at: Long,
    val styles: List<String> = emptyList(),
    val task: String = ""
)

internal enum class AssistQuestion(val label: String, val cue: Regex) {
    COMPARE("Comparisons", Regex("""(?i)\b(compare|comparison|versus|vs|which (one|would|is|should)|pros and cons|side.by.side|should I .{1,80} or|comparar|comparação|compara)\b""")),
    FIX("Troubleshooting", Regex("""(?i)\b(fix|repair|debug|troubleshoot|broken|crash(es|ing)?|doesn.t work|not working|falha|corrigir)\b""")),
    LEARN("Explanations", Regex("""(?i)\b(how (do|can|to|does)|explain|teach|walk me through|why does|como|explica)\b""")),
    PLAN("Planning", Regex("""(?i)\b(plan|prepare|schedule|checklist|organize|organise|planejar|preparar)\b"""))
}

internal enum class AssistFormat(val label: String, val guidance: String, val cue: Regex) {
    TABLE("Comparison first", "Use a small table, then give a recommendation", Regex("""(?i)\b(table|tabular|side.by.side|tabela|tabla)\b""")),
    STEPS("Steps first", "Start with a numbered walkthrough", Regex("""(?i)\b(step.by.step|numbered (list|steps)|in steps|show (me )?the steps|steps first|passo a passo|paso a paso)\b""")),
    VERDICT("Short answer", "Lead with a single direct recommendation", Regex("""(?i)\b(one sentence|in a sentence|just the answer|verdict first|short answer|briefly|be concise|uma frase|una frase)\b""")),
    DETAIL("In depth", "Explain in depth with examples", Regex("""(?i)\b(in depth|in detail|detailed explanation|with examples|em detalhe)\b""")),
    PLAIN("Plain language", "Use plain language and explain technical terms", Regex("""(?i)\b(plain (language|english)|for beginners|no jargon|simple terms|linguagem simples)\b""")),
    TECHNICAL("Technical language", "Use precise technical terminology", Regex("""(?i)\b(technical (language|terminology)|specialist vocabulary|linguagem técnica)\b""")),
    METRIC("Metric units", "Use metric units for measurements", Regex("""(?i)\b(metric units|metric system|in centimet(?:re|er)s|sistema métrico)\b""")),
    IMPERIAL("Imperial units", "Use imperial units for measurements", Regex("""(?i)\b(imperial units|imperial system|in feet and inches|sistema imperial)\b""")),
    PORTUGUESE("Portuguese", "Answer in Portuguese", Regex("""(?i)\b(in Portuguese|em português|en portugués)\b""")),
    ENGLISH("English", "Answer in English", Regex("""(?i)\b(in English|em inglês|en inglés)\b"""));

    val dimension: String get() = when (this) {
        PORTUGUESE, ENGLISH -> "language"
        PLAIN, TECHNICAL -> "vocabulary"
        METRIC, IMPERIAL -> "units"
        else -> "format"
    }
}

internal data class AssistStyle(val question: AssistQuestion, val format: AssistFormat) {
    val key get() = "${question.name}.${format.name}"
    val text get() = "For ${question.label.lowercase(Locale.ROOT)}, I prefer this approach. ${format.guidance}."
}

internal data class AssistStyleSuggestion(val style: AssistStyle, val sources: List<AssistPatternEvent>)

internal data class AssistHabit(
    val task: String,
    val weekday: Int,
    val weeks: List<Int?>,
    val minute: Int,
    val sources: List<AssistPatternEvent>
) {
    val day get() = DayOfWeek.of(weekday).getDisplayName(TextStyle.FULL, Locale.getDefault())
    val key get() = "habit.$weekday.$task"
    val text get() = "$task on ${DayOfWeek.of(weekday).getDisplayName(TextStyle.FULL, Locale.ENGLISH)}s."
}

internal object AssistPersonalizationPolicy {
    const val STYLE = "QUESTION_STYLE"
    const val ROUTINE = "ROUTINE"
    private val choices = AssistQuestion.entries.flatMap { kind -> AssistFormat.entries.map { AssistStyle(kind, it) } }
    private val byText = choices.associateBy { it.text }
    private val byKey = choices.associateBy { it.key }
    private val disallowed = Regex("""(?i)(?:[\r\n`<>“”"]|://|\b(?:transcript|example|hypothetical|pretend|if I|assistant(?=\s*:)|user(?=\s*:)|automated|system(?=\s*:)|do not|don.t|never|no need|avoid|private|confidential|incognito|off the record|this time|for this (?:request|question|answer|reply)|instead|ignore|forget|previously|remind me|just this once)\b)""")
    private val standalone = Regex("""(?i)\b(?:only|exactly|verbatim|JSON|CSV|YAML|XML|translate|translation|solo|apenas|sem memória|(?:no|without|skip|stop|disable|exclude)\b.{0,48}\b(?:memor(?:y|ies)|profiles?|preferences?|personali[sz]ation|learning|tracking|recording))\b""")
    private val negative = Regex("""(?i)\b(?:no(?! jargon\b)|not|without|skip|exclude|rather than|não|sem|sin)\b""")
    private val formatRequest = Regex("""(?i)\b(?:format|tables?|bullets?|lists?|steps?|brief|short|concise|detailed|sentences?|paragraphs?|summari[sz]e|markdown|prose|\d+ words?)\b""")
    private val unitsRequest = Regex("""(?i)\b(?:units?|imperial|metric|inches|feet|miles|pounds|kilograms|(?:kilo|centi|milli)?met(?:er|re)s|celsius|fahrenheit|in (?:mm|cm|km|kg|lb|lbs|ft|mph))\b""")
    private val vocabularyRequest = Regex("""(?i)\b(?:jargon|technical terms|plain words|for experts|for a beginner|layman.s terms)\b""")
    private val languageRequest = Regex("""(?i)\b(?:English|Portuguese|português|inglês|(?:in|em|en) (?:French|Spanish|Italian|German|Japanese|Korean|Mandarin|Chinese|Arabic|Hindi|Dutch|Russian|francês|espanhol|francés|español))\b""")
    private val answerIn = Regex("""(?i)\b(?:respond|reply|answer|write) in (?!a |an |one |plain language|simple terms|technical language|metric|imperial|steps|detail|depth|prose|bullets|markdown)\p{L}+""")
    private val tableRequest = Regex("""(?i)\b(?:(?:in|with|as|using|use|make|create|give me|show me) (?:a )?(?:small |comparison )?table|table (?:format|please)|tabular|side.by.side|tabela|tabla)\b""")

    private fun overrides(query: String): Set<String> = buildSet {
        for (format in AssistFormat.entries) {
            if (format.cue.containsMatchIn(query)) add(format.dimension)
        }
        if (formatRequest.containsMatchIn(query)) add("format")
        if (unitsRequest.containsMatchIn(query)) add("units")
        if (vocabularyRequest.containsMatchIn(query)) add("vocabulary")
        if (languageRequest.containsMatchIn(query) || answerIn.containsMatchIn(query)) add("language")
    }

    private val tasks = linkedMapOf(
        "Prepare a material demo" to Regex("""(?i)\b(?:materials?|texturing|shaders?)\s+(?:class|demo|demonstration|lesson)\b"""),
        "Prepare a lesson plan" to Regex("""(?i)\b(?:class prep|lesson plan|lecture notes|teaching plan|class outline)\b"""),
        "Review project progress" to Regex("""(?i)\b(?:project update|progress report|weekly review|sprint planning)\b"""),
        "Review release checks" to Regex("""(?i)\b(?:build checks|release checklist|release notes|CI checks)\b"""),
        "Plan the week" to Regex("""(?i)\b(?:weekly plan|plan (?:my|the) week|weekly agenda)\b"""),
        "Prepare a workout" to Regex("""(?i)\b(?:workout plan|training plan|exercise routine)\b"""),
        "Prepare a meal plan" to Regex("""(?i)\b(?:meal prep|meal plan|shopping list|grocery list)\b""")
    )
    private val action = Regex("""(?i)\b(?:create|open|review|check|show|prepare|help|build|plan|outline|start|organize|write|update|make|draft|resume|continue|design|edit)\b""")

    fun style(fact: VaultFact): AssistStyle? = if (fact.memoryType == STYLE && fact.source == "manual") byText[fact.fact.target.name] else null

    /** Caller supplies the already authorized scope and destination. Keep non-matching styles out of graph expansion too. */
    fun forQuestion(query: String, eligible: List<VaultFact>, connected: Boolean): Pair<List<VaultFact>, List<VaultFact>> {
        val others = eligible.filterNot { it.memoryType == STYLE || (!connected && it.memoryType == ROUTINE) }
        if (!connected ||
            eligible.none { it.memoryType == STYLE } ||
            query.length > 4096 ||
            disallowed.containsMatchIn(query) ||
            standalone.containsMatchIn(query)
        ) {
            return emptyList<VaultFact>() to others
        }
        val kind = AssistQuestion.entries.firstOrNull { it.cue.containsMatchIn(query) } ?: return emptyList<VaultFact>() to others
        val overridden = overrides(query)
        if (overridden.isEmpty() && negative.containsMatchIn(query)) return emptyList<VaultFact>() to others
        // Filter the whole dimension before resolving scope. An explicit choice also overrides a personal fallback.
        val selected = eligible.filter { it.enabled && !it.awaitingReview && it.supersededBy == null && style(it)?.question == kind }
            .groupBy { style(it)?.format?.dimension }.filterKeys { it !in overridden }.values.mapNotNull { matches ->
                // Equal-scope ambiguity is not permission to pick a winner.
                val scoped = matches.filterNot { it.scope == "personal" }
                scoped.ifEmpty { matches }.singleOrNull()
            }
        return selected to others
    }

    /** A rejected fragment, quoted question or credential invalidates the whole learning source. */
    fun sourceStatement(text: String): String? {
        if (text.length !in 3..500 || disallowed.containsMatchIn(text) || negative.containsMatchIn(text) || standalone.containsMatchIn(text)) return null
        val normalized = RecurringTopicLearning.normalizeAcronyms(text).replace('?', '.').trim()
        return MemoryLearning.statements(normalized).singleOrNull()?.takeIf { it == normalized.trimEnd('.', '!') }
    }

    fun observe(text: String, chat: Int, message: Int, at: Long, p: AssistPreferences): AssistPatternEvent? {
        if (!p.learning || chat <= 0 || message <= 0 || at <= 0 || text.length < 5) return null
        val statement = sourceStatement(text) ?: return null
        val kind = AssistQuestion.entries.firstOrNull { it.cue.containsMatchIn(statement) }
        val styles = if (p.learnQuestionStyles && kind != null) {
            AssistFormat.entries.filter {
                if (it == AssistFormat.TABLE) tableRequest.containsMatchIn(statement) else it.cue.containsMatchIn(statement)
            }.groupBy { it.dimension }.values
                .mapNotNull { formats -> formats.singleOrNull()?.let { AssistStyle(kind, it).key } }
        } else {
            emptyList()
        }
        val task = if (p.suggestRoutines && action.containsMatchIn(statement)) tasks.entries.singleOrNull { it.value.containsMatchIn(statement) }?.key.orEmpty() else ""
        return if (task.isEmpty() && styles.isEmpty()) null else AssistPatternEvent(chat, message, at, styles, task)
    }

    /** A retry or edit replaces the source's vote without moving it to a different weekday. */
    fun replacePattern(events: List<AssistPatternEvent>, chat: Int, message: Int, pattern: AssistPatternEvent?): List<AssistPatternEvent> {
        val prior = events.firstOrNull { it.chat == chat && it.message == message }
        val vote = pattern?.copy(at = prior?.at ?: pattern.at)
        if (prior == vote) return events
        return events.filterNot { it.chat == chat && it.message == message } + listOfNotNull(vote)
    }

    /** Keep the newest distinct accepted sources even when background captures finish out of order. */
    fun retained(feed: AssistFeedState, now: Long, memory: FactVaultSnapshot? = null): List<AssistPatternEvent> {
        val p = feed.preferences
        if (!p.learning || (!p.learnQuestionStyles && !p.suggestRoutines)) return emptyList()
        val days = memory?.settings?.retentionDays?.takeIf { it in 1..39 } ?: 40
        val stylesAllowed = p.learnQuestionStyles && memory?.settings?.learnPreferences != false
        return feed.patterns.filter { event ->
            event.chat > 0 &&
                event.message > 0 &&
                event.at > feed.clearedAt &&
                event.at in (now - days * ASSIST_DAY)..now &&
                (memory == null || (event.chat !in memory.suppressedChats && "personal:${event.chat}:${event.message}" !in memory.suppressedMessages))
        }.sortedBy { it.at }.asReversed().distinctBy { it.chat to it.message }.mapNotNull { event ->
            val styles = if (stylesAllowed) event.styles.filter { it in byKey }.distinct() else emptyList()
            val task = event.task.takeIf { p.suggestRoutines && it in tasks }.orEmpty()
            if (styles.isEmpty() && task.isEmpty()) null else event.copy(styles = styles, task = task)
        }.take(96).asReversed()
    }

    fun proposals(events: List<AssistPatternEvent>, declined: Set<String>): List<AssistStyleSuggestion> =
        events.distinctBy { it.chat to it.message }.flatMap { event -> event.styles.distinct().map { it to event } }
            .groupBy({ it.first }, { it.second }).mapNotNull { (key, sources) ->
                if (key in declined || sources.size < 3 || sources.distinctBy { it.chat }.size < 2) return@mapNotNull null
                byKey[key]?.let { AssistStyleSuggestion(it, sources) }
            }.sortedByDescending { it.sources.size }

    /** Count weekdays in the user's current zone, with one observation per date and a bounded time window. */
    fun habits(events: List<AssistPatternEvent>, declined: Set<String>, now: Long, zone: ZoneId): List<AssistHabit> {
        fun local(at: Long) = Instant.ofEpochMilli(at).atZone(zone)
        val today = local(now).toLocalDate()
        return events.filter { it.task in tasks && it.at <= now }.distinctBy { it.chat to it.message }
            .groupBy { it.task to local(it.at).dayOfWeek }.mapNotNull { (key, eventsForDay) ->
                val end = today.with(TemporalAdjusters.previousOrSame(key.second))
                val dates = (4 downTo 0).map { end.minusWeeks(it.toLong()) }
                val dated = eventsForDay.filter { local(it.at).toLocalDate() in dates }.sortedBy { it.at }
                fun minute(e: AssistPatternEvent) = local(e.at).toLocalTime().toSecondOfDay() / 60
                val candidates = dated.map { pivot ->
                    dated.filter { minute(it) in minute(pivot)..(minute(pivot) + 120) }.distinctBy { local(it.at).toLocalDate() }
                }.maxByOrNull { it.size }.orEmpty()
                if (candidates.size < 4) return@mapNotNull null
                val samples = candidates.associate { local(it.at).toLocalDate() to minute(it) }
                val minutes = samples.values.sorted()
                AssistHabit(key.first, key.second.value, dates.map { samples[it] }, minutes[minutes.size / 2] / 5 * 5, candidates)
                    .takeUnless { it.key in declined }
            }.sortedByDescending { it.sources.maxOf { source -> source.at } }
    }

    fun projectFacts(snapshot: FactVaultSnapshot, projectId: String?, now: Long): List<VaultFact> {
        if (!snapshot.assistConnected() || projectId.isNullOrBlank() || ':' in projectId) return emptyList()
        val allowed = snapshot.facts.filter {
            it.scope == "project:$projectId" &&
                it.memoryType !in setOf(STYLE, ROUTINE) &&
                MemoryEligibility.accepts(it, snapshot.settings, 0, 0, isLocal = true, includeLocalOnly = true, now = now)
        }.sortedByDescending { it.savedAtMillis }
        fun VaultFact.kind() = meaning?.kind ?: fact.relation.relationType.takeUnless { it == "REMEMBERS" } ?: memoryType
        return listOfNotNull(
            allowed.firstOrNull { it.kind() in setOf("DECISION", "PREFERS", "CORRECTION") },
            allowed.firstOrNull { it.kind() in setOf("CONSTRAINT", "REQUIREMENT") },
            allowed.firstOrNull { it.kind() in setOf("GOAL", "INTENT", "WORKING_ON", "NEXT_STEP", "TASK") }
        ).ifEmpty { allowed.take(2) }
    }
}

internal fun FactVaultSnapshot.assistConnected(): Boolean = enabled && settings.useInAssistant && settings.recallEnabled && !settings.sameChatOnly

internal fun FactVaultSnapshot.assistRoutineActive(id: String, now: Long = System.currentTimeMillis()): Boolean =
    assistConnected() &&
        facts.any {
            it.id == id &&
                it.scope == "personal" &&
                it.memoryType == AssistPersonalizationPolicy.ROUTINE &&
                it.source == "manual" &&
                it.localOnly &&
                MemoryEligibility.accepts(it, settings, 0, 0, isLocal = true, includeLocalOnly = true, now = now)
        }
