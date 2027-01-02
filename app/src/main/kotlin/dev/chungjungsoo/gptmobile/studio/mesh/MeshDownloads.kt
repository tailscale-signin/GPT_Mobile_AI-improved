package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val MESH_GEO = "kandinsky3d-geo"
internal const val MESH_REFINE = "direct3d-v3-1.1-int8"
internal val meshPackNames = mapOf(
    DEFAULT_LOCAL_MESH_MODEL to "TRELLIS.2 INT8",
    "hi3d-v1-fp16" to "Hi3D 1.0 FP16",
    MESH_GEO to "Kandinsky3D Geo",
    MESH_REFINE to "Direct3D-V3 1.1 INT8"
)

internal val installAllMeshes = MeshDownload("all", "", "available", false, "")

internal data class MeshDownload(
    val id: String,
    val size: String,
    val state: String,
    val verified: Boolean,
    val detail: String,
    val fraction: Float? = null
) {
    val active get() = state == "installing" || state == "pausing"
    val label get() = when (state) {
        "installing" -> "Pause"
        "pausing" -> "Pausing…"
        "failed", "paused" -> "Resume"
        "installed" -> if (verified) "GPU tested" else "Set up and test"
        else -> "Install and test"
    }

    fun path(): String {
        if (this === installAllMeshes) return "$MESH_PATH/bundles/all/install"
        require(id in meshPackNames && state in setOf("installing", "paused", "failed", "installed", "available"))
        require(state != "installed" || !verified)
        return "$MESH_PATH/bundles/$id/" + if (state == "installing") "pause" else "install"
    }
}

internal fun meshDownloads(doc: JsonObject): List<MeshDownload> {
    require(doc["schemaVersion"] == JsonPrimitive(1))
    return doc.arr("catalog").filterIsInstance<JsonObject>().groupBy { it.str("id") }.mapNotNull { (id, rows) ->
        if (id !in meshPackNames) return@mapNotNull null
        val row = rows.singleOrNull() ?: return@mapNotNull null
        val size = row.str("downloadGB").toDoubleOrNull()?.takeIf { it > 0 && it <= 100 } ?: return@mapNotNull null
        val state = row.str("state")
        if (state !in setOf("available", "paused", "failed", "installed", "installing", "pausing")) return@mapNotNull null
        val progress = row.obj("progress")
        val index = progress.str("fileIndex").toIntOrNull()
        val total = progress.str("fileCount").toIntOrNull()
        val prefix = if (state == "installing" && index != null && total != null && index in 1..total) "File $index of $total · " else ""
        val bytes = progress.str("downloadedBytes").toLongOrNull()
        val length = progress.str("totalBytes").toLongOrNull()
        val fraction = if (state == "installing" &&
            progress.str("phase") == "downloading" &&
            bytes != null &&
            length != null &&
            length > 0 &&
            bytes in 0..length
        ) {
            bytes.toFloat() / length
        } else {
            null
        }
        val tested = state == "installed" && row["verified"] == JsonPrimitive(true) && row["generationVerified"] == JsonPrimitive(true)
        MeshDownload(id, "$size GB", state, tested, prefix + row.str("message").take(200), fraction)
    }
}

// A lost POST can already have started a multi-gigabyte install. Only retry the catalog read.
internal suspend fun checkMeshDownload(
    action: MeshDownload?,
    read: suspend (MeshDownload?) -> List<MeshDownload>,
    reconnect: suspend (Long) -> Unit
): List<MeshDownload> {
    var command = action
    repeat(3) { attempt ->
        try {
            val rows = read(command)
            check(rows.isNotEmpty())
            if (action === installAllMeshes) {
                check(rows.size == meshPackNames.size && rows.any { it.state != "available" })
            } else if (action != null) {
                check(rows.any { it.id == action.id && it.state != "available" })
            }
            return rows
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            if (attempt == 2) throw error
            command = null
            reconnect(3000L shl attempt)
        }
    }
    error("Could not check 3D downloads.")
}
