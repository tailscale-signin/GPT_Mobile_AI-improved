package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Retain only explicit pending dependency identities; missing evidence is not an empty set. */
internal object GitHubAcceptanceDependencies {
    val fields = setOf("pending_dependency_count", "pending_dependency_hashes", "pending_dependency_coverage")
    data class Observation(val count: Int, val hashes: Set<String>, val complete: Boolean)

    fun project(row: JsonObject): JsonObject {
        val pending = row["pending_dependencies"] as? JsonArray ?: return JsonObject(emptyMap())
        if (pending.size > 4096) return JsonObject(emptyMap())
        val identities = pending.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
        if (identities.any { it.isNullOrBlank() || it.length > 1024 }) return JsonObject(emptyMap())
        val hashes = identities.filterNotNull().distinct().map { identity ->
            MessageDigest.getInstance("SHA-256").digest(("gptmobile.acceptance-dependency.v1:" + identity).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
        return buildJsonObject {
            put("pending_dependency_count", hashes.size)
            put("pending_dependency_hashes", JsonArray(hashes.take(32).map(::JsonPrimitive)))
            put("pending_dependency_coverage", if (hashes.size <= 32) "COMPLETE" else "PARTIAL")
        }
    }

    fun read(row: JsonObject): Observation? {
        val count = (row["pending_dependency_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..4096 } ?: return null
        val values = row["pending_dependency_hashes"] as? JsonArray ?: return null
        val hashes = values.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull ?: return null }
        if (hashes.size > 32 || hashes.size != hashes.distinct().size || hashes.any { !it.matches(Regex("[a-f0-9]{64}")) }) return null
        val coverage = (row["pending_dependency_coverage"] as? JsonPrimitive)?.contentOrNull
        if (coverage !in setOf("COMPLETE", "PARTIAL") || count < hashes.size || (coverage == "COMPLETE") != (count == hashes.size)) return null
        return Observation(count, hashes.toSet(), coverage == "COMPLETE")
    }

    fun valid(row: JsonObject): Boolean = row.keys.none { it in fields } || read(row) != null
}
