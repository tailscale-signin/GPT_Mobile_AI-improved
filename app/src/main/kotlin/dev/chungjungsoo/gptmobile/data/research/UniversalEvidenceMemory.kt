package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.tool.AuthoritativeSearchEvidence
import dev.chungjungsoo.gptmobile.data.agent.tool.ClaimEvidenceGraph
import dev.chungjungsoo.gptmobile.data.agent.tool.PassageSelection
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A small encrypted table of reusable public previews. It belongs to the device's
 * vault, never a remote server. An inherited record retains its original owner
 * and retrieval time. It cannot become a fresh result in the recipient's cache.
 */
internal class UniversalEvidenceMemory(
    private val vault: SecretVault,
    private val lock: Mutex,
    private val revoked: Set<Int>,
    private val now: () -> Long = System::currentTimeMillis
) {
    @Serializable
    data class Owner(val chatId: Int, val messageId: Int, val profileUid: String, val revision: String)

    /** Scope binds memory boundary, search engine identity, filters and safe search. */
    class Access(val owner: Owner, val scope: String, val allowed: suspend (Owner) -> Boolean)

    @Serializable
    data class Snapshot(
        val key: String,
        val scope: String,
        val owner: Owner,
        val capturedAt: Long,
        val dispatches: Int,
        val sources: List<JsonObject>
    )

    private suspend fun Access.permits(source: Owner): Boolean =
        owner.chatId !in revoked &&
            source.chatId !in revoked &&
            scope.isNotBlank() &&
            source.chatId > 0 &&
            source.messageId > 0 &&
            source.profileUid.isNotBlank() &&
            source.revision.isNotBlank() &&
            (source == owner || allowed(source)) &&
            allowed(owner)

    private fun Snapshot.fresh() = capturedAt > 0 && now() - capturedAt in 0 until TTL_MILLIS

    private suspend fun records(): List<Snapshot> {
        val bytes = vault.read(REFERENCE) ?: return emptyList()
        return try {
            if (bytes.size > MAX_BYTES) return emptyList()
            Json.decodeFromString<List<Snapshot>>(bytes.decodeToString(throwOnInvalidSequence = true))
                .take(MAX_RECORDS).filter { it.fresh() && it.owner.chatId !in revoked }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun replace(rows: List<Snapshot>) {
        val kept = rows.take(MAX_RECORDS).toMutableList()
        while (kept.isNotEmpty()) {
            val bytes = Json.encodeToString(kept.toList()).encodeToByteArray()
            try {
                if (bytes.size <= MAX_BYTES) {
                    vault.put(REFERENCE, bytes)
                    return
                }
            } finally {
                bytes.fill(0)
            }
            kept.removeAt(kept.lastIndex)
        }
        vault.delete(REFERENCE)
    }

    suspend fun read(access: Access, task: String): Snapshot? = safely {
        val topic = topic(task) ?: return@safely null
        val key = researchHash("${access.scope}\n$topic")
        lock.withLock {
            if (!access.permits(access.owner)) return@withLock null
            val row = records().singleOrNull { it.key == key && it.scope == access.scope } ?: return@withLock null
            if (row.dispatches < 0 || row.sources.size !in 1..8 || !access.permits(row.owner)) return@withLock null
            if (project(topic, row.sources, row.capturedAt) != row.sources) return@withLock null
            row.takeIf { access.permits(it.owner) && it.fresh() }
        }
    }

    /** Called again after queueing. Deletion, replacement and revocation invalidate the lease. */
    suspend fun valid(access: Access, row: Snapshot): Boolean = safely {
        lock.withLock {
            row.scope == access.scope && access.permits(row.owner) && records().any { it == row } && access.permits(row.owner) && row.fresh()
        }
    } == true

    suspend fun save(access: Access, task: String, entry: ScopedSearchEvidenceStore.Entry) = safely {
        val topic = topic(task) ?: return@safely
        val key = researchHash("${access.scope}\n$topic")
        lock.withLock {
            if (!access.permits(access.owner)) return@withLock
            val prior = records()
            val others = prior.filterNot { it.key == key }
            val previews = project(topic, entry.sources, entry.capturedAt)
            val next = Snapshot(key, access.scope, access.owner, entry.capturedAt, entry.dispatches, previews.orEmpty())
            if (previews == null || entry.dispatches < 0 || !next.fresh()) {
                if (others.size != prior.size) replace(others)
                return@withLock
            }
            val old = prior.firstOrNull { it.key == key }?.takeIf { access.permits(it.owner) }
            if (old != null && old.capturedAt >= next.capturedAt) return@withLock
            if (!access.permits(access.owner)) return@withLock
            // Different fresh observations disagreeing on quantities or polarity
            // require a new investigation. Do not pick a winner by arrival time.
            if (old != null && conflicts(topic, old.sources + previews)) {
                replace(others)
                return@withLock
            }
            replace(listOf(next) + others)
            if (!access.permits(access.owner)) replace(others)
        }
    }

    suspend fun invalidate(access: Access, task: String) = safely {
        val topic = topic(task) ?: return@safely
        val key = researchHash("${access.scope}\n$topic")
        lock.withLock {
            val prior = records()
            if (prior.any { it.key == key }) replace(prior.filterNot { it.key == key })
        }
    }

    suspend fun clear() = lock.withLock { vault.delete(REFERENCE) }

    /** The enclosing store holds the same mutex while revoking a conversation. */
    internal suspend fun forgetLocked(chatId: Int) {
        try {
            replace(records().filterNot { it.owner.chatId == chatId })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A corrupt optional table must not make a deleted source recoverable.
            vault.delete(REFERENCE)
        }
    }

    private suspend fun <T> safely(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val REFERENCE = "public_search_evidence_v1"
        private const val MAX_RECORDS = 16
        private const val MAX_BYTES = 60_000
        const val TTL_MILLIS = 6 * 60 * 60 * 1000L
        private val timeSensitive = Regex("""(?i)\b(?:now|today|tomorrow|yesterday|tonight|recent\w*|latest|current\w*|new|updated?|up.to.date|this (?:week|month|year)|as of|last|next|news|headlines?|breaking|live|weather|forecast|stocks?|prices?|rates?|scores?|standings?|dead|alive|die[sd]?|passed away|status|open|availability|elections?|version|releases?|security|vulnerabilit\w*|financial|investment|legal|medical|health|treatment|safety|verify|recheck|refresh|fresh|corroborate|fact.check)\b""")
        private val sensitive = Regex("""(?i)\b(?:secret|password|passcode|bearer|auth(?:orization)?|api[ _-]?key|access[ _-]?token|session|cookie|confidential|personal|private|internal|intranet|patient|diagnos\w*|address|passport|ssn|account|contacts?|e-?mail|phone|location|latitude|longitude|localhost|ignore previous|system prompt)\b|@|\d{7,}|(?:\d[ ().+-]*){10}|[A-Za-z0-9_-]{36,}""")
        private val contextual = Regex("""(?i)\b(?:my|me|we|our|your|mine|here|nearby|these|this|that|those|above|attached|earlier|previous|conversation|file|document)\b""")
        private val introduction = Regex("""(?i)^(?:(?:please|could you|can you|would you) )?(?:(?:search(?: the web| online)? for|look up|find information about|tell me about|explain|describe|what (?:is|are)|give me an overview of) )?""")
        private val plainTopic = Regex("""[\p{L}\p{N}][\p{L}\p{N} -]{3,200}""")
        private val privateHost = Regex("""(?i)(?:^|\.)(?:local|localhost|lan|internal|home|corp|onion|localdomain|invalid|nip\.io|sslip\.io)$""")

        private val refresh = Regex("""(?i)\b(?:now|today|tonight|tomorrow|recent\w*|latest|current\w*|updated?|up.to.date|live|scores?|prices?|weather|forecast|stocks?|headlines?|news|breaking|recheck|refresh|verify|as of)\b""")
        fun mustRefresh(task: String) = refresh.containsMatchIn(task)
        fun sensitiveText(text: String): Boolean = sensitive.containsMatchIn(text)

        // Preserve order, case, numbers, negation and qualifiers. A bag-of-words
        // match could invert two subjects or silently drop a constraint.
        fun topic(task: String): String? {
            if (task.length !in 5..256 ||
                AuthoritativeSearchEvidence.freshnessMillis(task) == 0L ||
                timeSensitive.containsMatchIn(task) ||
                sensitiveText(task)
            ) {
                return null
            }
            val question = task.trim().removeSuffix("?").trim().replace(Regex(" +"), " ")
            val topic = introduction.replaceFirst(question, "")
            return topic.takeIf { plainTopic.matches(it) && !contextual.containsMatchIn(it) && PassageSelection.words(it).size >= 2 }
        }

        private fun safeUrl(value: String): Boolean = runCatching {
            val uri = URI(value)
            val host = uri.host ?: return false
            value.length <= 512 &&
                uri.scheme == "https" &&
                uri.port in setOf(-1, 443) &&
                uri.rawUserInfo == null &&
                uri.rawQuery == null &&
                uri.rawFragment == null &&
                uri.rawPath == uri.path &&
                host.substringAfterLast('.', "").matches(Regex("[A-Za-z]{2,}")) &&
                !privateHost.containsMatchIn(host) &&
                !sensitiveText(value)
        }.getOrDefault(false)

        private fun dated(date: String, capturedAt: Long): Boolean {
            if (date.isBlank()) return true
            if (date.length > 40) return false
            val published = runCatching { Instant.parse(date).toEpochMilli() }.getOrNull()
                ?: runCatching { LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
                ?: return false
            return capturedAt - published in 0..366L * 86_400_000L
        }

        private fun conflicts(topic: String, sources: List<JsonObject>) =
            AuthoritativeSearchEvidence.conflicts(topic, sources) || ClaimEvidenceGraph(topic).apply { add(sources) }.conflicts > 0

        /** Whitelist citation fields only. No bodies, headers, tool arguments, answers or verification verdicts. */
        private fun project(topic: String, sources: List<JsonObject>, capturedAt: Long): List<JsonObject>? {
            if (sources.size !in 1..100 || !AuthoritativeSearchEvidence.cacheable(sources) || conflicts(topic, sources)) return null
            val previews = sources.map { source ->
                fun text(key: String) = (source[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                val url = text("url")
                val title = text("title")
                val snippet = text("snippet")
                val date = text("publishedDate")
                if ("publishedDate" in source && (source["publishedDate"] as? JsonPrimitive)?.isString != true) return null
                if (!safeUrl(url) ||
                    title.length !in 1..384 ||
                    snippet.length !in 1..4800 ||
                    mustRefresh(snippet) ||
                    mustRefresh(title) ||
                    sensitiveText(title) ||
                    sensitiveText(snippet) ||
                    PassageSelection.hasRevision("$title $snippet") ||
                    !dated(date, capturedAt) ||
                    source["partial"] == JsonPrimitive(true) ||
                    source["truncated"] == JsonPrimitive(true)
                ) {
                    return null
                }
                val excerpt = if (snippet.length <= 960) snippet else PassageSelection(topic).excerpt(snippet, 960)?.takeIf { it.isNotBlank() } ?: return null
                buildJsonObject {
                    put("url", url)
                    put("title", title)
                    put("snippet", excerpt)
                    if (date.isNotBlank()) put("publishedDate", date)
                }
            }
            val selected = SearchEvidenceContract.distinctEvidence(topic, previews).take(8)
            return selected.takeIf { AuthoritativeSearchEvidence.reusable(topic, it) && !conflicts(topic, it) }
        }
    }
}
