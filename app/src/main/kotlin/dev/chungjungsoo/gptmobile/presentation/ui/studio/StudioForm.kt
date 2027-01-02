package dev.chungjungsoo.gptmobile.presentation.ui.studio

import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioPromptPreparation
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.dimensionLimit
import dev.chungjungsoo.gptmobile.studio.dimensionMultiple
import dev.chungjungsoo.gptmobile.studio.hostedCutout
import dev.chungjungsoo.gptmobile.studio.imageChargeSummary
import dev.chungjungsoo.gptmobile.studio.pixelbinAsset
import dev.chungjungsoo.gptmobile.studio.stepLimit
import kotlinx.serialization.Serializable

internal val StudioRoute.title: String
    get() = when (this) {
        StudioRoute.DEVICE -> "Device"
        StudioRoute.GATEWAY -> "Gateway"
        StudioRoute.OPENROUTER -> "OpenRouter"
        StudioRoute.GEMINI -> "Gemini"
        StudioRoute.HORDE -> "AI Horde"
        StudioRoute.FREE -> "Free providers"
    }

internal val StudioOperation.title: String
    get() = when (this) {
        StudioOperation.CREATE -> "Create"
        StudioOperation.EDIT -> "Edit"
        StudioOperation.ENHANCE -> "Enhance"
        StudioOperation.UPSCALE -> "Upscale"
        StudioOperation.STYLE -> "Change style"
        StudioOperation.INPAINT -> "Edit area"
        StudioOperation.EXPAND -> "Expand"
        StudioOperation.REMOVE_BACKGROUND -> "Remove background"
        StudioOperation.RESTORE -> "Restore"
        StudioOperation.COLORIZE -> "Colourize"
        StudioOperation.VARIATION -> "Variation"
    }

internal val StudioOperation.hint: String
    get() = when (this) {
        StudioOperation.CREATE -> "Describe your image, lighting and composition."
        StudioOperation.EDIT -> "Describe the changes. Add more photos to combine them."
        StudioOperation.ENHANCE -> "Bring out light, colour and texture."
        StudioOperation.UPSCALE -> "Increase the image resolution."
        StudioOperation.STYLE -> "Choose a style or describe the new look."
        StudioOperation.INPAINT -> "Paint the area to replace or remove and describe the change."
        StudioOperation.EXPAND -> "Extend the scene beyond its edges."
        StudioOperation.REMOVE_BACKGROUND -> "Isolate the subject from the background."
        StudioOperation.RESTORE -> "Repair damage in an old photograph."
        StudioOperation.COLORIZE -> "Add natural colour to a black and white photo."
        StudioOperation.VARIATION -> "Explore another interpretation of the same subject."
    }

internal val studioStyles = listOf("Photorealistic", "Cinematic", "Illustration", "Anime", "3D render", "Seamless game texture", "Environment concept art")

internal fun List<StudioModel>.gatewayReferenceModels(): List<StudioModel> =
    filter {
        it.route == StudioRoute.GATEWAY &&
            it.unavailableReason.isBlank() &&
            StudioOperation.CREATE in it.operations &&
            it.minReferences == 0
    }.distinctBy { it.key }.sortedBy { it.label.lowercase() }

