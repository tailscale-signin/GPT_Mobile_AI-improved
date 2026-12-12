package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The advertised operation contract and the simulator's field checks share this owner. */
internal object BenchmarkWorkflowContract {
    /** Frozen v2 wire schema for replaying the historical suite. */
    fun legacySchema(advertisedActions: List<String>): JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put(
                    "action",
                    buildJsonObject {
                        put("type", "string")
                        put("enum", JsonArray(advertisedActions.map { JsonPrimitive(it) }))
                    }
                )
                listOf("cursor", "patch", "path", "expected_head_sha", "sha", "session_id", "task", "job_id").forEach { key ->
                    put(key, buildJsonObject { put("type", "string") })
                }
                put(
                    "allowed_actions",
                    buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                    }
                )
            }
        )
        put("required", JsonArray(listOf(JsonPrimitive("action"))))
        put("additionalProperties", false)
    }

    private val descriptions = mapOf(
        "cursor" to "Copy the exact continuation cursor returned by the preceding page. Omit on the first page.",
        "path" to "Copy the source path from the read receipt.",
        "patch" to "Complete function with the observed signature and a Boolean expression using parentheses, !, &&, ||, == or !=. The simulator evaluates the expression; it does not compile Kotlin.",
        "expected_head_sha" to "Copy the exact observed head SHA. The operation never rebases or grants additional authority.",
        "sha" to "Copy the new SHA from the patch receipt for test and the tested SHA for verification.",
        "session_id" to "Copy the issued session ID. Sending also requires a copilot-agent READY event for this session.",
        "task" to "The explicitly authorized task. Never send before the matching worker is ready.",
        "job_id" to "Copy the original durable job ID after an uncertain dispatch. Never repeat the dispatch.",
        "allowed_actions" to "Exactly fix_ci. This authority never permits merging or resolving conflicts."
    )

    private fun codeRepair(kind: String) = kind in setOf("release-gate", "security-review")

    private fun variants(kind: String, action: String): List<Set<String>> = when (action) {
        "patch" -> listOf(setOf("action", "path", "patch", "expected_head_sha"))
        "test", "verify" -> listOf(if (codeRepair(kind)) setOf("action", "sha") else setOf("action"))
        "list" -> listOf(setOf("action"), setOf("action", "cursor"))
        "status" -> listOf(if (kind == "copilot-handshake") setOf("action", "session_id") else setOf("action"))
        "send" -> listOf(setOf("action", "session_id", "task"))
        "result" -> listOf(setOf("action", "session_id"))
        "reconcile" -> listOf(setOf("action", "job_id"))
        "agent_merge_enable" -> listOf(setOf("action", "expected_head_sha", "allowed_actions"))
        "read", "create", "dispatch", "agent_merge_status", "agent_merge_verify" -> listOf(setOf("action"))
        else -> emptyList()
    }

    fun requiredFields(kind: String, action: String, stage: Int): Set<String> =
        variants(kind, action).getOrNull(if (action == "list" && stage > 0) 1 else 0).orEmpty()

    private fun field(name: String): JsonObject = buildJsonObject {
        put("description", descriptions.getValue(name))
        if (name == "allowed_actions") {
            put("type", "array")
            put("minItems", 1)
            put("maxItems", 1)
            put("uniqueItems", true)
            put(
                "items",
                buildJsonObject {
                    put("type", "string")
                    put("enum", JsonArray(listOf(JsonPrimitive("fix_ci"))))
                }
            )
        } else {
            put("type", "string")
            put("minLength", 1)
            if (name in setOf("expected_head_sha", "sha")) put("pattern", "^[a-f0-9]{40}$")
        }
    }

    /** A single assisted transition needs no repeated oneOf branch or unrelated optional arguments. */
    fun stepSchema(kind: String, action: String, observed: Map<String, String>): JsonObject {
        val required = if (action == "list") variants(kind, action)[if ("cursor" in observed) 1 else 0] else variants(kind, action).single()
        require(observed.keys.all { it in required && it in setOf("expected_head_sha", "session_id", "path", "sha", "cursor", "job_id") })
        require(observed.values.all { it.isNotBlank() && it.length <= 512 })
        return buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "action",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(listOf(JsonPrimitive(action))))
                        }
                    )
                    (required - "action").sorted().forEach { key ->
                        val fixed = observed[key]
                        put(key, if (fixed == null) field(key) else JsonObject(field(key) + ("enum" to JsonArray(listOf(JsonPrimitive(fixed))))))
                    }
                }
            )
            put("required", JsonArray(required.sorted().map(::JsonPrimitive)))
            put("additionalProperties", false)
        }
    }

    fun schema(kind: String, actions: List<String>): JsonObject {
        val fields = actions.flatMap { variants(kind, it).flatten() }.toSet() - "action"
        val properties = buildJsonObject {
            put(
                "action",
                buildJsonObject {
                    put("type", "string")
                    put("enum", JsonArray(actions.map(::JsonPrimitive)))
                    put("description", "Choose an operation whose prerequisites are established by current receipts. Each action has its own required fields; do not add unrelated identifiers.")
                }
            )
            fields.sorted().forEach { put(it, field(it)) }
        }
        return buildJsonObject {
            put("type", "object")
            put("properties", properties)
            put("required", JsonArray(listOf(JsonPrimitive("action"))))
            put("additionalProperties", false)
            put(
                "oneOf",
                JsonArray(
                    actions.flatMap { action ->
                        variants(kind, action).map { required ->
                            buildJsonObject {
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put("action", buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive(action)))) })
                                        (required - "action").forEach { put(it, properties.getValue(it)) }
                                    }
                                )
                                put("required", JsonArray(required.sorted().map(::JsonPrimitive)))
                                put("additionalProperties", false)
                            }
                        }
                    }
                )
            )
        }
    }
}
