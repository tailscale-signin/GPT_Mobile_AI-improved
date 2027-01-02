package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.photos.PhotoDeliveryTrace
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.data.photos.loadPhotoPreview
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioZoom
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A photo that has left the phone loads again when its row is on screen. Links still require a separate tap. */
@Composable
internal fun FreePhotoGallery(
    groups: List<PhotoGroup>,
    modifier: Modifier = Modifier,
    loadViewer: (suspend (PhotoHit) -> Bitmap?)? = null,
    loadPreview: suspend (PhotoHit) -> Bitmap? = { loadPhotoPreview(it) }
) {
    var selectedPage by rememberSaveable { mutableStateOf<String?>(null) }
    val rows = remember(groups) { groups.filter { it.photos.isNotEmpty() } }
    if (rows.isEmpty()) return
    DisableSelection {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            rows.forEach { group ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(group.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    val single = rows.size == 1 && group.photos.size == 1
                    val frame = if (single) ChatPhotoFrame.forPhoto(group.photos.first(), LocalDensity.current.density, true, 1.55f, 340f) else null
                    LazyRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = if (single) Arrangement.Center else Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(group.photos) { index, hit ->
                            Column(
                                Modifier.widthIn(max = frame?.maxWidthDp?.dp ?: 340.dp)
                                    .fillParentMaxWidth(if (group.photos.size == 1) 1f else 0.8f)
                                    .clip(MaterialTheme.shapes.large)
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .clickable(role = Role.Button, onClickLabel = "View photo ${index + 1} of ${group.photos.size}") {
                                        selectedPage = hit.page
                                    }
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().aspectRatio(frame?.aspect ?: 1.55f).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center
                                ) {
                                    PhotoPreview(hit, if (single) loadViewer ?: loadPreview else loadPreview, surface = "gallery") { bitmap ->
                                        Image(bitmap, null, Modifier.fillMaxSize(), contentScale = if (single) ContentScale.Fit else ContentScale.Crop, filterQuality = FilterQuality.Medium)
                                    }
                                }
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(hit.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOf(hit.creator, hit.provider, hit.license).filter { it.isNotBlank() }.joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (rows.any { group -> group.photos.any { it.provider.contains("Openverse", ignoreCase = true) } }) {
                Text(
                    "Made using Openverse. Not endorsed or certified by Openverse.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        // An arriving row must not dismiss a viewer already open on an earlier result.
        val group = rows.firstOrNull { row -> row.photos.any { it.page == selectedPage } }
        if (group != null) {
            PhotoViewer(group, group.photos.indexOfFirst { it.page == selectedPage }, loadViewer ?: loadPreview) {
                selectedPage = null
            }
        }
    }
}

/**
 * One row inside a written answer. The text beside it already introduces the subject, so the row shows the
 * pictures and where each came from. The full page title and link are in the viewer.
 */
@Composable
internal fun AnswerPhotoRow(
    group: PhotoGroup,
    showTitle: Boolean,
    modifier: Modifier = Modifier,
    editorial: Boolean = false,
    loadThumbnail: (suspend (PhotoHit) -> Bitmap?)? = null,
    loadPreview: suspend (PhotoHit) -> Bitmap? = { loadPhotoPreview(it) }
) {
    var selectedPage by rememberSaveable { mutableStateOf<String?>(null) }
    if (group.photos.isEmpty()) return
    val one = group.photos.size == 1
    DisableSelection {
        Column(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (showTitle && !editorial) Text(group.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            if (editorial) {
                EditorialGallery(group, loadPreview, loadThumbnail ?: loadPreview) { selectedPage = it.page }
            } else {
                val frame = if (one) ChatPhotoFrame.forPhoto(group.photos.first(), LocalDensity.current.density, true, 1.5f, 420f) else null
                LazyRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = if (one) Arrangement.Center else Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(group.photos) { index, hit ->
                        // A partly visible next photo shows that the row scrolls.
                        Column(Modifier.widthIn(max = frame?.maxWidthDp?.dp ?: 260.dp).fillParentMaxWidth(if (one) 1f else 0.62f)) {
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(frame?.aspect ?: 4f / 3f)
                                    .clip(MaterialTheme.shapes.large)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .clickable(role = Role.Button, onClickLabel = "View photo ${index + 1} of ${group.photos.size}") { selectedPage = hit.page },
                                contentAlignment = Alignment.Center
                            ) {
                                PhotoPreview(hit, loadPreview, surface = "inline") { bitmap ->
                                    Image(bitmap, hit.title, Modifier.fillMaxSize(), contentScale = if (one) ContentScale.Fit else ContentScale.Crop, filterQuality = FilterQuality.Medium)
                                }
                            }
                            if (!hit.provider.equals("Brave Images", ignoreCase = true)) {
                                Text(
                                    hit.creator.removePrefix("www.").ifBlank { hit.provider },
                                    Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
        val start = group.photos.indexOfFirst { it.page == selectedPage }
        if (start >= 0) PhotoViewer(group, start, loadPreview) { selectedPage = null }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.EditorialGallery(
    group: PhotoGroup,
    load: suspend (PhotoHit) -> Bitmap?,
    loadThumbnail: suspend (PhotoHit) -> Bitmap?,
    open: (PhotoHit) -> Unit
) {
    val photos = group.photos
    val portrait = Regex("(?i)\\b(?:portrait|headshot|close[- ]up)\\b").containsMatchIn(group.title)
    val frame = ChatPhotoFrame.forPhoto(photos.first(), LocalDensity.current.density, photos.size == 1, if (portrait) 1f else 1.65f, 520f)
    val pager = rememberPagerState { photos.size }
    val scope = rememberCoroutineScope()
    HorizontalPager(
        state = pager,
        modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = frame.maxWidthDp.dp).fillMaxWidth()
    ) { index ->
        val hit = photos[index]
        Box(
            Modifier.fillMaxWidth().aspectRatio(frame.aspect).clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.Button, onClickLabel = "Enlarge photo") { open(hit) },
            contentAlignment = Alignment.Center
        ) {
            PhotoPreview(hit, load, surface = "editorial_hero") { bitmap ->
                Image(bitmap, hit.title, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
            }
        }
    }
    val current = photos[pager.currentPage.coerceIn(photos.indices)]
    if (current.title.isNotBlank() && current.title != current.creator && !current.title.equals(group.title, ignoreCase = true)) {
        var full by remember(current.page) { mutableStateOf(false) }
        var truncated by remember(current.page) { mutableStateOf(false) }
        val caption = current.title.trim()
        Text(
            caption,
            modifier = if (truncated || full) Modifier.clickable(onClickLabel = if (full) "Collapse caption" else "Read full caption") { full = !full } else Modifier,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
            maxLines = if (full) Int.MAX_VALUE else 2,
            onTextLayout = { if (!full) truncated = it.hasVisualOverflow },
            overflow = TextOverflow.Ellipsis
        )
    }
    val byline = buildList {
        if (photos.size > 1) add("${pager.currentPage + 1} of ${photos.size}")
        // The full-screen viewer keeps the publisher, source and rights information.
        if (!current.provider.equals("Brave Images", ignoreCase = true)) {
            add(current.creator.removePrefix("www."))
            add(current.provider)
        }
    }.filter { it.isNotBlank() }.distinct().joinToString(" · ")
    if (byline.isNotEmpty()) {
        Text(
            byline,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
    if (photos.size > 1) {
        val strip = rememberLazyListState()
        LaunchedEffect(pager.settledPage) {
            strip.scrollToItem(pager.settledPage.coerceIn(photos.indices))
        }
        LazyRow(Modifier.fillMaxWidth(), state = strip, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(photos) { index, hit ->
                val color = if (index == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh
                Box(
                    Modifier.width(84.dp).aspectRatio(1.4f).semantics { selected = index == pager.currentPage }.clip(MaterialTheme.shapes.medium).background(color).padding(2.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.Button, onClickLabel = "Show photo ${index + 1} of ${photos.size}") {
                            scope.launch { pager.animateScrollToPage(index) }
                        }
                ) {
                    PhotoPreview(hit, loadThumbnail, surface = "thumbnail") { bitmap ->
                        EditorialPhoto(bitmap, hit.title, 1.4f)
                    }
                }
            }
        }
    }
}

/** Locate a single face locally. Group shots and uncertain detections keep their full frame. */
private fun portraitAlignment(bitmap: Bitmap, targetRatio: Float): Alignment? {
    if (bitmap.width < 32 || bitmap.height < 32 || bitmap.isRecycled) return null
    val scale = minOf(1f, 320f / maxOf(bitmap.width, bitmap.height))
    val width = (bitmap.width * scale).toInt() and -2
    val height = (bitmap.height * scale).toInt()
    if (minOf(width, height) < 32) return null
    val preview = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
    try {
        android.graphics.Canvas(preview).drawBitmap(bitmap, null, android.graphics.Rect(0, 0, width, height), null)
        val faces = arrayOfNulls<android.media.FaceDetector.Face>(2)
        if (android.media.FaceDetector(width, height, 2).findFaces(preview, faces) != 1) return null
        val face = faces.first() ?: return null
        if (face.confidence() < 0.5f) return null
        val eyes = android.graphics.PointF()
        face.getMidPoint(eyes)
        val visibleWidth = minOf(width.toFloat(), height * targetRatio)
        val visibleHeight = minOf(height.toFloat(), width / targetRatio)
        if (face.eyesDistance() * 3.6f > minOf(visibleWidth, visibleHeight)) return null
        fun bias(offset: Float, overflow: Float): Float =
            if (overflow < 1f) 0f else (offset / overflow).coerceIn(0f, 1f) * 2f - 1f
        return androidx.compose.ui.BiasAbsoluteAlignment(
            bias(eyes.x - visibleWidth * 0.5f, width - visibleWidth),
            bias(eyes.y - visibleHeight * 0.4f, height - visibleHeight)
        )
    } catch (_: RuntimeException) {
        return null
    } catch (_: LinkageError) {
        return null
    } finally {
        preview.recycle()
    }
}

@Composable
private fun EditorialPhoto(bitmap: ImageBitmap, title: String, ratio: Float) {
    key(bitmap, ratio) {
        val focus by produceState<Alignment?>(null) {
            value = withContext(Dispatchers.Default) { portraitAlignment(bitmap.asAndroidBitmap(), ratio) }
        }
        Image(
            bitmap,
            title,
            Modifier.fillMaxSize(),
            alignment = focus ?: Alignment.Center,
            contentScale = if (focus == null) ContentScale.Fit else ContentScale.Crop
        )
    }
}

private data class PreviewResult(val bitmap: ImageBitmap?)

@Composable
private fun PhotoPreview(hit: PhotoHit, loadPreview: suspend (PhotoHit) -> Bitmap?, surface: String, content: @Composable (ImageBitmap) -> Unit) {
    key(hit) {
        var attempt by remember { mutableStateOf(0) }
        val run = LocalEditorialRun.current
        // A run or retry owns its decoded state, render identity and draw evidence.
        key(surface, run, attempt) {
            val previewKey = PhotoDeliveryTrace.key(hit.previewId) ?: "unknown"
            val render = remember { java.util.UUID.randomUUID().toString() }
            val trace = "surface=$surface · preview=$previewKey · attempt=$attempt · render=$render" + run?.let { " · run=$it" }.orEmpty()
            val delivery = remember {
                PhotoDeliveryObservation { event -> AppLogRecorder.record("PHOTO_UI", "$event · $trace") }
            }
            val preview by produceState<PreviewResult?>(null) {
                value = null
                val bitmap = try {
                    loadPreview(hit)?.asImageBitmap()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                val event = if (bitmap == null) "PREVIEW_UNAVAILABLE" else "PREVIEW_DECODED"
                AppLogRecorder.record("PHOTO_UI", "$event · $trace")
                value = PreviewResult(bitmap)
            }
            val result = preview
            when {
                result == null -> CircularProgressIndicator()
                result.bitmap == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Photo unavailable", style = MaterialTheme.typography.bodyMedium)
                    if (surface != "thumbnail" && attempt < 2) {
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                    }
                }
                else -> Box(
                    Modifier.fillMaxSize()
                        .onGloballyPositioned { coordinates ->
                            if (coordinates.isAttached) {
                                val clipped = coordinates.boundsInWindow()
                                delivery.positioned(coordinates.size.width, coordinates.size.height, clipped.width, clipped.height)
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            if (size.width > 0f && size.height > 0f) delivery.drawn()
                        }
                ) {
                    content(result.bitmap)
                }
            }
        }
    }
}

@Composable
private fun PhotoViewer(group: PhotoGroup, start: Int, loadPreview: suspend (PhotoHit) -> Bitmap?, onClose: () -> Unit) {
    val pager = rememberPagerState(initialPage = start) { group.photos.size }
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close photo viewer") }
                    Text(group.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (group.photos.size > 1) {
                        IconButton(
                            onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } },
                            enabled = pager.currentPage > 0
                        ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous photo") }
                        Text("${pager.currentPage + 1} / ${group.photos.size}", style = MaterialTheme.typography.labelLarge)
                        IconButton(
                            onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                            enabled = pager.currentPage < group.photos.lastIndex
                        ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next photo") }
                    }
                }
                HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { index ->
                    val hit = group.photos[index]
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        PhotoPreview(hit, loadPreview, surface = "viewer") { bitmap -> ZoomablePhoto(bitmap, hit.title) }
                    }
                }
                val current = group.photos[pager.currentPage.coerceIn(group.photos.indices)]
                key(current.page) { PhotoCredit(current, uri) }
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(bitmap: ImageBitmap, title: String) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(bitmap) { mutableStateOf(StudioZoom()) }
    val source = IntSize(bitmap.width, bitmap.height)
    val transform = rememberTransformableState { centroid, scale, delta, _ ->
        zoom = zoom.transform(size, source, scale, centroid, delta)
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            bitmap,
            title,
            Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .onSizeChanged {
                    size = it
                    zoom = StudioZoom()
                }
                // One-finger drags page through results until zoom gives the image room to pan.
                .transformable(state = transform, canPan = { zoom.scale > 1f })
                .pointerInput(source) {
                    detectTapGestures(
                        onDoubleTap = { focus ->
                            zoom = if (zoom.scale == 1f) zoom.transform(size, source, 2.5f, focus) else StudioZoom()
                        }
                    )
                }
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.pan.x
                    translationY = zoom.pan.y
                },
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.Medium
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { zoom = zoom.transform(size, source, (zoom.scale - 0.5f) / zoom.scale) }, enabled = zoom.scale > 1f) {
                Icon(Icons.Rounded.Remove, "Zoom out")
            }
            TextButton(onClick = { zoom = StudioZoom() }) { Text("${(zoom.scale * 100).roundToInt()}%") }
            IconButton(onClick = { zoom = zoom.transform(size, source, (zoom.scale + 0.5f) / zoom.scale) }, enabled = zoom.scale < 6f) {
                Icon(Icons.Rounded.Add, "Zoom in")
            }
        }
    }
}

@Composable
private fun PhotoCredit(hit: PhotoHit, uri: UriHandler) {
    val source = remember(hit.page) { SearchUrlIdentity.parse(hit.page)?.navigationUrl }
    val license = remember(hit.licenseUrl) { SearchUrlIdentity.parse(hit.licenseUrl)?.navigationUrl }
    var failed by remember(hit) { mutableStateOf(false) }
    fun open(url: String) {
        failed = runCatching { uri.openUri(url) }.isFailure
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 168.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(hit.title, style = MaterialTheme.typography.titleMedium)
        val dimensions = if (hit.previewWidth in 48..8192 && hit.previewHeight in 48..8192) {
            "${hit.previewWidth} × ${hit.previewHeight} px"
        } else {
            ""
        }
        Text(listOf(hit.creator, hit.provider, dimensions).filter { it.isNotBlank() }.distinct().joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.weight(1f)) {
                if (license != null && license != source) {
                    TextButton(onClick = { open(license) }) { Text(hit.license.ifBlank { "License" }) }
                } else {
                    Text(hit.license.ifBlank { "Check usage rights at source" }, style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = { source?.let(::open) }, enabled = source != null) {
                Text("Open source")
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.padding(start = 6.dp))
            }
        }
        if (failed) Text("Unable to open this link.", color = MaterialTheme.colorScheme.error)
    }
}
