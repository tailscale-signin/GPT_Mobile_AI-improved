package dev.chungjungsoo.gptmobile.data.rag

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Source-bound extraction: external text, code, questions and secrets are not personal observations. */
internal object MemoryLearning {
    private val optOut = Regex("(?i)\\b(?:do not|don't|don’t|never)\\s+(?:remember|save|store|memorize)\\b")
    private val credentials = Regex("(?i)\\bghs_[A-Za-z0-9._-]{36,}|\\b(?:password|api[_ -]?key|access[_ -]?token|secret[_ -]?key|bearer)\\b|\\b(?:sk|ghp|github_pat)-?[A-Za-z0-9_]{16,}|-----BEGIN .*PRIVATE KEY")

    // Android's ICU treats [:] as an unfinished POSIX property, unlike desktop Java.
    private val explicit = Regex("(?i)^(?:please\\s+)?(?:remember(?:\\s+that)?|save\\s+this(?:\\s+fact)?:?)[ :]+(.+)$")

    fun statements(text: String): List<String> {
        if (optOut.containsMatchIn(text)) return emptyList()
        var code = false
        return text.lineSequence().mapNotNull { line ->
            val value = line.trim()
            if (value.startsWith("```") || value.startsWith("~~~")) {
                code = !code
                null
            } else if (code || value.startsWith('>')) {
                null
            } else {
                value
            }
        }.flatMap { it.split(Regex("(?<=[.!?])\\s+")).asSequence() }
            .map { it.trim().trimEnd('.', '!') }
            .filterNot { Regex("(?i)^(?:if|suppose|imagine|for example|example:|user:|assistant:)\\b|\\b(?:said|says|claims|claimed|quoted|reported)\\b").containsMatchIn(it) }
            .filter { it.length in 4..1000 && '?' !in it && !it.startsWith('"') && !it.startsWith('“') && !credentials.containsMatchIn(it) }
            .take(32).toList()
    }

    fun hasExplicitRequest(text: String): Boolean = explicit.containsMatchIn(text)

    fun observation(text: String): KnowledgeFact = KnowledgeFact(
        KnowledgeEntity("user", "User", "PERSON"),
        KnowledgeRelation("user", "REMEMBERS", text.lowercase(Locale.ROOT), context = text),
        KnowledgeEntity(text.lowercase(Locale.ROOT), text, "OBSERVATION")
    )

    fun meaning(text: String): MemoryMeaning? = MemoryMeaningPolicy.extract(text)

