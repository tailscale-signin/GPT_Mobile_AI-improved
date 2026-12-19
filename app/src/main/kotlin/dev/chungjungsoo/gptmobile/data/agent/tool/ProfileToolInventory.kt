package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One source of declarations, scoped to the receiving profile, provider, model and current grants. */
internal data class ProfileInventoryKey(val profile: String, val source: String, val authority: String)

@Serializable
internal data class ProfileToolEntry(
    val name: String,
    val alias: String,
    val description: String,
    val family: String,
    val input: JsonObject,
    val output: JsonObject? = null,
    val dependencies: List<String> = emptyList(),
    val permission: String,
    val assigned: Boolean,
    val remote: JsonObject? = null,
    val declaration: JsonObject? = null,
    val unavailableReason: String? = null,
    val schemaDialectVersion: Int = 0
) {
    /** An availability observation, never execution authority. Full schemas remain intact. */
    fun compileAdmission(onCompile: () -> Unit = {}): ProfileToolEntry {
        if (schemaDialectVersion == SCHEMA_DIALECT_VERSION) return this
        onCompile()
        val failure = try {
            dev.chungjungsoo.gptmobile.data.agent.CompiledToolContracts.compile(input)
            output?.let(dev.chungjungsoo.gptmobile.data.agent.CompiledToolContracts::compile)
            null
        } catch (failure: IllegalArgumentException) {
            failure
        } catch (failure: IllegalStateException) {
            failure
        }
        return copy(unavailableReason = failure?.let { "UNSUPPORTED_TOOL_SCHEMA: ${it.message.orEmpty().take(240)}" }, schemaDialectVersion = SCHEMA_DIALECT_VERSION)
    }
    val fingerprint by lazy {
        val inputHash = dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint.schema(input)
        val outputHash = output?.let(dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint::schema).orEmpty()
        GitHubRepositoryStateStore.digest("$name/$inputHash/$outputHash")
    }
    fun validate() {
        require(name.isNotBlank() && alias.isNotBlank()) { "Missing tool identity" }
        require(input["type"] == null || input["type"] == JsonPrimitive("object")) { "Tool arguments must be an object" }
        for (schema in listOfNotNull(input, output)) {
            require("properties" !in schema || schema["properties"] is JsonObject) { "Invalid schema properties" }
            if ("required" in schema) {
                val required = schema["required"] as? JsonArray
                require(required != null && required.all { it is JsonPrimitive && it.isString } && required.distinct().size == required.size) { "Invalid required fields" }
            }
        }
    }

    val recordDigest by lazy { GitHubRepositoryStateStore.digest(Json.encodeToString(serializer(), this)) }

    companion object {
        private const val SCHEMA_DIALECT_VERSION = 1
    }
}

internal data class ProfileInventory(
    val tools: List<ProfileToolEntry>,
    val observedAt: Long,
    val recovered: Boolean = false,
    val providerVersion: String? = null,
    val checkedAt: Long = observedAt,
    val persisted: Boolean = true
) {
    fun fresh(now: Long) = !recovered && checkedAt >= 0 && now - observedAt in 0 until 24 * 60 * 60_000L
}

internal data class ProfileToolHealth(
    val successes: Int,
    val failures: Int,
    val lastAt: Long,
    val lastError: String?,
    val lastSuccessAt: Long? = null,
    val lastFailureAt: Long? = null,
    val consecutiveFailures: Int = 0
) {
    val reliability: Int get() = ((successes.toLong() + 1) * 100 / (successes.toLong() + failures + 2)).toInt()

    companion object {
        fun observe(previous: ProfileToolHealth?, error: String?, at: Long) = ProfileToolHealth(
            (previous?.successes ?: 0) + if (error == null) 1 else 0,
            (previous?.failures ?: 0) + if (error == null) 0 else 1,
            at,
            error ?: previous?.lastError,
            if (error == null) at else previous?.lastSuccessAt,
            if (error != null) at else previous?.lastFailureAt,
            if (error == null) 0 else (previous?.consecutiveFailures ?: 0) + 1
        )
    }
}
