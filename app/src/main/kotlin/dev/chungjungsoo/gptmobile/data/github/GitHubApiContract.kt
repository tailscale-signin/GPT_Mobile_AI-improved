package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Bounded transport metadata. Endpoint requirements are not evidence of granted permissions. */
internal object GitHubApiContract {
    fun headers(version: String, transport: String, header: (String) -> String?): JsonObject = buildJsonObject {
        put("api_version_requested", version)
        put("transport", transport)
        safe(header("X-GitHub-Api-Version-Selected"), 32)?.let { put("api_version_selected", it) }
        safe(header("Deprecation"), 160)?.let { put("deprecation", it) }
        safe(header("Sunset"), 160)?.let { put("sunset", it) }
        put("deprecation_observed", !header("Deprecation").isNullOrBlank() || !header("Sunset").isNullOrBlank())
        put(
            "rate_limit",
            buildJsonObject {
                for ((field, name) in listOf("limit" to "X-RateLimit-Limit", "remaining" to "X-RateLimit-Remaining", "used" to "X-RateLimit-Used", "reset" to "X-RateLimit-Reset")) {
                    header(name)?.toLongOrNull()?.takeIf { it >= 0 }?.let { put(field, it) }
                }
                safe(header("X-RateLimit-Resource"), 32)?.let { put("resource", it) }
                safe(header("Retry-After"), 80)?.let { put("retry_after", it) }
            }
        )
        put(
            "permission_observation",
            buildJsonObject {
                put("grant_status", "UNVERIFIED")
                val scopes = safe(header("X-OAuth-Scopes"), 2048)
                put("token_scopes_state", if (scopes == null) "NOT_REPORTED" else "REPORTED")
                scopes?.let { put("oauth_scopes", it) }
                if (GitHubCredentialScope.excessive(scopes)) put("credential_warning", GitHubCredentialScope.WARNING)
                safe(header("X-Accepted-OAuth-Scopes"), 2048)?.let { put("accepted_oauth_scopes", it) }
                safe(header("X-Accepted-GitHub-Permissions"), 2048)?.let { put("accepted_github_permissions", it) }
                // SSO headers can contain a one-time authorization URL; retain only the state.
                header("X-GitHub-SSO")?.substringBefore(';')?.trim()?.takeIf { it in setOf("required", "partial-results") }?.let { put("sso_requirement", it) }
                put("endpoint_requirements_are_grants", false)
            }
        )
    }

    fun invalidField(field: String): Nothing = throw GitHubApiContractFailure(
        buildJsonObject {
            put("schema", "github.api-contract.v1")
            put("status", "FAILED")
            put("scope", "CONSUMED_RESPONSE_ENVELOPE")
            put("additive_fields_accepted", true)
            put("breaking_change_cause", "UNDETERMINED")
            put("missing_or_invalid_fields", JsonArray(listOf(JsonPrimitive(field))))
        }
    )

    /** Validate the consumed REST/GraphQL envelope while accepting additional fields. */
    fun assess(path: String, status: Int, payload: JsonElement, transport: String = "REST", method: String = "GET"): JsonObject {
        val route = path.substringBefore('?')
        val problems = mutableListOf<String>()
        var covered = true
        fun objectRoot(): JsonObject? = (payload as? JsonObject).also { if (it == null) problems += "$:object" }
        fun collection(root: JsonObject?, key: String) {
            if (root == null) return
            if (root[key] !is JsonArray) problems += "$key:array"
            root["total_count"]?.let { total ->
                if ((total as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.let { it >= 0 } != true) problems += "total_count:nonnegative_integer"
            }
        }
        if (status == 204 || status == 304) {
            covered = false
        } else if (transport == "GRAPHQL") {
            val root = objectRoot()
            if (root != null) {
                if (root["data"] !is JsonObject && root["errors"] !is JsonArray) problems += "data_or_errors:object_or_array"
                if ("data" in root && root["data"] != JsonNull && root["data"] !is JsonObject) problems += "data:object_or_null"
                if ("errors" in root && root["errors"] !is JsonArray) problems += "errors:array"
            }
        } else if (method != "GET") {
            if (payload !is JsonObject && payload !is JsonArray) problems += "$:object_or_array" else covered = false
        } else {
            val arrayRoute = Regex("/repos/[^/]+/[^/]+/(?:branches|commits|pulls|issues|releases|tags|labels|milestones|rulesets|pulls/[0-9]+/(?:files|comments|reviews|commits)|issues/[0-9]+/(?:comments|events|timeline|labels))").matches(route)
            when {
                arrayRoute -> if (payload !is JsonArray) problems += "$:array"
                route.matches(Regex("/repos/[^/]+/[^/]+/actions/workflows")) -> collection(objectRoot(), "workflows")
                route.matches(Regex("/repos/[^/]+/[^/]+/actions/(?:runs|workflows/[^/]+/runs)")) -> collection(objectRoot(), "workflow_runs")
                route.matches(Regex("/repos/[^/]+/[^/]+/actions/runs/[0-9]+(?:/attempts/[0-9]+)?/jobs")) -> collection(objectRoot(), "jobs")
                route.matches(Regex("/repos/[^/]+/[^/]+/actions/(?:artifacts|runs/[0-9]+/artifacts)")) -> collection(objectRoot(), "artifacts")
                route.startsWith("/search/") -> collection(objectRoot(), "items")
                route.endsWith("/check-runs") -> collection(objectRoot(), "check_runs")
                payload !is JsonObject && payload !is JsonArray -> problems += "$:object_or_array"
                else -> covered = false
            }
        }
        return buildJsonObject {
            put("schema", "github.api-contract.v1")
            put(
                "status",
                if (problems.isNotEmpty()) {
                    "FAILED"
                } else if (covered) {
                    "PASSED"
                } else {
                    "NOT_COVERED"
                }
            )
            put("scope", "CONSUMED_RESPONSE_ENVELOPE")
            put("additive_fields_accepted", true)
            put("breaking_change_cause", "UNDETERMINED")
            put("missing_or_invalid_fields", JsonArray(problems.distinct().map(::JsonPrimitive)))
        }
    }

    private fun safe(value: String?, limit: Int): String? = value?.takeIf { it.length <= limit && it.none(Char::isISOControl) }
}

internal class GitHubApiContractFailure(val evidence: JsonObject) :
    IllegalStateException(
        "GITHUB_API_CONTRACT_VIOLATION: the response does not match the consumed endpoint contract. Retain its request receipt and inspect the declared API version. An accepted mutation requires reconciliation before retry."
    )
