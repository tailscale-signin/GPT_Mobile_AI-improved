package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioPreview
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps
import dev.chungjungsoo.gptmobile.studio.mesh.meshViews
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalMakeMesh = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun MeshButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("mesh.open")) {
        Icon(Icons.Rounded.ViewInAr, "3D Studio Alpha", tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun MeshCard(row: MeshRecord, session: MeshSession) {
    Surface(
        onClick = { session.show(id = row.id) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp).testTag("mesh.asset"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("3D Studio  ·  " + (row.engine?.name ?: "On device"), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            Text(row.title, maxLines = 2)
            if (row.active) {
                val pct = row.percent
                if (pct == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
            }
            Text(listOfNotNull(row.status, row.percent?.takeIf { row.active }?.let { "$it%" }, row.extension.uppercase().ifEmpty { null }, row.collection.ifBlank { null }, if (row.favourite) "★" else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun MeshStudio(
    session: MeshSession,
    owner: (suspend () -> ChatRoomV2)? = null,
    onText: (() -> Unit)? = null,
    onConcept: ((String) -> Unit)? = null,
    accepted: (MeshRecord, MeshDraft) -> Unit = { _, _ -> }
) {
    if (!session.visible) return
    val records by session.records.collectAsStateWithLifecycle()
    val selected = records.firstOrNull { it.id == session.detail }
    val draft = session.draft
    val privateMode = session.privateMode
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) session.importFile(uri, owner, accepted)
    }
    Dialog(
        onDismissRequest = session::dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp).testTag("mesh.studio")) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("3D Studio", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    Text("ALPHA", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = session::dismiss, enabled = !session.busy || session.checking) { Text("Close") }
                }
                if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!privateMode) Button(onClick = { session.show(MeshDraft()) }, enabled = !session.busy) { Text("Create") }
                    OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }, enabled = !session.busy, modifier = Modifier.testTag("mesh.import")) { Text("Import GLB") }
                    OutlinedButton(onClick = { session.show() }, enabled = !session.busy) { Text("Library") }
                }
                if (privateMode) Text("Private session · On-device viewing only. Exported copies remain outside this session.", style = MaterialTheme.typography.bodySmall)
                key(selected?.id, draft != null) {
                    if (selected == null && draft == null) {
                        var favourites by remember { mutableStateOf(false) }
                        var query by remember { mutableStateOf("") }
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search models and collections") }, singleLine = true)
                        FilterChip(favourites, { favourites = !favourites }, { Text("Favourites") })
                        val visible = records.filter { (!favourites || it.favourite) && (it.title + " " + it.collection).contains(query, true) }
                        if (visible.isEmpty()) Text("No matching assets. Import a self-contained GLB to begin.", style = MaterialTheme.typography.bodyMedium)
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize()) {
                            items(visible.size, key = { visible[it].id }) { MeshCard(visible[it], session) }
                        }
                    } else {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (selected != null) MeshDetail(session, selected)
                            if (draft != null && !privateMode) MeshForm(session, draft, owner, onText, onConcept, accepted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> Choices(label: String, items: List<T>, current: T?, select: (T) -> Unit, enabled: Boolean, text: (T) -> String) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item -> FilterChip(item == current, { select(item) }, { Text(text(item)) }, enabled = enabled) }
    }
}

@Composable
private fun MeshForm(
    session: MeshSession,
    form: MeshDraft,
    owner: (suspend () -> ChatRoomV2)?,
    onText: (() -> Unit)?,
    onConcept: ((String) -> Unit)?,
    accepted: (MeshRecord, MeshDraft) -> Unit
) {
    val context = LocalContext.current
    val engine = session.engine
    val photos = form.photos
    val generate = form.operation == "generate"
    val settings = form.options
    val editable = !session.busy
    var seedText by remember(session.draft?.operation, session.engine?.uid) { mutableStateOf(settings.seed.toString()) }
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (session.visible && !session.privateMode && session.draft == form) {
            if (it) session.discover(false) else session.error = "Allow local network access to reach Gateway."
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && photos.size < 4 && !session.privateMode && session.draft == form && !session.busy) {
            session.draft = form.copy(photos = photos + MeshInput(uri = uri))
        }
    }
    Text(meshOps.getValue(form.operation), style = MaterialTheme.typography.titleMedium)
    if (generate) {
        OutlinedTextField(
            form.text,
            { session.draft = form.copy(text = it.take(1024)) },
            Modifier.fillMaxWidth(),
            label = { Text(if (photos.isEmpty()) "Describe one object" else "Asset name · stays on this device") },
            enabled = editable,
            minLines = 2,
            maxLines = 5
        )
        photos.forEachIndexed { index, photo ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioPreview(photo.uri?.toString() ?: photo.path, meshViews[index], Modifier.weight(1f).height(92.dp), edge = 256)
                Text(meshViews[index])
                TextButton(onClick = { session.draft = form.copy(photos = photos.filterIndexed { i, _ -> i != index }) }, enabled = editable) { Text("Remove") }
            }
        }
        if (photos.size < 4) OutlinedButton(onClick = { picker.launch("image/*") }, enabled = editable) { Text("Add ${meshViews[photos.size].lowercase()} image") }
        if (photos.isEmpty() && onConcept != null && form.text.isNotBlank()) {
            TextButton(onClick = {
                session.dismiss()
                onConcept(form.text)
            }, enabled = !session.busy) { Text("Create a reference in Image Studio") }
        }
    } else {
        Text(form.source?.title.orEmpty(), maxLines = 2)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                grant.launch(permission)
            } else {
                session.discover(false)
            }
        }, enabled = !session.busy, modifier = Modifier.testTag("mesh.gateway")) { Text("Check Gateway") }
        if (generate) {
            FilterChip(
                selected = session.cloudEnabled,
                onClick = session::toggleCloud,
                enabled = !session.busy,
                modifier = Modifier.testTag("mesh.cloud"),
                label = { Text(if (session.cloudEnabled) "OpenRouter on" else "OpenRouter") }
            )
        }
    }
    if (session.engines.size > 1) Choices("Connection", session.engines, engine, session::chooseEngine, editable) { it.name }
    if (engine == null) {
        Text(if (generate) "Choose Gateway for local image-to-3D, or OpenRouter for text or up to four views. Checking a provider does not submit your asset." else "Select your paired Windows Gateway. Blender processes this file locally on the PC.")
    } else {
        val possible = form.operation in engine.operations
        val allowed = form.canSubmit(engine) &&
            (engine.cloud || !generate || seedText.toIntOrNull() == settings.seed)
        Text(
            engine.name + " · " + when {
                engine.cloud -> "HY 3D 3.6"
                generate -> "TRELLIS.2 INT8"
                else -> "Blender"
            },
            color = MaterialTheme.colorScheme.primary
        )
        if (!possible) {
            Text(if (generate) engine.setup.ifBlank { "Check ComfyUI and the TRELLIS.2 weights on this PC." } else "Install Blender on the selected PC and refresh.")
        }
        if (generate && !engine.cloud && "smoke" in engine.operations) {
            MeshGpuTest(session, engine.uid, possible)
        }
        if (generate || form.operation in setOf("lod", "remesh")) {
            val targets = engine.faceChoices(settings.faces)
            if (targets.isEmpty()) Text("This model has no compatible face target. Choose another connection.")
            Choices("Target faces", targets, settings.faces, {
                session.draft = form.copy(options = settings.copy(faces = it))
            }, editable) { if (it % 1000 == 0) "${it / 1000}k" else it.toString() }
        }
        if (engine.cloud && engine.pbr) FilterChip(settings.pbr, { session.draft = form.copy(options = settings.copy(pbr = !settings.pbr)) }, { Text("PBR materials") }, enabled = editable)
        if (!engine.cloud && form.operation in setOf("generate", "bake", "render", "turntable")) {
            Choices(if (generate || form.operation == "bake") "Texture size" else "Output size", if (form.operation == "turntable") listOf(512, 1024) else listOf(512, 1024, 2048), settings.texture, {
                session.draft = form.copy(options = settings.copy(texture = it))
            }, editable) { "$it px" }
        }
        if (!engine.cloud && generate) {
            OutlinedTextField(
                value = seedText,
                onValueChange = { value ->
                    if (value.length <= 10 && value.all { it in '0'..'9' }) {
                        seedText = value
                        value.toIntOrNull()?.let { session.draft = form.copy(options = settings.copy(seed = it)) }
                    }
                },
                enabled = editable,
                label = { Text("Seed") },
                singleLine = true,
                isError = seedText.toIntOrNull() == null
            )
            if (seedText.toIntOrNull() == null) Text("Enter a seed from 0 to 2147483647.")
        }
        if (form.operation in setOf("render", "turntable")) {
            Choices("Render device", listOf("auto", "gpu", "cpu"), settings.device, { session.draft = form.copy(options = settings.copy(device = it)) }, editable) { it.uppercase() }
            Choices("Samples", listOf(4, 16, 32), settings.samples, { session.draft = form.copy(options = settings.copy(samples = it)) }, editable) { it.toString() }
            if (form.operation == "turntable") Choices("Frames in PNG sequence", listOf(8, 16, 24, 48), settings.frames, { session.draft = form.copy(options = settings.copy(frames = it)) }, editable) { it.toString() }
        }
        if (engine.cloud) {
            if (photos.size > 1 && !engine.multi) Text("This model accepts a single view. Remove the extra images to continue.")
            val price = engine.price(photos.size)
            Text(if (price.isBlank()) "No price available for this input." else "Estimated base USD $price. Extra views and options may cost more. OpenRouter Global receives ${if (photos.isEmpty()) "your prompt" else "the selected images"}. No zero retention. Stopping locally does not cancel charges.")
        } else {
            Text(if (generate && photos.size != 1) "Select one image for local generation. You can make a reference in Image Studio first." else "Local PC processing. The Gateway retains results for up to 24 hours. External ComfyUI may retain inputs.")
        }
        if (form.operation in setOf("stl", "3mf")) Text("Check dimensions, manifold edges and wall thickness before printing.")
        Button(
            onClick = { session.submit(owner, accepted) },
            modifier = Modifier.fillMaxWidth().testTag("mesh.submit"),
            enabled = editable && allowed && engine.cloud == session.cloudEnabled
        ) { Text(if (engine.cloud) "Send to OpenRouter · Paid" else "Run on Gateway") }
    }
    if (form.composer && onText != null) {
        TextButton(onClick = {
            session.dismiss()
            onText()
        }, enabled = !session.busy) { Text("Send original as text") }
    }
}

