package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A prior live admission permits internal parsing only; it never authorizes a source read. */
internal class PhoneRepositoryCachedAccess(
    private val store: GitHubRepositoryStateStore,
    private val connection: String,
    private val authority: String,
    private val context: GitHubConversationContext
) {
    private val fence = GitHubImmutableDiffCache(store, connection)
    private val repository = "/repos/${GitHubWorkspaceClient.segment(context.owner)}/${GitHubWorkspaceClient.segment(context.repo)}"
    private val scope = "phone-cached-preparation:" + GitHubRepositoryStateStore.digest("$connection:$authority")
    private val key = GitHubRepositoryStateStore.digest("${repository.lowercase()}:${context.commitSha}")

    suspend fun capture(): GitHubImmutableDiffCache.Generation? = fence.captureAuthority(authority, repository)

    suspend fun retain(generation: GitHubImmutableDiffCache.Generation?) {
        if (generation == null || fence.currentAuthority(authority, repository) != generation) return
        optional { store.write(scope, key, encode(generation)) }
    }

    suspend fun current(): Boolean {
        val generation = fence.currentAuthority(authority, repository) ?: return false
        return optional { store.read(scope, key) == encode(generation) } == true
    }

    private fun encode(generation: GitHubImmutableDiffCache.Generation): JsonObject = buildJsonObject {
        put("credential_generation", generation.credential)
        put("repository_generation", generation.repository)
        put("commit_sha", JsonPrimitive(context.commitSha))
    }

    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
