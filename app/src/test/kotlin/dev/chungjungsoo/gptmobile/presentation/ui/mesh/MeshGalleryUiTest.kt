package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample
import java.io.File
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeshGalleryUiTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val root by lazy { File(app.cacheDir, "gallery-" + UUID.randomUUID()) }
    private lateinit var session: MeshSession
    private lateinit var gallery: MeshGalleryState
    private var imports = 0

    private fun mount(records: List<MeshRecord>, privateMode: Boolean = false) {
        val store = MeshLibrary(root, ephemeral = true)
        runBlocking {
            store.load()
            for (row in records) {
                if (row.extension == "glb") {
                    store.directory(row.id).mkdirs()
                    store.artifact(row).writeBytes(OrbitSample.glb())
                }
                store.insert(row)
            }
        }
        val boundary = MeshJobs({ store }, store::load, { error("Unexpected connection") }, { _, _ -> error("Unexpected submission") }, {}, {})
        compose.runOnUiThread {
            session = MeshSession(app, boundary)
            session.bind(privateMode)
            session.show()
        }
        compose.setContent {
            MaterialTheme {
                gallery = remember { MeshGalleryState() }
                if (session.visible) {
                    val rows by session.records.collectAsState()
                    val selected = rows.firstOrNull { it.id == session.detail }
                    TrackOpenedModel(gallery, selected)
                    if (selected == null && session.draft == null) {
                        MeshGallery(session, rows, { imports++ }, {}, Modifier.fillMaxSize(), gallery)
                    }
                }
            }
        }
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            session.historyReady
        }
    }

    @After
    fun release() {
        if (::session.isInitialized) {
            compose.runOnUiThread {
                session.dismiss()
                session.viewModelScope.cancel()
            }
        }
        root.deleteRecursively()
    }

    @Test
    fun favouritesSearchAndNavigationStayScopedToTheDialog() {
        val radio = MeshRecord(title = "Radio", file = "model.glb", phase = "done", created = 1)
        val phone = MeshRecord(title = "Phone", file = "model.glb", phase = "done", created = 2)
        mount(listOf(radio, phone, MeshRecord(title = "Queued model")))
        compose.onNodeWithText("Library").assertIsEnabled()
        compose.onNodeWithTag("mesh.import").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, imports)
        compose.onNodeWithTag("mesh.favourite.${radio.id}").performClick()
        compose.waitUntil(5000) {
            // The IO update publishes through a collector on Robolectric's paused main looper.
            shadowOf(Looper.getMainLooper()).idle()
            !session.busy && session.records.value.any { it.id == radio.id && it.favourite }
        }
        compose.onNodeWithTag("mesh.sort").performClick()
        compose.onNodeWithTag("mesh.sort.NAME").performClick()
        compose.runOnIdle { assertEquals(GallerySort.NAME, gallery.filter.sort) }
        compose.onNodeWithTag("mesh.favourites").performClick().assertIsSelected()
        compose.onNodeWithText("Phone").assertDoesNotExist()
        compose.runOnIdle { gallery.toggleSearch() }
        compose.onNodeWithTag("mesh.search.field").performTextReplacement("RAD")
        compose.onNodeWithText("Radio").performClick()
        compose.runOnIdle {
            assertEquals(radio.id, session.detail)
            session.show()
        }
        compose.onNodeWithTag("mesh.favourites").assertIsSelected()
        compose.runOnIdle {
            assertEquals("RAD", gallery.filter.query)
            gallery.toggleSearch()
        }
        compose.onNodeWithTag("mesh.shelf.JOBS").performClick()
        compose.onNodeWithText("Queued model").assertIsDisplayed()
        compose.onNodeWithTag("mesh.shelf.ALL").performClick()
        compose.onNodeWithText("LAST OPENED").assertIsDisplayed()
        compose.onNodeWithTag("mesh.hero.open").performClick()
        compose.runOnIdle {
            assertEquals(radio.id, session.detail)
            session.dismiss()
        }
        compose.runOnIdle {
            assertEquals(GalleryFilter(), gallery.filter)
            assertEquals(0, gallery.thumbnails.size())
        }
    }

    @Test
    fun privateGalleryAllowsImportAndHidesGenerationAndJobs() {
        mount(emptyList(), privateMode = true)
        compose.onNodeWithTag("mesh.import").assertIsDisplayed().performClick()
        compose.onNodeWithTag("mesh.create").assertDoesNotExist()
        compose.onNodeWithTag("mesh.shelf.JOBS").assertDoesNotExist()
        assertEquals(1, imports)
        assertTrue(session.privateMode)
        compose.runOnIdle { session.applyDefaults(StudioDefaults(meshEnabled = false)) }
        compose.onNodeWithTag("mesh.import").assertDoesNotExist()
        compose.onNodeWithTag("mesh.sample").assertDoesNotExist()
        compose.onNodeWithText("Library").assertIsEnabled()
    }
}
