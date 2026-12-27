package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class RasterResult(val bitmap: Bitmap?)

@Composable
internal fun LegacyImagePreview(image: LegacyImageProjection.Image) {
    val result by key(image) {
        produceState<RasterResult?>(null) {
            value = withContext(Dispatchers.Default) { RasterResult(image.xml?.let(LegacySvgRaster::render)) }
        }
    }
    val bitmap = result?.bitmap
    when {
        result == null -> Text(LegacyImageProjection.PENDING)
        bitmap != null -> Image(
            bitmap.asImageBitmap(),
            image.label,
            Modifier.fillMaxWidth().aspectRatio((bitmap.width.toFloat() / bitmap.height).coerceIn(0.55f, 4f)).clip(RoundedCornerShape(18.dp))
        )
        else -> Column {
            Text(LegacyImageProjection.UNAVAILABLE, style = MaterialTheme.typography.bodyMedium)
            val draft = LocalChartQuestion.current
            if (draft != null && StudioPreferences.observe().imageEnabled) {
                TextButton(onClick = { draft("/image Recreate the illustration from the previous answer.") }) {
                    Text("Draft image request")
                }
            }
        }
    }
}
