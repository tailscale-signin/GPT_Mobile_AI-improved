package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioDeviceVision
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Each stroke packs its diameter relative to the short edge, then normalized x and y pairs.
internal fun writeStudioMask(directory: File, width: Int, height: Int, strokes: List<FloatArray>, subject: Bitmap? = null): String {
    require(width in 1..2048 && height in 1..2048 && (strokes.isNotEmpty() || subject != null))
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val file = File(directory, "${UUID.randomUUID()}.png")
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.BLACK)
        if (subject != null) {
            canvas.drawBitmap(subject, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            strokeCap = Paint.Cap.ROUND
        }
        for (stroke in strokes) {
            require(stroke.size >= 3 && stroke.size % 2 == 1)
            paint.strokeWidth = stroke[0] * minOf(width, height)
            canvas.drawCircle(stroke[1] * width, stroke[2] * height, paint.strokeWidth / 2f, paint)
            for (i in 3 until stroke.size step 2) {
                canvas.drawLine(stroke[i - 2] * width, stroke[i - 1] * height, stroke[i] * width, stroke[i + 1] * height, paint)
            }
        }
        check(directory.isDirectory || directory.mkdirs())
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return file.absolutePath
    } catch (failure: Exception) {
        file.delete()
        throw failure
    } finally {
        bitmap.recycle()
    }
}

