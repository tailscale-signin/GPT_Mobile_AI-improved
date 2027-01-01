package dev.chungjungsoo.gptmobile.studio

import java.text.Normalizer

internal object StudioPolicy {
    private val words = Regex("""[\p{L}\p{M}\p{N}_]+""")
    private val visualTerms = """
        image images imagery picture pictures pics pic photograph photographs photography photographic photo photos
        selfie selfies portrait portraits headshot headshots landscape landscapes concept concepts artwork artworks art
        illustration illustrations illustrate illustrated illustrating illustrator drawing drawings draw draws redraw
        sketch sketches sketched doodle doodles paint painting paintings painted watercolour watercolor charcoal poster
        posters logo logos logotype icon icons avatar avatars wallpaper wallpapers thumbnail thumbnails banner banners
        flyer flyers coverart mockup mockups storyboard storyboards infographic infographics diagram diagrams graphic
        graphics visual visuals visualise visualize visualization visualisation render renders rendering rendered 3d
        sculpt sculpture wireframe wireframes sprite sprites texture textures mattepainting posterize caricature
        caricatures anime manga pixelart photoreal photorealistic realistic photomontage collage collages vector vectors
        silhouette silhouettes mural murals cinematic isometric stylize stylise restyle retouch retouching recolour
        recolor colourise colorize upscale upscaling outpaint inpaint inpainting outpainting crop uncrop sharpen denoise
        airbrush comic comics moodboard moodboards blueprint blueprints sticker stickers
    """.trim().split(Regex("""\s+""")).toSet()
    private val visualPhrase = Regex(
        """\b(?:(?:book|album)\s+cover|cover\s+art|character\s+design|mood\s+board|mock[-\s]up|matte\s+painting|pixel\s+art|product\s+shot|t[-\s]shirt\s+design|design\s+(?:me\s+)?(?:an?\s+)?(?:mascot|character|game\s+environment)|remove\s+(?:the\s+)?background|change\s+(?:the\s+)?(?:background|lighting))\b"""
    )

    /** A passive composer hint. Never use the presence of a keyword to submit a render. */
    fun showImageSettings(text: String): Boolean {
        if (text.isBlank()) return false
        val draft = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        return words.findAll(draft).any { it.value in visualTerms } || visualPhrase.containsMatchIn(draft)
    }

    private val command = Regex("""^/image(?:\s|$)""")
    private val courtesy = Regex("""^(?:(?:please|can you|could you|would you)\s+)+""")
    private val textTask = Regex(
        """\b(?:generators?|editors?|viewers?|apps?|plugins?|libraries|library|pipelines?|tools?|apis?|prompts?|tutorials?|instructions?|definitions?|code|logging|essays?|guides?|metadata|file size|history of|tests?|quizzes|quiz|plans?|lists?|conclusions?|examples?|descriptions?|captions?|explanations?|settings|image models?)\b"""
    )
    private val draw = Regex("""^(?:draw|redraw|sketch|paint|illustrate|visuali[sz]e|render|doodle)\s+""")
    private val request = Regex("""^(?:create|craft|make|generate|design|give me|show me)\s+""")
    private val output = Regex(
        """\b(?:photos?|photographs?|images?|illustrations?|portraits?|pictures?|pics?|wallpapers?|renders?|artworks?|art|paintings?|selfies?|headshots?|landscapes?|drawings?|sketch(?:es)?|doodles?|posters?|logos?|icons?|avatars?|thumbnails?|banners?|flyers?|mockups?|storyboards?|infographics?|diagrams?|graphics?|visuals?|sprites?|textures?|caricatures?|collages?|comics?|moodboards?|stickers?)\b"""
    )
    private val description = Regex(
        """^(?:an? |the )?(?:(?:cinematic|photorealistic|realistic|digital|styli[sz]ed|anime|3d|watercolou?r|concept) )*(?:portrait|landscape|photo|photograph|concept art|picture|sketch|logo|drawing|image|painting|illustration|wallpaper|poster|headshot|icon|render|avatar|thumbnail|storyboard|mockup)\b"""
    )
    private val change = Regex(
        """^(?:edit|replace|change|add|remove|turn|make (?:it|this|that|the|these|my)|recolou?r|adjust|brighten|darken|restore|upscale|enhance|extend|expand|crop|uncrop|retouch|restyle|sharpen|denoise|colou?ri[sz]e|keep|try another|give me a variation)\b"""
    )

    fun lastImage(jobs: List<StudioJob>, turn: Int): StudioImage? =
        jobs.firstOrNull { it.afterTurn == turn && it.stage == StudioStage.COMPLETE && it.images.isNotEmpty() }?.images?.first()

