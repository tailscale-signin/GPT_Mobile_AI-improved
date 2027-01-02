package dev.chungjungsoo.gptmobile.studio.mesh

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal enum class MeshCloudRestriction { ZERO_RETENTION, REMOTE_STORAGE, REGION, ROUTING, ACCESS, CHANGED }

internal class MeshCloudBlocked(
    val reasons: Set<MeshCloudRestriction>,
    val anotherProfileFailed: Boolean = false
) : IllegalStateException(
    when {
        anotherProfileFailed -> "Some profiles block cloud 3D. Other profiles are unavailable. Retry or use Gateway."
        reasons.size != 1 -> "No compatible OpenRouter Global profile. Use Gateway to keep your current settings."
        MeshCloudRestriction.ZERO_RETENTION in reasons -> "This profile requires zero data retention. OpenRouter 3D Alpha retains results. Use Gateway instead."
        MeshCloudRestriction.REMOTE_STORAGE in reasons -> "This profile blocks remote response storage. OpenRouter 3D saves the model for download. Use Gateway instead."
        MeshCloudRestriction.REGION in reasons -> "OpenRouter 3D needs a Global profile. Use Gateway or choose a compatible profile."
        MeshCloudRestriction.ACCESS in reasons -> "OpenRouter denied 3D access. Check the key’s permissions and Global region, or use Gateway."
        MeshCloudRestriction.CHANGED in reasons -> "OpenRouter settings changed. Check the profile again or use Gateway."
        else -> "OpenRouter 3D cannot enforce this routing policy. Use Gateway or choose a compatible profile."
    }
)

internal const val MESH_PATH = "/gateway/3d"
internal const val ROUTER_3D = "/alpha/3d"
internal const val HY_MODEL = "tencent/hy-3d-3.6"
internal const val DEFAULT_LOCAL_MESH_MODEL = "trellis_2_int8_convrot.safetensors"

internal fun validLocalMeshModelId(id: String): Boolean {
    if (id in meshPackNames) return true
    if (id.length !in 1..200) return false
    val path = id.replace('\\', '/')
    if (!Regex("""(?i)[\p{L}\p{N}_ .()+/\[\]-]+\.safetensors""").matches(path)) return false
    if (path.split('/').any { it.isEmpty() || it.trim() != it || it.endsWith('.') }) return false
    return Regex("""(?i)trellis[-_. ]?2(?:[^0-9]|$)""").containsMatchIn(path)
}

internal const val INPUT_LIMIT = 32 * 1024 * 1024
internal const val GLB_LIMIT = 64 * 1024 * 1024
internal val meshViews = listOf("Front", "Back", "Left", "Right")
internal val meshOps = linkedMapOf(
    "generate" to "Generate model", "smoke" to "Local GPU test", "render" to "Render PNG", "turntable" to "Turntable frames",
    "lod" to "Reduce triangles", "remesh" to "Retopologize", "bake" to "UV unwrap & bake",
    "obj" to "OBJ + materials", "fbx" to "FBX", "blend" to "Blender project", "stl" to "STL",
    "3mf" to "3MF", "usdz" to "USDZ"
)
internal val meshExtensions = mapOf(
    "render" to "png", "turntable" to "zip", "obj" to "zip", "generate" to "glb", "smoke" to "glb",
    "lod" to "glb", "remesh" to "glb", "bake" to "glb", "fbx" to "fbx", "blend" to "blend",
    "stl" to "stl", "3mf" to "3mf", "usdz" to "usdz"
)
private val meshTerms = Regex("""(?i)(?:^/3d\b|\b(?:3[ -]?d|mesh|retopolog\w*|low[ -]?poly|high[ -]?poly|game asset|blender (?:asset|model)|model this|sculpt|glb|gltf|fbx|stl|usdz)\b)""")
private val meshRequest = Regex("""(?i)^\s*(?:(?:please|can you|could you|would you)\s+)*(?:create|make|build|generate|convert|model|sculpt|turn|design)\b""")
private val meshQuestion = Regex("""(?i)^(?:please\s+)?(?:can|could|would)\s+you\s+""")
private val stillImageRequest = Regex(
    """(?i)(?:^/image(?:\s|$)|\b3[ -]?d\s+(?:images?|photo|picture|illustration|renders?|poster|artwork|icon|wallpaper|portrait)\b|\b(?:photo|picture|illustration|render|poster|image|portrait|wallpaper)\s+(?:of|depicting|showing)\b)"""
)
private val meshTextTask = Regex("""(?i)\b(?:tutorials?|guides?|plugins?|apis?|viewers?|generators?|prompts?|instructions?|documentation|settings|code examples?)\b""")
private val photoToModel = Regex("""(?i)\b(?:turn|convert)\s+.{1,280}?\s+(?:in)?to\s+(?:an?\s+)?(?:3[ -]?d(?:\s+(?:model|mesh|object|asset))?|mesh|glb|fbx|stl)(?:[.?!,]|$|\s+(?:with|for|using)\b)""")

