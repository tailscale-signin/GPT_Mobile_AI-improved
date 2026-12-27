package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioPreview
import dev.chungjungsoo.gptmobile.presentation.ui.studio.tripoDraft
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.meshViews

@Composable
internal fun MeshSteps(step: Int, enabled: Boolean = true, canReview: Boolean = true, onStep: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 320.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            listOf("Source", "Settings", "Review").forEachIndexed { index, label ->
                if (index > 0) {
                    HorizontalDivider(
                        Modifier.then(if (stacked) Modifier.width(8.dp) else Modifier.weight(1f)).padding(horizontal = 3.dp),
                        color = if (index <= step) colors.primary else colors.outlineVariant
                    )
                }
                val active = step == index
                val badge: @Composable () -> Unit = {
                    Box(
                        Modifier.background(if (index <= step) colors.primary else colors.surfaceContainerHigh, CircleShape)
                            .sizeIn(minWidth = 26.dp, minHeight = 26.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (index < step) {
                            Icon(Icons.Rounded.Check, "Completed", Modifier.size(16.dp), colors.onPrimary)
                        } else {
                            Text(
                                (index + 1).toString(),
                                color = if (active) colors.onPrimary else colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                val caption: @Composable () -> Unit = {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        color = if (active) colors.primary else colors.onSurfaceVariant
                    )
                }
                val tab = Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                    .testTag("mesh.step.$index")
                    .selectable(selected = active, enabled = enabled && index <= step + 1 && (index != 2 || canReview), role = Role.Tab) { onStep(index) }
                if (stacked) {
                    Column(tab.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        badge()
                        caption()
                    }
                } else {
                    Row(tab, verticalAlignment = Alignment.CenterVertically) {
                        badge()
                        Spacer(Modifier.width(6.dp))
                        caption()
                    }
                }
            }
        }
    }
}

/** Tripo sends named angles. OpenRouter sends a fixed prefix, so gaps would silently mislabel an image. */
internal fun MeshDraft.withGuidedPhoto(view: String, image: MeshInput, tripo: Boolean): MeshDraft? {
    if (operation != "generate" || source != null || view !in meshViews || photos.size > meshViews.size) return null
    if (image.uri == null && image.path.isBlank()) return null
    if (photos.isEmpty() && view != meshViews.first()) return null
    val order = if (tripo) viewOrder else meshViews
    if (order.size != meshViews.size || order.first() != meshViews.first() || order.toSet() != meshViews.toSet()) return null
    val index = order.indexOf(view)
    if (photos.withIndex().any { (i, input) -> i != index && input == image }) return null
    if (index < photos.size) return copy(photos = photos.toMutableList().apply { this[index] = image }, viewOrder = order)
    if (!tripo && index != photos.size) return null
    return copy(photos = photos + image, viewOrder = order).assignView(photos.size, view)
}

@Composable
internal fun MeshGuidedSource(
    session: MeshSession,
    form: MeshDraft,
    studioImages: List<StudioImage>,
    single: Boolean = false,
    onChangeMode: () -> Unit
) {
    if (session.privateMode || !session.generationEnabled || form.operation != "generate" || !session.visible) return
    val colors = MaterialTheme.colorScheme
    val tripo = session.tripoSelected
    val editable = !session.busy
    val order = if (tripo) form.viewOrder else meshViews
    val photos = form.photos
    val front = meshViews.first()
    var selected by remember(session, form, tripo) { mutableStateOf<String?>(null) }
    var library by remember(session, form, session.tripoAvailable) { mutableStateOf<String?>(null) }

    fun current() = session.visible &&
        !session.privateMode &&
        session.generationEnabled &&
        !session.busy &&
        session.draft === form &&
        session.tripoSelected == tripo &&
        (!tripo || session.tripoAvailable)

    fun update(next: MeshDraft?) {
        if (!current()) return
        if (next == null) {
            session.error = "Choose a different image for each view. Add the front first."
            return
        }
        session.draft = if (tripo) next else next.copy(viewOrder = meshViews)
        session.error = null
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val view = selected
        selected = null
        if (uri != null && current()) {
            if (view == null || uri.scheme != "content") {
                session.error = "Choose this view again from your photo library."
            } else {
                update(form.withGuidedPhoto(view, MeshInput(uri = uri), tripo))
            }
        }
    }
    fun pick(view: String) {
        if (!current() || selected != null) return
        selected = view
        try {
            picker.launch("image/*")
        } catch (_: ActivityNotFoundException) {
            selected = null
            session.error = "No photo picker is available on this device."
        } catch (_: SecurityException) {
            selected = null
            session.error = "Photo access was denied. Choose an accessible image."
        }
    }

    val studio = session.tripoAvailable
    val compact = single && photos.size <= 1
    val next = if (compact) front else order.getOrNull(photos.size)
    if (compact) {
        Row(
            Modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.large).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val photo = photos.firstOrNull()
            Row(
                Modifier.weight(1f).heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium)
                    .testTag("mesh.view.Front").clickable(enabled = editable, role = Role.Button) { pick(front) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (photo == null) {
                    Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.padding(start = 10.dp))
                } else {
                    StudioPreview(photo.uri?.toString() ?: photo.path, "Front", Modifier.size(56.dp).clip(MaterialTheme.shapes.small), edge = 180)
                }
                Text(if (photo == null) "Add front image" else "Replace image", style = MaterialTheme.typography.labelLarge)
            }
            if (studio) {
                IconButton({ library = front }, Modifier.testTag("tripo.studio"), enabled = editable) {
                    Icon(Icons.Rounded.PhotoLibrary, "Choose from Image Studio")
                }
            }
            if (photo != null) {
                IconButton({ update(form.removePhoto(0)) }, Modifier.testTag("mesh.photo.remove.0"), enabled = editable) {
                    Icon(Icons.Rounded.Close, "Remove front view")
                }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Model views", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Surface(
                onClick = onChangeMode,
                enabled = editable,
                shape = CircleShape,
                color = colors.primary.copy(alpha = .12f),
                contentColor = colors.primary,
                modifier = Modifier.testTag("mesh.guided.mode")
            ) {
                Row(Modifier.padding(12.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Multi-view", style = MaterialTheme.typography.labelLarge)
                    Icon(Icons.Rounded.ExpandMore, "Change source", Modifier.size(18.dp))
                }
            }
        }
        Text(
            when {
                tripo -> "Start with the front. Add up to three more angles."
                session.cloudEnabled -> "OpenRouter uses front, back, left and right in order."
                studio -> "Add the front first. For custom angles, select Tripo in Settings."
                else -> "Start with the front, then add back, left and right in order."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
        for (pair in meshViews.chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (view in pair) {
                    val index = order.indexOf(view)
                    val image = photos.getOrNull(index)
                    val canAdd = index == photos.size || (tripo && photos.isNotEmpty())
                    Box(Modifier.weight(1f)) {
                        if (image == null) {
                            EmptyView(view, editable && canAdd, canAdd) { pick(view) }
                        } else {
                            FilledView(
                                view, image, index, order, editable, tripo,
                                onPick = { pick(view) },
                                onStudio = if (studio) ({ library = view }) else null,
                                onMove = { update(form.movePhoto(index, it)) },
                                onAssign = { update(form.assignView(index, it)) },
                                onRemove = { update(form.removePhoto(index)) }
                            )
                        }
                    }
                }
            }
        }
        if (studio && next != null) {
            Surface(
                onClick = { library = next },
                modifier = Modifier.fillMaxWidth().testTag("tripo.studio"),
                color = colors.surfaceContainer,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .5f)),
                enabled = editable
            ) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.PhotoLibrary, null)
                    Column(Modifier.weight(1f)) {
                        Text("Image Studio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(if (tripo) "Choose from saved images" else "Use saved images with Tripo", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Icon(Icons.Rounded.Add, "Add a saved view")
                }
            }
        }
    }
    val angle = library
    if (studio && angle != null) {
        if (tripo) {
            GuidedLibrary(studioImages, form, angle, editable, onDismiss = { library = null }) { image ->
                library = null
                if (current()) {
                    val source = tripoDraft(listOf(image), studioImages)?.photos?.singleOrNull()
                    if (source == null) {
                        session.error = "This image changed. Choose a current view."
                    } else {
                        update(form.withGuidedPhoto(angle, source, tripo = true))
                    }
                }
            }
        } else {
            AlertDialog(
                onDismissRequest = { library = null },
                title = { Text("Use Tripo for saved images?") },
                text = { Text("Select the paid Tripo profile to choose views from Image Studio. You can review the cost before sending anything.") },
                confirmButton = {
                    TextButton({ if (current()) session.toggleTripo() }, enabled = editable) { Text("Select Tripo") }
                },
                dismissButton = { TextButton({ library = null }) { Text("Cancel") } }
            )
        }
    }
}

