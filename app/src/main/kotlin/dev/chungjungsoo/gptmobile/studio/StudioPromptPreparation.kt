package dev.chungjungsoo.gptmobile.studio

/** A local, bounded refinement pass. No extra inference, provider call, or creative assumption. */
internal object StudioPromptPreparation {
    fun limit(model: StudioModel): Int = when (model.route) {
        StudioRoute.FREE -> freeSource(model.provider).promptLimit
        StudioRoute.HORDE -> 1000
        StudioRoute.GATEWAY -> 4000
        StudioRoute.DEVICE -> if (model.id == "device-tools") 8000 else 2000
        else -> 8000
    }

    fun supportsRefinement(model: StudioModel): Boolean =
        !model.hostedCutout &&
            model.id != "device-tools" &&
            model.id != "device-subject" &&
            model.route in setOf(StudioRoute.DEVICE, StudioRoute.GATEWAY, StudioRoute.OPENROUTER, StudioRoute.GEMINI, StudioRoute.HORDE)

    fun refine(request: StudioRequest, base: String): String {
        if (!supportsRefinement(request.model) || request.quality !in setOf(StudioQuality.PRO, StudioQuality.ULTRA)) return base
        val clauses = when (request.operation) {
            StudioOperation.CREATE -> listOf(
                "Follow the requested subject, composition, style and constraints precisely.",
                "Keep explicitly requested details and text consistent; do not invent unrelated elements."
            )
            StudioOperation.EDIT, StudioOperation.INPAINT -> listOf(
                "Make only the requested changes and preserve unaffected content.",
                "Respect the reference composition and all explicit exclusions."
            )
            StudioOperation.EXPAND -> listOf(
                "Preserve existing content and extend the scene consistently.",
                "Match the original perspective, lighting and visual continuity."
            )
            StudioOperation.STYLE -> listOf(
                "Apply the requested style while retaining the requested subject and composition.",
                "Preserve explicitly requested details."
            )
            else -> emptyList()
        }
        var result = base
        val maximum = limit(request.model)
        for (clause in clauses.take(if (request.quality == StudioQuality.ULTRA) 2 else 1)) {
            if (!result.contains(clause) && result.length + clause.length + 1 <= maximum) {
                result = "$result $clause"
            }
        }
        return result
    }
}
