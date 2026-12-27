package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioPhoto
import dev.chungjungsoo.gptmobile.presentation.ui.studio.decodeStudioPhoto
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val chatImageDispatcher = Dispatchers.IO.limitedParallelism(2)

/** Resolve only app-owned chat media. A restored path is not authority to read another private file. */
internal fun readableChatImage(context: Context, path: String): File? {
    if (path.isBlank()) return null
    val file = File(path)
    if (!file.isAbsolute || !file.isFile) return null
    val image = file.canonicalFile
    val files = context.filesDir.canonicalFile
    val cache = context.cacheDir.canonicalFile
    return image.takeIf {
        image.parentFile == File(files, "attachments") ||
            image.toPath().startsWith(File(files, "share-inbox").toPath()) ||
            image.parentFile == File(cache, "chat-private") ||
            (image.parentFile == cache && image.name.startsWith("chat-upload-"))
    }
}

internal suspend fun loadChatPhoto(context: Context, attachment: ChatAttachment, edge: Int): StudioPhoto = withContext(chatImageDispatcher) {
    // Cache files can disappear at any time. A historical photo remains usable from the owned original.
    val paths = if (edge >= 2048) {
        listOf(attachment.localFilePath, attachment.preparedFilePath)
    } else {
        listOf(attachment.preparedFilePath, attachment.localFilePath)
    }
    for (path in paths.distinct()) {
        try {
            val source = readableChatImage(context, path) ?: continue
            return@withContext StudioPhoto(decodeStudioPhoto(context, source.path, edge))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A second, independently owned rendition may still be readable.
        }
    }
    StudioPhoto(failed = true)
}

@Composable
internal fun ChatPhotoPreview(
    attachment: ChatAttachment,
    description: String,
    modifier: Modifier,
    edge: Int = 256,
    scale: ContentScale = ContentScale.Fit
) {
    val context = LocalContext.current.applicationContext
    key(attachment.localFilePath, attachment.preparedFilePath, edge) {
        val state by produceState(StudioPhoto()) { value = loadChatPhoto(context, attachment, edge) }
        val bitmap = state.bitmap
        val alpha by animateFloatAsState(if (bitmap == null) 0f else 1f, tween(190), label = "Photo preview")
        Box(
            modifier.background(Color.Black.copy(alpha = .25f)).semantics {
                contentDescription = if (state.failed) "$description unavailable" else description
            },
            contentAlignment = Alignment.Center
        ) {
            when {
                bitmap != null -> Image(
                    bitmap.asImageBitmap(),
                    null,
                    Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }.testTag("chat_photo_pixels"),
                    contentScale = scale
                )
                state.failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.BrokenImage, null, tint = Color.White)
                    Text("Unavailable", color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
                else -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
internal fun ChatPhotoGrid(photos: List<ChatAttachment>, modifier: Modifier = Modifier) {
    if (photos.isEmpty()) return
    var opened by remember(photos) { mutableIntStateOf(-1) }
    val actions = LocalChatPhotoActions.current
    Column(modifier.clip(RoundedCornerShape(20.dp)), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val count = minOf(4, photos.size)
        val rows = if (count > 2) 2 else 1
        repeat(rows) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                val cells = if (row == 1 && count == 3) 1 else minOf(2, count)
                repeat(cells) { cell ->
                    val index = row * 2 + cell
                    val photo = photos[index]
                    val ratio = when {
                        count == 1 -> ((photo.width ?: 4).toFloat() / (photo.height ?: 3).coerceAtLeast(1)).coerceIn(.7f, 2.1f)
                        cells == 1 -> 2f
                        else -> 1f
                    }
                    val label = "Photo ${index + 1} of ${photos.size}"
                    Box(
                        Modifier.weight(1f).heightIn(max = 340.dp).aspectRatio(ratio)
                            .testTag("chat_photo_$index")
                            .clickable(role = Role.Button, onClickLabel = "Open photo") { opened = index },
                        contentAlignment = Alignment.Center
                    ) {
                        ChatPhotoPreview(
                            photo,
                            label,
                            Modifier.fillMaxSize(),
                            edge = if (count == 1) 896 else 448,
                            scale = if (count == 1) ContentScale.Fit else ContentScale.Crop
                        )
                        if (index == 3 && photos.size > 4) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
                                Text("+${photos.size - 4}", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                            }
                        }
                    }
                }
            }
        }
    }
    if (opened in photos.indices) {
        ChatPhotoViewer(photos, opened, { opened = -1 }, "Use photo again", actions?.reuse)
    }
}