@Composable
private fun EmptyView(view: String, enabled: Boolean, available: Boolean, onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tone = if (available) colors.primary else colors.onSurfaceVariant
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().heightIn(min = 164.dp).clip(shape).background(colors.surfaceContainerLow)
            .drawBehind {
                drawRoundRect(
                    color = tone.copy(alpha = .48f),
                    cornerRadius = CornerRadius(18.dp.toPx()),
                    style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                )
            }
            .testTag("mesh.view.$view").clickable(enabled, role = Role.Button, onClick = onPick).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Rounded.Add, null, Modifier.size(44.dp).background(tone.copy(alpha = .12f), CircleShape).padding(10.dp), tone)
        Text("Add ${view.lowercase()} view", style = MaterialTheme.typography.titleSmall, color = tone, textAlign = TextAlign.Center)
        Text(if (view == meshViews.first()) "Required" else "Optional", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun FilledView(
    view: String,
    image: MeshInput,
    index: Int,
    order: List<String>,
    editable: Boolean,
    tripo: Boolean,
    onPick: () -> Unit,
    onStudio: (() -> Unit)?,
    onMove: (Int) -> Unit,
    onAssign: (String) -> Unit,
    onRemove: () -> Unit
) {
    var expanded by remember(image, view, editable) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainer)) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 164.dp).testTag("mesh.view.$view")
                .clickable(editable, role = Role.Button, onClickLabel = "Edit $view view") { expanded = true },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            StudioPreview(image.uri?.toString() ?: image.path, "$view view", Modifier.fillMaxWidth().height(116.dp).padding(10.dp), edge = 384)
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(view, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), colors.onSurfaceVariant)
            }
        }
        IconButton(onRemove, Modifier.align(Alignment.TopStart).testTag("mesh.photo.remove.$index"), enabled = editable) {
            Icon(Icons.Rounded.Close, "Remove $view view", Modifier.size(24.dp).background(colors.surface, CircleShape).padding(3.dp), colors.onSurface)
        }
        if (index > 0) {
            IconButton(
                { onMove(index - 1) },
                Modifier.align(Alignment.TopEnd).testTag("mesh.photo.move.$index"),
                enabled = editable
            ) {
                Icon(Icons.Rounded.SwapHoriz, "Swap $view with ${order[index - 1]}", Modifier.size(24.dp).background(colors.primary, CircleShape).padding(3.dp), colors.onPrimary)
            }
        } else {
            Icon(Icons.Rounded.Check, "Front selected", Modifier.align(Alignment.TopEnd).padding(12.dp).size(20.dp).background(colors.primary, CircleShape).padding(3.dp), colors.onPrimary)
        }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Replace image") },
                onClick = {
                    expanded = false
                    onPick()
                },
                modifier = Modifier.testTag("mesh.photo.replace.$index")
            )
            if (onStudio != null) {
                DropdownMenuItem(
                    text = { Text("Replace from Image Studio") },
                    onClick = {
                        expanded = false
                        onStudio()
                    }
                )
            }
            if (index > 0) {
                DropdownMenuItem(
                    text = { Text("Move to front") },
                    onClick = {
                        expanded = false
                        onMove(0)
                    }
                )
                if (tripo) {
                    for (angle in meshViews.drop(1)) {
                        DropdownMenuItem(
                            text = { Text(angle) },
                            enabled = angle != view,
                            onClick = {
                                expanded = false
                                onAssign(angle)
                            },
                            modifier = Modifier.testTag("tripo.angle.$index.$angle")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuidedLibrary(
    images: List<StudioImage>,
    form: MeshDraft,
    view: String,
    editable: Boolean,
    onDismiss: () -> Unit,
    onChoose: (StudioImage) -> Unit
) {
    val choices = remember(images, form.photos) { images.filterNot { image -> form.photos.any { it.path == image.path } } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose ${view.lowercase()} view") },
        text = {
            if (choices.isEmpty()) {
                Text("No other saved images are available. Choose a photo from this device or create one in Image Studio.")
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(choices, key = { it.id }) { image ->
                        Box(
                            Modifier.size(116.dp).clip(MaterialTheme.shapes.medium).testTag("tripo.add." + image.id)
                                .clickable(enabled = editable, role = Role.Button, onClickLabel = "Use as $view view") { onChoose(image) }
                        ) {
                            StudioPreview(image.path, image.request.prompt, Modifier.matchParentSize(), edge = 300)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}
