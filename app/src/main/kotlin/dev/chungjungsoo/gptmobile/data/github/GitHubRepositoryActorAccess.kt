package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Actor-level repository rights are not credential endpoint permissions or task consent. */
internal enum class GitHubRepositoryActorAccess {
    ALLOWED,
    DENIED,
    UNKNOWN;

    companion object {
        fun observe(repository: JsonObject?): GitHubRepositoryActorAccess {
            val permissions = repository?.get("permissions") as? JsonObject
            if (permissions != null) {
                if (listOf("push", "maintain", "admin").any { permissions[it] == JsonPrimitive(true) }) return ALLOWED
                if (permissions["push"] == JsonPrimitive(false)) return DENIED
            }
            return when (repository?.get("viewer_permission")) {
                JsonPrimitive("ADMIN"), JsonPrimitive("MAINTAIN"), JsonPrimitive("WRITE") -> ALLOWED
                JsonPrimitive("READ"), JsonPrimitive("TRIAGE") -> DENIED
                else -> UNKNOWN
            }
        }
    }
}
