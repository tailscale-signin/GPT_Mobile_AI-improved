package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.FiniteReasoning
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Whole-request grammars only: unsupported or additional premises never become a guessed solver input. */
internal object RequestedFiniteAnswer {
    private val boxes = Regex(
        """(?i)Exactly one of three boxes contains a coin\. Label ([A-Z]) says (?:the coin|it) is (not )?in ([A-Z]); label ([A-Z]) says (?:the coin|it) is (not )?in ([A-Z]); label ([A-Z]) says (?:the coin|it) is (not )?in ([A-Z])\. Exactly (one|two|three|0|1|2|3) labels? (?:is|are) true\. Which box contains the coin\?"""
    )
    private val schedule = Regex(
        """(?i)Jobs ([A-Z]), ([A-Z]), ([A-Z]) take ([1-9][0-9]{0,5}), ([1-9][0-9]{0,5}), ([1-9][0-9]{0,5}) minutes\. ([A-Z]) needs ([A-Z]) finished; ([A-Z]) is independent\. (One|Two|Three|Four|Five|Six|Seven|Eight|[1-8]) workers? each do one job at a time\. What is the earliest time all jobs finish\?"""
    )
    private val format = Regex("""(?i)\s*(?:Return exactly one uppercase letter: [A-Z], [A-Z], or [A-Z]\.|Return (?:only (?:the |a )?(?:number|integer)|a whole number in digits(?:, without units or other text)?)[.!]?)\s*$""")
    private fun count(value: String) = when (value.lowercase()) {
        "one" -> 1
        "two" -> 2
        "three" -> 3
        "four" -> 4
        "five" -> 5
        "six" -> 6
        "seven" -> 7
        "eight" -> 8
        else -> value.toInt()
    }

    data class Observation(val operation: String, val premises: JsonObject, val target: String, val result: JsonObject, val matches: Boolean?) {
        fun json() = buildJsonObject {
            put("schema", "requested-finite-verification-v1")
            put("operation", operation)
            put("parsed_premises", premises)
            put("requested_target", target)
            put("solver_result", result)
            matches?.let { put("answer_matches", it) }
            put("authority", "ACCEPTED_USER_PREMISES_ONLY")
        }
    }

    fun observe(request: String, answer: String): Observation? {
        if (request.length > 4096) return null
        val problem = request.trim().replace(format, "").trim()
        boxes.matchEntire(problem)?.let { matched ->
            val groups = matched.groupValues
            val candidates = listOf(groups[1], groups[4], groups[7]).map { it.uppercase() }
            if (candidates.distinct().size != 3) return null
            val truth = listOf(1, 4, 7).map { offset ->
                val referenced = groups[offset + 2].uppercase()
                if (referenced !in candidates) return null
                if (groups[offset + 1].isBlank()) listOf(referenced) else candidates.filter { it != referenced }
            }
            val premises = buildJsonObject {
                put("candidates", JsonArray(candidates.map(::JsonPrimitive)))
                put("true_for", JsonArray(truth.map { JsonArray(it.map(::JsonPrimitive)) }))
                put("true_count", count(groups[10]))
            }
            val result = FiniteReasoning.logic(premises)
            val expected = (result["consistent_candidates"] as? JsonArray)?.singleOrNull() as? JsonPrimitive
            val supplied = Regex("(?i)(?:Box\\s+)?([A-Z])\\.?").matchEntire(answer.trim())?.groupValues?.get(1)?.uppercase()
            return Observation("FINITE_LOGIC", premises, "COIN_BOX", result, expected?.let { it.content == supplied })
        }
        schedule.matchEntire(problem)?.let { matched ->
            val groups = matched.groupValues
            val names = groups.subList(1, 4).map { it.uppercase() }
            val dependent = groups[7].uppercase()
            val prerequisite = groups[8].uppercase()
            val independent = groups[9].uppercase()
            if (names.distinct().size != 3 || setOf(dependent, prerequisite, independent) != names.toSet()) return null
            val premises = buildJsonObject {
                put("workers", count(groups[10]))
                put(
                    "tasks",
                    JsonArray(
                        names.mapIndexed { index, name ->
                            buildJsonObject {
                                put("id", name)
                                put("duration", groups[index + 4].toInt())
                                put("after", JsonArray(if (name == dependent) listOf(JsonPrimitive(prerequisite)) else emptyList()))
                            }
                        }
                    )
                )
            }
            val result = FiniteReasoning.schedule(premises)
            val expected = (result["minimum_duration"] as? JsonPrimitive)?.contentOrNull
            val supplied = Regex("([0-9]{1,8})(?: minutes?)?\\.?").matchEntire(answer.trim())?.groupValues?.get(1)
            return Observation("FINITE_SCHEDULE", premises, "MINIMUM_ALL_JOBS_FINISHED_MINUTES", result, expected?.let { it == supplied })
        }
        return null
    }

    fun failure(request: String, answer: String): String? {
        val observation = observe(request, answer) ?: return null
        return when (observation.matches) {
            true -> null
            false -> "INCORRECT_${observation.operation}_TARGET"
            null -> "${observation.operation}_PREMISES_UNRESOLVED"
        }
    }
}
