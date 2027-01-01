package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36])
class FreePhotoGalleryTest {
    @get:Rule val compose = createComposeRule(effectContext = StandardTestDispatcher())

    private val paris = PhotoHit(
        title = "Seine at dusk",
        page = "https://example.org/paris",
        creator = "Lou",
        license = "CC BY",
        licenseUrl = "https://creativecommons.org/licenses/by/4.0/",
        provider = "WordPress via Openverse"
    )
    private val coast = paris.copy(title = "Sea cliffs", page = "https://example.org/normandy", creator = "Sam")
    private var groups by mutableStateOf(listOf(PhotoGroup("France", listOf(paris, coast))))
    private val opened = mutableListOf<String>()

    private fun render(available: Boolean = true) {
        val bitmap = if (available) Bitmap.createBitmap(32, 20, Bitmap.Config.ARGB_8888) else null
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                MaterialTheme { FreePhotoGallery(groups, loadPreview = { bitmap }) }
            }
        }
    }

    @Test
    fun decodedPreviewNeedsBothDrawAndClippedViewportBounds() {
        val events = mutableListOf<String>()
        val delivery = PhotoDeliveryObservation { events += it }
        delivery.positioned(100, 100, 0f, 0f)
        delivery.drawn()
        delivery.positioned(100, 100, 20f, 100f)
        assertEquals(listOf("PREVIEW_PLACED", "PREVIEW_DRAWN"), events)
        delivery.positioned(100, 100, 100f, 60f)
        delivery.positioned(100, 100, 100f, 100f)
        delivery.drawn()
        assertEquals(listOf("PREVIEW_PLACED", "PREVIEW_DRAWN", "PREVIEW_DRAWN_IN_VIEWPORT"), events)
    }

    @Test
    fun placementAloneDoesNotCountAsVisualDelivery() {
        val events = mutableListOf<String>()
        val delivery = PhotoDeliveryObservation { events += it }
        delivery.positioned(120, 100, 120f, 100f)
        assertEquals(listOf("PREVIEW_PLACED"), events)
        delivery.drawn()
        assertEquals(listOf("PREVIEW_PLACED", "PREVIEW_DRAWN", "PREVIEW_DRAWN_IN_VIEWPORT"), events)
    }

    @Test
    fun galleryOpensInPlaceAndOnlyExplicitLinkTapsLeaveChat() {
        render()
        compose.onNodeWithText("France").assertIsDisplayed()
        compose.onNodeWithText("Made using Openverse.", substring = true).assertIsDisplayed()
        compose.onNodeWithText(paris.title).performClick()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        assertEquals(emptyList<String>(), opened)
        compose.onNodeWithText("CC BY").performClick()
        compose.onNodeWithText("Open source").performClick()
        assertEquals(listOf(paris.licenseUrl, paris.page), opened)
        compose.onNodeWithContentDescription("Close photo viewer").performClick()
        compose.onNodeWithText("1 / 2").assertDoesNotExist()
    }

    @Test
    fun zoomCanResetAndSwipeSurvivesMoreResults() {
        render()
        compose.onNodeWithText(paris.title).performClick()
        compose.onNodeWithContentDescription("Zoom in").performClick()
        compose.onNodeWithText("150%").performClick()
        compose.onNodeWithText("100%").assertIsDisplayed()
        compose.runOnIdle { groups = groups + PhotoGroup("More", listOf(paris.copy(page = "https://example.org/other", title = "River"))) }
        compose.onNodeWithContentDescription(paris.title).performTouchInput { swipeLeft() }
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous photo").performClick()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun singlePhotoShowsRealFileDimensionsAndNoRedundantPagingControls() {
        val preview = paris.copy(previewWidth = 1280, previewHeight = 960)
        groups = listOf(PhotoGroup("France", listOf(preview)))
        render()
        compose.onNodeWithText(preview.title).performClick()
        compose.onNodeWithText("1280 × 960 px", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous photo").assertDoesNotExist()
        compose.onNodeWithContentDescription("Next photo").assertDoesNotExist()
        compose.onNodeWithText("1 / 1").assertDoesNotExist()
        compose.onNodeWithText("Open source").assertIsDisplayed()
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun unavailablePhotoRetainsAttributionAndPageWithoutAutomaticNavigation() {
        groups = listOf(PhotoGroup("France", listOf(paris)))
        render(available = false)
        compose.onNodeWithText("Photo unavailable").assertIsDisplayed().performClick()
        compose.onNodeWithText("Lou · WordPress via Openverse").assertIsDisplayed()
        assertEquals(emptyList<String>(), opened)
        compose.onNodeWithText("Open source").performClick()
        assertEquals(listOf(paris.page), opened)
    }

    @Test
    fun failedPreviewCanBeRetriedWithoutLeavingTheAnswer() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        var calls = 0
        compose.setContent {
            MaterialTheme {
                AnswerPhotoRow(PhotoGroup("Paris", listOf(paris)), showTitle = false, loadPreview = {
                    if (++calls == 1) null else bitmap
                })
            }
        }
        compose.onNodeWithText("Photo unavailable").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithContentDescription(paris.title).assertIsDisplayed()
        compose.onNodeWithText("Photo unavailable").assertDoesNotExist()
        assertEquals(2, calls)
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun malformedSavedLinksCannotLaunchAnExternalApp() {
        groups = listOf(PhotoGroup("France", listOf(paris.copy(page = "intent://example", licenseUrl = "file:///sdcard/file"))))
        render()
        compose.onNodeWithText(paris.title).performClick()
        compose.onNodeWithText("Open source").assertIsNotEnabled()
        compose.onNodeWithText("CC BY").assertIsDisplayed()
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun answerRowNamesItsSourceAndOpensTheSameViewer() {
        val bitmap = Bitmap.createBitmap(32, 20, Bitmap.Config.ARGB_8888)
        compose.setContent {
            MaterialTheme { AnswerPhotoRow(PhotoGroup("Paris", listOf(paris, coast)), showTitle = false, loadPreview = { bitmap }) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Paris").assertDoesNotExist()
        compose.onNodeWithText("Lou").assertIsDisplayed()
        compose.onNodeWithContentDescription("Seine at dusk").performClick()
        compose.onNodeWithContentDescription("Close photo viewer").assertIsDisplayed()
        compose.onNodeWithText("Open source").assertIsDisplayed()
    }
}
