package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.photoOutputSize
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun StudioLibrary(
    images: List<StudioImage>,
    privateMode: Boolean,
    onUpdate: (StudioImage) -> Unit,
    onOpen: (StudioImage) -> Unit,
    onCreate: () -> Unit
) {
    var query by if (privateMode) remember { mutableStateOf("") } else rememberSaveable { mutableStateOf("") }
    var stars by rememberSaveable { mutableStateOf(false) }
    var collection by if (privateMode) remember { mutableStateOf<String?>(null) } else rememberSaveable { mutableStateOf<String?>(null) }
    val folders = remember(images) { images.map { it.collection }.filter(String::isNotBlank).distinct().sorted() }
    val selected = collection?.takeIf { it in folders }
    val preferences = StudioPreferences.observe()
    val tripo = LocalTripoImages.current?.takeUnless { privateMode || !preferences.meshEnabled }
    var picking by remember(privateMode, tripo != null) { mutableStateOf(false) }
    var chosen by remember(picking) { mutableStateOf(emptyList<StudioImage>()) }
    val available = remember(tripo) { tripo?.images.orEmpty().associateBy { it.id } }
    val picks = chosen.filter { available[it.id]?.path == it.path && available[it.id]?.jobId == it.jobId }
    val matches = remember(query, stars, selected, images, picking, available) {
        images.filteredImages("", stars, selected).filter { image -> image.displayName.contains(query.trim(), ignoreCase = true) || listOf(image).filteredImages(query, stars, selected).isNotEmpty() }.filter { !picking || it.id in available }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(150) },
            placeholder = { Text("Search prompts, models or collections", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = if (query.isNotBlank()) {
                { IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Clear search") } }
            } else {
                null
            },
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth().testTag("studio.search")
        )
        LazyRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                FilterChip(!stars && selected == null, {
                    stars = false
                    collection = null
                }, { Text("All · ${images.size}") }, shape = CircleShape)
            }
            item {
                FilterChip(stars, { stars = !stars }, { Text("Favourites") }, leadingIcon = { Icon(Icons.Rounded.Favorite, null, Modifier.size(16.dp)) }, shape = CircleShape)
            }
            itemsIndexed(folders) { _, folder ->
                FilterChip(selected == folder, { collection = if (selected == folder) null else folder }, { Text(folder) }, shape = CircleShape)
            }
        }
        if (tripo != null && available.isNotEmpty()) {
            if (picking) {
                TripoSelectionBar(picks, { tripo.review(picks) }, { picking = false })
            } else {
                TextButton(onClick = { picking = true }, modifier = Modifier.testTag("tripo.select")) {
                    Text("Tripo 3D · Select views")
                }
            }
        }
        if (matches.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(48.dp))
                Text(
                    if (images.isNotEmpty()) {
                        "No matching images"
                    } else if (preferences.imageEnabled) {
                        "Your first image starts here"
                    } else {
                        "No saved images"
                    },
                    style = MaterialTheme.typography.titleMedium
                )
                if (images.isEmpty() && !preferences.imageEnabled) {
                    Text("Enable Image Studio in Plugins & Tools to create images.", style = MaterialTheme.typography.bodyMedium)
                } else if (images.isEmpty()) {
                    Text(if (privateMode) "Private images are kept for this session." else "Create an image or bring in a photo to edit.", style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onCreate) { Text("Open Image Studio") }
                } else {
                    TextButton(onClick = {
                        stars = false
                        collection = null
                        query = ""
                    }) { Text("Clear filters") }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(146.dp),
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(matches, key = { it.id }) { image ->
                    val index = picks.indexOfFirst { it.id == image.id }
                    Column(
                        Modifier.clip(RoundedCornerShape(18.dp)).testTag("studio.image." + image.id)
                            .clickable(enabled = !picking || index >= 0 || picks.size < 4) {
                                if (!picking) {
                                    onOpen(image)
                                } else {
                                    chosen = if (index >= 0) picks.filterNot { it.id == image.id } else picks + image
                                }
                            }
                    ) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                            StudioPreview(image.path, image.request.prompt, Modifier.matchParentSize(), edge = 460, scale = ContentScale.Crop)
                            if (picking) {
                                val colors = MaterialTheme.colorScheme
                                val label = if (index < 0) "+" else "${index + 1} · " + dev.chungjungsoo.gptmobile.studio.mesh.meshViews[index]
                                Text(
                                    label,
                                    Modifier.align(Alignment.TopStart).padding(6.dp)
                                        .background(if (index < 0) colors.surface else colors.primary, CircleShape)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    color = if (index < 0) colors.onSurface else colors.onPrimary,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            } else {
                                StudioFavourite(image, Modifier.align(Alignment.TopEnd).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), CircleShape), onUpdate)
                            }
                        }
                        Text(image.displayName.ifBlank { image.request.prompt }, Modifier.padding(top = 8.dp, start = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${image.width} × ${image.height} · ${image.request.model.route.title}", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
internal fun StudioDetail(
    image: StudioImage,
    images: List<StudioImage>,
    privateMode: Boolean,
    onOpen: (StudioImage) -> Unit,
    onUpdate: (StudioImage) -> Unit,
    onDelete: () -> Unit,
    onUseInChat: ((File) -> Unit)?,
    onDraft: (StudioForm) -> Unit
) = key(image.id) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var move by rememberSaveable { mutableStateOf(false) }
    val colours = MaterialTheme.colorScheme
    var receipt by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    val preferences = StudioPreferences.observe()
    var expanded by if (privateMode) remember { mutableStateOf(false) } else rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().testTag("studio.detail")) {
        StudioImageTarget(
            image,
            privateMode,
            expanded,
            onToggle = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth().weight(1f),
            edge = 2048
        )
        Column(Modifier.padding(16.dp)) {
            if (image.displayName.isNotBlank()) Text(image.displayName, style = MaterialTheme.typography.titleMedium)
            if (image.captionSkipped) StudioCaptionNotice()
            if (image.collection.isNotBlank()) Text(image.collection, color = colours.primary, style = MaterialTheme.typography.labelLarge)
            Text(image.request.prompt, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            StudioToolbarReveal(expanded) {
                StudioImageActions(
                    image,
                    onDraft,
                    onUpdate,
                    onEditPrompt = { onDraft(image.draft(null)) },
                    onDetails = { receipt = true },
                    onHistory = { history = true },
                    privateMode = privateMode
                ) { close ->
                    if (preferences.imageEnabled) {
                        StudioAction(Icons.Rounded.AspectRatio, "Upscale", enabled = photoOutputSize(image.width, image.height, StudioOperation.UPSCALE) != null) {
                            close()
                            onDraft(image.draft(StudioOperation.UPSCALE).changeModel(StudioRoute.DEVICE))
                        }
                    }
                    if (onUseInChat != null) {
                        StudioAction(Icons.AutoMirrored.Rounded.Send, "Use in chat") {
                            close()
                            onUseInChat(File(image.path))
                        }
                    }
                    StudioAction(Icons.Rounded.Folder, "Rename image") {
                        close()
                        rename = true
                    }
                    StudioAction(Icons.Rounded.Folder, "Move to collection") {
                        close()
                        move = true
                    }
                    StudioExport(image, shareOnly = true)
                    StudioAction(Icons.Rounded.DeleteOutline, "Delete image") {
                        close()
                        confirmDelete = true
                    }
                }
            }
        }
    }
    if (receipt) StudioReceipt(image, privateMode) { receipt = false }
    if (history) {
        val versions = remember(image.id, images) { images.versionsOf(image) }
        StudioVersions(image, versions, privateMode, onOpen) { history = false }
    }
    if (confirmDelete) {
        FadingAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this version?") },
            text = { Text("This permanently removes the local image. Exported copies and other versions stay available.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("Delete", color = colours.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
    if (rename) {
        var title by remember(image.id) { mutableStateOf(image.displayName) }
        FadingAlertDialog(
            onDismissRequest = { rename = false },
            title = { Text("Rename image") },
            text = { OutlinedTextField(title, { title = it.take(100) }, singleLine = true, label = { Text("Image name") }) },
            confirmButton = {
                TextButton(onClick = {
                    onUpdate(image.copy(displayName = title.trim()))
                    rename = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { rename = false }) { Text("Cancel") } }
        )
    }
    if (move) {
        var name by if (privateMode) remember { mutableStateOf(image.collection) } else rememberSaveable { mutableStateOf(image.collection) }
        FadingAlertDialog(
            onDismissRequest = { move = false },
            title = { Text("Move to collection") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it.take(80) }, label = { Text("Collection name") }, singleLine = true, placeholder = { Text("Leave blank to remove") })
                    StudioChoices(images.map { it.collection }.filter { it.isNotEmpty() }.distinct().sorted(), name) { name = it }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    move = false
                    onUpdate(image.copy(collection = name.trim()))
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { move = false }) { Text("Cancel") } }
        )
    }
}

@Composable
internal fun StudioCaptionNotice() {
    Text(
        "The caption couldn’t be added. Your original image is saved.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 6.dp).testTag("studio.captionSkipped")
    )
}

@Composable
internal fun StudioReceipt(image: StudioImage, privateMode: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val receipt = image.receipt
    val request = image.request
    val details = remember(image) {
        buildList {
            add("Rendered on" to request.model.route.title)
            if (receipt.provider.isNotBlank()) add("Provider" to receipt.provider)
            add("Model" to receipt.model)
            if (receipt.hardware.isNotBlank()) add("Hardware" to receipt.hardware)
            receipt.memoryMiB?.let { add("GPU memory" to "$it MiB") }
            add("Size" to "${image.width} × ${image.height} · ${android.text.format.Formatter.formatFileSize(context, image.sizeBytes)}")
            if (request.style.isNotBlank()) add("Style" to request.style)
            if (request.localCaption.isNotBlank()) add("Caption" to if (image.captionSkipped) "Original saved without caption" else "Added on device")
            receipt.seed?.let { add("Seed" to it.toString()) }
            receipt.durationMs?.let { add("Duration" to String.format(Locale.getDefault(), "%.3f s", it / 1000.0)) }
            add((if (request.count > 1) "Job cost" else "Cost") to (receipt.costUsd?.takeIf { it.isFinite() }?.let { "USD ${it.toBigDecimal().stripTrailingZeros().toPlainString()}" } ?: "Not reported"))
            add("Created" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(image.createdAt)))
        }
    }
    StudioPanel("Render details", onDismiss, privateMode) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            StudioPreview(image.path, image.request.prompt, Modifier.size(62.dp).clip(RoundedCornerShape(14.dp)), edge = 180, scale = ContentScale.Crop)
            Text(image.request.prompt, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
            StudioExport(image)
        }
        for ((label, value) in details) {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(label, Modifier.weight(0.38f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, Modifier.weight(0.62f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}

@Composable
internal fun StudioVersions(image: StudioImage, versions: List<StudioImage>, privateMode: Boolean, onOpen: (StudioImage) -> Unit, onClose: () -> Unit) {
    StudioPanel("Version history", onClose, privateMode) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(versions, key = { _, version -> version.id }) { index, version ->
                val active = version.id == image.id
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        onClick = {
                            onClose()
                            onOpen(version)
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = if (active) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
                    ) {
                        StudioPreview(version.path, "Open version ${index + 1}", Modifier.size(92.dp), edge = 240, scale = ContentScale.Crop)
                    }
                    Text("v${index + 1}", style = MaterialTheme.typography.labelSmall, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}