internal fun tripoCommand(text: String): Boolean {
    val prompt = text.trimStart()
    return prompt.startsWith("/tripo", ignoreCase = true) && (prompt.length == 6 || prompt[6].isWhitespace())
}

internal fun meshHint(text: String): Boolean {
    if (tripoCommand(text) || explicitMeshCommand(text)) return true
    val draft = text.trimStart().take(4000)
    if (!meshTerms.containsMatchIn(draft) || meshTextTask.containsMatchIn(draft)) return false
    return !stillImageRequest.containsMatchIn(draft) || (!draft.startsWith('/') && photoToModel.containsMatchIn(draft))
}
internal fun explicitMeshCommand(text: String): Boolean {
    val prompt = text.trimStart()
    return prompt.startsWith("/3d", ignoreCase = true) && (prompt.length == 3 || prompt[3].isWhitespace())
}

internal fun meshCommand(text: String): Boolean {
    val prompt = text.trim()
    if (explicitMeshCommand(prompt)) return true
    return meshRequest.containsMatchIn(prompt) &&
        meshHint(prompt) &&
        (!prompt.endsWith('?') || meshQuestion.containsMatchIn(prompt))
}

@Serializable
internal data class MeshEngine(
    val uid: String,
    val authority: String,
    val name: String,
    val cloud: Boolean,
    val operations: List<String>,
    val textPrice: String = "",
    val imagePrice: String = "",
    val pbr: Boolean = false,
    val multi: Boolean = false,
    val minFaces: Int = 3000,
    val maxFaces: Int = 200000,
    val limit: Int = INPUT_LIMIT,
    val setup: String = "",
    // Only provider restrictions, never credentials or asset content. Null means an older, unreviewed offer.
    val reviewedRouting: JsonObject? = null,
    val tripo: Boolean = false,
    // Older OpenRouter journals predate model selection and always referred to Hunyuan 3.6.
    val modelId: String = if (cloud && !tripo) HY_MODEL else "",
    val modelName: String = if (modelId == HY_MODEL) "HY 3D 3.6" else modelId,
    val supportsFaces: Boolean = true,
    val explicitGlb: Boolean = true,
    val promptLimit: Int = 1024,
    val maxImageBytes: Int = 4 * 1024 * 1024,
    val maxTotalImageBytes: Int = 18 * 1024 * 1024,
    val minImageSide: Int = 128,
    val maxImageSide: Int = 5000,
    val idleSwitch: Boolean = false
) {
    fun price(photos: Int) = if (photos > 0) imagePrice else textPrice
}

@Serializable
internal data class MeshOptions(
    val faces: Int = 20000,
    val texture: Int = 1024,
    val seed: Int = 42,
    val pbr: Boolean = true,
    val device: String = "auto",
    val frames: Int = 24,
    val samples: Int = 16
)

