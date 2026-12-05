package dev.chungjungsoo.gptmobile.data.openrouter

internal object OpenRouterCatalogLimits {
    data class Limits(val context: Int?, val output: Int?, val reasoningMandatory: Boolean?, val reasoningEfforts: Set<String>, val observedAtMillis: Long)
    fun forRequest(provider: String, url: String?, model: String, routing: String?): Limits? = error("Catalog lookup is outside fixture runner harness")
}
