package dev.chungjungsoo.gptmobile.data.github

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Pinned comparison bodies share encrypted source retention, never execution-receipt capacity. */
internal class GitHubImmutableDiffCache(private val store: GitHubRepositoryStateStore, private val connection: String) {
    data class Generation(val credential: String, val repository: String)

    private val unavailable = ConcurrentHashMap.newKeySet<String>()

    /** Capture before dispatch; a late success cannot inherit a newer denial fence. */
    suspend fun capture(requestIdentity: String, path: String): Generation? {
        if (!GitHubResponseCache.isImmutableComparison(path)) return null
        return captureAuthority(requestIdentity, path)
    }

    /** Internal maintenance receipts share the observed-denial fence, never source payloads. */
    suspend fun captureAuthority(requestIdentity: String, path: String): Generation? {
        if (repository(path) == null) return null
        val scope = scope(requestIdentity)
        if (scope in unavailable) return null
        return optional {
            for (key in listOf(CREDENTIAL_GENERATION, repositoryGeneration(path))) {
                if (store.readSourceGeneration(scope, key) == null) {
                    store.update(scope, key) { it ?: newGeneration() }
                }
            }
            current(scope, path)
        }
    }

    suspend fun currentAuthority(requestIdentity: String, path: String): Generation? {
        if (repository(path) == null || scope(requestIdentity) in unavailable) return null
        return optional { current(scope(requestIdentity), path) }
    }

    suspend fun read(requestIdentity: String, path: String): GitHubResponseCache.Entry? {
        if (!GitHubResponseCache.isImmutableComparison(path)) return null
        val scope = scope(requestIdentity)
        if (scope in unavailable) return null
        return optional {
            val record = store.read(scope, key(path)) ?: return@optional null
            if (record["version"] != JsonPrimitive(2) || record["path"] != JsonPrimitive(path)) return@optional null
            val generation = current(scope, path) ?: return@optional null
            if (record["credential_generation"] != JsonPrimitive(generation.credential) || record["repository_generation"] != JsonPrimitive(generation.repository)) return@optional null
            val value = record["body"] as? JsonObject ?: return@optional null
            val observed = (record["observed_at_millis"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return@optional null
            GitHubResponseCache.Entry(
                etag = (record["etag"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                value = value,
                storedAtMillis = observed,
                immutable = true,
                link = (record["link"] as? JsonPrimitive)?.contentOrNull
            )
        }
    }

    suspend fun write(requestIdentity: String, path: String, value: JsonElement, etag: String?, link: String?, observedAtMillis: Long, generation: Generation) {
        if (!GitHubResponseCache.isImmutableComparison(path) || value !is JsonObject || observedAtMillis <= 0) return
        val scope = scope(requestIdentity)
        if (scope in unavailable) return
        optional {
            if (current(scope, path) != generation) return@optional
            val record = buildJsonObject {
                put("version", 2)
                put("path", path)
                put("credential_generation", generation.credential)
                put("repository_generation", generation.repository)
                put("body", value)
                put("etag", etag.orEmpty())
                put("observed_at_millis", observedAtMillis)
                link?.let { put("link", it) }
            }
            if (record.toString().encodeToByteArray().size <= GitHubRepositoryStateStore.MAX_RECORD_BYTES - 28) {
                store.write(scope, key(path), record)
            }
        }
    }

    /** HTTP 401 invalidates this credential everywhere; repository 403 invalidates that repository. */
    suspend fun invalidate(requestIdentity: String, path: String, status: Int) {
        if (status !in setOf(401, 403)) return
        val scope = scope(requestIdentity)
        val marker = if (status == 401 || repository(path) == null) CREDENTIAL_GENERATION else repositoryGeneration(path)
        // An observed denial remains effective even if its caller is cancelled.
        withContext(NonCancellable) {
            try {
                store.write(scope, marker, newGeneration())
            } catch (_: Exception) {
                unavailable.add(scope)
                // Missing generations are never defaulted while serving a cached body.
                // Removal can succeed even when a full disk prevented replacement.
                runCatching { store.remove(scope, marker) }
            }
        }
    }

    private suspend fun current(scope: String, path: String): Generation? {
        val credential = store.readSourceGeneration(scope, CREDENTIAL_GENERATION)?.generation() ?: return null
        val repository = store.readSourceGeneration(scope, repositoryGeneration(path))?.generation() ?: return null
        return Generation(credential, repository)
    }

    private fun JsonObject.generation() = (get("generation") as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-f0-9-]{36}")) }
    private fun newGeneration() = buildJsonObject { put("generation", UUID.randomUUID().toString()) }
    private fun repository(path: String) = Regex("^(/repos/[^/?]+/[^/?]+)(?:/|\\?|$)").find(path)?.groupValues?.get(1)?.lowercase(java.util.Locale.ROOT)
    private fun repositoryGeneration(path: String) = "source-diff:authority:repository:" + GitHubRepositoryStateStore.digest(requireNotNull(repository(path)))

    // The request identity includes host, durable account and current credential.
    // The generations and path key bind each body to its exact page and revision pair.
    // Never retain credentials or their raw scope string.
    private fun scope(requestIdentity: String) = "immutable-diff:" + GitHubRepositoryStateStore.digest("$connection:$requestIdentity")
    private fun key(path: String) = "source-diff:v2:" + GitHubRepositoryStateStore.digest(path)

    private suspend fun <T> optional(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A missing/corrupt/evicted body falls through to the authorized GET;
        // optional persistence cannot turn an observed response into a failure.
        null
    }

    companion object {
        private const val CREDENTIAL_GENERATION = "source-diff:authority:credential"
    }
}
