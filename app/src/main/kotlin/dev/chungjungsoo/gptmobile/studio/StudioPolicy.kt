package dev.chungjungsoo.gptmobile.studio

/** Text and photo analysis stay in chat. An explicit image intent opens a review sheet. */
internal object StudioPolicy {
    private val create = Regex(
        """^(?:(?:please|can you|could you|would you)\s+)*(?:(?:generate|create|draw|render|make|paint|design)\s+(?:me\s+)?(?:(?:a|an|the|some|one|\d+)\s+)?(?:[\p{L}\d-]+\s+){0,4}(?:photos?|photographs?|images?|illustrations?|portraits?|pictures?|wallpapers?|renders?|artwork|paintings?)\b(?!\s+(?:generator|editor|viewer|app|model|plugin|library|pipeline|tool|api|prompts?)\b)|/image\b)""",
        RegexOption.IGNORE_CASE
    )
    private val change = Regex(
        """^(?:(?:please|can you|could you|would you)\s+)*(?:edit|replace|change|add|remove|turn|make|recolou?r|adjust|brighten|darken|restore|upscale|enhance|extend|expand|crop|colou?ri[sz]e|keep|try another|give me a variation)\b""",
        RegexOption.IGNORE_CASE
    )

    fun lastImage(jobs: List<StudioJob>, turn: Int): StudioImage? =
        jobs.firstOrNull { it.afterTurn == turn && it.stage == StudioStage.COMPLETE && it.images.isNotEmpty() }?.images?.first()

    fun intent(text: String, hasReference: Boolean): StudioOperation? {
        val prompt = text.trim().take(300)
        if (create.containsMatchIn(prompt)) return if (hasReference && !prompt.startsWith("/image")) StudioOperation.EDIT else StudioOperation.CREATE
        if (!hasReference || !change.containsMatchIn(prompt)) return null
        return when {
            prompt.contains("remove the background", true) || prompt.contains("remove background", true) -> StudioOperation.REMOVE_BACKGROUND
            prompt.contains("upscale", true) -> StudioOperation.UPSCALE
            prompt.contains("enhance", true) -> StudioOperation.ENHANCE
            prompt.contains("restore", true) -> StudioOperation.RESTORE
            prompt.startsWith("expand", true) || prompt.startsWith("extend", true) -> StudioOperation.EXPAND
            else -> StudioOperation.EDIT
        }
    }

    fun validate(request: StudioRequest, privateMode: Boolean) = with(request) {
        require(!privateMode || model.route == StudioRoute.DEVICE) { "Private images must stay on this device." }
        require(prompt.isNotBlank() && prompt.length <= 4000 && negative.length <= 2000 && style.length <= 160) { "Use a description of up to 4,000 characters." }
        require(operation in model.operations) { "Select a model that supports this operation." }
        val minimum = maxOf(model.minReferences, if (operation == StudioOperation.CREATE) 0 else 1)
        require(references.size in minimum..minOf(8, model.maxReferences)) { "Check the number of reference photos." }
        require((operation == StudioOperation.INPAINT) == (mask != null)) { "Use a brush mask for area edits only." }
        require(count in 1..minOf(4, model.maxCount))
        require(ratio.isBlank() || ratio in model.ratios)
        require(resolution.isBlank() || resolution in model.resolutions || model.supportsSize && resolution.matches(Regex("[0-9]{3,4}x[0-9]{3,4}")))
        require(negative.isBlank() || model.supportsNegative)
        require(seed == null || model.supportsSeed && seed >= 0)
        require(steps == null || model.supportsSteps && steps in 1..50)
        require(guidance == null || model.supportsGuidance && guidance in 1f..15f)
    }

    fun prepare(request: StudioRequest): StudioRequest = with(request) {
        val instruction = when (operation) {
            StudioOperation.CREATE -> ""
            StudioOperation.EDIT -> "Edit the reference. Preserve all unrelated details."
            StudioOperation.ENHANCE -> "Improve lighting, colour balance and clarity while retaining the original composition."
            StudioOperation.UPSCALE -> "Increase resolution and recover fine detail."
            StudioOperation.STYLE -> "Restyle this image while preserving composition."
            StudioOperation.INPAINT -> "Replace only the selected area. Match perspective and lighting."
            StudioOperation.EXPAND -> "Extend the scene naturally into the empty border."
            StudioOperation.REMOVE_BACKGROUND -> "Remove the background and leave it transparent."
            StudioOperation.RESTORE -> "Repair fading, scratches and noise while preserving likeness."
            StudioOperation.COLORIZE -> "Colourise the photograph using realistic colours."
            StudioOperation.VARIATION -> "Create a new variation of this image."
        }
        val level = quality.ordinal
        val sizes = model.resolutions.sortedBy {
            val n = it.removeSuffix("K").toDoubleOrNull() ?: 0.0
            if (it.endsWith("K")) n * 1024 else n
        }
        copy(
            prompt = listOfNotNull(instruction, prompt.trim(), style.takeIf { it.isNotBlank() }?.let { "Visual style: $it." }).filter(String::isNotBlank).joinToString(" "),
            resolution = resolution.ifBlank { sizes.getOrNull((sizes.size - 1) * level / 4).orEmpty() },
            steps = steps ?: if (model.family == "flux2") {
                4
            } else if (model.supportsSteps) {
                listOf(8, 14, 20, 30, 40)[level]
            } else {
                null
            }
        )
    }
}
