package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterReceiptContext
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterReceiptStore
import dev.chungjungsoo.gptmobile.data.openrouter.account.recordOpenRouterReceipts
import dev.chungjungsoo.gptmobile.util.LenientJson
import java.util.UUID
import kotlinx.coroutines.flow.flowOf

/** Record the same usage metadata as other queued requests, without putting prompts into receipts. */
internal suspend fun privateQueueReceipt(
    store: OpenRouterReceiptStore,
    uid: String,
    endpoint: String,
    job: PrivateJob
): suspend (String) -> Unit {
    val context = store.capture(
        OpenRouterReceiptContext(uid, job.revision, endpoint, "queue", job.model, "batch", UUID.randomUUID().toString())
    )
    return { body ->
        val chunk = LenientJson.decodeFromString<ChatCompletionChunk>(body)
        flowOf(chunk).recordOpenRouterReceipts(context, store, captureAtDispatch = false).collect { }
    }
}