/** Automatic only considers local destinations. An explicit model stays pinned, including after refresh. */
@Serializable
internal data class StudioForm(
    val route: StudioRoute? = null,
    val key: String? = null,
    val operation: StudioOperation = StudioOperation.CREATE,
    val prompt: String = "",
    val quality: StudioQuality = StudioQuality.BALANCED,
    val references: List<String> = emptyList(),
    val parent: String? = null,
    val mask: String? = null,
    val style: String = "",
    val ratio: String = "",
    val resolution: String = "",
    val count: Int = 1,
    val custom: Boolean = false,
    val width: String = "",
    val height: String = "",
    val negative: String = "",
    val seed: String = "",
    val steps: String = "",
    val guidance: String = "",
    val requireSupportedOptions: Boolean = false,
    val localCaption: String = "",
    val lora: String = "",
    val controlNet: String = ""
) {
    fun changeModel(destination: StudioRoute?, id: String? = null) = copy(
        route = destination, key = id, ratio = "", resolution = "", count = 1, custom = false,
        negative = "", seed = "", steps = "", guidance = "", lora = "", controlNet = ""
    )

    fun chargeSummary(model: StudioModel): String {
        val refs = maxOf(references.size, if (parent == null) 0 else 1)
        return model.imageChargeSummary(count, refs, if (custom) "${width}x$height" else resolution, quality)
    }

    fun removeReference(index: Int) = copy(
        references = references.filterIndexed { i, _ -> i != index },
        mask = mask.takeUnless { index == 0 },
        parent = parent.takeUnless { index == 0 }
    )

    fun available(models: List<StudioModel>, privateMode: Boolean): List<StudioModel> =
        models.filter { model ->
            model.unavailableReason.isBlank() &&
                (!privateMode || model.route == StudioRoute.DEVICE) &&
                (if (route == null) !model.cloud else model.route == route)
        }.distinctBy { it.key }.sortedBy { it.route != StudioRoute.GATEWAY }

    fun select(candidates: List<StudioModel>): StudioModel? {
        if (key != null) return candidates.firstOrNull { it.key == key }
        val suggested = candidates.filterNot { it.hostedCutout }
        return suggested.firstOrNull {
            operation in it.operations && references.size in it.minReferences..it.maxReferences
        } ?: suggested.firstOrNull { operation in it.operations }
    }

    /** User-directed switches retain the draft. Only an explicit reset may discard output settings. */
    fun switchRenderer(destination: StudioRoute?, id: String? = null) =
        // Only an exact pin identifies the same renderer. Auto can resolve to a different model after a refresh.
        if (id != null && destination == route && id == key) this else copy(route = destination, key = id, requireSupportedOptions = true)

    fun incompatibleSettings(model: StudioModel): List<String> = buildList {
        if (custom && !model.supportsSize) add("Custom size")
        if (!custom && ratio.isNotBlank() && ratio !in model.ratios) add("Aspect ratio")
        if (!custom && resolution.isNotBlank() && resolution !in model.resolutions) add("Resolution")
        if (count !in 1..model.maxCount.coerceIn(1, 4)) add("Image count")
        if (negative.isNotBlank() && !model.supportsNegative) add("Negative prompt")
        if (seed.isNotBlank() && !model.supportsSeed) add("Seed")
        if (steps.isNotBlank() && (!model.supportsSteps || steps.toIntOrNull()?.let { it in 1..model.stepLimit } != true)) add("Steps")
        if (guidance.isNotBlank() && !model.supportsGuidance) add("Guidance")
    }

    fun resetIncompatible(model: StudioModel): StudioForm {
        val sized = custom && model.supportsSize
        return copy(
            custom = sized,
            ratio = ratio.takeIf { sized || !custom && it in model.ratios }.orEmpty(),
            resolution = resolution.takeIf { sized || !custom && it in model.resolutions }.orEmpty(),
            count = count.coerceIn(1, model.maxCount.coerceIn(1, 4)),
            negative = negative.takeIf { model.supportsNegative }.orEmpty(),
            seed = seed.takeIf { model.supportsSeed }.orEmpty(),
            steps = steps.takeIf { model.supportsSteps && it.toIntOrNull()?.let { value -> value in 1..model.stepLimit } == true }.orEmpty(),
            guidance = guidance.takeIf { model.supportsGuidance }.orEmpty()
        )
    }

    fun unsupportedOption(model: StudioModel): String? =
        if (requireSupportedOptions || key != null) incompatibleSettings(model).firstOrNull() else null

    fun dimensionProblem(model: StudioModel): String? {
        if (custom && model.supportsSize) {
            val limit = if (model.route == StudioRoute.GATEWAY) model.dimensionLimit else 4096
            val step = model.dimensionMultiple
            if (listOf(width, height).any { (it.toIntOrNull() ?: 0) !in 256..limit || it.toInt() % step != 0 }) return "Use multiples of $step from 256 to $limit pixels."
            if (model.route == StudioRoute.OPENROUTER && maxOf(width.toInt(), height.toInt()) > 3 * minOf(width.toInt(), height.toInt())) {
                return "The longest side must be at most three times the shortest side."
            }
        }
        return null
    }

    fun requiresUnsupportedMask(model: StudioModel): Boolean =
        operation in setOf(StudioOperation.INPAINT, StudioOperation.EXPAND) &&
            when (model.route) {
                StudioRoute.GATEWAY -> !model.supportsMask
                StudioRoute.OPENROUTER -> !model.supportsMask || model.maskTransport !in setOf("markup", "provider")
                else -> false
            }

    fun problem(model: StudioModel?): String? {
        if (model == null) return if (key != null) "The selected model is unavailable. Choose another model." else "Choose a model for ${operation.title.lowercase()}."
        if (key != null && key != model.key) return "The saved model is unavailable. Choose a new model."
        if (model.hostedCutout) {
            if (key == null) return "Choose the hosted file tool explicitly."
            if (style.isNotBlank()) return "Select Original style for a hosted file."
            if (!pixelbinAsset.matches(prompt.trim())) return "Enter a Pixelbin asset path such as props/gate.png."
        }
        unsupportedOption(model)?.let { return "$it is unavailable for this model. Review the settings before sending." }
        if (operation !in model.operations) return "Choose a model with support for ${operation.title.lowercase()}."
        val minimum = maxOf(model.minReferences, if (operation == StudioOperation.CREATE) 0 else 1)
        if (references.size < minimum) return if (minimum == 1) "Add a reference photo." else "Add at least $minimum photos."
        if (references.size > minOf(model.maxReferences, 8)) return if (model.maxReferences == 0) "Remove photos or choose a model with image input." else "Use up to ${minOf(model.maxReferences, 8)} reference photos."
        if (requiresUnsupportedMask(model)) return "Choose a model with native mask support."
        if (lora.isNotEmpty() && lora !in model.loras) return "Choose an installed LoRA."
        if (controlNet.isNotEmpty() && (controlNet !in model.controlNets || references.size != 1 || mask != null)) return "Choose one control map and an installed ControlNet."
        if (operation == StudioOperation.INPAINT && mask == null) return "Paint an area on the first photo."
        val needsPrompt = operation in setOf(StudioOperation.CREATE, StudioOperation.EDIT, StudioOperation.INPAINT) || operation == StudioOperation.STYLE && style.isBlank()
        if (needsPrompt && prompt.isBlank()) return "Enter a description."
        if (prompt.length > 4000) return "Shorten the description to 4,000 characters."
        val maxPrompt = StudioPromptPreparation.limit(model)
        val prepared = StudioPolicy.prepare(StudioRequest(model, prompt, operation, quality = quality, style = style))
        if (prepared.prompt.length > maxPrompt) return "Shorten the description by ${prepared.prompt.length - maxPrompt} characters to fit this model."
        dimensionProblem(model)?.let { return it }
        if (model.supportsSeed && seed.isNotEmpty() && (seed.toIntOrNull() ?: -1) < 0) return "Seed must be between 0 and 2147483647."
        if (model.supportsSteps && steps.isNotEmpty() && (steps.toIntOrNull() ?: 0) !in 1..model.stepLimit) return "Choose 1–${model.stepLimit} steps."
        if (model.supportsGuidance && guidance.isNotEmpty() && (guidance.toFloatOrNull() ?: 0f) !in 1f..15f) return "Guidance must be between 1 and 15."
        return null
    }

    fun request(model: StudioModel): StudioRequest {
        require(problem(model) == null)
        val sized = custom && model.supportsSize
        return StudioRequest(
            model = model,
            prompt = prompt.trim().ifBlank { if (operation == StudioOperation.STYLE) "Apply the selected style." else operation.hint },
            operation = operation,
            references = references,
            parentId = parent,
            mask = mask.takeIf { operation == StudioOperation.INPAINT },
            quality = quality,
            style = style,
            ratio = ratio.takeIf { !sized && it in model.ratios }.orEmpty(),
            resolution = if (sized) "${width}x$height" else resolution.takeIf { it in model.resolutions }.orEmpty(),
            count = count.coerceIn(1, model.maxCount.coerceIn(1, 4)),
            negative = negative.takeIf { model.supportsNegative }.orEmpty(),
            seed = seed.toLongOrNull().takeIf { model.supportsSeed },
            steps = steps.toIntOrNull().takeIf { model.supportsSteps },
            guidance = guidance.toFloatOrNull().takeIf { model.supportsGuidance },
            localCaption = localCaption.trim(),
            lora = lora,
            controlNet = controlNet
        )
    }
}

