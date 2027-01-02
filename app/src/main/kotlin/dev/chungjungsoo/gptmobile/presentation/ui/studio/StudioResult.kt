package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.GatewayModelCard
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LocalMakeMesh
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

internal fun createdLabel(durationMs: Long?): String = when {
    durationMs == null || durationMs < 0 -> "Image created"
    durationMs < 1000 -> "Created in <1s"
    else -> "Created in ${(durationMs / 1000.0).roundToLong()}s"
}

@Composable
internal fun StudioResult(
    job: StudioJob,
    compact: Boolean,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    onEditPrompt: (StudioRequest) -> Unit,
    onOpen: (StudioImage) -> Unit,
    onUpdate: (StudioImage) -> Unit,
    onDraft: (StudioForm) -> Unit,
    privateMode: Boolean = false,
    onResume: (() -> Unit)? = null,
    inlineModels: InlineImageModels? = null,
    versions: (StudioImage) -> List<StudioImage> = { listOf(it) }
) {
    val colours = MaterialTheme.colorScheme
    val motion = quickMotionEnabled()
    val enabled = StudioPreferences.observe().imageEnabled
    val selection = LocalStudioSelection.current ?: rememberStudioSelection(job.roomId, job.roomCreated, privateMode)
    var dismissed by remember(job.id) { mutableStateOf(false) }
    var compare by remember(job.id, privateMode) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("studio.render"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (dismissed) {
            // Keep references available while Undo is visible. Scrolling away cancels the delete.
            LaunchedEffect(job.id) {
                delay(5500)
                onDismiss()
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Request dismissed", Modifier.weight(1f))
                TextButton(onClick = { dismissed = false }) { Text("Undo") }
            }
            return@Column
        }
        Surface(
            modifier = Modifier.align(Alignment.End).fillMaxWidth(if (compact) 1f else 0.9f),
            color = Color.Transparent,
            contentColor = colours.onSurface
        ) {
            Row(horizontalArrangement = Arrangement.End) {
                Text(
                    job.request.prompt,
                    Modifier.clip(RoundedCornerShape(19.dp)).background(colours.primary.copy(alpha = 0.135f)).padding(horizontal = 15.dp, vertical = 11.dp),
                    style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    maxLines = if (compact) 1 else 6,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        when {
            job.active -> {
                val loading = if (motion) rememberInfiniteTransition(label = "Rendering image") else null
                val turn = loading?.animateFloat(0f, 360f, infiniteRepeatable(tween(820, easing = LinearEasing)), label = "Render spinner")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.padding(end = 10.dp).size(17.dp)) {
                        val stroke = Stroke(2.dp.toPx())
                        drawCircle(colours.primary.copy(alpha = 0.25f), style = stroke)
                        drawArc(colours.primary, turn?.value ?: -90f, 90f, false, style = stroke)
                    }
                    Text(
                        listOfNotNull(job.status, job.percent?.let { "$it%" }, job.eta?.let { "About $it s" }).joinToString(" · "),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    TextButton(onClick = onStop) { Text(if (job.request.model.cloud) "Stop waiting" else "Cancel") }
                }
                if (!compact) {
                    key(job.id, privateMode) {
                        StudioLivePreview(job.preview) {
                            val sweep = loading?.animateFloat(-1f, 1f, infiniteRepeatable(tween(2000)), label = "Render shimmer")
                            Canvas(
                                Modifier.widthIn(max = 680.dp).fillMaxWidth().height(132.dp)
                                    .clip(RoundedCornerShape(18.dp)).background(colours.surfaceVariant).testTag("studio.pending")
                            ) {
                                val start = (sweep?.value ?: 0f) * size.width
                                drawRect(
                                    Brush.linearGradient(
                                        listOf(Color.Transparent, colours.primary.copy(alpha = 0.13f), Color.Transparent),
                                        start = Offset(start, 0f),
                                        end = Offset(start + size.width, size.height * 0.75f)
                                    )
                                )
                            }
                        }
                    }
                }
                val pct = job.percent
                if (pct != null) {
                    val progress by animateFloatAsState(pct.coerceIn(0, 100) / 100f, tween(if (motion) 220 else 0), label = "Image progress")
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            }
            job.images.isEmpty() -> {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Icon(Icons.Rounded.ErrorOutline, null, Modifier.padding(top = 13.dp).size(20.dp), tint = colours.error)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(
                            if (job.status.startsWith("Image provider declined the request.")) "The provider declined this request." else job.status,
                            Modifier.padding(top = 12.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (enabled && job.stage == StudioStage.PAUSED && onResume != null && !privateMode) {
                            TextButton(onClick = onResume) { Text(stringResource(R.string.retry)) }
                        } else if (enabled) {
                            TextButton(onClick = { onEditPrompt(job.request) }) { Text("Edit prompt") }
                            if (!privateMode && job.stage == StudioStage.FAILED && job.request.model.cloud) {
                                TextButton(
                                    onClick = { onDraft(job.request.retryForm().changeModel(StudioRoute.FREE)) },
                                    modifier = Modifier.testTag("studio.reviewAlternative")
                                ) { Text("Review another free provider") }
                            }
                        }
                    }
                    IconButton(onClick = { dismissed = true }) { Icon(Icons.Rounded.Close, "Dismiss request") }
                }
            }
        }
        if (job.stage == StudioStage.COMPLETE &&
            job.images.isNotEmpty() &&
            (job.images.size > 1 || job.request.quality in setOf(StudioQuality.PRO, StudioQuality.ULTRA))
        ) {
            TextButton(onClick = { compare = true }, modifier = Modifier.fillMaxWidth().testTag("studio.compareCandidates")) {
                Text(if (job.images.size > 1) "Compare ${job.images.size} returned images" else "Review image locally")
            }
            if (compare) StudioCandidateComparison(job, privateMode, onOpen, onUpdate) { compare = false }
        }
        if (job.stage == StudioStage.COMPLETE && job.images.size < job.request.count) {
            Text(
                "${job.images.size} of ${job.request.count} requested images returned. No additional generation was started.",
                style = MaterialTheme.typography.bodySmall,
                color = colours.onSurfaceVariant
            )
        }
        job.images.forEach { image ->
            key(image.roomId, image.jobId, image.id, privateMode) {
                var receipt by remember { mutableStateOf(false) }
                var history by remember { mutableStateOf(false) }
                var visible by remember { mutableStateOf(!motion) }
                LaunchedEffect(Unit) { visible = true }
                AnimatedVisibility(
                    visible,
                    enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 28 },
                    exit = fadeOut()
                ) {
                    Column(Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
                        val inline = inlineModels?.takeUnless { privateMode || it.session.privateMode }
                        val model = inline?.rows?.get(image.id)
                        val original: @Composable () -> Unit = {
                            Column(Modifier.fillMaxWidth()) {
                                val expanded = selection.expanded(image)
                                StudioImageTarget(
                                    image,
                                    privateMode,
                                    expanded,
                                    onToggle = { selection.toggle(image) },
                                    modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(max = if (model != null) 384.dp else 720.dp)
                                        .aspectRatio(image.width.coerceAtLeast(1).toFloat() / image.height.coerceAtLeast(1))
                                        .clip(RoundedCornerShape(18.dp)).background(colours.surfaceVariant),
                                    edge = 1200
                                )
                                StudioToolbarReveal(expanded) {
                                    StudioImageActions(
                                        image,
                                        onDraft,
                                        onUpdate,
                                        onEditPrompt = { onEditPrompt(image.request) },
                                        onDetails = { receipt = true },
                                        onHistory = { history = true },
                                        privateMode = privateMode,
                                        offerConversion = job.stage == StudioStage.COMPLETE &&
                                            (model == null || model.phase == "failed" || model.phase == "stopped")
                                    ) { close ->
                                        StudioAction(Icons.Rounded.PhotoLibrary, "Open in library") {
                                            close()
                                            onOpen(image)
                                        }
                                    }
                                }
                            }
                        }
                        if (model != null) {
                            key(model.id) {
                                GatewayModelCard(model, inline.session, original) {
                                    StudioPreview(image.path, "Source image", Modifier.fillMaxSize(), edge = 720)
                                }
                            }
                        } else {
                            Row(
                                Modifier.clip(CircleShape).clickable(onClickLabel = "Render details") { receipt = true }
                                    .heightIn(min = 46.dp).padding(horizontal = 2.dp).testTag("studio.receipt"),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(20.dp), tint = colours.primary)
                                Text("Image Studio", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                Text(createdLabel(image.receipt.durationMs), style = MaterialTheme.typography.bodyMedium, color = colours.onSurfaceVariant)
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(17.dp), tint = colours.onSurfaceVariant)
                            }
                            if (image.captionSkipped) StudioCaptionNotice()
                            original()
                        }
                    }
                }
                if (receipt) StudioReceipt(image, privateMode) { receipt = false }
                if (history) {
                    val related = remember(image.id) { versions(image) }
                    StudioVersions(image, related, privateMode, onOpen) { history = false }
                }
            }
        }
    }
}

@Composable
internal fun StudioFavourite(image: StudioImage, modifier: Modifier = Modifier, onUpdate: (StudioImage) -> Unit) {
    val motion = quickMotionEnabled()
    val pulse by animateFloatAsState(
        if (image.favourite) 1f else 0f,
        animationSpec = keyframes {
            durationMillis = if (motion) 290 else 0
            if (image.favourite && motion) 1.24f at 145
        },
        label = "Image favourite"
    )
    IconButton(onClick = { onUpdate(image.copy(favourite = !image.favourite)) }, modifier = modifier.size(48.dp)) {
        Icon(
            if (image.favourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if (image.favourite) "Remove from favourites" else "Add to favourites",
            Modifier.size(22.dp).graphicsLayer {
                scaleX = maxOf(1f, pulse)
                scaleY = scaleX
            },
            tint = if (image.favourite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

internal class InlineImageModels(val session: MeshSession, val rows: Map<String, MeshRecord>)

internal class ImageMeshAction(
    val enabled: Boolean,
    val preparing: String?,
    val cancel: (() -> Unit)? = null,
    val start: (StudioImage) -> Unit
)

internal val LocalImageMeshAction = staticCompositionLocalOf<ImageMeshAction?> { null }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StudioImageActions(
    image: StudioImage,
    onDraft: (StudioForm) -> Unit,
    onUpdate: (StudioImage) -> Unit,
    onEditPrompt: () -> Unit,
    onDetails: () -> Unit,
    onHistory: () -> Unit,
    privateMode: Boolean,
    offerConversion: Boolean = true,
    additionalActions: @Composable ColumnScope.(close: () -> Unit) -> Unit = {}
) {
    val preferences = StudioPreferences.observe()
    var more by remember { mutableStateOf(false) }
    var retry by remember(image.id, preferences.imageEnabled) { mutableStateOf(false) }
    val context = LocalContext.current
    val colours = MaterialTheme.colorScheme
    val convert = LocalImageMeshAction.current?.takeIf {
        offerConversion && !privateMode && preferences.meshEnabled && preferences.imageEnabled
    }
    // Keep the existing 48 dp actions and give the labelled shortcut its own row on narrow screens.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 258.dp + 124.dp * LocalDensity.current.fontScale
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 5.dp).testTag("studio.actions"),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (preferences.imageEnabled) {
                IconButton(onClick = { onDraft(preferences.image.forImage(image, StudioOperation.EDIT, privateMode)) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Edit, "Edit image", Modifier.size(22.dp), tint = colours.onSurfaceVariant)
                }
            }
            StudioExport(image)
            StudioFavourite(image, onUpdate = onUpdate)
            if (preferences.imageEnabled) {
                IconButton(onClick = { retry = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Refresh, "Regenerate", Modifier.size(22.dp), tint = colours.onSurfaceVariant)
                }
            }
            IconButton(onClick = { more = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreHoriz, "More image actions", Modifier.size(22.dp), tint = colours.onSurfaceVariant)
            }
            if (convert != null) {
                val preparing = convert.preparing == image.id
                val cancel = convert.cancel.takeIf { preparing }
                Button(
                    enabled = cancel != null || convert.enabled && !preparing,
                    onClick = { if (cancel != null) cancel() else convert.start(image) },
                    modifier = (if (stacked) Modifier.fillMaxWidth() else Modifier).heightIn(min = 48.dp).testTag("studio.imageToMesh"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (preparing) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.ViewInAr, null, Modifier.size(20.dp))
                    }
                    val label = when {
                        cancel != null -> "Cancel connection"
                        preparing -> "Preparing…"
                        else -> "3D Studio"
                    }
                    Text(label, Modifier.padding(start = 6.dp))
                }
            }
        }
    }
    if (retry) {
        StudioPanel("Regenerate", { retry = false }, privateMode) {
            Text(image.request.prompt, maxLines = 3, overflow = TextOverflow.Ellipsis)
            StudioAction(Icons.Rounded.History, "Original settings") {
                retry = false
                onDraft(image.draft(null))
            }
            StudioAction(Icons.Rounded.AutoAwesome, "Current defaults") {
                retry = false
                onDraft(preferences.image.forImage(image, null, privateMode))
            }
        }
    }
    if (more) {
        val close = { more = false }
        StudioPanel("Image options", close, privateMode) {
            val tripo = LocalTripoImages.current
            if (preferences.meshEnabled && !privateMode && tripo != null && tripo.images.any { it.id == image.id && it.jobId == image.jobId }) {
                StudioAction(Icons.Rounded.ViewInAr, "Create with Tripo 3D") {
                    close()
                    tripo.review(listOf(image))
                }
            }
            val makeMesh = LocalMakeMesh.current
            if (preferences.meshEnabled && !privateMode && makeMesh != null) {
                StudioAction(Icons.Rounded.ViewInAr, "Make 3D") {
                    close()
                    makeMesh(image.path)
                }
            }
            if (preferences.imageEnabled) {
                StudioAction(Icons.Rounded.Edit, "Edit prompt") {
                    close()
                    onEditPrompt()
                }
            }
            StudioAction(Icons.Rounded.ContentCopy, "Copy prompt") {
                val clip = ClipData.newPlainText("Image prompt", image.request.prompt)
                if (privateMode) {
                    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                }
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                close()
            }
            if (preferences.imageEnabled) {
                StudioAction(Icons.Rounded.AutoAwesome, "Create a variation") {
                    close()
                    onDraft(preferences.image.forImage(image, StudioOperation.VARIATION, privateMode))
                }
            }
            StudioAction(Icons.Rounded.History, "Version history") {
                close()
                onHistory()
            }
            StudioAction(Icons.Rounded.Info, "Render details") {
                close()
                onDetails()
            }
            additionalActions(close)
        }
    }
}

@Composable
internal fun StudioAction(icon: ImageVector, title: String, enabled: Boolean = true, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = action, enabled = enabled).heightIn(min = 50.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(22.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioPanel(title: String, onDismiss: () -> Unit, privateMode: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        properties = ModalBottomSheetProperties(securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close $title") }
            }
            content()
        }
    }
}
