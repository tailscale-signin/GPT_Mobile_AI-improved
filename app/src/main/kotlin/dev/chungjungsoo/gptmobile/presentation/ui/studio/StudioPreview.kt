package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class StudioPhoto(val bitmap: Bitmap? = null, val failed: Boolean = false)

private val previewDispatcher = Dispatchers.IO.limitedParallelism(2)

/** Downsample before allocation. ImageDecoder applies the source's EXIF orientation. */
internal fun decodeStudioPhoto(context: Context, source: String, edge: Int): Bitmap {
    val input = when {
        source.startsWith("content://") -> ImageDecoder.createSource(context.contentResolver, Uri.parse(source))
        source.startsWith("file://") -> ImageDecoder.createSource(File(requireNotNull(Uri.parse(source).path)))
        else -> ImageDecoder.createSource(File(source))
    }
    return ImageDecoder.decodeBitmap(input) { decoder, info, _ ->
        val reduction = minOf(1.0, edge.coerceIn(32, 2048).toDouble() / maxOf(info.size.width, info.size.height))
        decoder.setTargetSize(maxOf(1, (info.size.width * reduction).toInt()), maxOf(1, (info.size.height * reduction).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
}

@Composable
internal fun studioPhoto(source: String, edge: Int): StudioPhoto = key(source, edge) {
    val context = LocalContext.current.applicationContext
    val current by produceState(StudioPhoto()) {
        value = try {
            withContext(previewDispatcher) { StudioPhoto(decodeStudioPhoto(context, source, edge)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            StudioPhoto(failed = true)
        }
    }
    current
}

@Composable
internal fun StudioPreview(source: String, description: String, modifier: Modifier = Modifier, edge: Int = 512, scale: ContentScale = ContentScale.Fit) {
    val photo = studioPhoto(source, edge)
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            photo.failed -> Icon(Icons.Rounded.BrokenImage, "Could not load $description")
            photo.bitmap != null -> Image(photo.bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = scale)
            else -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
    }
}
