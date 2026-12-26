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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import dev.chungjungsoo.gptmobile.studio.StudioRoute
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
    val matches = remember(query, stars, selected, images) { images.filteredImages(query, stars, selected) }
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
                FilterChip(stars, { stars = !stars }, { Text("Favourites") }, leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(16.dp)) }, shape = CircleShape)
            }
            itemsIndexed(folders) { _, folder ->
                FilterChip(selected == folder, { collection = if (selected == folder) null else folder }, { Text(folder) }, shape = CircleShape)
            }
        }
        if (matches.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(48.dp))
                Text(if (images.isEmpty()) "Your first image starts here" else "No matching images", style = MaterialTheme.typography.titleMedium)
                if (images.isEmpty()) {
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
                    Column(Modifier.clip(RoundedCornerShape(18.dp)).clickable { onOpen(image) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                            StudioPreview(image.path, image.request.prompt, Modifier.matchParentSize(), edge = 460, scale = ContentScale.Crop)
                            FavouriteButton(image, Modifier.align(Alignment.TopEnd).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), CircleShape), onUpdate)
                        }
                        Text(image.request.prompt, Modifier.padding(top = 8.dp, start = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${image.width} × ${image.height} · ${image.request.model.route.title}", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun FavouriteButton(image: StudioImage, modifier: Modifier, onUpdate: (StudioImage) -> Unit) {
    IconButton(onClick = { onUpdate(image.copy(favourite = !image.favourite)) }, modifier = modifier) {
        if (image.favourite) Icon(Icons.Rounded.Star, "Remove favourite") else Icon(Icons.Rounded.StarBorder, "Add to favourites")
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
    var move by rememberSaveable { mutableStateOf(false) }
    val versions = remember(image.id, images) { images.versionsOf(image) }
    val colours = MaterialTheme.colorScheme
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag("studio.detail")
    ) {
        item {
            StudioPreview(
                image.path,
                image.request.prompt,
                Modifier.fillMaxWidth().aspectRatio((image.width.toFloat() / image.height).coerceIn(0.72f, 2.1f))
                    .clip(RoundedCornerShape(24.dp)).background(colours.surfaceVariant),
                edge = 1600
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FavouriteButton(image, Modifier, onUpdate)
                StudioExport(image)
                IconButton(onClick = { move = true }) { Icon(Icons.Rounded.Folder, "Move to collection") }
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Rounded.DeleteOutline, "Delete image") }
            }
            if (image.collection.isNotBlank()) Text(image.collection, color = colours.primary, style = MaterialTheme.typography.labelLarge)
            Text(image.request.prompt, style = MaterialTheme.typography.bodyLarge)
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Button(onClick = { onDraft(image.draft(StudioOperation.EDIT)) }) { Text("Edit") } }
                item { OutlinedButton(onClick = { onDraft(image.draft(null)) }) { Text("Regenerate") } }
                item { OutlinedButton(onClick = { onDraft(image.draft(StudioOperation.VARIATION)) }) { Text("Variations") } }
                item { OutlinedButton(onClick = { onDraft(image.draft(StudioOperation.UPSCALE).changeModel(StudioRoute.DEVICE)) }) { Text("Upscale") } }
                if (onUseInChat != null) {
                    item { OutlinedButton(onClick = { onUseInChat(File(image.path)) }) { Text("Use in chat") } }
                }
            }
        }
        if (versions.size > 1) {
            item {
                Text("Versions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(versions, key = { _, version -> version.id }) { index, version ->
                        val active = version.id == image.id
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Surface(
                                onClick = { onOpen(version) },
                                shape = RoundedCornerShape(14.dp),
                                border = if (active) BorderStroke(2.dp, colours.primary) else null
                            ) {
                                StudioPreview(version.path, "Open version ${index + 1}", Modifier.size(76.dp), edge = 200, scale = ContentScale.Crop)
                            }
                            Text("v${index + 1}", style = MaterialTheme.typography.labelSmall, color = if (active) colours.primary else colours.onSurface)
                        }
                    }
                }
            }
        }
        item { StudioReceiptView(image) }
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
private fun StudioReceiptView(image: StudioImage) {
    val context = LocalContext.current
    val receipt = image.receipt
    val request = image.request
    val details = remember(image) {
        buildList {
            add("Rendered on" to request.model.route.title)
            add("Provider" to receipt.provider)
            add("Model" to receipt.model)
            if (receipt.hardware.isNotBlank()) add("Hardware" to receipt.hardware)
            receipt.memoryMiB?.let { add("GPU memory" to "$it MiB") }
            add("Size" to "${image.width} × ${image.height} · ${android.text.format.Formatter.formatFileSize(context, image.sizeBytes)}")
            if (request.style.isNotBlank()) add("Style" to request.style)
            receipt.seed?.let { add("Seed" to it.toString()) }
            receipt.durationMs?.let { add("Duration" to String.format(Locale.getDefault(), "%.1f s", it / 1000.0)) }
            add((if (request.count > 1) "Job cost" else "Cost") to (receipt.costUsd?.takeIf { it.isFinite() }?.let { "USD ${it.toBigDecimal().stripTrailingZeros().toPlainString()}" } ?: "Not reported"))
            add("Created" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(image.createdAt)))
        }
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Render details", style = MaterialTheme.typography.titleMedium)
            for ((label, value) in details) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(label, Modifier.weight(0.38f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, Modifier.weight(0.62f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
