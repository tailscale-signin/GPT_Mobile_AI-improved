package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class ReplyPredictionSettings(
    val enabled: Boolean = false,
    val learning: Boolean = false,
    val revision: Long = 0,
    internal val learningRevision: Long = 0
)

internal data class ReplyWording(val id: Int, val text: String, val remembered: Boolean, val count: Int) {
    override fun toString() = "ReplyWording(remembered=$remembered, count=$count)"
}

/** References and change detectors only. The original messages remain the authority for every lookup. */
@Serializable
internal data class ReplySource(
    val chat: Int,
    val answer: Int,
    val reply: Int,
    val at: Long,
    val route: String,
    val digest: String,
    val wording: String,
    val manual: Boolean = false,
    val dismissals: Int = 0,
    val chatOnly: Boolean = false
) {
    // Loosening recall later must never expose wording collected under a narrower grant.
    fun mayUseIn(destination: Int?, sameChatOnly: Boolean) = (!chatOnly && !sameChatOnly) || destination == chat
}

@Serializable
internal data class ReplyDismissal(val chat: Int, val answer: Int, val at: Long, val digest: String)

@Serializable
internal data class ReplyPatterns(
    val enabled: Boolean = false,
    val learning: Boolean = false,
    val since: Long = 0,
    val sources: List<ReplySource> = emptyList(),
    val dismissed: List<ReplyDismissal> = emptyList()
) {
    val active get() = enabled && learning

    fun retained(now: Long, days: Int, clearedAt: Long): ReplyPatterns {
        val cutoff = maxOf(clearedAt, now - (days.takeIf { it in 1..39 } ?: 40) * ASSIST_DAY)
        fun valid(at: Long) = at > cutoff && at <= now
        return copy(
            sources = sources.filter { valid(it.at) }.distinctBy { it.reply }.sortedByDescending { it.at }.take(96),
            dismissed = dismissed.filter { valid(it.at) }.distinctBy { it.answer }.take(48)
        )
    }

    fun add(source: ReplySource): ReplyPatterns {
        val old = sources.find { it.reply == source.reply }
        // Recomposition and repeated delivery of the same turn must not add another vote or refresh its age.
        if (old != null && old.digest != source.digest) return forgetSource(source.reply)
        if (old != null && (old.manual || !source.manual)) return this
        val promoted = old?.copy(manual = true, dismissals = 0) ?: source
        val rest = sources.filter { it.reply != source.reply }.map {
            if (promoted.manual && it.wording == promoted.wording) it.copy(manual = false, dismissals = 0) else it
        }
        return copy(sources = (listOf(promoted) + rest).take(96))
    }

    fun forgetSource(id: Int) = copy(sources = sources.filterNot { it.reply == id })

    fun forget(id: Int): ReplyPatterns {
        val key = sources.find { it.reply == id }?.wording ?: return this
        return copy(sources = sources.filterNot { it.wording == key })
    }

    fun dismiss(event: ReplyDismissal, ids: List<Long>): ReplyPatterns {
        if (dismissed.any { it.answer == event.answer && it.digest == event.digest }) return this
        return copy(
            dismissed = (listOf(event) + dismissed.filterNot { it.answer == event.answer }).take(48),
            sources = sources.map {
                if (it.reply.toLong() in ids) it.copy(dismissals = (it.dismissals + 1).coerceAtMost(2)) else it
            }
        )
    }
}

/** Separate from the public briefing snapshot so background refreshes cannot overwrite learning or opt-outs. */
@Singleton
class ReplyPredictionVault @Inject constructor(private val vault: SecretVault) {
    private val mutex = Mutex()
    private var current: ReplyPatterns? = null
    private val mutable = MutableStateFlow(ReplyPredictionSettings())
    internal val settings = mutable.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true }

    private fun publish(value: ReplyPatterns, cleared: Boolean = false) {
        val prior = mutable.value
        val revision = prior.revision + 1
        // Other replies may arrive while a send is queued. Only a changed grant revokes its receipt.
        val changed = cleared || current != null && (prior.enabled != value.enabled || prior.learning != value.learning)
        current = value
        mutable.value = ReplyPredictionSettings(value.enabled, value.learning, revision, if (changed) revision else prior.learningRevision)
    }

    private suspend fun readLocked(): ReplyPatterns {
        current?.let { return it }
        val bytes = vault.read(KEY)
        val value = try {
            if (bytes == null) ReplyPatterns() else json.decodeFromString<ReplyPatterns>(bytes.decodeToString())
        } finally {
            bytes?.fill(0)
        }
        publish(value)
        return value
    }

    internal suspend fun read() = withContext(Dispatchers.IO) { mutex.withLock { readLocked() } }

    /** Only short vault operations hold this lock. Room reads and ranking happen outside it. */
    internal suspend fun update(cleared: Boolean = false, change: (ReplyPatterns) -> ReplyPatterns): ReplyPatterns = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = readLocked()
            val next = change(previous)
            if (next == previous && !cleared) return@withLock previous
            val bytes = json.encodeToString(next).encodeToByteArray()
            try {
                withContext(NonCancellable) {
                    vault.put(KEY, bytes)
                    publish(next, cleared)
                }
            } finally {
                bytes.fill(0)
            }
            next
        }
    }

    internal suspend fun reset() = withContext(Dispatchers.IO) {
        mutex.withLock {
            withContext(NonCancellable) {
                vault.delete(KEY)
                publish(ReplyPatterns(), cleared = true)
            }
        }
    }

    internal companion object {
        const val KEY = "reply-prediction-local-v1"
    }
}
