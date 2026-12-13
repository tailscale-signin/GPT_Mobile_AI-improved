package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Repository-level exclusion across clients of one engineering Gateway.
 * The callback is bound to the original Gateway and principal before a send.
 * It cannot authorize a GitHub request or change the selected destination. */
internal class GitHubPublicationFence(
    private val host: String,
    private val repository: String?,
    private val acquire: suspend (String, String) -> (suspend (Int) -> Unit)
) {
    private val pending = ConcurrentHashMap<String, suspend (Int) -> Unit>()

    suspend fun admit(path: String?): (suspend (Int) -> Unit)? {
        val route = path?.substringBefore('?') ?: return null
        val target = when {
            route == "/graphql" -> requireNotNull(repository) { "Select the repository for this GitHub mutation." }
            route.startsWith("/repos/", ignoreCase = true) -> {
                val parts = route.removePrefix("/").split('/', limit = 4)
                require(parts.size >= 3)
                parts[1] + "/" + parts[2]
            }
            else -> return null
        }
        require(target.matches(Regex("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")) && target.split('/').none { it == "." || it == ".." })
        val scope = sha("github-publication-v1|" + host.lowercase(Locale.ROOT) + "|" + target.lowercase(Locale.ROOT))
        return acquire(scope, sha(UUID.randomUUID().toString()))
    }

    fun bind(id: String, release: suspend (Int) -> Unit) {
        check(pending.putIfAbsent(id, release) == null)
    }

    suspend fun finish(id: String?, status: Int) {
        val release = id?.let(pending::remove) ?: return
        if (status == 0 || status in 200..299 || status in 400..499 && status !in setOf(408, 499)) {
            settle(release, status)
        }
    }

    companion object {
        // A failed acknowledgement must never convert an accepted GitHub write
        // to a retryable request. Only the original settlement can be repeated.
        suspend fun settle(release: suspend (Int) -> Unit, status: Int) {
            withContext(NonCancellable) {
                repeat(2) {
                    val accepted = try {
                        withTimeoutOrNull(5_000L) {
                            release(status)
                            true
                        }
                    } catch (_: Exception) {
                        false
                    }
                    if (accepted == true) return@withContext
                }
            }
        }

        private fun sha(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
