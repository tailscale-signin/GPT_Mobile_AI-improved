package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.MemoryEligibility
import dev.chungjungsoo.gptmobile.data.rag.MemoryTopicEvidence
import kotlinx.serialization.Serializable

/** A bounded history in the encrypted feed. Zero IDs denote a highlight open, never a transcript. */
@Serializable
data class AssistInterest(val at: Long, val chat: Int = 0, val message: Int = 0, val visited: Boolean = false)

private fun AssistInterest.forgotten(memory: FactVaultSnapshot) =
    chat > 0 && (chat in memory.suppressedChats || "personal:$chat:$message" in memory.suppressedMessages)

internal fun AssistFollow.withoutForgottenInterest(memory: FactVaultSnapshot, now: Long): AssistFollow {
    if (interest.isEmpty()) return this
    val days = memory.settings.retentionDays.takeIf { it in 1..29 } ?: 30
    val remaining = interest.filter {
        it.at >= started && it.at in (now - days * ASSIST_DAY + 1)..now && !it.forgotten(memory)
    }
    return if (interest == remaining) this else copy(interest = remaining)
}

/** Editing a saved question retracts its old vote and any automatic follow it originally authorized. */
internal fun AssistFeedState.correctedInterest(chat: Int, message: Int, teamId: String?, topic: String?): AssistFeedState {
    if (chat <= 0 || message <= 0) return this
    val removed = mutableSetOf<String>()
    val updated = follows.mapNotNull { follow ->
        val matches = if (follow.team) follow.id == teamId else follow.name.equals(topic, true)
        if (matches) return@mapNotNull follow
        if (follow.learned && follow.sourceChat == chat && follow.sourceMessage == message) {
            removed += follow.id
            return@mapNotNull null
        }
        val votes = follow.interest.filterNot { it.chat == chat && it.message == message }
        if (votes == follow.interest) follow else follow.copy(interest = votes)
    }
    if (updated == follows) return this
    return copy(follows = updated, highlights = highlights.filterNot { it.followId in removed })
}

/** Keep the follow's original permission, game limit and expiry independent of recent activity. */
internal fun AssistFollow.recordInterest(event: AssistInterest, preferences: AssistPreferences): AssistFollow {
    if (!preferences.learning || event.at < started || !eligible(preferences, event.at)) return this
    if (event.chat > 0 && interest.any { it.chat == event.chat && it.message == event.message }) return this
    // Accepted messages can finish processing out of order. A delayed event cannot erase newer evidence.
    val ordered = (interest + event).sortedBy { it.at }
    val newest = ordered.last().at
    return copy(interest = ordered.filter { newest - it.at in 0 until 30 * ASSIST_DAY }.takeLast(8))
}

private fun relevance(age: Long): Int = when (age) {
    in 0 until 7 * ASSIST_DAY -> 4
    in 7 * ASSIST_DAY until 14 * ASSIST_DAY -> 2
    in 14 * ASSIST_DAY until 30 * ASSIST_DAY -> 1
    else -> 0
}

internal fun AssistFollow.priority(now: Long): Int {
    if (paused || expired(now)) return 0
    return interest.sumOf { event ->
        val weight = if (event.chat == 0) {
            1
        } else if (event.visited) {
            3
        } else {
            2
        }
        weight * relevance(now - event.at)
    }
}

/** Apply the same explicit choices to Home cards, bubbles, the follow list and voice. */
internal fun AssistFollow.feedPriority(now: Long, learning: Boolean, preferredInterest: String): Int {
    val explicit = if (boosted) 100 else 0
    if (!learning) return explicit
    val preferred = if (preferredInterest.isNotBlank() && name.equals(preferredInterest, true)) 200 else 0
    return priority(now) + explicit + preferred
}

/** Opening Assist only reinforces the latest recent question, once. Loading Home never counts. */
internal fun AssistFeedState.recentQuestion(now: Long): Pair<AssistFollow, AssistInterest>? {
    if (!preferences.learning) return null
    return follows.asSequence().filter { it.eligible(preferences, now) }.mapNotNull { follow ->
        follow.interest.lastOrNull { it.chat > 0 && now - it.at in 0..3_600_000L }?.let { follow to it }
    }.maxByOrNull { it.second.at }
}

internal fun AssistFeedState.visit(now: Long, memory: FactVaultSnapshot): AssistFeedState {
    if (!memory.permitsAssist()) return this
    // Use the same grants and approved sources as the panel before giving a visit any weight.
    val (recent, event) = visible(now, memory).recentQuestion(now) ?: return this
    if (event.visited || event.forgotten(memory) || recent.suppressedBy(memory)) return this
    val updated = recent.copy(interest = recent.interest.map { if (it == event) it.copy(visited = true) else it })
    return copy(follows = follows.map { if (it.id == updated.id) updated else it })
}

