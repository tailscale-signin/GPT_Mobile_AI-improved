package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation
import java.util.UUID

/** An opaque, process-local routing key. Never upload a chat ID, user text, profile hash or credential. */
internal class OpenAiPromptCache(private val now: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private data class Entry(val key: String, val at: Long)

    private val entries = linkedMapOf<Pair<Int, String>, Entry>()

    @Synchronized
    fun routingKey(
        endpoint: String,
        model: String,
        chatId: Int?,
        verifiedPublic: Boolean,
        profileRevision: String,
        constraints: RequestConstraints
    ): String? {
        val permission = constraints.openAiPromptCacheEpoch ?: return null
        if (permission != ReadinessInvalidation.epoch ||
            !verifiedPublic ||
            chatId == null ||
            chatId <= 0 ||
            chatId != constraints.publicSavedChatId ||
            profileRevision.isBlank() ||
            endpoint.trim().trimEnd('/') != "https://api.openai.com/v1" ||
            !supported.matches(model) ||
            constraints.requestRole !in setOf(null, "primary") ||
            constraints.requireGatewayConversation ||
            constraints.gatewayExclusiveLevel != null ||
            constraints.combined != null ||
            constraints.sourceTranslation ||
            constraints.freshResponse
        ) {
            return null
        }
        val time = now()
        val owner = chatId to "$permission:$profileRevision"
        entries.entries.removeAll { time - it.value.at !in 0..600_000L }
        val key = entries.remove(owner)?.key ?: UUID.randomUUID().toString()
        entries[owner] = Entry(key, time)
        if (entries.size > 64) entries.remove(entries.keys.first())
        return key
    }

    private companion object {
        // Later models manage prefix routing automatically. Never request extended retention.
        val supported = Regex("""gpt-(?:4o(?:-mini)?|4\.1(?:-mini|-nano)?|5(?:\.[1245])?(?:-mini|-nano)?)(?:-\d{4}-\d{2}-\d{2})?""")
    }
}
