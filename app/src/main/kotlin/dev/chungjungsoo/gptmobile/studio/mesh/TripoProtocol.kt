package dev.chungjungsoo.gptmobile.studio.mesh

import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val TRIPO_MODEL = "v3.5-20261108"
internal const val TRIPO_CREDITS = 40
internal const val TRIPO_CHANGED = "3D · Tripo profile changed. Select the profile again."

/** Only the encrypted vault record revision and the reviewed terms go into a job. */
internal fun tripoEngine(revision: String): MeshEngine {
    require(revision.isNotBlank())
    return MeshEngine(
        uid = "studio-tripo",
        authority = revision,
        name = "Tripo",
        cloud = true,
        operations = listOf("generate"),
        textPrice = "0.40",
        imagePrice = "0.40",
        pbr = true,
        multi = true,
        reviewedRouting = buildJsonObject {
            put("model", TRIPO_MODEL)
            put("credits", TRIPO_CREDITS)
        },
        tripo = true
    )
}

/** The random UUID salts the binding. A vault revision change cannot silently switch accounts. */
internal fun MeshRecord.bindTripoKey(key: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("nexus/tripo/v1/$id/".encodeToByteArray())
    val bytes = key.encodeToByteArray()
    return try {
        Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest(bytes))
    } finally {
        bytes.fill(0)
    }
}

internal fun MeshRecord.checkTripo(revision: String?, key: String? = null) {
    val selected = requireNotNull(engine)
    check(revision != null && selected.tripo && selected.cloud && selected.uid == "studio-tripo") { TRIPO_CHANGED }
    if (remote.isNotEmpty()) {
        check(phase !in setOf("queued", "unsent") && operation == "generate" && refs in 0..4)
        tripoId(remote)
        check(
            if (tripoKeyBinding.isEmpty()) {
                revision == selected.authority
            } else {
                key != null && MessageDigest.isEqual(tripoKeyBinding.encodeToByteArray(), bindTripoKey(key).encodeToByteArray())
            }
        ) { TRIPO_CHANGED }
        return
    }
    check(selected == tripoEngine(revision)) { TRIPO_CHANGED }
    require(operation == "generate" && parent.isEmpty() && options.validFor(selected, operation))
    require(refs in 0..4 && (refs != 0 || title.isNotBlank() && title.length <= 1024))
    val labels = selectedTripoViews()
    require(labels.size == refs && labels.distinct().size == refs && labels.all { it in meshViews })
    require(refs == 0 || labels.first() == meshViews.first())
}

internal fun MeshRecord.selectedTripoViews() = tripoViews.ifEmpty { meshViews.take(refs) }

internal val MeshRecord.tripoType: String
    get() = when (refs) {
        0 -> "text_to_model"
        1 -> "image_to_model"
        in 2..4 -> "multiview_to_model"
        else -> error("Invalid view count")
    }

private val opaqueId = Regex("[A-Za-z0-9_-]{1,200}")
internal fun tripoId(value: String) = value.also { require(opaqueId.matches(it)) }

/** Bind every uploaded token to the camera angle reviewed for that exact file. */
internal fun MeshRecord.tripoBody(tokens: List<String>): JsonObject {
    checkTripo(engine?.authority)
    require(tokens.size == refs)
    tokens.forEach { tripoId(it) }
    val views = selectedTripoViews()
    return buildJsonObject {
        put("model", TRIPO_MODEL)
        put("texture", true)
        put("pbr", options.pbr)
        put("face_limit", options.faces)
        put("geometry_quality", "standard")
        put("texture_quality", "standard")
        when (refs) {
            0 -> put("prompt", title)
            1 -> put("input", tokens.single())
            else -> put(
                "inputs",
                buildJsonArray {
                    tokens.forEachIndexed { index, token ->
                        add(buildJsonObject { put(views[index].lowercase(), token) })
                    }
                }
            )
        }
    }
}

internal fun MeshRecord.acceptTripoTask(taskId: String): MeshRecord {
    check(engine?.tripo == true && phase == "sending" && remote.isEmpty())
    val accepted = copy(phase = "running", remote = tripoId(taskId), status = "Submitted to Tripo", pauseAfterSubmit = false)
    return if (pauseAfterSubmit) accepted.stopTracking() else accepted
}

internal fun MeshRecord.tripoProgress(data: JsonObject): MeshRecord {
    check(engine?.tripo == true && data.str("task_id") == tripoId(remote) && data.str("type") == tripoType)
    val version = data.obj("input").str("model_version")
    // Accept another valid Tripo release only for the exact task ID and operation above.
    require(version.isEmpty() || version.matches(Regex("v[0-9]+[.][0-9]+(?:[.][0-9]+)?(?:-[0-9]{8})?")))
    val requested = engine.reviewedRouting?.str("model").orEmpty().ifEmpty { TRIPO_MODEL }
    val changed = version.isNotEmpty() && version != requested
    val progress = data.str("progress").toIntOrNull()?.coerceIn(0, 100)
    return when (data.str("status")) {
        "queued" -> copy(phase = "running", status = "Queued at Tripo", percent = progress)
        "running" -> copy(phase = "running", status = "Building model", percent = progress)
        "failed", "banned" -> copy(phase = "failed", status = "Tripo could not create this model.")
        "cancelled" -> copy(phase = "failed", status = "Cancelled by Tripo")
        "expired" -> copy(phase = "failed", status = "Tripo file expired", receipt = tripoReceipt(data, receipt))
        "success" -> {
            val billed = tripoReceipt(data, receipt) + if (changed) " · Returned version differs from request ($version)" else ""
            when {
                data.str("files_expired") == "true" -> copy(phase = "failed", status = "Tripo file expired", receipt = billed)
                data.obj("output").str("model_url").isBlank() ->
                    copy(phase = "paused", status = "Tripo returned no model. Resume to check again.", receipt = billed)
                else -> copy(phase = "downloading", status = "Saving output", percent = 100, receipt = billed)
            }
        }
        else -> copy(phase = "running", status = "Waiting for Tripo")
    }
}

private val tripoCredits = Regex("[0-9]{1,9}([.][0-9]{1,2})?")

internal fun tripoReceipt(data: JsonObject, previous: String = ""): String {
    // A missing local GLB may be downloaded again. Never carry over its old mesh statistics.
    val amount = data.str("credits_consumed").takeIf(tripoCredits::matches)
        ?: previous.substringAfter("Tripo · H3.5 · ", "").substringBefore(" credits", "").takeIf(tripoCredits::matches)
    return "Tripo · H3.5" + (amount?.let { " · $it credits" } ?: "")
}
