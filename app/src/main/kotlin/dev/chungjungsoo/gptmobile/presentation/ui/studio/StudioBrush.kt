package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Each stroke packs its diameter relative to the short edge, then normalized x and y pairs.
internal fun writeStudioMask(directory: File, width: Int, height: Int, strokes: List<FloatArray>): String {
    require(width in 1..2048 && height in 1..2048 && strokes.isNotEmpty())
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val file = File(directory, "${UUID.randomUUID()}.png")
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.BLACK)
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
internal fun StudioBrush(source: String, privateMode: Boolean, onClose: () -> Unit, onSave: (String) -> Unit) {
    val photo = studioPhoto(source, 2048)
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var brushSize by rememberSaveable { mutableFloatStateOf(0.08f) }
    var strokes by if (privateMode) remember { mutableStateOf(arrayListOf<FloatArray>()) } else rememberSaveable { mutableStateOf(arrayListOf<FloatArray>()) }
    val current = remember { mutableStateListOf<Offset>() }
    val accent = MaterialTheme.colorScheme.primary
    val canAdd = strokes.size < 128 && strokes.sumOf { it.size } < 16000
    FadingDialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Cancel selection") }
                    Text("Paint area", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { strokes = ArrayList(strokes.dropLast(1)) }, enabled = !saving && strokes.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, "Undo stroke")
                    }
                    TextButton(onClick = { strokes = arrayListOf() }, enabled = !saving && strokes.isNotEmpty()) { Text("Clear") }
                }
                val bitmap = photo.bitmap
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
                                    .pointerInput(brushSize, saving, canAdd) {
                                        if (saving || !canAdd) return@pointerInput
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
                        error -> "Couldn’t save the selection. Check available storage."
                        !canAdd -> "Stroke limit reached. Undo a stroke or use the selection."
                        else -> "Paint over what you want to change."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Brush", style = MaterialTheme.typography.labelLarge)
                    Slider(brushSize, { brushSize = it }, Modifier.weight(1f), valueRange = 0.01f..0.3f)
                    Button(
                        enabled = !saving && strokes.isNotEmpty() && bitmap != null,
                        onClick = {
                            val original = bitmap ?: return@Button
                            saving = true
                            scope.launch {
                                try {
                                    val path = withContext(Dispatchers.IO) {
                                        writeStudioMask(File(context.cacheDir, "studio-masks"), original.width, original.height, strokes)
                                    }
                                    onSave(path)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = true
                                } finally {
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