/** The UI, queue admission and serialization share the renderer's operation-specific bounds. */
internal fun MeshOptions.validFor(target: MeshEngine, operation: String): Boolean {
    if (operation !in meshOps || operation !in target.operations) return false
    val facesAvailable = faces in target.minFaces..target.maxFaces
    val textureAvailable = texture in listOf(512, 1024, 2048)
    if (target.tripo && !target.cloud) return false
    if (target.cloud) return operation == "generate" && (facesAvailable || (!target.tripo && !target.supportsFaces))
    if (operation == "smoke") return true // The Gateway supplies the entire sample request.
    if (target.limit <= 0) return false
    return when (operation) {
        "generate" -> facesAvailable && faces in 100..200000 && textureAvailable && seed >= 0
        "render" -> textureAvailable && device in listOf("auto", "cpu", "gpu") && samples in 1..128
        "turntable" -> textureAvailable && device in listOf("auto", "cpu", "gpu") && samples in 1..32 && frames in 8..48
        "lod", "remesh" -> facesAvailable && faces in 100..500000
        "bake" -> textureAvailable
        else -> true // Geometry-only exports do not send any generation or render settings.
    }
}

@Serializable
internal data class TripoSource(val jobId: String, val imageId: String, val roomId: Int, val roomCreated: Long)

@Serializable
internal data class MeshRecord(
    val id: String = UUID.randomUUID().toString(),
    val roomId: Int = 0,
    val roomCreated: Long = 0,
    val afterTurn: Int = 0,
    val created: Long = System.currentTimeMillis(),
    val title: String,
    val engine: MeshEngine? = null,
    val operation: String = "import",
    val options: MeshOptions = MeshOptions(),
    val parent: String = "",
    val refs: Int = 0,
    val phase: String = "queued",
    val remote: String = "",
    val status: String = "Waiting to start",
    val percent: Int? = null,
    val file: String = "",
    val favourite: Boolean = false,
    val collection: String = "",
    val receipt: String = "",
    // Older journals used the first N Studio views. Never infer a new angle after a restart.
    val tripoViews: List<String> = emptyList(),
    val pauseAfterSubmit: Boolean = false,
    val tripoSources: List<TripoSource> = emptyList(),
    // Per-job key binding, never the credential itself. Legacy rows require their vault revision.
    val tripoKeyBinding: String = "",
    val imageShortcut: Boolean = false,
    // Preserve the last confirmed Gateway message and percentage during a break in polling.
    val photoFailures: Int = 0,
    val checkingPhoto: Boolean = false
) {
    val active: Boolean get() = phase in setOf("queued", "sending", "running", "downloading")
    val canResume: Boolean get() = phase == "paused" && remote.isNotEmpty() || phase == "unsent" && remote.isEmpty()
    val extension: String get() = file.substringAfterLast('.', "")
}

// A continuation is read-only. A preassigned UUID in "sending" is not an accepted render.
internal val MeshRecord.canFollowPhoto: Boolean
    get() = imageShortcut &&
        operation == "generate" &&
        refs == 1 &&
        engine?.cloud == false &&
        !engine.tripo &&
        remote.isNotBlank() &&
        remote == id &&
        (phase == "running" || phase == "downloading")

// Older Android journals only stored the reconnect message alongside the previous percentage.
private const val LEGACY_PHOTO_WAIT = "Waiting to reconnect"
internal val MeshRecord.reconnectingPhoto: Boolean
    get() = canFollowPhoto && phase == "running" && (photoFailures > 0 || status == LEGACY_PHOTO_WAIT)

internal val MeshRecord.canCheckPhoto: Boolean
    get() = reconnectingPhoto && !checkingPhoto

internal fun MeshRecord.checkPhotoNow(): MeshRecord =
    if (canCheckPhoto) copy(checkingPhoto = true) else this

internal fun MeshRecord.missedPhotoStatus(): MeshRecord {
    check(canFollowPhoto && phase == "running")
    if (photoFailures >= 20) {
        return copy(
            phase = "paused",
            status = "Can’t reach Gateway. Check that your PC is online, then resume the same job.",
            checkingPhoto = false
        )
    }
    return copy(photoFailures = photoFailures.coerceAtLeast(0) + 1, checkingPhoto = false)
}

internal val MeshRecord.photoRetryMillis: Long
    get() = when (photoFailures) {
        1 -> 2_000L
        2 -> 4_000L
        3 -> 8_000L
        4 -> 15_000L
        else -> 30_000L
    }

