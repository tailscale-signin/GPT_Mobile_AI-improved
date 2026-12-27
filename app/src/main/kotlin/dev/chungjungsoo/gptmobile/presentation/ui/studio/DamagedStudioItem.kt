package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.chungjungsoo.gptmobile.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun DamagedStudioItem(id: String, export: (Uri) -> Unit, delete: () -> Unit) {
    var confirm by remember(id) { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) export(uri)
    }
    Column {
        Text(stringResource(R.string.studio_damaged), color = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.studio_damaged_info), style = MaterialTheme.typography.bodySmall)
        Row {
            if (confirm) {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) }
                TextButton(onClick = delete) { Text(stringResource(R.string.studio_damage_confirm)) }
            } else {
                TextButton(onClick = { save.launch("recovered-$id.zip") }) { Text(stringResource(R.string.studio_damage_export)) }
                TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.studio_damage_delete)) }
            }
        }
    }
}

/** Only recalculate when library membership/output changes, never for every progress update. */
@Composable
internal fun StudioUsage(files: List<String>, mesh: Boolean) {
    val context = LocalContext.current
    val size by produceState<Long?>(null, mesh, files) {
        value = withContext(Dispatchers.IO) {
            val root = File(context.noBackupFilesDir, if (mesh) "3d-studio" else "image-studio/library")
            root.walkTopDown().maxDepth(2).filter { it.isFile }.sumOf { it.length() }
        }
    }
    size?.let { Text(stringResource(R.string.studio_usage, Formatter.formatFileSize(context, it)), style = MaterialTheme.typography.labelSmall) }
}
