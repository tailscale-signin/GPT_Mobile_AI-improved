package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject

// Explicit host ports: captured workspace, in-memory storage, and unused UI paths.
data class GitHubConversationContext(val connectionUid: String, val owner: String, val repo: String, val ref: String, val commitSha: String, val mainProfileUid: String) {
    fun sameWorkspace(other: GitHubConversationContext): Boolean = connectionUid == other.connectionUid && owner.equals(other.owner, true) && repo.equals(other.repo, true) && ref == other.ref && mainProfileUid == other.mainProfileUid
}
class GitHubRepositoryStateStore {
    private val saved = mutableMapOf<Pair<String, String>, JsonObject>()
    suspend fun read(scope: String, key: String): JsonObject? = saved[scope to key]
    suspend fun write(scope: String, key: String, value: JsonObject) {
        saved[scope to key] = value
    }
    suspend fun remove(scope: String, key: String) {
        saved.remove(scope to key)
    }
    companion object {
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}
internal object GitHubReviewComparison {
    fun acceptsBaselineInput(value: String): Boolean = error("Baseline input validation is outside this host scope: ${value.length}")
}
internal fun GitHubChatDecision.notificationBinding(): String = error("Notification delivery is outside this host scope")
