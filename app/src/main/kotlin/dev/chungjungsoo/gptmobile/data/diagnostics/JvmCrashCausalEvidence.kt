package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Local crash evidence only: bounded types/frames and process identity, never messages, paths or a causal guess. */
internal object JvmCrashCausalEvidence {
    private val typePattern = Regex("[A-Za-z_$][A-Za-z0-9_.$]{0,239}")
    private val framePattern = Regex("[A-Za-z_$][A-Za-z0-9_.$]{0,239}#[A-Za-z_$<>][A-Za-z0-9_$<>-]{0,159}")
    private val sessionPattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")

    fun capture(error: Throwable, processId: Int, sessionId: String, occurredAtMillis: Long): JsonObject? {
        if (error is VirtualMachineError || error is ThreadDeath) return null
        if (processId <= 0 || !sessionPattern.matches(sessionId) || occurredAtMillis <= 0) return null
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val chain = mutableListOf<JsonObject>()
        var current: Throwable? = error
        while (current != null && chain.size < 8 && seen.add(current)) {
            val failure = current
            val type = failure.javaClass.name.takeIf(typePattern::matches) ?: "UnrecognizedThrowable"
            val stack = failure.stackTrace.take(64)
            val application = stack.filter { it.className.startsWith("dev.chungjungsoo.gptmobile.") }
            var frameCharacters = 0
            val frames = (application.take(1) + stack.take(2) + application.drop(1).take(3) + stack).mapNotNull { frame ->
                "${frame.className}#${frame.methodName}".takeIf(framePattern::matches)
            }.distinct().filter { frame ->
                (frameCharacters + frame.length + 4 <= 400).also { if (it) frameCharacters += frame.length + 4 }
            }.take(8)
            chain += buildJsonObject {
                put("type", type)
                put("frames", JsonArray(frames.map(::JsonPrimitive)))
            }
            current = failure.cause
        }
        return buildJsonObject {
            put("schema", "gptmobile.jvm-crash-causal.v1")
            put("process_id", processId)
            put("process_session_id", sessionId)
            put("occurred_at_ms", occurredAtMillis)
            put("cause_chain", JsonArray(chain))
            chain.lastOrNull()?.get("type")?.let { put(if (current == null) "root_exception_type" else "deepest_observed_exception_type", it) }
            put("chain_complete", current == null)
            put("root_cause_attribution", "NOT_ESTABLISHED")
        }
    }

    fun validate(value: JsonObject?): JsonObject? {
        value ?: return null
        if (value["schema"] != JsonPrimitive("gptmobile.jvm-crash-causal.v1") || value.toString().encodeToByteArray().size > 7000) return null
        if (value.keys.any { it !in setOf("schema", "process_id", "process_session_id", "occurred_at_ms", "cause_chain", "root_exception_type", "deepest_observed_exception_type", "chain_complete", "root_cause_attribution", "process_exit") }) return null
        if ((value["process_id"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } != true || (value["occurred_at_ms"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } != true) return null
        if ((value["process_session_id"] as? JsonPrimitive)?.contentOrNull?.let(sessionPattern::matches) != true || value["root_cause_attribution"] != JsonPrimitive("NOT_ESTABLISHED")) return null
        val chain = value["cause_chain"] as? JsonArray ?: return null
        if (chain.size !in 1..8 ||
            chain.any { raw ->
                val row = raw as? JsonObject
                val frames = row?.get("frames") as? JsonArray
                row == null || row.keys != setOf("type", "frames") || (row["type"] as? JsonPrimitive)?.contentOrNull?.let(typePattern::matches) != true || frames == null || frames.size > 8 || frames.any { (it as? JsonPrimitive)?.contentOrNull?.let(framePattern::matches) != true }
            }
        ) {
            return null
        }
        if (value["chain_complete"] !in setOf(JsonPrimitive(true), JsonPrimitive(false))) return null
        val typeKey = if (value["chain_complete"] == JsonPrimitive(true)) "root_exception_type" else "deepest_observed_exception_type"
        if (value[typeKey] != (chain.last() as JsonObject)["type"]) return null
        if ("process_exit" in value && value["process_exit"] !is JsonObject) return null
        (value["process_exit"] as? JsonObject)?.let { exit ->
            if (exit.keys != setOf("reason", "timestamp_ms", "join") || exit["reason"] != JsonPrimitive("JVM_CRASH") || exit["join"] != JsonPrimitive("EXACT_PID_SESSION_AND_CRASH_WINDOW") || (exit["timestamp_ms"] as? JsonPrimitive)?.longOrNull?.let { it >= (value["occurred_at_ms"] as JsonPrimitive).longOrNull!! && it - (value["occurred_at_ms"] as JsonPrimitive).longOrNull!! <= 60_000 } != true) return null
        }
        return value
    }

    fun joinExit(value: JsonObject?, processId: Int, sessionId: String?, timestamp: Long): JsonObject? {
        val evidence = validate(value) ?: return null
        if (evidence["process_id"] != JsonPrimitive(processId) || evidence["process_session_id"] != JsonPrimitive(sessionId)) return null
        val crash = (evidence["occurred_at_ms"] as JsonPrimitive).longOrNull ?: return null
        if (timestamp < crash || timestamp - crash > 60_000) return null
        return JsonObject(
            evidence + (
                "process_exit" to buildJsonObject {
                    put("reason", "JVM_CRASH")
                    put("timestamp_ms", timestamp)
                    put("join", "EXACT_PID_SESSION_AND_CRASH_WINDOW")
                }
                )
        )
    }
}