    fun extract(text: String, sensitivity: Int, meaningEnabled: Boolean = true): List<KnowledgeFact> = statements(text).flatMap { statement ->
        val request = explicit.matchEntire(statement)
        val value = request?.groupValues?.get(1) ?: statement
        val graph = KnowledgeGraphEngine()
        graph.extractAndStoreFromText(value, sensitivity)
        val facts = graph.getAllEntities().flatMap { graph.querySubgraph(it.id, 1) }.toMutableList()
        val target = "([^.!?;\\n]{1,250})"
        val patterns = listOf(
            Regex("(?iu)^(?:my name is|call me) $target$") to "NAMED",
            Regex("(?iu)^(?:I work as|I am|I'm|I’m) (?:a|an) $target$") to "OCCUPATION",
            Regex("(?iu)^my (?:time ?zone) is $target$") to "TIMEZONE",
            Regex("(?iu)^my pronouns are $target$") to "PRONOUNS",
            Regex("(?iu)^(?:I (?:avoid|dislike)|I cannot eat|I can't eat) $target$") to "AVOIDS",
            Regex("(?iu)^(?:I teach|I instruct|my course is) $target$") to "TEACHES",
            Regex("(?iu)^(?:I am interested in|I’m interested in|I enjoy|I love) $target$") to "INTERESTED_IN",
            Regex("(?iu)^(?:I need|I require|my budget is|my deadline is) $target$") to "CONSTRAINT",
            Regex("(?iu)^(?:I own|my (?:phone|computer|laptop) is) $target$") to "OWNS",
            Regex("(?iu)^(?:I live in|I am based in|I'm based in|I’m based in) $target$") to "LOCATED_IN",
            Regex("(?iu)^(?:I prefer|I like|my favorite(?: [^.!?;]{1,60})? is) $target$") to "PREFERS",
            Regex("(?iu)^(?:I use|I mainly use|I primarily use) $target$") to "USES",
            Regex("(?iu)^(?:my goal is|I am trying to|I'm trying to|I’m trying to) $target$") to "GOAL",
            Regex("(?iu)^(?:I (?:prefer replies|prefer responses|prefer answers) in|please (?:reply|respond|answer) in) $target$") to "RESPONSE_LANGUAGE"
        ) + if (sensitivity >= 40) listOf(Regex("(?iu)^(?:I am|I'm|I’m) (?:working on|building|developing|learning|studying) $target$") to "WORKING_ON") else emptyList()
        patterns.forEach { (pattern, relation) ->
            pattern.matchEntire(value)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() && !Regex("(?i)\\b(?:not|never|maybe|if)\\b").containsMatchIn(it) }?.let { name ->
                facts += KnowledgeFact(KnowledgeEntity("user", "User", "PERSON"), KnowledgeRelation("user", relation, name.lowercase(Locale.ROOT), context = statement), KnowledgeEntity(name.lowercase(Locale.ROOT), name, "FACT"))
            }
        }
        val meaning = if (meaningEnabled) meaning(value) else null
        // Existing goals/constraints already receive meaning from their source context.
        // Do not duplicate them or bypass the sensitivity gate for bare wants/needs.
        val needsEpisode = meaning != null && (meaning.kind != "INTENT" || (facts.isEmpty() && (sensitivity > 50 || request != null)))
        if (needsEpisode) {
            val normalized = value.lowercase(Locale.ROOT)
            facts += KnowledgeFact(
                KnowledgeEntity("user", "User", "PERSON"),
                KnowledgeRelation("user", "MEMORY_EPISODE", normalized, context = statement),
                KnowledgeEntity(normalized, value, "EPISODE")
            )
        }
        if (request != null && facts.isEmpty()) facts += observation(value)
        facts.map { it.copy(relation = it.relation.copy(context = statement)) }
    }.filter { MemoryCapturePolicy.accepts(it, sensitivity) }

    /** The model may select whole statements, but cannot rewrite or fabricate what the user said. */
    fun modelObservations(text: String, response: JsonObject, sensitivity: Int): List<KnowledgeFact> {
        val originals = statements(text)
        return (response["observations"] as? JsonArray).orEmpty().mapNotNull { item ->
            val row = item as? JsonObject ?: return@mapNotNull null
            val quote = (row["quote"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
            val original = originals.firstOrNull { it.equals(quote.trim().trimEnd('.', '!'), ignoreCase = true) } ?: return@mapNotNull null
            val kind = (row["kind"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val relation = when (kind) {
                "preference" -> "PREFERS"
                "profile" -> "PROFILE"
                "project" -> "WORKING_ON"
                "goal" -> "GOAL"
                "constraint" -> "CONSTRAINT"
                "interest" -> "INTERESTED_IN"
                "intent", "decision", "requirement", "failure", "correction" -> "MEMORY_EPISODE"
                else -> return@mapNotNull null
            }
            val fact = observation(original).let {
                it.copy(
                    relation = it.relation.copy(relationType = relation),
                    target = if (relation == "MEMORY_EPISODE") it.target.copy(type = "EPISODE", attributes = mapOf("memoryKind" to kind.uppercase(Locale.ROOT))) else it.target
                )
            }
            fact.takeIf { MemoryCapturePolicy.accepts(it, sensitivity) }
        }.distinctBy { it.target.id }
    }
}
