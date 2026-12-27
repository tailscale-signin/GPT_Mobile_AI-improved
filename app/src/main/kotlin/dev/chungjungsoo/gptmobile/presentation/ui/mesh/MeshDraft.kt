package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps

internal data class MeshDraft(
    val text: String = "",
    val photos: List<MeshInput> = emptyList(),
    val source: MeshRecord? = null,
    val operation: String = "generate",
    val options: MeshOptions = MeshOptions(),
    val composer: Boolean = false,
    val original: String = ""
) {
    /** Shared by the button and the last check before creating a chat or staging a file. */
    fun canSubmit(target: MeshEngine): Boolean {
        if (operation !in target.operations || operation !in meshOps || operation == "smoke") return false
        if (options.faces !in target.minFaces..target.maxFaces) return false
        if (operation != "generate") {
            return !target.cloud && source?.phase == "done" && source.extension == "glb" && photos.isEmpty()
        }
        if (source != null || options.seed < 0) return false
        if (!target.cloud) return photos.size == 1
        if (target.price(photos.size).isBlank()) return false
        return if (photos.isEmpty()) text.isNotBlank() && text.length <= 1024 else photos.size in 1..(if (target.multi) 4 else 1)
    }

    fun proposal(target: MeshEngine, afterTurn: Int): MeshRecord {
        require(canSubmit(target)) { "3D · Review the input and selected engine before sending." }
        return MeshRecord(
            title = text.trim().ifEmpty { if (source == null) "Reference model" else "${meshOps[operation]} · ${source.title.take(70)}" },
            afterTurn = afterTurn,
            engine = target,
            options = options,
            operation = operation,
            parent = source?.id.orEmpty(),
            collection = source?.collection.orEmpty(),
            refs = if (source != null) 1 else photos.size
        )
    }
}

internal fun MeshEngine.faceChoices(current: Int): List<Int> {
    val standard = listOf(3000, 10000, 20000, 50000, 100000, 200000)
    val choices = if (cloud) standard + listOf(minFaces, maxFaces, current) else standard
    return choices.filter { it in minFaces..maxFaces }.distinct().sorted()
}