    fun intent(text: String, hasReference: Boolean): StudioOperation? {
        if (StudioConversation.mixed(text) != null) return if (hasReference) StudioOperation.EDIT else StudioOperation.CREATE
        return singleIntent(text, hasReference)
    }

    internal fun singleIntent(text: String, hasReference: Boolean): StudioOperation? {
        val original = text.trim()
        val start = original.take(4000).lowercase()
        if (command.containsMatchIn(start)) return StudioOperation.CREATE
        if (StudioConversation.textOnly(start)) return null
        val prompt = StudioConversation.normalizedTest(start.replaceFirst(courtesy, ""))
        if (textTask.containsMatchIn(prompt)) return null
        val create = draw.containsMatchIn(prompt) ||
            (request.containsMatchIn(prompt) && (output.containsMatchIn(prompt) || visualPhrase.containsMatchIn(prompt))) ||
            (!original.endsWith('?') && description.containsMatchIn(prompt))
        if (create) return if (hasReference) StudioOperation.EDIT else StudioOperation.CREATE
        if (!hasReference || !change.containsMatchIn(prompt)) return null
        return when {
            prompt.contains("remove the background") || prompt.contains("remove background") -> StudioOperation.REMOVE_BACKGROUND
            prompt.startsWith("upscale") -> StudioOperation.UPSCALE
            prompt.startsWith("enhance") -> StudioOperation.ENHANCE
            prompt.startsWith("restore") -> StudioOperation.RESTORE
            prompt.startsWith("expand") || prompt.startsWith("extend") -> StudioOperation.EXPAND
            else -> StudioOperation.EDIT
        }
    }

    fun validate(request: StudioRequest, privateMode: Boolean, prepared: Boolean = false) = with(request) {
        require(!privateMode || model.route == StudioRoute.DEVICE) { "Private images must stay on this device." }
        require(model.unavailableReason.isBlank()) { "Refresh the image catalog before generating." }
        require(mask == null || model.route !in setOf(StudioRoute.GATEWAY, StudioRoute.OPENROUTER) || model.supportsMask) {
            "Choose an image endpoint with native mask support."
        }
        require(model.route != StudioRoute.GATEWAY || operation !in setOf(StudioOperation.INPAINT, StudioOperation.EXPAND) || model.supportsMask) {
            "Choose a model with native mask support."
        }
        require(localCaption.length <= 240) { "Use up to 240 characters for the caption." }
        require(prompt.isNotBlank() && prompt.length <= 4000 && negative.length <= 2000 && style.length <= 160) { "Use a description of up to 4,000 characters." }
        require(operation in model.operations) { "Select a model that supports this operation." }
        val minimum = maxOf(model.minReferences, if (operation == StudioOperation.CREATE) 0 else 1)
        require(references.size in minimum..minOf(8, model.maxReferences)) { "Check the number of reference photos." }
        val needsMask = operation == StudioOperation.INPAINT || prepared && operation == StudioOperation.EXPAND
        require(needsMask == (mask != null)) {
            if (prepared) "The edit mask could not be prepared. Try the edit again." else "Use a brush mask for area edits only."
        }
        require(count in 1..minOf(4, model.maxCount))
        require(ratio.isBlank() || ratio in model.ratios)
        require(resolution.isBlank() || resolution in model.resolutions || model.supportsSize && resolution.matches(Regex("[0-9]{3,4}x[0-9]{3,4}")))
        require(lora.isBlank() || lora in model.loras)
        require(controlNet.isBlank() || controlNet in model.controlNets && references.size == 1 && mask == null)
        require(negative.isBlank() || model.supportsNegative)
        require(seed == null || model.supportsSeed && seed >= 0)
        require(steps == null || model.supportsSteps && steps in 1..model.stepLimit)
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
        val base = listOfNotNull(instruction, prompt.trim(), style.takeIf { it.isNotBlank() }?.let { "Visual style: $it." }).filter(String::isNotBlank).joinToString(" ")
        val preparedPrompt = if (model.hostedCutout) prompt.trim() else StudioPromptPreparation.refine(request, base)
        copy(
            prompt = preparedPrompt,
            resolution = model.renderResolution(resolution, quality),
            steps = model.renderSteps(steps, quality)
        )
    }
}

internal fun StudioModel.renderSteps(requested: Int?, quality: StudioQuality): Int? = when {
    requested != null -> requested
    route == StudioRoute.GATEWAY -> null // The PC owns model-specific and operator-configured sampling defaults.
    family == "flux2" -> 4
    supportsSteps -> defaultRenderSteps[quality.ordinal]
    else -> null
}

private val defaultRenderSteps = intArrayOf(8, 14, 20, 30, 40, 50)
