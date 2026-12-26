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

internal fun AssistFollow.withoutForgottenInterest(memory: FactVaultSnapshot): AssistFollow =
    if (interest.any { it.forgotten(memory) }) copy(interest = interest.filterNot { it.forgotten(memory) }) else this

/** Keep the follow's original permission, game limit and expiry independent of recent activity. */
internal fun AssistFollow.recordInterest(event: AssistInterest, preferences: AssistPreferences): AssistFollow {
    if (!preferences.learning || !eligible(preferences, event.at)) return this
    if (event.chat > 0 && interest.any { it.chat == event.chat && it.message == event.message }) return this
    return copy(interest = (interest.filter { event.at - it.at in 0 until 30 * ASSIST_DAY } + event).takeLast(8))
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
        val weight = if (event.chat == 0 || event.visited) 2 else 1
        weight * relevance(now - event.at)
    }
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
    val (recent, event) = recentQuestion(now) ?: return this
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
    if (!permitsAssist()) return emptyList()
    val labels = facts.asSequence().filter { fact ->
        fact.scope == "personal" &&
            fact.source == "recurring_topic" &&
            fact.fact.relation.relationType == "DISCUSSES" &&
            MemoryEligibility.accepts(fact, settings, fact.sourceChatId, 0, isLocal = true, includeLocalOnly = false, now = now)
    }.associateBy { it.fact.target.name }
    return topics.mapNotNull { topic ->
        if (topic.scope != "personal") return@mapNotNull null
        val fact = labels["Recurring conversation topic: ${topic.label}"] ?: return@mapNotNull null
        val keys = topic.messageKeys.filterTo(mutableSetOf()) {
            it.substringBefore(':').toIntOrNull() !in suppressedChats && "personal:$it" !in suppressedMessages
        }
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