internal val MeshRecord.lastPhotoUpdate: String?
    get() {
        if (!reconnectingPhoto) return null
        val stage = status.takeUnless { it == LEGACY_PHOTO_WAIT || it.isBlank() }
        val pct = percent?.takeIf { it in 1..99 }?.let { "$it%" }
        return listOfNotNull(stage, pct).joinToString(" · ").takeIf { it.isNotEmpty() }
    }

// Fifty successful 72-second observation windows cover the Gateway's 30-minute render deadline
// and leave room for queueing. Resuming a paused job starts a fresh watch of the same remote ID.
internal const val PHOTO_WATCH_WINDOWS = 50

internal fun MeshRecord.nextPhotoWindow(window: Int): Int? =
    (window + 1).takeIf { canFollowPhoto && phase == "running" && window in 0 until PHOTO_WATCH_WINDOWS - 1 }

internal fun MeshRecord.allowSubmission(meshEnabled: Boolean, imageEnabled: Boolean): Boolean =
    meshEnabled && (!imageShortcut || imageEnabled)

internal fun MeshRecord.holdPhoto(): MeshRecord {
    check(imageShortcut && phase == "queued" && remote.isEmpty())
    return copy(phase = "unsent", status = "Photo saved. Enable Image Studio and 3D Studio to retry.", percent = null)
}

internal fun MeshRecord.converting(source: TripoSource): Boolean =
    operation == "generate" && engine?.cloud == false && (active || canResume) && tripoSources.singleOrNull() == source

