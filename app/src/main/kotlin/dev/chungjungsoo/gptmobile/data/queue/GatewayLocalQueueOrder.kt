package dev.chungjungsoo.gptmobile.data.queue

internal data class GatewayLocalQueueEntry(val id: String, val chatId: Int, val position: Long)

/** Mirrors the dispatcher's one eligible head per chat, ordered by the persisted global sequence. */
internal object GatewayLocalQueueOrder {
    const val RESOURCE = "device_gateway_admission"

    fun positions(prompts: List<GatewayLocalQueueEntry>, eligibleHeads: Set<String>): Map<String, Int> = prompts
        .sortedWith(compareBy<GatewayLocalQueueEntry> { it.position }.thenBy { it.id })
        .distinctBy { it.chatId }
        .filter { it.id in eligibleHeads }
        .mapIndexed { index, prompt -> prompt.id to index + 1 }
        .toMap()
}
