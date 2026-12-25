package dev.chungjungsoo.gptmobile.data.research

import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Only the origin is needed to show where a worker is reading. Never retain query, path or credentials. */
internal fun researchDisplayHost(url: String): String = runCatching {
    val uri = URI(url)
    if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("https", "http") || uri.rawUserInfo != null) return ""
    uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.").take(253)
}.getOrDefault("")

internal class ResearchAnalysisSource(url: String) : AbstractCoroutineContextElement(Key) {
    val host = researchDisplayHost(url)
    companion object Key : CoroutineContext.Key<ResearchAnalysisSource>
}

internal enum class ResearchWorkerRole {
    SEARCH,
    READER,
    PAPER_READER,
    PLANNER,
    ANALYST,
    REVIEWER,
    WRITER
}

internal data class ResearchWorkerActivity(val role: ResearchWorkerRole, val host: String)

/**
 * Ephemeral work only. Completion counts always come from the retained evidence ledger.
 * Independent handles prevent a retry or sibling on the same host from removing another worker.
 */
internal object ResearchLiveActivity {
    private data class Entry(val root: String, val worker: ResearchWorkerActivity)
    private val next = AtomicLong()
    private val active = MutableStateFlow<Map<Long, Entry>>(emptyMap())

    fun observe(root: String) = active.map { entries ->
        entries.values.filter { it.root == root }.map { it.worker }
    }.distinctUntilChanged()

    fun start(root: String, role: ResearchWorkerRole, origin: ResearchAnalysisSource?): Long? {
        if (root.isBlank()) return null
        val token = next.incrementAndGet()
        val entry = Entry(root, ResearchWorkerActivity(role, origin?.host.orEmpty()))
        active.update { it + (token to entry) }
        return token
    }

    fun finish(token: Long?) {
        if (token != null) active.update { it - token }
    }

    suspend fun <T> reading(root: String, url: String?, paper: Boolean, work: suspend () -> T): T {
        val role = when {
            paper -> ResearchWorkerRole.PAPER_READER
            url != null -> ResearchWorkerRole.READER
            else -> ResearchWorkerRole.SEARCH
        }
        val token = start(root, role, url?.let(::ResearchAnalysisSource))
        return try {
            work()
        } finally {
            finish(token)
        }
    }
}
