package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chungjungsoo.gptmobile.studio.mesh.MeshFrames
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun MeshTurntable(file: File, options: MeshOptions) {
    val frames = remember(file) { MeshFrames(file, options.frames, minOf(options.texture, 1024)) }
    val cache = remember(frames) { arrayOfNulls<ImageBitmap>(frames.count) }
    var index by rememberSaveable(file.path) { mutableIntStateOf(0) }
    var playing by rememberSaveable(file.path) { mutableStateOf(false) }
    var shown by remember(frames) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(frames) { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(frames, active, index, playing) {
        if (!active || failed) return@LaunchedEffect
        try {
            val current = index
            val image = cache[current] ?: withContext(Dispatchers.IO) {
                val bytes = frames.read(current)
                val config = BitmapFactory.Options().apply { inSampleSize = frames.sample }
                requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, config)).asImageBitmap()
            }.also { cache[current] = it }
            shown = image
            if (playing) {
                delay(100L)
                index = (current + 1) % frames.count
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
            playing = false
        }
    }
    if (failed) {
        Text("This frame could not be previewed. Save the original ZIP to inspect the sequence.")
        return
    }
    Column(Modifier.testTag("mesh.turntable")) {
        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
            val bitmap = shown
            if (bitmap == null) CircularProgressIndicator() else Image(bitmap, "Turntable frame", Modifier.matchParentSize())
        }
        Slider(
            value = index.toFloat(),
            onValueChange = {
                playing = false
                index = it.roundToInt()
            },
            modifier = Modifier.semantics { contentDescription = "Turntable frame number" },
            steps = frames.count - 2,
            valueRange = 0f..(frames.count - 1).toFloat()
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { playing = !playing }, enabled = shown != null, modifier = Modifier.testTag("mesh.play")) { Text(if (playing) "Pause" else "Play") }
            TextButton(onClick = {
                playing = false
                index = (index + frames.count - 1) % frames.count
            }) { Text("Prev") }
            Text("${index + 1} / ${frames.count}")
            TextButton(onClick = {
                playing = false
                index = (index + 1) % frames.count
            }) { Text("Next") }
        }
    }
}