@Composable
internal fun StudioBrush(source: String, privateMode: Boolean, onClose: () -> Unit, onSave: (String) -> Unit) = key(source, privateMode) {
    val photo = studioPhoto(source, 2048)
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var brushSize by rememberSaveable { mutableFloatStateOf(0.08f) }
    var strokes by if (privateMode) remember { mutableStateOf(arrayListOf<FloatArray>()) } else rememberSaveable { mutableStateOf(arrayListOf<FloatArray>()) }
    val current = remember { mutableStateListOf<Offset>() }
    val accent = MaterialTheme.colorScheme.primary
    val bitmap = photo.bitmap
    var hasModels by remember { mutableStateOf(false) }
    var showTools by remember { mutableStateOf(false) }
    var tap by remember { mutableStateOf(false) }
    // Save only coordinates for normal conversations. Recreate the matte after rotation.
    var point by if (privateMode) remember { mutableStateOf<FloatArray?>(null) } else rememberSaveable { mutableStateOf<FloatArray?>(null) }
    var subject by remember { mutableStateOf<Bitmap?>(null) }
    var selectionFailed by remember { mutableStateOf(false) }
    val selecting = point != null && subject == null
    val hasSelection = strokes.isNotEmpty() || subject != null
    LaunchedEffect(Unit) { hasModels = withContext(Dispatchers.IO) { StudioDeviceVision.installed(context) } }
    LaunchedEffect(bitmap, point) {
        val xy = point ?: return@LaunchedEffect
        val sourcePhoto = bitmap ?: return@LaunchedEffect
        try {
            subject = StudioDeviceVision.selection(context, sourcePhoto, xy[0], xy[1])
            tap = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            point = null
            selectionFailed = true
            hasModels = withContext(Dispatchers.IO) { StudioDeviceVision.installed(context) }
        }
    }
    if (showTools && bitmap != null) {
        StudioVisionDialog(
            bitmap,
            privateMode,
            onClose = {
                showTools = false
                tap = hasModels
            },
            onRefresh = { hasModels = it }
        )
    }
    val canAdd = strokes.size < 128 && strokes.sumOf { it.size } < 16000
    FadingDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
        )
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Cancel selection") }
                    Text("Paint area", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(
                        onClick = {
                            if (strokes.isNotEmpty()) {
                                strokes = ArrayList(strokes.dropLast(1))
                            } else {
                                point = null
                                subject = null
                            }
                        },
                        enabled = !saving && !selecting && hasSelection
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, "Undo stroke")
                    }
                    TextButton(
                        onClick = {
                            strokes = arrayListOf()
                            point = null
                            subject = null
                            selectionFailed = false
                        },
                        enabled = !saving && !selecting && hasSelection
                    ) { Text("Clear") }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (photo.failed) {
                        Text("Choose this photo again to restore access.")
                    } else if (bitmap == null) {
                        CircularProgressIndicator()
                    } else {
                        val ratio = bitmap.width.toFloat() / bitmap.height
                        val width = minOf(maxWidth, maxHeight * ratio)
                        Box(Modifier.size(width, width / ratio).clipToBounds()) {
                            Image(bitmap.asImageBitmap(), "Photo to edit", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            subject?.let { mask ->
                                Image(
                                    mask.asImageBitmap(),
                                    "Selected subject",
                                    Modifier.fillMaxSize(),
                                    contentScale = ContentScale.FillBounds,
                                    colorFilter = ColorFilter.tint(accent.copy(alpha = 0.65f))
                                )
                            }
                            Box(
                                Modifier.fillMaxSize()
                                    .drawWithContent {
                                        drawContent()
                                        val ink = accent.copy(alpha = 0.65f)
                                        val w = size.width
                                        val h = size.height
                                        for (stroke in strokes) {
                                            val diameter = stroke[0] * minOf(w, h)
                                            drawCircle(ink, diameter / 2f, Offset(stroke[1] * w, stroke[2] * h))
                                            for (i in 3 until stroke.size step 2) {
                                                drawLine(ink, Offset(stroke[i - 2] * w, stroke[i - 1] * h), Offset(stroke[i] * w, stroke[i + 1] * h), diameter, StrokeCap.Round)
                                            }
                                        }
                                        if (current.isNotEmpty()) {
                                            val diameter = brushSize * minOf(w, h)
                                            drawCircle(ink, diameter / 2f, current.first())
                                            for (i in 1 until current.size) drawLine(ink, current[i - 1], current[i], diameter, StrokeCap.Round)
                                        }
                                    }
                                    .pointerInput(brushSize, saving, canAdd, tap, selecting) {
                                        if (saving || selecting) return@pointerInput
                                        if (tap) {
                                            detectTapGestures { offset ->
                                                selectionFailed = false
                                                subject = null
                                                point = floatArrayOf(
                                                    (offset.x / size.width).coerceIn(0f, 1f),
                                                    (offset.y / size.height).coerceIn(0f, 1f)
                                                )
                                            }
                                            return@pointerInput
                                        }
                                        if (!canAdd) return@pointerInput
                                        awaitEachGesture {
                                            val first = awaitFirstDown()
                                            first.consume()
                                            current.clear()
                                            current.add(first.position)
                                            try {
                                                val complete = drag(first.id) { change ->
                                                    change.consume()
                                                    if (current.size < 1024 && (current.last() - change.position).getDistanceSquared() > 4f) current.add(change.position)
                                                }
                                                if (complete) {
                                                    val stroke = FloatArray(1 + 2 * current.size)
                                                    stroke[0] = brushSize
                                                    current.forEachIndexed { i, point ->
                                                        stroke[i * 2 + 1] = (point.x / size.width).coerceIn(0f, 1f)
                                                        stroke[i * 2 + 2] = (point.y / size.height).coerceIn(0f, 1f)
                                                    }
                                                    strokes = ArrayList(strokes).apply { add(stroke) }
                                                }
                                            } finally {
                                                current.clear()
                                            }
                                        }
                                    }
                            )
                        }
                    }
                }
                Text(
                    when {
                        selecting -> "Finding the subject on this device…"
                        selectionFailed -> "Couldn’t isolate this subject. Try another point or use the brush."
                        tap -> "Tap an object to select it. Paint to add details."
                        error -> "Couldn’t save the selection. Check available storage."
                        !canAdd -> "Stroke limit reached. Undo a stroke or use the selection."
                        else -> "Paint over what you want to change."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            selectionFailed = false
                            if (hasModels) tap = !tap else showTools = true
                        },
                        modifier = Modifier.testTag("studio.vision.tap"),
                        enabled = !saving && !selecting && bitmap != null
                    ) { Text(if (tap) "Use brush" else "Select object") }
                    Slider(brushSize, { brushSize = it }, Modifier.weight(1f), enabled = !tap && !selecting, valueRange = 0.01f..0.3f)
                    Button(
                        enabled = !saving && !selecting && hasSelection && bitmap != null,
                        onClick = {
                            val original = bitmap ?: return@Button
                            saving = true
                            scope.launch {
                                var pending: File? = null
                                try {
                                    val path = withContext(Dispatchers.IO) {
                                        writeStudioMask(File(context.cacheDir, "studio-masks"), original.width, original.height, strokes, subject)
                                            .also { pending = File(it) }
                                    }
                                    onSave(path)
                                    pending = null
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = true
                                } finally {
                                    pending?.let { file -> withContext(NonCancellable + Dispatchers.IO) { file.delete() } }
                                    saving = false
                                }
                            }
                        }
                    ) { Text("Apply") }
                }
            }
        }
    }
}