@Composable
internal fun ChatPhotoViewer(
    photos: List<ChatAttachment>,
    initial: Int,
    close: () -> Unit,
    actionLabel: String,
    action: ((ChatAttachment) -> Unit)?
) {
    if (initial !in photos.indices) return
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(initialPage = initial) { photos.size }
        val scope = rememberCoroutineScope()
        val active = photos.getOrNull(pager.currentPage) ?: return@Dialog
        var zoom by remember(active) { mutableFloatStateOf(1f) }
        var offset by remember(active) { mutableStateOf(Offset.Zero) }
        fun toggleZoom() {
            zoom = if (zoom > 1f) 1f else 2.5f
            offset = Offset.Zero
        }
        Column(
            Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(12.dp).testTag("chat_photo_viewer"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 6.dp)) {
                    Text(active.resolvedDisplayName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append("${pager.currentPage + 1} of ${photos.size}")
                            if (active.width != null && active.height != null) append("  ·  ${active.width} × ${active.height} px")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.LightGray
                    )
                }
                IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Close photo", tint = Color.White) }
            }
            HorizontalPager(
                state = pager,
                userScrollEnabled = zoom <= 1f,
                modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().testTag("photo_gallery")
            ) { page ->
                var size by remember { mutableStateOf(IntSize.Zero) }
                val transform = rememberTransformableState { centroid, change, pan, _ ->
                    if (page == pager.currentPage) {
                        val next = (zoom * change).coerceIn(1f, 5f)
                        val centre = Offset(size.width / 2f, size.height / 2f)
                        val anchor = if (centroid.isSpecified) centroid - centre else Offset.Zero
                        val movement = (offset - anchor) * (next / zoom) + anchor + pan
                        val width = (active.width ?: size.width).coerceAtLeast(1)
                        val height = (active.height ?: size.height).coerceAtLeast(1)
                        val fit = minOf(size.width.toFloat() / width, size.height.toFloat() / height)
                        val x = ((width * fit * next - size.width) / 2).coerceAtLeast(0f)
                        val y = ((height * fit * next - size.height) / 2).coerceAtLeast(0f)
                        offset = Offset(movement.x.coerceIn(-x, x), movement.y.coerceIn(-y, y))
                        zoom = next
                    }
                }
                Box(
                    Modifier.fillMaxSize().onSizeChanged { size = it }
                        .transformable(state = transform, canPan = { zoom > 1f })
                        .pointerInput(active) { detectTapGestures(onDoubleTap = { toggleZoom() }) }
                ) {
                    ChatPhotoPreview(
                        photos[page],
                        "Photo ${page + 1} of ${photos.size}",
                        Modifier.fillMaxSize().graphicsLayer {
                            if (page == pager.currentPage) {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = offset.x
                                translationY = offset.y
                            }
                        },
                        edge = 2048
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                if (photos.size > 1) {
                    IconButton(
                        onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } },
                        enabled = pager.currentPage > 0 && !pager.isScrollInProgress
                    ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous photo", tint = if (pager.currentPage > 0) Color.White else Color.Gray) }
                }
                IconButton(onClick = ::toggleZoom) {
                    if (zoom > 1f) Icon(Icons.Rounded.ZoomOut, "Reset zoom", tint = Color.White) else Icon(Icons.Rounded.ZoomIn, "Zoom in", tint = Color.White)
                }
                if (action != null) {
                    Button(onClick = {
                        close()
                        action(active)
                    }, enabled = !pager.isScrollInProgress, modifier = Modifier.weight(1f, fill = false)) {
                        Text(actionLabel)
                    }
                }
                if (photos.size > 1) {
                    IconButton(
                        onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                        enabled = pager.currentPage < photos.lastIndex && !pager.isScrollInProgress
                    ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next photo", tint = if (pager.currentPage < photos.lastIndex) Color.White else Color.Gray) }
                }
            }
        }
    }
}
