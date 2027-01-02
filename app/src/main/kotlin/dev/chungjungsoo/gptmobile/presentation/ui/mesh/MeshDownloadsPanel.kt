package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.StudioHttpFailure
import dev.chungjungsoo.gptmobile.studio.mesh.MESH_GEO
import dev.chungjungsoo.gptmobile.studio.mesh.MeshDownload
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.checkMeshDownload
import dev.chungjungsoo.gptmobile.studio.mesh.installAllMeshes
import dev.chungjungsoo.gptmobile.studio.mesh.meshPackNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun MeshDownloadsPanel(session: MeshSession, engine: MeshEngine, refresh: () -> Unit) {
    var expanded by remember(engine) { mutableStateOf(false) }
    TextButton({ expanded = !expanded }, enabled = !session.busy, modifier = Modifier.testTag("mesh.downloads")) {
        Text(if (expanded) "Hide 3D downloads" else "Download 3D models on this PC")
    }
    if (!expanded) return
    MeshDownloadList(engine, session.busy, { session.downloads(engine, it) }, refresh)
}

@Composable
internal fun MeshDownloadList(
    engine: MeshEngine,
    busy: Boolean,
    downloads: suspend (MeshDownload?) -> List<MeshDownload>,
    refresh: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    var rows by remember(engine) { mutableStateOf(emptyList<MeshDownload>()) }
    var pending by remember(engine) { mutableStateOf<String?>(null) }
    var requesting by remember(engine) { mutableStateOf<String?>(null) }
    var failure by remember(engine) { mutableStateOf<String?>(null) }
    var revision by remember(engine) { mutableStateOf(0) }
    suspend fun update(row: MeshDownload? = null) {
        if (pending != null) return
        requesting = row?.id
        pending = when {
            row == null -> if (rows.isEmpty()) "Checking downloads…" else ""
            row.active -> "Requesting pause…"
            row === installAllMeshes -> "Starting setup for the remaining models…"
            else -> "Starting ${meshPackNames.getValue(row.id)}…"
        }
        failure = null
        try {
            val previous = rows
            rows = checkMeshDownload(row, downloads) { wait ->
                pending = "Reconnecting to check the download…"
                delay(wait)
            }
            revision++
            if (previous.isNotEmpty() &&
                rows.none { it.active || it.state == "failed" || it.state == "paused" } &&
                rows.any { item -> item.verified && previous.none { it.id == item.id && it.verified } } &&
                !busy
            ) {
                refresh?.invoke()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: StudioHttpFailure) {
            failure = when (error.code) {
                401, 403 -> "Access denied. Check Open Network on the selected Gateway and connect over a trusted private network."
                404, 405 -> "Update Windows Gateway to use 3D downloads."
                409 -> "Check for another Image Studio or 3D download on this PC, then refresh."
                429 -> "Gateway is busy. Wait a moment and refresh downloads."
                else -> "Gateway could not confirm setup. Check storage on the PC and refresh downloads."
            }
        } catch (_: Exception) {
            failure = "Could not confirm download progress. Check the selected PC and refresh downloads."
        } finally {
            requesting = null
            pending = null
        }
    }
    // Poll the receipt only. A lost mutation response never triggers another installation.
    LaunchedEffect(engine, revision) {
        if (revision == 0) {
            update()
        } else if (rows.any { it.active }) {
            delay(3000)
            if (failure == null) update()
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(engine.name + " · 16 GB GPU target", style = MaterialTheme.typography.titleMedium)
            Text(
                "Windows installs ComfyUI, the required nodes and weights, then runs a GPU sample. All four use about 43 GB of weights plus setup space. Shared files download once. Complex scenes can need more memory.",
                style = MaterialTheme.typography.bodySmall
            )
            failure?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton({ scope.launch { update() } }, enabled = pending == null) { Text("Refresh downloads") }
            }
            val available = pending == null && failure == null && !busy
            if (!pending.isNullOrEmpty()) {
                Text(pending.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val remaining = rows.count { !it.verified }
            if (rows.size == meshPackNames.size && remaining > 0) {
                OutlinedButton(
                    { scope.launch { update(installAllMeshes) } },
                    enabled = available && rows.none { it.active },
                    modifier = Modifier.testTag("mesh.download.all")
                ) { Text(if (remaining == rows.size) "Install all 4 and test" else "Finish setup · $remaining remaining") }
            }
            for (row in rows) {
                val enabled = available && (row.state == "installing" || (!rows.any { it.active } && !row.verified))
                OutlinedButton(
                    { scope.launch { update(row) } },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().testTag("mesh.download." + row.id)
                ) {
                    Column {
                        Text(meshPackNames.getValue(row.id) + " · " + row.size, style = MaterialTheme.typography.titleSmall)
                        Text(if (requesting == row.id) pending.orEmpty() else row.label)
                    }
                }
                Text(
                    if (row.id == MESH_GEO) {
                        "Geometry only · Needs DINOv3 access, CUDA 12.8 Toolkit, Visual Studio 2022 C++ and 32 GB RAM on Windows"
                    } else {
                        "Textured GLB · Includes TRELLIS.2 INT8"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                row.fraction?.let { fraction ->
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
                if (row.detail.isNotBlank()) {
                    Text(
                        row.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (row.state == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (refresh != null && rows.any { it.verified }) TextButton(refresh, enabled = available) { Text("Refresh Gateway models") }
        }
    }
}
