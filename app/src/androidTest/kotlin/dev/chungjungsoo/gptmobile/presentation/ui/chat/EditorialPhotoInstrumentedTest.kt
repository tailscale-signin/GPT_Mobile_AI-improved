package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Sample the hero itself so a working thumbnail or a successful decode cannot pass this check. */
class EditorialPhotoInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tallPhotosKeepTheTopAndBottomOfTheSourceInTheInlineFrame() {
        val hit = PhotoHit(
            "Tall lighthouse",
            page = "https://example.org/lighthouse",
            creator = "Sam",
            license = "CC0",
            licenseUrl = "",
            provider = "Archive",
            previewWidth = 240,
            previewHeight = 480
        )
        val bitmap = Bitmap.createBitmap(240, 480, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint()
        canvas.drawColor(Color.BLACK)
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, 240f, 64f, paint)
        paint.color = Color.BLUE
        canvas.drawRect(0f, 416f, 240f, 480f, paint)
        compose.setContent {
            MaterialTheme {
                AnswerPhotoRow(PhotoGroup("Lighthouse", listOf(hit)), false, Modifier.width(280.dp), editorial = true) { bitmap }
            }
        }
        val photo = compose.onNodeWithContentDescription(hit.title, useUnmergedTree = true)
        photo.assertIsDisplayed()
        val frame = photo.captureToImage().asAndroidBitmap()
        assertTrue(frame.height > frame.width)
        assertTrue(Color.red(frame.getPixel(frame.width / 2, frame.height / 16)) > 230)
        assertTrue(Color.blue(frame.getPixel(frame.width / 2, frame.height * 15 / 16)) > 230)
        compose.onNodeWithText("Sam · Archive").assertIsDisplayed()
    }

    @Test fun swipingChangesTheVisiblePixelsAndCreditTogether() {
        val first = PhotoHit("Lake", page = "https://example.org/lake", creator = "Lou", license = "CC0", licenseUrl = "", provider = "Archive")
        val second = first.copy(title = "Forest", page = "https://example.org/forest", creator = "Sam")
        val group = PhotoGroup("Landscapes", listOf(first, second))
        val blue = Bitmap.createBitmap(165, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val green = Bitmap.createBitmap(165, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        compose.setContent {
            MaterialTheme {
                AnswerPhotoRow(group, showTitle = false, modifier = Modifier.width(280.dp).testTag("gallery"), editorial = true) {
                    if (it == first) blue else green
                }
            }
        }
        val gallery = compose.onNodeWithTag("gallery")
        fun hero(): Int {
            val pixels = gallery.captureToImage().asAndroidBitmap()
            return pixels.getPixel(pixels.width / 2, pixels.width / 4)
        }
        compose.onNodeWithText("1 of 2 · Lou · Archive").assertIsDisplayed()
        assertTrue(Color.blue(hero()) > 230 && Color.green(hero()) < 25)
        gallery.performTouchInput { swipe(Offset(width * 0.9f, width / 4f), Offset(width * 0.1f, width / 4f)) }
        compose.waitForIdle()
        compose.onNodeWithText("2 of 2 · Sam · Archive").assertIsDisplayed()
        assertTrue(Color.green(hero()) > 230 && Color.blue(hero()) < 25)
    }
}
