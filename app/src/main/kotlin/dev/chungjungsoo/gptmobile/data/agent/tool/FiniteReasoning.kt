package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Deterministic checks of caller-supplied finite premises. Both operations run entirely on device. */
internal object FiniteReasoning {
    val logicSchema = Json.parseToJsonElement(
        """{"type":"object","description":"One candidate is actual. Each statement lists the candidates for which it is true.","properties":{"candidates":{"type":"array","items":{"type":"string"},"minItems":1,"maxItems":32},"true_for":{"type":"array","items":{"type":"array","items":{"type":"string"}},"minItems":1,"maxItems":64},"true_count":{"type":"integer","minimum":0,"maximum":64}},"required":["candidates","true_for","true_count"],"additionalProperties":false}"""
    ).jsonObject
    val scheduleSchema = Json.parseToJsonElement(
        """{"type":"object","description":"Shortest nonpreemptive schedule on identical workers, one task per worker at a time. Tasks use the same time unit.","properties":{"workers":{"type":"integer","minimum":1,"maximum":8},"tasks":{"type":"array","minItems":1,"maxItems":8,"items":{"type":"object","properties":{"id":{"type":"string"},"duration":{"type":"integer","minimum":1,"maximum":1000000},"after":{"type":"array","items":{"type":"string"}}},"required":["id","duration","after"],"additionalProperties":false}}},"required":["workers","tasks"],"additionalProperties":false}"""
    ).jsonObject

    private fun JsonElement?.items(max: Int): JsonArray =
        (this as? JsonArray)?.takeIf { it.size <= max } ?: throw IllegalArgumentException("Expected a bounded array of at most $max entries.")

    private fun JsonElement?.name(): String =
        (this as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 64 }?.content
            ?: throw IllegalArgumentException("Expected a nonblank name of at most 64 characters.")

    private fun JsonElement?.integer(range: IntRange): Int =
        (this as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in range }
            ?: throw IllegalArgumentException("Expected an integer in ${range.first}..${range.last}.")

    private fun JsonElement?.fields(vararg names: String): JsonObject =
        (this as? JsonObject)?.takeIf { it.keys == names.toSet() } ?: throw IllegalArgumentException("Expected fields ${names.joinToString()}.")

    private fun JsonElement?.names(max: Int): List<String> = items(max).map { it.name() }.also {
        require(it.distinct().size == it.size) { "Duplicate names are ambiguous." }
    }

    fun logic(input: JsonElement): JsonObject {
        val problem = input.fields("candidates", "true_for", "true_count")
        val candidates = problem["candidates"].names(32)
        require(candidates.isNotEmpty()) { "Supply at least one candidate." }
        val statements = problem["true_for"].items(64).map { it.names(candidates.size).toSet() }
        require(statements.isNotEmpty() && statements.all { candidates.containsAll(it) }) { "Each statement must refer only to declared candidates." }
        val count = problem["true_count"].integer(0..statements.size)
        val matches = candidates.filter { candidate -> statements.count { candidate in it } == count }
        return buildJsonObject {
            put("consistent_candidates", JsonArray(matches.map(::JsonPrimitive)))
            put(
                "status",
                when (matches.size) {
                    0 -> "INCONSISTENT"
                    1 -> "UNIQUE"
                    else -> "AMBIGUOUS"
                }
            )
        }
    }

    private data class Task(val id: String, val duration: Int, val after: List<String>)

    fun schedule(input: JsonElement): JsonObject {
        val problem = input.fields("workers", "tasks")
        val workers = problem["workers"].integer(1..8)
        val tasks = problem["tasks"].items(8).map {
            val row = it.fields("id", "duration", "after")
            Task(row["id"].name(), row["duration"].integer(1..1_000_000), row["after"].names(7))
        }
        val indices = tasks.map { it.id }.withIndex().associate { it.value to it.index }
        require(tasks.isNotEmpty() && indices.size == tasks.size) { "Supply one to eight distinct task names." }
        val dependencies = tasks.map { task ->
            task.after.map { indices[it] ?: throw IllegalArgumentException("An undeclared prerequisite was referenced.") }
        }
        val finish = IntArray(tasks.size)
        val available = IntArray(minOf(workers, tasks.size))
        var best = Int.MAX_VALUE
        var bestFinish = intArrayOf()

        // Every feasible schedule has a topological start order. For that order the earliest
        // available identical worker can start each job no later than in the original schedule.
        fun visit(depth: Int, makespan: Int) {
            if (makespan >= best) return
            if (depth == tasks.size) {
                best = makespan
                bestFinish = finish.copyOf()
                return
            }
            val worker = available.indices.minBy { available[it] }
            val free = available[worker]
            for ((i, task) in tasks.withIndex()) {
                if (finish[i] != 0 || dependencies[i].any { finish[it] == 0 }) continue
                val end = maxOf(free, dependencies[i].maxOfOrNull { finish[it] } ?: 0) + task.duration
                available[worker] = end
                finish[i] = end
                visit(depth + 1, maxOf(makespan, end))
                available[worker] = free
                finish[i] = 0
            }
        }
        visit(0, 0)
        require(best != Int.MAX_VALUE) { "The task dependencies contain a cycle." }
        return buildJsonObject {
            put("minimum_duration", best)
            put("start_times", buildJsonObject { tasks.forEachIndexed { i, task -> put(task.id, bestFinish[i] - task.duration) } })
        }
    }
}
