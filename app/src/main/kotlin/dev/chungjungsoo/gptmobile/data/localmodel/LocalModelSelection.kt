package dev.chungjungsoo.gptmobile.data.localmodel

import dev.chungjungsoo.gptmobile.data.database.entity.LocalModel
import dev.chungjungsoo.gptmobile.data.localruntime.LocalAccelerators
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository

internal data class LocalModelSelection(val modelId: String, val record: LocalModel?, val path: String)

/** Keep benchmark preflight and inference on the same installed package, including legacy IDs. */
internal suspend fun LocalModelRepository.resolveLocalModelSelection(modelId: String, accelerator: String?): LocalModelSelection = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val wantsNpu = LocalAccelerators.normalize(accelerator) == LocalAccelerators.NPU
    var id = modelId
    var record = getById(id)
    var path = resolveDownloadedPath(id)
    val installedNpu = path?.let { LocalModelPackages.isCompiledNpuPackage(it) }
        ?: (record?.fileName?.let(LocalModelPackages::isNpuFile) == true)
    if (!wantsNpu && (path == null || installedNpu)) {
        id = "$modelId-litert"
        path = resolveDownloadedPath(id)
        record = getById(id)
    }
    val installedPath = path ?: throw LocalModelSelectionException(
        if (!wantsNpu && installedNpu) LocalModelSelectionException.Reason.INCOMPATIBLE_ACCELERATOR else LocalModelSelectionException.Reason.MISSING_DOWNLOAD
    )
    if (!wantsNpu && LocalModelPackages.isCompiledNpuPackage(installedPath)) {
        throw LocalModelSelectionException(LocalModelSelectionException.Reason.INCOMPATIBLE_ACCELERATOR)
    }
    LocalModelSelection(id, record, installedPath)
}
