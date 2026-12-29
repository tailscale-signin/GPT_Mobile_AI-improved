package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.openrouter.account.perMillion
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

internal const val BATCH_MODE_MAX_CHARS = 65_536

// A review is tied to the observed prices. A backwards clock jump also requires a refresh.
internal fun batchPriceLifetimeMs(observedAt: Long?, now: Long = System.currentTimeMillis()): Long {
    if (observedAt == null || observedAt < 0 || observedAt > now) return 0
    return (900_001L - (now - observedAt)).coerceAtLeast(0L)
}

enum class BatchExecution(val title: String) {
    PRIVATE("Private Batch"),
    DISCOUNTED("Discounted Batch")
}

private val standardVariant = Regex("~?[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(?::free)?")
private val batchVariant = Regex("~?[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+:batch")

/** Keep the exact variant for price display and selection. Only submission uses the base slug. */
internal data class BatchModeModel(val id: String, val title: String, val inputPrice: String, val outputPrice: String)

internal fun batchModeModels(
    catalog: List<OpenRouterModelItem>,
    execution: BatchExecution = BatchExecution.DISCOUNTED
): List<BatchModeModel> =
    catalog.mapNotNull { model ->
        val pattern = if (execution == BatchExecution.PRIVATE) standardVariant else batchVariant
        if (!pattern.matches(model.id)) return@mapNotNull null
        val architecture = model.architecture ?: return@mapNotNull null
        fun allowsText(key: String) = (architecture[key] as? JsonArray)?.contains(JsonPrimitive("text")) == true
        if (!allowsText("input_modalities") || !allowsText("output_modalities")) return@mapNotNull null
        BatchModeModel(
            id = model.id,
            title = model.name?.trim()?.takeIf { it.isNotEmpty() } ?: model.id.removeSuffix(":batch"),
            inputPrice = perMillion(model.pricing?.prompt) ?: return@mapNotNull null,
            outputPrice = perMillion(model.pricing?.completion) ?: return@mapNotNull null
        )
    }.groupBy { it.id }.values.mapNotNull { offers ->
        // Do not choose a price by catalog order when a paid variant has conflicting rates.
        val first = offers.first()
        first.takeIf { offers.all { it.inputPrice == first.inputPrice && it.outputPrice == first.outputPrice } }
    }

/** Match each ordinary account model independently, even when some batch variants are listed. */
internal fun missingBatchVariants(account: List<OpenRouterModelItem>): Set<String> {
    val ids = account.mapTo(hashSetOf()) { it.id }
    return ids.mapNotNullTo(hashSetOf()) { base ->
        val variant = "$base:batch"
        variant.takeIf { batchVariant.matches(it) && it !in ids }
    }
}

/**
 * Some account catalogs list only ordinary slugs. Match published batch prices to exact account
 * models without widening any other picker, synthesizing discounts or replacing account prices.
 */
internal fun supplementalBatchOffers(
    account: List<OpenRouterModelItem>,
    published: List<OpenRouterModelItem>
): List<OpenRouterModelItem> {
    // An ordinary model's pricing and capabilities don't describe its batch endpoint.
    // Only a matching account ID admits discovery. The batch variant must pass its own checks.
    val missing = missingBatchVariants(account)
    val candidates = published.filter { it.id in missing }
    val valid = batchModeModels(candidates).mapTo(hashSetOf()) { it.id }
    return candidates.filter { it.id in valid }.distinctBy { it.id }.sortedBy { it.name ?: it.id }
}

// Line separator is a soft break inside a prompt. Keeping physical rows stable
// preserves job splitting, encrypted originals and row IDs for failed-only retries.
internal fun batchPromptText(row: String): String = row.replace('\u2028', '\n')

internal fun batchPromptRow(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').replace('\n', '\u2028')

/** Preserve line numbers for out-of-order provider results. Never submit a truncated subset. */
internal fun batchModeRequests(text: String, limit: Int): List<NativeBatchRequest> {
    require(limit in 1..1000) { "Check the batch size in OpenRouter settings." }
    require(text.length <= BATCH_MODE_MAX_CHARS) { "Split the input into batches of up to 65,536 characters." }
    val requests = mutableListOf<NativeBatchRequest>()
    text.lineSequence().forEachIndexed { index, line ->
        if (line.isBlank()) return@forEachIndexed
        require(requests.size < limit) { "Use up to $limit prompts per batch." }
        val message = JSONObject().put("role", "user").put("content", batchPromptText(line))
        requests += NativeBatchRequest("row-${index + 1}", JSONObject().put("messages", JSONArray().put(message)))
    }
    require(requests.isNotEmpty()) { "Enter at least one prompt." }
    return requests
}

internal data class BatchModeBlock(val message: String, val reviewRouting: Boolean)

internal fun batchModeBlockReason(settings: OpenRouterSettings): String? = batchModeBlock(settings)?.message

internal fun batchModeBlock(settings: OpenRouterSettings): BatchModeBlock? {
    if (!settings.batchingEnabled) return BatchModeBlock("Enable the background queue in OpenRouter routing settings first.", reviewRouting = true)
    if (settings.baseUrl.trim().trimEnd('/') != "https://openrouter.ai/api/v1") {
        return BatchModeBlock("Batch requires an OpenRouter connection on the global endpoint.", reviewRouting = false)
    }
    return OpenRouterPolicy.batchRestriction(settings.routing ?: OpenRouterProviderRouting(), settings.noRemoteResponseStorage)
        ?.let { BatchModeBlock(it, reviewRouting = true) }
}

/** A per-submission copy. Never save it as connection defaults or use it for other chat modes. */
internal fun OpenRouterSettings.forBatch(execution: BatchExecution): OpenRouterSettings {
    val policy = routing ?: OpenRouterProviderRouting()
    OpenRouterPolicy.validate(policy)
    val privateJob = execution == BatchExecution.PRIVATE
    return copy(
        noRemoteResponseStorage = privateJob,
        responseCachingEnabled = false,
        routing = if (privateJob) policy.copy(zdr = true, dataCollection = "deny") else policy.copy(zdr = null, dataCollection = null)
    )
}

internal fun executionBlock(settings: OpenRouterSettings, execution: BatchExecution): BatchModeBlock? {
    val effective = try {
        settings.forBatch(execution)
    } catch (_: IllegalArgumentException) {
        return BatchModeBlock("Check your OpenRouter routing settings for conflicts.", true)
    }
    if (execution == BatchExecution.DISCOUNTED || !effective.batchingEnabled) return batchModeBlock(effective)
    if (effective.baseUrl.trim().trimEnd('/') !in dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity.endpoints) {
        return BatchModeBlock("Choose a verified OpenRouter endpoint.", false)
    }
    return null
}
