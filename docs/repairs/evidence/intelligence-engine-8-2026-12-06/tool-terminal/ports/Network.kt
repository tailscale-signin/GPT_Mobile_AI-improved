package dev.chungjungsoo.gptmobile.data.network
import kotlinx.serialization.json.JsonObject
data class ProviderLimitDecision(val mayWait: Boolean)
data class Detail(val message: String, val code: String, val providerLimit: ProviderLimitDecision? = null, val failureDetails: JsonObject? = null)
fun providerExceptionDetails(error: Throwable, partialOutput: Boolean): Detail? = null
