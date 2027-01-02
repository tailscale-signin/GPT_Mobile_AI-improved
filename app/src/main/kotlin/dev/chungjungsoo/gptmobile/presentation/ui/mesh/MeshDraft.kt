package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.mesh.DEFAULT_LOCAL_MESH_MODEL
import dev.chungjungsoo.gptmobile.studio.mesh.HY_MODEL
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps
import dev.chungjungsoo.gptmobile.studio.mesh.meshViews
import dev.chungjungsoo.gptmobile.studio.mesh.validFor

internal const val MESH_PROMPT_LIMIT = 1024

/** A remembered choice carries no account authority, pricing or permission to submit. */
internal data class MeshChoice(val uid: String, val modelId: String? = null)

internal val MeshEngine.choice: MeshChoice
    get() = MeshChoice(uid, modelId.takeIf { !tripo && it.isNotBlank() })

internal val StudioDefaults.meshChoice: MeshChoice?
    get() = meshProfileUid?.let {
        // Before model selection was available, a pinned OpenRouter profile always meant Hunyuan.
        MeshChoice(it, if (meshRoute == "OPENROUTER") meshModelId ?: HY_MODEL else meshModelId)
    }

internal fun MeshChoice.matches(engine: MeshEngine): Boolean =
    engine.choice == this ||
        (!engine.cloud && uid == engine.uid && modelId == null && engine.modelId == DEFAULT_LOCAL_MESH_MODEL)

internal val MeshEngine.displayLabel: String
    get() = if (tripo || modelName.isBlank()) name else "$name · $modelName"

internal val MeshEngine.gatewayStatus: String
    get() = when {
        "generate" in operations -> "Ready"
        "smoke" in operations -> "GPU test required"
        else -> "Setup required"
    }

internal fun MeshRecord.tests(target: MeshEngine): Boolean =
    operation == "smoke" &&
        engine != null &&
        !engine.cloud &&
        !target.cloud &&
        engine.authority == target.authority &&
        engine.choice.matches(target)

internal enum class MeshSource(val label: String) { TEXT("Text"), IMAGE("Image"), MULTI("Multi-view") }

