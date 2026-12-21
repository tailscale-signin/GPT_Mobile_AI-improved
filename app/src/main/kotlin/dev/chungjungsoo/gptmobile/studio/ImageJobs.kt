package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import java.io.File

internal fun imageJobDirectory(context: Context, id: String): File {
    require(id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
    return File(context.noBackupFilesDir, "image-studio/jobs/$id")
}