/** Restore precisely the inputs accepted for the job. The next submission still needs approval. */
internal fun StudioRequest.retryForm(): StudioForm {
    val custom = model.supportsSize && resolution.matches(Regex("[0-9]+x[0-9]+"))
    return StudioForm(
        route = model.route,
        key = model.key,
        operation = operation,
        prompt = prompt,
        quality = quality,
        references = references,
        parent = parentId,
        mask = mask,
        style = style,
        ratio = ratio,
        resolution = resolution,
        count = count,
        custom = custom,
        width = if (custom) resolution.substringBefore("x") else "",
        height = if (custom) resolution.substringAfter("x") else "",
        negative = negative,
        seed = seed?.toString().orEmpty(),
        steps = steps?.toString().orEmpty(),
        guidance = guidance?.toString().orEmpty(),
        localCaption = localCaption,
        lora = lora,
        controlNet = controlNet
    )
}

internal fun StudioImage.draft(action: StudioOperation?): StudioForm {
    if (action == null) return request.retryForm().copy(parent = id)
    val model = request.model
    return StudioForm(
        route = model.route,
        key = model.key.takeIf { action in model.operations && model.maxReferences > 0 },
        operation = action,
        quality = request.quality,
        references = listOf(path),
        parent = id
    )
}

internal fun List<StudioImage>.versionsOf(image: StudioImage): List<StudioImage> {
    val byId = associateBy { it.id }
    val progress = ArrayDeque<String>()
    val links = groupBy { it.request.parentId }
    val visited = hashSetOf<String>()
    progress.add(image.id)
    while (progress.isNotEmpty()) {
        val id = progress.removeFirst()
        if (!visited.add(id)) continue
        byId[id]?.request?.parentId?.let { progress.add(it) }
        links[id]?.forEach { progress.add(it.id) }
    }
    return filter { it.id in visited }.sortedBy { it.createdAt }
}

internal fun List<StudioImage>.filteredImages(query: String, stars: Boolean, folder: String?): List<StudioImage> {
    val search = query.trim()
    return filter {
        (!stars || it.favourite) &&
            (folder == null || folder == it.collection) &&
            (search.isEmpty() || it.request.prompt.contains(search, true) || it.receipt.model.contains(search, true) || it.collection.contains(search, true))
    }.sortedByDescending { it.createdAt }
}