internal fun JsonObject.str(k: String): String = (get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.obj(k: String) = get(k) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.arr(k: String) = get(k) as? JsonArray ?: JsonArray(emptyList())
internal fun safeRemote(id: String, cloud: Boolean): String {
    require(if (cloud) id.matches(Regex("3d-[a-zA-Z0-9_-]{1,100}")) else id == UUID.fromString(id).toString())
    return id
}

internal fun discoverLocalMeshes(doc: JsonObject, uid: String, authority: String, name: String): List<MeshEngine> {
    check(doc["schemaVersion"] == JsonPrimitive(1) && doc["operations"] is JsonArray) {
        "3D · Update the selected Gateway and check its 3D engines again."
    }
    val entries = doc.arr("models").filterIsInstance<JsonObject>().filter { it.str("id") != "blender" }
    if (entries.isEmpty()) {
        // Older Gateways may report only the aggregate capabilities.
        val ops = doc.arr("operations").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter {
            when (it) {
                "generate" -> doc["comfyui"] == JsonPrimitive(true) && doc["qualified"] == JsonPrimitive(true)
                "smoke" -> doc["comfyui"] == JsonPrimitive(true)
                else -> it in meshOps && doc["blender"] == JsonPrimitive(true)
            }
        }.distinct()
        return listOf(
            MeshEngine(
                uid,
                authority,
                name,
                false,
                ops,
                minFaces = 100,
                idleSwitch = doc["supportsIdleModelSwitch"] == JsonPrimitive(true),
                limit = (doc.str("max_input_bytes").toIntOrNull() ?: INPUT_LIMIT).coerceIn(0, INPUT_LIMIT)
            )
        )
    }
    return entries.mapNotNull { model ->
        val id = model.str("id")
        val legacy = id == "trellis.2-int8"
        if (!legacy && !validLocalMeshModelId(id)) return@mapNotNull null
        val comfy = doc["comfyui"] == JsonPrimitive(true) && model["available"] != JsonPrimitive(false)
        val ops = doc.arr("operations").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter {
            when (it) {
                "generate" -> comfy && doc["qualified"] == JsonPrimitive(true) && model["ready"] == JsonPrimitive(true)
                "smoke" -> comfy
                else -> it in meshOps && doc["blender"] == JsonPrimitive(true)
            }
        }.distinct()
        MeshEngine(
            uid,
            authority,
            name,
            false,
            ops,
            minFaces = 100,
            idleSwitch = doc["supportsIdleModelSwitch"] == JsonPrimitive(true),
            limit = (doc.str("max_input_bytes").toIntOrNull() ?: INPUT_LIMIT).coerceIn(0, INPUT_LIMIT),
            setup = model.str("message").take(200),
            modelId = if (legacy) "" else id,
            modelName = if (legacy) "TRELLIS.2" else meshPackNames[id] ?: id.replace('\\', '/').substringBeforeLast('.')
        )
    }
}

internal fun discoverMesh(doc: JsonObject, uid: String, authority: String, name: String, cloud: Boolean, modelId: String = HY_MODEL): MeshEngine {
    if (!cloud) {
        check(doc["schemaVersion"] == JsonPrimitive(1) && doc["operations"] is JsonArray) {
            "3D · Update the selected Gateway and check its 3D engines again."
        }
        val models = discoverLocalMeshes(doc, uid, authority, name)
        return models.firstOrNull { it.modelId == modelId }
            ?: models.firstOrNull { it.modelId == DEFAULT_LOCAL_MESH_MODEL || it.modelId.isBlank() }
                .takeIf { modelId == HY_MODEL || modelId.isBlank() }
            ?: error("3D · The selected Gateway model is unavailable. Refresh and select it again.")
    }
    return discoverRouterMeshes(doc, uid, authority, name).singleOrNull { it.modelId == modelId }
        ?: error("3D · The reviewed OpenRouter model is unavailable. Refresh and select a model before sending.")
}

internal fun MeshRecord.payload(data: List<String>, routing: JsonObject = JsonObject(emptyMap())): JsonObject = buildJsonObject {
    val target = requireNotNull(engine)
    require(!target.tripo)
    require(data.size == refs && options.validFor(target, operation)) { "3D · Review the input and selected engine settings before sending." }
    if (target.cloud) {
        require(operation == "generate" && target.price(refs).isNotBlank())
        require(validRouterMeshModelId(target.modelId))
        put("model", target.modelId)
        if (target.explicitGlb) put("output_format", "glb")
        if (target.supportsFaces) put("face_count", options.faces)
        if (target.pbr) put("enable_pbr", options.pbr)
        if (routing.isNotEmpty()) put("provider", routing)
        if (refs == 0) {
            require(title.isNotBlank() && title.length <= target.promptLimit) { "3D · Shorten the prompt for this model." }
            put("prompt", title)
        } else {
            require(refs in 1..(if (target.multi) 4 else 1))
            fun url(i: Int) = "data:image/png;base64," + data[i]
            put("image_url", url(0))
            if (refs > 1) {
                put(
                    "images",
                    buildJsonArray {
                        for (i in 1 until refs) {
                            add(
                                buildJsonObject {
                                    put("role", meshViews[i].lowercase() + "_view")
                                    put("url", url(i))
                                }
                            )
                        }
                    }
                )
            }
        }
    } else {
        put("id", safeRemote(id, false))
        put("operation", operation)
        if (operation in setOf("generate", "smoke") && target.modelId.isNotBlank()) {
            require(validLocalMeshModelId(target.modelId))
            put("model", target.modelId)
        }
        if (operation == "smoke") {
            require(data.isEmpty())
            return@buildJsonObject
        }
        put("input", data.single())
        if (operation == "generate") {
            put("faces", options.faces)
            if (target.modelId != MESH_GEO) put("texture_size", options.texture)
            put("seed", options.seed)
        } else {
            put(
                "options",
                buildJsonObject {
                    when (operation) {
                        "render", "turntable" -> {
                            put("device", options.device)
                            put("size", if (operation == "render") options.texture else minOf(1024, options.texture))
                            put("samples", options.samples)
                            if (operation == "turntable") put("frames", options.frames)
                        }
                        "lod", "remesh" -> put("targetTriangles", options.faces)
                        "bake" -> put("size", options.texture)
                    }
                }
            )
        }
    }
}

internal fun MeshRecord.reconcile(doc: JsonObject): MeshRecord {
    require(remote.isNotBlank() && doc.str("id") == remote)
    if (engine?.cloud == false) require(doc.str("operation") == operation)
    if (engine != null && "model" in doc) {
        val expected = if (engine.cloud) engine.modelId else engine.modelId.ifBlank { DEFAULT_LOCAL_MESH_MODEL }
        require(doc.str("model") == expected)
    }
    val state = doc.str("status")
    val pct = doc.str("progress").toIntOrNull()?.coerceIn(0, 100)
    val localMessage = if (engine?.cloud == false) doc.str("message").filterNot { it.isISOControl() }.trim().take(150) else ""
    return when (state) {
        "completed" -> copy(
            phase = "downloading",
            status = "Saving output",
            percent = 100,
            receipt = if (engine?.cloud == true && !engine.tripo) routerReceipt(engine, doc) else receipt
        )
        "failed", "expired", "cancelled" -> copy(
            phase = "failed",
            status = when (state) {
                "expired" -> "Provider file expired"
                "cancelled" -> if (engine?.cloud == true) "Cancelled by provider" else "Cancelled on Gateway"
                else -> if (engine?.cloud == true) "Provider failed to create a model" else localMessage.ifBlank { "Local processing failed" }
            }
        )
        "queued", "running", "in_progress" -> copy(
            phase = "running",
            percent = pct,
            status = when {
                localMessage.isNotEmpty() -> localMessage
                doc.str("status_detail") == "queued_at_provider" -> "Queued at provider"
                doc.str("status_detail") == "submitting" -> "Submitting to provider"
                doc.str("status_detail") == "generating" -> "Building model"
                doc.str("status_detail") == "finalizing" -> "Finalizing"
                state == "queued" -> "Queued"
                else -> "Processing"
            }
        )
        else -> error("Unknown 3D job state")
    }.let { updated ->
        if (photoFailures == 0 && !checkingPhoto) updated else updated.copy(photoFailures = 0, checkingPhoto = false)
    }
}

/** A paid POST can already be in flight. Keep the worker alive until it has journalled the task ID. */
internal fun MeshRecord.stopTracking(): MeshRecord = when {
    !active -> this
    engine?.cloud == true && phase == "sending" && remote.isEmpty() -> {
        val service = if (engine.tripo) "Tripo" else "OpenRouter"
        copy(pauseAfterSubmit = true, status = "Stopping tracking after $service returns the task ID")
    }
    imageShortcut && phase == "queued" && remote.isBlank() -> copy(phase = "stopped", status = "Cancelled before sending.")
    imageShortcut && phase == "downloading" -> copy(phase = "paused", status = "Download paused. Resume to save the model.")
    remote.isBlank() -> copy(phase = "stopped", status = "Tracking stopped. Remote work may continue.")
    else -> copy(phase = "paused", status = "Tracking stopped. Remote work may continue.")
}

internal fun MeshRecord.acceptRouterTask(remoteId: String): MeshRecord {
    check(engine?.cloud == true && !engine.tripo && phase == "sending" && remote.isEmpty())
    val accepted = copy(phase = "running", remote = safeRemote(remoteId, true), status = "Submitted", pauseAfterSubmit = false)
    return if (pauseAfterSubmit) accepted.stopTracking() else accepted
}

/** Only the transport can establish that the body has not been submitted. */
internal class MeshUploadDisabled : IllegalStateException()

internal fun MeshRecord.disabledBeforeUpload(): MeshRecord {
    check(phase == "sending" && engine?.tripo == false)
    // Gateway reserves the request UUID before dispatch. It is not an accepted job ID yet.
    check(remote.isEmpty() || (!engine.cloud && remote == id))
    if (imageShortcut) return copy(phase = "queued", remote = "", pauseAfterSubmit = false).holdPhoto()
    return copy(phase = "unsent", remote = "", pauseAfterSubmit = false, status = "Not sent. Enable 3D Studio and retry.")
}

/** A preassigned Gateway UUID is not proof of admission. Only retry polling, never a dispatched POST. */
internal fun MeshRecord.afterFailure(code: Int?, interrupted: Boolean, attempt: Int, message: String): MeshRecord {
    val transient = if (code == null) interrupted else code == 408 || code == 429 || code >= 500
    val rejected = phase == "sending" && code != null && code in 400..499 && code != 408
    return when {
        rejected -> copy(phase = "failed", remote = "", status = message)
        phase == "sending" && remote.isBlank() ->
            copy(phase = "failed", status = "Submission uncertain. Check ${if (engine?.tripo == true) "Tripo" else "OpenRouter"} activity before repeating.")
        transient && phase == "queued" && remote.isEmpty() -> if (attempt < 12) {
            copy(status = "Waiting for a connection before sending")
        } else {
            copy(phase = "unsent", status = "Not sent. Inputs saved. Retry when connected.")
        }
        transient && attempt < 5 && remote.isNotBlank() ->
            copy(status = "Waiting to reconnect")
        remote.isNotBlank() && code !in setOf(400, 404, 410, 413, 422) ->
            copy(phase = "paused", status = message)
        else -> copy(phase = "failed", status = message)
    }
}

/** Persist the account-level policy with the reviewed offer so a delayed worker cannot broaden it. */
internal fun MeshRecord.confirmReviewedRouting(current: JsonObject) {
    val offer = requireNotNull(engine)
    if (offer.cloud && phase == "queued" && offer.reviewedRouting != current) {
        throw MeshCloudBlocked(setOf(MeshCloudRestriction.CHANGED))
    }
}

/** Re-check only unsent work, using discovery from the same authenticated client. */
internal fun MeshRecord.confirmCurrentOffer(current: MeshEngine) {
    val reviewed = requireNotNull(engine)
    check(!reviewed.tripo && !current.tripo && current.uid == reviewed.uid && current.cloud == reviewed.cloud && current.authority == reviewed.authority)
    check(operation in current.operations) { "3D · This operation is no longer available. Refresh the engine before sending." }
    check(options.validFor(current, operation)) { "3D · The engine limits changed. Review your settings before sending." }
    if (imageShortcut) {
        check(!current.cloud && current.idleSwitch && current.modelId == reviewed.modelId) {
            "3D · The Gateway or model changed. Reopen 3D Studio to check the connection."
        }
    }
    if (!current.cloud && reviewed.modelId.isNotBlank()) {
        check(current.modelId == reviewed.modelId) { "3D · The selected Gateway model changed. Refresh and select it again." }
    }
    if (current.cloud) {
        check(current.modelId == reviewed.modelId) { "3D · The selected model changed. Review it before sending." }
        check(current.price(refs).isNotEmpty() && reviewed.price(refs).isNotEmpty() && current.price(refs).toBigDecimal().compareTo(reviewed.price(refs).toBigDecimal()) == 0) {
            "3D · The base price changed. Review it before sending a new request."
        }
        val compatibleInput = if (refs == 0) {
            title.length <= current.promptLimit
        } else {
            (refs == 1 || (current.multi && reviewed.multi)) &&
                current.maxImageBytes == reviewed.maxImageBytes &&
                current.maxTotalImageBytes == reviewed.maxTotalImageBytes &&
                current.minImageSide == reviewed.minImageSide &&
                current.maxImageSide == reviewed.maxImageSide
        }
        check(compatibleInput && current.pbr == reviewed.pbr && current.supportsFaces == reviewed.supportsFaces && current.explicitGlb == reviewed.explicitGlb) {
            "3D · The model options changed. Review your settings before sending."
        }
    }
}

internal fun meshReceipt(operation: String, metadata: JsonObject): String {
    fun field(key: String) = metadata.str(key).filterNot { it.isISOControl() }.take(110).trim()
    fun positive(key: String) = field(key).toIntOrNull()?.takeIf { it > 0 }
    val localModel = operation == "generate" || operation == "smoke"
    return buildList {
        add("Windows Gateway")
        add(if (localModel) meshPackNames[field("model")] ?: "TRELLIS.2" else ("Blender " + field("blender")).trim())
        add(field("renderer"))
        add(field("method"))
        add(field("device"))
        add(field("deviceName"))
        positive("size")?.let { add("$it px") }
        positive("samples")?.let { add("$it samples") }
        positive("frames")?.takeIf { it > 1 }?.let { add("$it frames") }
        if (operation == "remesh" || operation == "lod") {
            positive("sourceTriangles")?.let { add("Source $it triangles") }
        }
        if (field("geometryOnly") == "true") add("Geometry only")
        if (field("printabilityChecked") == "false") add("Printability unverified")
        if (field("fallbackReason").isNotEmpty()) add(field("fallbackReason"))
    }.filter { it.isNotEmpty() }.distinct().joinToString(" · ")
}