internal data class MeshDraft(
    val text: String = "",
    val photos: List<MeshInput> = emptyList(),
    val source: MeshRecord? = null,
    val operation: String = "generate",
    val options: MeshOptions = MeshOptions(),
    val composer: Boolean = false,
    val original: String = "",
    // A name typed in image mode must never turn into a prompt when the last photo is removed.
    val photoName: String? = null,
    val viewOrder: List<String> = meshViews,
    val imageOrigin: ImageMeshOrigin? = null,
    private val selectedSource: MeshSource? = null,
    // Unused angles stay local while changing tabs. Only photos may be staged or reviewed.
    private val parked: List<MeshInput> = emptyList()
) {
    val displayName: String get() = photoName ?: text.take(180)

    val mode: MeshSource
        get() = selectedSource ?: when (photos.size) {
            0 -> MeshSource.TEXT
            1 -> MeshSource.IMAGE
            else -> MeshSource.MULTI
        }

    val sourceReady: Boolean
        get() = when (mode) {
            MeshSource.TEXT -> photos.isEmpty() && text.isNotBlank() && text.length <= MESH_PROMPT_LIMIT
            MeshSource.IMAGE -> photos.size == 1
            MeshSource.MULTI -> photos.size in 2..4
        }

    fun switchSource(next: MeshSource): MeshDraft {
        if (next == mode || operation != "generate") return this
        val inputs = photos + parked
        val count = when (next) {
            MeshSource.TEXT -> 0
            MeshSource.IMAGE -> 1
            MeshSource.MULTI -> inputs.size
        }
        return copy(selectedSource = next, photos = inputs.take(count), parked = inputs.drop(count))
    }

    // Hidden angles return when switching back to multi-view, so they still own their photos.
    fun usesPhoto(input: MeshInput, except: Int = -1): Boolean =
        input in parked || photos.indices.any { it != except && photos[it] == input }

    fun movePhoto(index: Int, to: Int): MeshDraft {
        if (index !in photos.indices || to !in photos.indices || index == to) return this
        return copy(photos = photos.toMutableList().apply { add(to, removeAt(index)) })
    }

    /** Exchange slots when the requested view is in use. Front always stays first. */
    fun assignView(index: Int, label: String): MeshDraft {
        val other = viewOrder.indexOf(label)
        if (index !in photos.indices || index == 0 || other <= 0 || other == index) return this
        return copy(
            viewOrder = viewOrder.toMutableList().apply {
                this[other] = this[index]
                this[index] = label
            }
        )
    }

    fun removePhoto(index: Int): MeshDraft {
        if (index !in photos.indices) return this
        val next = photos.filterIndexed { i, _ -> i != index }
        // Removing the front promotes the next image. Preserve all other assignments.
        if (next.isEmpty()) {
            return if (parked.isEmpty()) {
                copy(photos = next, viewOrder = meshViews, selectedSource = null)
            } else {
                copy(photos = next, selectedSource = MeshSource.IMAGE)
            }
        }
        val order = viewOrder.toMutableList()
        order.add(order.removeAt(maxOf(1, index)))
        return copy(photos = next, viewOrder = order, selectedSource = mode)
    }

    /** Shared by the button and the last check before creating a chat or staging a file. */
    fun canSubmit(target: MeshEngine): Boolean {
        if (operation == "smoke" || !options.validFor(target, operation)) return false
        if (operation != "generate") {
            return !target.cloud && source?.phase == "done" && source.extension == "glb" && photos.isEmpty()
        }
        if (source != null || !sourceReady) return false
        if (!target.cloud) return photos.size == 1
        if (target.price(photos.size).isBlank()) return false
        if (photos.isEmpty() && text.trim().length > target.promptLimit) return false
        if (target.tripo && (viewOrder.size != meshViews.size || viewOrder.toSet() != meshViews.toSet() || viewOrder.first() != meshViews.first())) return false
        if (photos.distinct().size != photos.size) return false
        return photos.size <= 1 || target.multi
    }

    fun proposal(target: MeshEngine, afterTurn: Int): MeshRecord {
        require(canSubmit(target)) { "3D · Review the input and selected engine before sending." }
        return MeshRecord(
            title = (if (photos.isEmpty()) text else displayName).trim().ifEmpty { if (source == null) "Reference model" else "${meshOps[operation]} · ${source.title.take(70)}" },
            afterTurn = afterTurn,
            engine = target,
            options = options,
            operation = operation,
            parent = source?.id.orEmpty(),
            collection = source?.collection.orEmpty(),
            refs = if (source != null) 1 else photos.size,
            tripoViews = if (target.tripo) viewOrder.take(photos.size) else emptyList()
        )
    }
}

internal fun MeshEngine.faceChoices(current: Int): List<Int> {
    if (!supportsFaces) return emptyList()
    val standard = listOf(3000, 10000, 20000, 50000, 100000, 200000)
    val choices = if (cloud) standard + listOf(minFaces, maxFaces, current) else standard
    return choices.filter { it in minFaces..maxFaces }.distinct().sorted()
}

internal enum class MeshPreset(val label: String, val faces: Int, val pixels: Int, val samples: Int, val frames: Int) {
    QUICK("Quick", 3000, 512, 4, 8),
    BALANCED("Balanced", 20000, 1024, 16, 24),
    DETAIL("Detail", 100000, 2048, 32, 48);

    /** Preserve device, seed and material choices. Never silently substitute a different face count. */
    fun applyTo(form: MeshDraft, engine: MeshEngine?): MeshOptions? {
        if (form.operation == "generate" && engine?.supportsFaces == false) return null
        val current = form.options
        val target = when (form.operation) {
            "generate" -> current.copy(faces = faces, texture = if (engine?.cloud == true) current.texture else pixels)
            "render" -> current.copy(texture = pixels, samples = samples)
            "turntable" -> current.copy(texture = minOf(1024, pixels), samples = samples, frames = frames)
            "lod", "remesh" -> current.copy(faces = faces)
            "bake" -> current.copy(texture = pixels)
            else -> return null
        }
        if (engine != null && form.operation in setOf("generate", "lod", "remesh") && faces !in engine.minFaces..engine.maxFaces) return null
        return target
    }
}