@Composable
private fun MeshGpuTest(session: MeshSession, uid: String, ready: Boolean) {
    val records by session.records.collectAsStateWithLifecycle()
    val test = records.firstOrNull { it.engine?.uid == uid && it.operation == "smoke" && (it.id == session.testId || it.active) }
    LaunchedEffect(test?.id, test?.phase, session.busy) {
        if (test != null && test.phase == "done") session.testComplete(test.id, uid)
    }
    if (!ready) Text("The first test runs TRELLIS.2 on a sample included with Gateway. It may take several minutes. Your photos stay on this phone during the test.")
    if (test != null) {
        MeshCard(test, session)
        if (test.active) TextButton(onClick = { session.stop(test) }, enabled = !session.busy) { Text("Cancel test") }
        if (test.canResume) TextButton(onClick = { session.resume(test) }, enabled = !session.busy) { Text("Resume tracking") }
    }
    if (test?.active != true && test?.canResume != true) {
        OutlinedButton(onClick = session::testGateway, enabled = !session.busy, modifier = Modifier.testTag("mesh.test")) {
            Text(if (ready) "Retest local GPU" else "Run local GPU test")
        }
    }
}

@Composable
private fun MeshDetail(session: MeshSession, row: MeshRecord) {
    val store = session.store ?: return
    var name by remember { mutableStateOf(row.title) }
    var collection by remember { mutableStateOf(row.collection) }
    var confirm by remember { mutableStateOf(false) }
    Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 3)
    Text(row.status + (row.percent?.takeIf { row.active }?.let { " · $it%" } ?: ""))
    if (row.active) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = { session.stop(row) }, enabled = !session.busy) { Text(if (row.engine?.cloud == true) "Stop waiting" else "Cancel") }
    }
    if (row.canResume) Button(onClick = { session.resume(row) }, enabled = !session.busy) { Text("Resume tracking") }
    if (row.file.isNotEmpty()) {
        val file = store.artifact(row)
        when (row.extension) {
            "glb" -> MeshViewer(file, Modifier.fillMaxWidth())
            "zip" -> if (row.operation == "turntable") MeshTurntable(file, row.options)
            "png" -> StudioPreview(file.path, row.title, Modifier.fillMaxWidth().height(240.dp), edge = 1024)
        }
        Text(row.receipt, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        MeshExport(file, session, row)
        if (row.extension == "glb" && !session.privateMode) {
            Text("Local Gateway tools · originals are preserved", style = MaterialTheme.typography.labelLarge)
            meshOps.keys.filter { it != "generate" && it != "smoke" }.chunked(3).forEach { chunk ->
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    chunk.forEach { operation ->
                        OutlinedButton(
                            onClick = { session.show(MeshDraft(source = row, operation = operation)) },
                            enabled = !session.busy,
                            modifier = Modifier.testTag("mesh.tool." + operation)
                        ) { Text(meshOps.getValue(operation)) }
                    }
                }
            }
        }
        OutlinedTextField(name, { name = it.take(180) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(collection, { collection = it.take(48) }, label = { Text("Collection") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row {
            TextButton(onClick = { session.update(row, name, collection) }) { Text("Save details") }
            TextButton(onClick = { session.update(row, favourite = !row.favourite) }) { Text(if (row.favourite) "Unfavourite" else "Favourite") }
        }
        val related = session.records.collectAsStateWithLifecycle().value.filter { it.id == row.parent || it.parent == row.id }
        if (related.isNotEmpty()) {
            Text("Related versions")
            related.forEach { TextButton(onClick = { session.show(id = it.id) }) { Text(it.title, maxLines = 1) } }
        }
    }
    if (!row.active) {
        TextButton(onClick = { if (confirm) session.remove(row) else confirm = true }) {
            Text(if (confirm) "Confirm removal from this device" else "Remove from device")
        }
    }
}

@Composable
private fun MeshExport(file: File, session: MeshSession, row: MeshRecord) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mime = when (file.extension) {
        "glb" -> "model/gltf-binary"
        "png" -> "image/png"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        if (uri != null) session.export(file, uri)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { save.launch("Nexus-${row.id.take(8)}.${file.extension}") }, enabled = !session.busy) { Text("Save ${file.extension.uppercase()}") }
        OutlinedButton(onClick = {
            scope.launch {
                try {
                    val uri = withContext(Dispatchers.IO) {
                        val dir = File(context.cacheDir, "chat-exports/mesh")
                        check(dir.isDirectory || dir.mkdirs())
                        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }?.forEach { it.delete() }
                        val copy = File.createTempFile("Nexus-", ".${file.extension}", dir)
                        file.inputStream().use { input -> copy.outputStream().use { check(input.copyTo(it) == file.length()) } }
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
                    }
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        clipData = ClipData.newUri(context.contentResolver, "3D Studio", uri)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, "Share asset"))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    session.error = "Could not share this asset."
                }
            }
        }) { Text("Share") }
    }
}
