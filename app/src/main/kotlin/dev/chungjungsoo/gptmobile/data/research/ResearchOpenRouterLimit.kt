package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterMaxPrice
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPolicy
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.pricing.PriceFreshness
import dev.chungjungsoo.gptmobile.data.pricing.PriceSource
import dev.chungjungsoo.gptmobile.data.pricing.billingProvider
import dev.chungjungsoo.gptmobile.data.pricing.decimalRate
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A catalogue reference is usable only as an enforced ceiling on this text-only request. */
internal class ResearchOpenRouterLimit private constructor(
    private val uid: String,
    val price: ModelPrice,
    private val input: BigDecimal,
    private val output: BigDecimal
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ResearchOpenRouterLimit> {
        fun from(profile: PlatformV2, reference: dev.chungjungsoo.gptmobile.data.pricing.ModelPrice, now: Long): ResearchOpenRouterLimit? {
            if (billingProvider(profile) != "OPENROUTER" || profile.batchMode || profile.model.endsWith(":batch")) return null
            if (profile.model.endsWith(":online") || profile.model.startsWith("~") || profile.model in setOf("openrouter/auto", "openrouter/free")) return null
            if (reference.provider != "OPENROUTER" ||
                reference.model != profile.model ||
                reference.source != PriceSource.PROVIDER_API ||
                !reference.routingReference ||
                reference.currency != "USD" ||
                reference.conditionalPricing ||
                !reference.valid() ||
                reference.freshness(now) == PriceFreshness.EXPIRED ||
                reference.sourceUrl.isBlank()
            ) {
                return null
            }
            val input = decimalRate(reference.inputPerMillion) ?: return null
            val output = decimalRate(reference.outputPerMillion) ?: return null
            // No tools, web-search plugins, image input or flat request fees are budgeted.
            if (reference.extras.any { (key, value) ->
                    when (key) {
                        "Image / image", "Web search / search" -> false
                        "Cache write / 1M tokens" -> BigDecimal(value) > input
                        else -> BigDecimal(value).signum() != 0
                    }
                }
            ) {
                return null
            }
            if (decimalRate(reference.cachedInputPerMillion)?.let { it > input } == true) return null
            fun micros(rate: BigDecimal) = rate.movePointRight(6).setScale(0, RoundingMode.CEILING).longValueExact()
            return try {
                val price = ModelPrice(profile.model, micros(input), micros(output), reference.sourceUrl, reference.validatedAt)
                ResearchOpenRouterLimit(profile.uid, price, input, output)
            } catch (_: ArithmeticException) {
                null
            }
        }
    }

    fun constrain(policy: OpenRouterProviderRouting): OpenRouterProviderRouting {
        val ceiling = OpenRouterMaxPrice(prompt = JsonPrimitive(input), completion = JsonPrimitive(output), request = JsonPrimitive(0))
        return OpenRouterPolicy.resolve(policy, OpenRouterProviderRouting(maxPrice = ceiling))
    }

    fun requireWire(profileUid: String?, body: JsonObject) {
        val limits = (body["provider"] as? JsonObject)?.get("max_price") as? JsonObject
        fun bounded(key: String, ceiling: BigDecimal): Boolean {
            val number = limits?.get(key) as? JsonPrimitive ?: return false
            return !number.isString && decimalRate(number.content)?.let { it <= ceiling } == true
        }
        val messages = body["messages"] as? JsonArray
        val textOnly = !messages.isNullOrEmpty() &&
            messages.all { message ->
                when (val content = (message as? JsonObject)?.get("content")) {
                    is JsonPrimitive -> content.isString
                    is JsonArray -> content.all { (it as? JsonObject)?.get("type") == JsonPrimitive("text") }
                    else -> false
                }
            }
        if (!textOnly ||
            body["modalities"] != null ||
            uid != profileUid ||
            body["model"] != JsonPrimitive(price.model) ||
            body["models"] != null ||
            body["tools"] != null ||
            body["plugins"] != null ||
            !bounded("prompt", input) ||
            !bounded("completion", output) ||
            !bounded("request", BigDecimal.ZERO)
        ) {
            throw PhysicalAttemptRejected("RESEARCH_PRICE_CEILING_MISSING")
        }
    }

    fun matches(profile: PlatformV2, now: Long): Boolean =
        profile.uid == uid &&
            profile.model == price.model &&
            billingProvider(profile) == "OPENROUTER" &&
            now - price.checkedAt in 0..72L * 3_600_000L
}
