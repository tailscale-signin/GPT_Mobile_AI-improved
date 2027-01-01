package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import dev.chungjungsoo.gptmobile.studio.mesh.MESH_GEO
import dev.chungjungsoo.gptmobile.studio.mesh.MeshDownload
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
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
    val scope = rememberCoroutineScope()
    var rows by remember(engine) { mutableStateOf(emptyList<MeshDownload>()) }
    var pending by remember(engine) { mutableStateOf(false) }
    var failure by remember(engine) { mutableStateOf(false) }
    var revision by remember(engine) { mutableStateOf(0) }
    suspend fun update(row: MeshDownload? = null) {
        if (pending) return
        pending = true
        try {
            val previouslyActive = rows.firstOrNull { it.active }?.id
            rows = session.downloads(engine, row)
            if (previouslyActive != null && rows.none { it.active } && rows.any { it.verified } && !session.busy) refresh()
            failure = rows.isEmpty()
            revision++
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = true
        } finally {
            pending = false
        }
    }
    // Poll the receipt only. A lost mutation response never triggers another installation.
    LaunchedEffect(engine, revision) {
        if (revision == 0) {
            update()
        } else if (rows.any { it.active }) {
            delay(3000)
            if (!failure) update()
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(engine.name + " · 16 GB GPU target", style = MaterialTheme.typography.titleMedium)
            Text(
                "Windows installs ComfyUI, the required nodes and weights, then runs a GPU sample. All four use about 43 GB of weights plus setup space. Shared files download once. Complex scenes can need more memory.",
                style = MaterialTheme.typography.bodySmall
            )
            if (failure) Text("Update Windows Gateway and refresh downloads. Another install may be active.")
            if (rows.size == meshPackNames.size && rows.any { !it.verified }) {
                OutlinedButton(
                    { scope.launch { update(installAllMeshes) } },
                    enabled = !pending && !failure && !session.busy && rows.none { it.active },
                    modifier = Modifier.testTag("mesh.download.all")
                ) { Text("Install all 4 and test") }
            }
            for (row in rows) {
                Text(meshPackNames.getValue(row.id) + " · " + row.size, style = MaterialTheme.typography.titleSmall)
                Text(
                    if (row.id == MESH_GEO) {
                        "Geometry only · Needs DINOv3 access, CUDA 12.8 Toolkit, Visual Studio 2022 C++ and 32 GB RAM on Windows"
                    } else {
                        "Textured GLB · Includes TRELLIS.2 INT8"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (row.detail.isNotBlank()) Text(row.detail, style = MaterialTheme.typography.bodySmall)
                val enabled = !pending && !failure && !session.busy && (row.state == "installing" || (!rows.any { it.active } && !(row.verified && row.state == "installed")))
                OutlinedButton({ scope.launch { update(row) } }, enabled = enabled, modifier = Modifier.testTag("mesh.download." + row.id)) {
                    Text(row.label)
                }
            }
            if (failure) TextButton({ scope.launch { update() } }, enabled = !pending) { Text("Refresh downloads") }
            if (rows.any { it.verified }) TextButton(refresh, enabled = !session.busy) { Text("Refresh Gateway models") }
        }
    }
}
