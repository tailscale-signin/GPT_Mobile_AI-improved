package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits

/** Native schema is optional; the private output validator remains authoritative on every route. */
internal object IntelligenceAdvisorySchema {
    enum class Status {
        NATIVE_SCHEMA,
        NOT_STRUCTURED_ROLE,
        PROVIDER_UNSUPPORTED,
        ENDPOINT_UNQUALIFIED,
        MODEL_SELECTOR_UNRESOLVED,
        CATALOG_MISSING,
        CATALOG_STALE,
        MODEL_UNKNOWN,
        STRUCTURED_OUTPUT_UNSUPPORTED
    }

    data class Selection(val schemaJson: String?, val status: Status) {
        val mode: String get() = if (schemaJson != null) "NATIVE_SCHEMA" else "PROMPT_VALIDATED"
    }

    fun select(schemaJson: String?, model: String, catalog: OpenRouterCatalogLimits.Observation): Selection {
        if (schemaJson == null) return Selection(null, Status.NOT_STRUCTURED_ROLE)
        if (model.isBlank() || model.startsWith("~") || model in setOf("openrouter/auto", "openrouter/free")) {
            return Selection(null, Status.MODEL_SELECTOR_UNRESOLVED)
        }
        val unavailable = when (catalog.status) {
            OpenRouterCatalogLimits.ObservationStatus.NOT_OPENROUTER -> Status.PROVIDER_UNSUPPORTED
            OpenRouterCatalogLimits.ObservationStatus.CUSTOM_ENDPOINT -> Status.ENDPOINT_UNQUALIFIED
            OpenRouterCatalogLimits.ObservationStatus.CATALOG_MISSING -> Status.CATALOG_MISSING
            OpenRouterCatalogLimits.ObservationStatus.CATALOG_STALE -> Status.CATALOG_STALE
            OpenRouterCatalogLimits.ObservationStatus.MODEL_UNKNOWN -> Status.MODEL_UNKNOWN
            OpenRouterCatalogLimits.ObservationStatus.AVAILABLE,
            OpenRouterCatalogLimits.ObservationStatus.ROUTING_OVERRIDE -> null
        }
        if (unavailable != null) return Selection(null, unavailable)
        // require_parameters on this private request restricts the router to hosts
        // that support the schema; no different model is admitted as a fallback.
        return if (catalog.limits?.structuredOutputs == true) {
            Selection(schemaJson, Status.NATIVE_SCHEMA)
        } else {
            Selection(null, Status.STRUCTURED_OUTPUT_UNSUPPORTED)
        }
    }
}