internal fun AssistFeedState.openHighlight(item: AssistHighlight, now: Long, memory: FactVaultSnapshot): AssistFeedState {
    if (item.deliveryKey in opened) return this
    val read = copy(opened = opened + item.deliveryKey)
    if (!preferences.learning || !memory.permitsAssist() || item.followId.isBlank()) return read
    return read.copy(
        follows = follows.map {
            if (it.id == item.followId && !it.suppressedBy(memory)) it.recordInterest(AssistInterest(now), preferences) else it
        }
    )
}

/** Re-evaluate the live Memory evidence when a source is removed or a review decision changes. */
internal fun FactVaultSnapshot.personalInterests(now: Long, source: String? = null): List<MemoryTopicEvidence> {
    if (!permitsAssist() || !settings.learnInterests) return emptyList()
    fun validSource(key: String): Boolean {
        val chat = key.substringBefore(':').toIntOrNull() ?: return false
        val message = key.substringAfter(':', "").toIntOrNull() ?: return false
        return chat > 0 && message > 0 && key == "$chat:$message" && chat !in suppressedChats && "personal:$key" !in suppressedMessages
    }
    if (source != null && !validSource(source)) return emptyList()
    val labels = facts.asSequence().filter { fact ->
        fact.scope == "personal" &&
            fact.source == "recurring_topic" &&
            fact.fact.relation.relationType == "DISCUSSES" &&
            MemoryEligibility.accepts(fact, settings, fact.sourceChatId, 0, isLocal = true, includeLocalOnly = false, now = now)
    }.associateBy { it.fact.target.name }
    return topics.mapNotNull { topic ->
        if (topic.scope != "personal") return@mapNotNull null
        val fact = labels["Recurring conversation topic: ${topic.label}"] ?: return@mapNotNull null
        val keys = topic.messageKeys.filterTo(mutableSetOf(), ::validSource)
        if (keys.size < settings.topicRepetitions) return@mapNotNull null
        // A frequently discussed topic rotates its 16 most recent message keys.
        // Keep the original approved fact source valid while that record survives.
        if (source != null && source !in keys && source != "${fact.sourceChatId}:${fact.sourceMessageId}" && source !in fact.evidenceSources) return@mapNotNull null
        topic.copy(messageKeys = keys)
    }
}

internal fun AssistFeedState.suggestedTopics(memory: FactVaultSnapshot, now: Long): List<String> {
    if (!preferences.learning) return emptyList()
    val settings = memory.settings
    return memory.personalInterests(now).asSequence().filter { topic ->
        topic.lastSeenMillis > clearedAt &&
            muted.none { it.equals(topic.label, true) } &&
            follows.none { it.name.equals(topic.label, true) }
    }.sortedWith(
        compareByDescending<MemoryTopicEvidence> {
            val frequency = if (settings.rankByFrequency) it.messageKeys.size else 1
            frequency * if (settings.rankByRecency) relevance(now - it.lastSeenMillis) else 1
        }.thenByDescending { if (settings.rankByRecency) it.lastSeenMillis else 0L }
    ).map { it.label }.distinct().take(4).toList()
}

internal enum class AssistFeedback { MORE, KNOWN, SNOOZE, STOP, RESET }

/** Explicit reactions only. Reading a story never extends a follow, starts a search, or implies consent. */
internal fun AssistFeedState.tuneStory(item: AssistHighlight, action: AssistFeedback, now: Long = System.currentTimeMillis()): AssistFeedState {
    val follow = follows.firstOrNull { it.id == item.followId } ?: return this
    if (highlights.none { it.id == item.id && it.deliveryKey == item.deliveryKey && it.followId == follow.id && it.expires > now }) return this
    return when (action) {
        AssistFeedback.KNOWN -> copy(dismissed = (dismissed + item.id).distinct().takeLast(80))
        AssistFeedback.STOP -> copy(
            follows = follows.filterNot { it.id == follow.id },
            highlights = highlights.filterNot { it.followId == follow.id },
            muted = (muted + follow.name).distinct(),
            preferredInterest = preferredInterest.takeUnless { it.equals(follow.name, true) }.orEmpty()
        )
        AssistFeedback.MORE, AssistFeedback.SNOOZE, AssistFeedback.RESET -> copy(
            follows = follows.map { record ->
                if (record.id != follow.id) {
                    record
                } else {
                    when (action) {
                        AssistFeedback.MORE -> record.copy(boosted = true)
                        AssistFeedback.SNOOZE -> record.copy(snoozedUntil = now + ASSIST_DAY)
                        else -> record.copy(snoozedUntil = 0L, boosted = false)
                    }
                }
            }
        )
    }
}
