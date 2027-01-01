package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import dev.chungjungsoo.gptmobile.presentation.ui.chat.StudioSurface
import dev.chungjungsoo.gptmobile.presentation.ui.chat.StudioTurn
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LocalMakeMesh
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingsTypographyScope
import dev.chungjungsoo.gptmobile.presentation.ui.setting.StudioCatalog
import dev.chungjungsoo.gptmobile.presentation.ui.setting.StudioDefaultsEditor
import dev.chungjungsoo.gptmobile.presentation.ui.setting.StudioDestinations
import dev.chungjungsoo.gptmobile.presentation.ui.setting.StudioKind
import dev.chungjungsoo.gptmobile.presentation.ui.setting.StudioMenuDestinations
import dev.chungjungsoo.gptmobile.presentation.ui.setting.StudioPluginGroup
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioFiles
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Real Android photo tools and chat defaults. No cloud accounts, network calls or billable submissions. */
class StudioInteractionInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var previous: StudioDefaults
    private val source get() = File(directory, "source.png")
    private val defaults = StudioDefaults(
        image = StudioForm(route = StudioRoute.DEVICE, key = StudioFiles.tools.key),
        mesh = MeshOptions(faces = 32000, texture = 2048, seed = 27),
        followChatQuality = true
    ).sanitized()

    @Before
    fun prepare() {
        context = compose.activity.applicationContext
        directory = File(context.cacheDir, "studio-test-${UUID.randomUUID()}").apply { check(mkdir()) }
        runBlocking(Dispatchers.IO) {
            previous = StudioPreferences.read(context)
            StudioPreferences.update(context) { defaults }
        }
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            for (x in 20..43) for (y in 8..23) bitmap.setPixel(x, y, Color.RED)
            source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    @After
    fun restore() {
        try {
            if (::previous.isInitialized) runBlocking { StudioPreferences.update(context) { previous } }
        } finally {
            if (::directory.isInitialized) directory.deleteRecursively()
        }
    }

    private fun resolve(turn: StudioTurn) =
        turn.image(StudioChatDraft(), "Upscale this photo", listOf(source.path), null, false)

    private fun render(turn: StudioTurn): StudioJob = runBlocking(Dispatchers.IO) {
        val form = checkNotNull(resolve(turn))
        val model = checkNotNull(form.select(form.available(listOf(StudioFiles.tools), turn.privateMode)))
        val request = form.request(model)
        assertEquals(StudioOperation.UPSCALE, request.operation)
        StudioPolicy.validate(request, turn.privateMode)
        val job = StudioJob(roomId = 1, roomCreated = 1, afterTurn = 0, request = request)
        val folder = File(directory, job.id)
        val staged = job.copy(request = StudioFiles.stage(context, folder, request))
        val working = StudioFiles.prepare(folder, staged.request)
        val image = StudioFiles.materialize(folder, staged, working, StudioFiles.photoTools(working), 0)
        val output = checkNotNull(BitmapFactory.decodeFile(image.path))
        try {
            assertEquals(128 to 64, output.width to output.height)
            assertEquals(Color.RED, output.getPixel(64, 32))
            assertEquals(Color.WHITE, output.getPixel(4, 4))
        } finally {
            output.recycle()
        }
        staged.copy(stage = StudioStage.COMPLETE, images = listOf(image))
    }

    @Test
    fun livePortraitPreviewKeepsItsFullFrameThroughAnUnreadableUpdate() {
        val portrait = File(directory, "portrait.png")
        val bitmap = Bitmap.createBitmap(120, 240, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.RED)
            portrait.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        val turn = StudioTurn(StudioSurface.SINGLE, IntelligenceEffort.BALANCED, StudioPreferences.read(context))
        val form = checkNotNull(resolve(turn))
        val model = checkNotNull(form.select(form.available(listOf(StudioFiles.tools), turn.privateMode)))
        val job = mutableStateOf(
            StudioJob(
                roomId = 1,
                roomCreated = 1,
                afterTurn = 0,
                request = form.request(model),
                stage = StudioStage.RUNNING,
                preview = portrait.path
            )
        )
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(220.dp).verticalScroll(rememberScrollState())) {
                    StudioResult(job.value, false, {}, {}, {}, {}, {}, {})
                }
            }
        }
        val preview = compose.onNodeWithContentDescription("Rendering preview")
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithContentDescription("Rendering preview").fetchSemanticsNodes().isNotEmpty()
        }
        preview.performScrollTo()
        val frame = preview.fetchSemanticsNode().size
        assertTrue(kotlin.math.abs(frame.height - frame.width * 2) <= 1)
        val painted = preview.captureToImage().asAndroidBitmap()
        assertEquals(Color.RED, painted.getPixel(painted.width / 2, painted.height / 8))
        assertEquals(Color.RED, painted.getPixel(painted.width / 2, painted.height * 7 / 8))

        compose.runOnIdle { job.value = job.value.copy(preview = File(directory, "missing.png").path) }
        preview.assertExists()
        assertEquals(frame, preview.fetchSemanticsNode().size)

        compose.runOnIdle { job.value = job.value.copy(preview = null) }
        preview.assertDoesNotExist()
        compose.onNodeWithTag("studio.pending").assertExists()
    }

    @Test
    fun localOutputSeparatesFullscreenFromTheToolbarAndTransfersTheSelectedImage() {
        val turn = StudioTurn(StudioSurface.SINGLE, IntelligenceEffort.BALANCED, StudioPreferences.read(context))
        val job = render(turn)
        val image = job.images.single()
        var edit: StudioForm? = null
        var transfer: String? = null
        var shortcut: String? = null
        val connecting = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalMakeMesh provides { path -> transfer = path },
                    LocalImageMeshAction provides ImageMeshAction(
                        enabled = !connecting.value,
                        preparing = image.id.takeIf { connecting.value },
                        cancel = { connecting.value = false }
                    ) {
                        shortcut = it.id
                        connecting.value = true
                    }
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        StudioResult(
                            job,
                            compact = true,
                            onStop = {},
                            onDismiss = {},
                            onEditPrompt = {},
                            onOpen = { error("Unexpected library navigation") },
                            onUpdate = {},
                            onDraft = { edit = it }
                        )
                    }
                }
            }
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithContentDescription(image.request.prompt).fetchSemanticsNodes().isNotEmpty()
        }
        val picture = compose.onNodeWithTag("studio.image")
        val actions = compose.onNodeWithTag("studio.actions")
        actions.assertDoesNotExist()
        picture.performScrollTo()
        val bounds = picture.fetchSemanticsNode().boundsInRoot
        val corner = compose.onNodeWithTag("studio.expand")
        val target = corner.fetchSemanticsNode().boundsInRoot
        assertTrue(target.left > bounds.center.x && target.top > bounds.center.y)
        assertTrue(target.right <= bounds.right && target.bottom <= bounds.bottom)
        corner.performTouchInput { click() }
        val viewer = compose.onNodeWithTag("studio.fullscreen").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(viewer.width > bounds.width && viewer.height > bounds.height)
        compose.onNodeWithContentDescription("Zoom in").performClick()
        compose.onNodeWithText("150%").performClick()
        compose.onNodeWithText("100%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Exit full screen").performClick()
        compose.onNodeWithTag("studio.fullscreen").assertDoesNotExist()
        actions.assertDoesNotExist()

        picture.performScrollTo().performTouchInput { click() }
        actions.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Edit").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit image").performClick()
        compose.runOnIdle {
            assertEquals(StudioOperation.EDIT, edit?.operation)
            assertEquals(listOf(image.path), edit?.references)
            assertNull(transfer)
        }
        compose.onNodeWithTag("studio.imageToMesh").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(image.id, shortcut)
            assertNull(transfer)
        }
        compose.onNodeWithText("Cancel connection").performScrollTo().performClick()
        compose.runOnIdle { assertFalse(connecting.value) }
        compose.onNodeWithTag("studio.imageToMesh").assertIsEnabled()
        compose.onNodeWithContentDescription("More image actions").performScrollTo().performClick()
        compose.onNodeWithText("Make 3D").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(image.path, transfer) }
        picture.performScrollTo().performTouchInput { click() }
        actions.assertDoesNotExist()
    }

    @Test
    fun pluginSwitchesHideOnlyTheirOwnSettingsAndKeepSavedChoices() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioPluginGroup(StudioPreferences.observe(), StudioKind.entries, false, false, {}, {}, {})
                }
            }
        }
        fun toggle(kind: StudioKind, enabled: Boolean) {
            val tag = "studio.switch.${kind.entry.key}"
            val row = compose.onNodeWithTag(tag)
            row.performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                kind.enabled(StudioPreferences.read(context)) == enabled &&
                    compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            if (enabled) row.assertIsOn() else row.assertIsOff()
            val destination = compose.onNodeWithTag("studio.defaults.${kind.entry.key}")
            if (enabled) destination.assertExists() else destination.assertDoesNotExist()
        }
        toggle(StudioKind.IMAGE, false)
        compose.onNodeWithTag("studio.defaults.3d-studio").assertExists()
        toggle(StudioKind.MESH, false)
        toggle(StudioKind.IMAGE, true)
        compose.onNodeWithTag("studio.defaults.3d-studio").assertDoesNotExist()
        toggle(StudioKind.MESH, true)
        assertEquals(defaults, StudioPreferences.read(context))
    }

    @Test
    fun studioEditorsSaveAndReopenAcrossAllNexusThemes() {
        val profiles = NexusPalettes.profiles
        assertEquals(19, profiles.size)
        assertEquals(19, profiles.map { it.id }.distinct().size)
        val captures = File(context.filesDir, "ui-review/studio-settings")
        check(captures.deleteRecursively() && captures.mkdirs())
        val theme = mutableStateOf(profiles.first())
        val plugins = mutableStateOf(false)
        val editor = mutableStateOf<StudioKind?>(null)
        val offline = object : StudioCatalog {
            override suspend fun models(route: StudioRoute): List<StudioModel> = throw AssertionError("Unexpected lookup of $route")
            override suspend fun engines(route: String): List<MeshEngine> = throw AssertionError("Unexpected lookup of $route")
        }
        runBlocking(Dispatchers.IO) { StudioPreferences.update(context) { StudioDefaults(followChatQuality = true) } }
        compose.setContent {
            val profile = theme.value
            val colors = resolveThemeColorScheme(DynamicTheme.OFF, profile.mode == ThemeMode.DARK, null, profile.palette)
            MaterialTheme(colorScheme = colors) {
                SettingsTypographyScope {
                    val saved = StudioPreferences.observe()
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (plugins.value) {
                            StudioDestinations(saved) { editor.value = it }
                        } else {
                            StudioMenuDestinations(saved) { editor.value = it }
                        }
                    }
                    editor.value?.let { kind ->
                        StudioDefaultsEditor(kind, saved, false, offline) { editor.value = null }
                    }
                }
            }
        }

        fun openStudio(key: String, fromPlugins: Boolean) {
            compose.runOnIdle { plugins.value = fromPlugins }
            val row = compose.onNodeWithTag("studio.defaults.$key")
            row.performScrollTo().assertIsDisplayed()
            // Only the leading icon uses the accent. Check it before the editor's Save button exists.
            val bitmap = row.captureToImage().asAndroidBitmap()
            try {
                val profile = theme.value
                val location = if (fromPlugins) "Plugins" else "Behavior"
                assertTrue("$location / ${profile.id} / $key icon", hasAccent(bitmap, profile.palette.primary.toInt(), stride = 1))
            } finally {
                bitmap.recycle()
            }
            row.performClick()
            compose.onNodeWithTag("studio.editor.$key").assertIsDisplayed()
        }

        for ((index, profile) in profiles.withIndex()) {
            compose.runOnIdle { theme.value = profile }
            for (kind in StudioKind.entries) {
                val key = kind.entry.key
                val case = "${profile.id.removePrefix("nexus:")}-$key"
                val before = StudioPreferences.read(context)
                val image = kind == StudioKind.IMAGE
                val choice = if (image) {
                    if (index % 2 == 0) "4:5" else "9:16"
                } else {
                    if (index % 2 == 0) "2048" else "512"
                }
                val expected = if (image) {
                    before.copy(image = before.image.copy(ratio = choice))
                } else {
                    before.copy(mesh = before.mesh.copy(texture = choice.toInt()))
                }
                val page = compose.onNodeWithTag("studio.editor.$key")
                openStudio(key, fromPlugins = false)
                val quality = compose.onNodeWithTag("studio.followChatQuality").performScrollTo().assertIsDisplayed()
                if (before.followChatQuality) quality.assertIsOn() else quality.assertIsOff()
                compose.onNodeWithText("Follow chat intelligence").assertIsDisplayed()
                compose.onNodeWithText(choice).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
                val save = compose.onNodeWithTag("studio.defaults.save")
                if (hasAnyAncestor(hasScrollAction()).matches(save.fetchSemanticsNode())) save.performScrollTo()
                save.assertIsEnabled().assertIsDisplayed()
                val bitmap = page.captureToImage().asAndroidBitmap()
                try {
                    File(captures, "$case.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    assertTrue("$case must display the preset accent", hasAccent(bitmap, profile.palette.primary.toInt()))
                } finally {
                    bitmap.recycle()
                }
                save.performClick()
                compose.waitUntil(timeoutMillis = 10_000) { editor.value == null }
                page.assertDoesNotExist()
                assertEquals(case, expected, StudioPreferences.read(context))
                openStudio(key, fromPlugins = true)
                compose.onNodeWithText(choice).assertIsSelected()
                compose.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
                page.assertDoesNotExist()
            }
        }
    }

    // Sample actual pixels. A missing theme or blank capture must fail even if semantics pass.
    private fun hasAccent(bitmap: Bitmap, expected: Int, stride: Int = 8): Boolean {
        var matches = 0
        for (y in 0 until bitmap.height step stride) {
            for (x in 0 until bitmap.width step stride) {
                if (bitmap.getPixel(x, y) == expected) matches++
                if (matches >= 32) return true
            }
        }
        return false
    }

    @Test
    fun allChatModesAndLevelsProduceLocalPixelsAndGateMeshReview() {
        val saved = StudioPreferences.read(context)
        val engine = MeshEngine("local", "review", "Gateway", false, listOf("generate"))
        val quality = mapOf(
            IntelligenceEffort.INSTANT to StudioQuality.INSTANT,
            IntelligenceEffort.FAST to StudioQuality.FAST,
            IntelligenceEffort.MEDIUM to StudioQuality.BALANCED,
            IntelligenceEffort.BALANCED to StudioQuality.BALANCED,
            IntelligenceEffort.DEEP to StudioQuality.ADVANCED,
            IntelligenceEffort.PRO to StudioQuality.PRO,
            IntelligenceEffort.ULTRA to StudioQuality.ULTRA
        )
        var renders = 0
        var reviews = 0
        for (mode in StudioSurface.entries) {
            for (effort in IntelligenceEffort.entries) {
                val case = "$mode / $effort"
                val turn = StudioTurn(mode, effort, saved)
                val job = render(turn)
                assertEquals(case, quality.getValue(effort), job.request.quality)
                renders++
                val privateChat = mode == StudioSurface.PRIVATE || mode == StudioSurface.TEMPORARY
                assertEquals(case, saved.mesh.takeUnless { privateChat }, turn.meshOptions)
                val prompt = "Turn this image into a 3D model"
                val draft = turn.meshDraft(prompt, emptyList(), false, job, job.afterTurn) { false }
                if (privateChat) {
                    assertNull(case, draft)
                } else {
                    checkNotNull(draft) { case }
                    assertEquals(case, listOf(MeshInput(path = job.images.single().path)), draft.photos)
                    val model = draft.proposal(engine, job.afterTurn)
                    assertEquals(case, 1, model.refs)
                    assertEquals(case, saved.mesh, model.options)
                    reviews++
                }
                val imageOff = StudioTurn(mode, effort, saved.copy(imageEnabled = false))
                assertNull(case, resolve(imageOff))
                assertEquals(case, turn.meshOptions, imageOff.meshOptions)
                val meshOff = StudioTurn(mode, effort, saved.copy(meshEnabled = false))
                assertNull(case, meshOff.meshOptions)
                assertNull(case, meshOff.meshDraft(prompt, emptyList(), false, job, job.afterTurn) { false })
                assertEquals(case, StudioOperation.UPSCALE, resolve(meshOff)?.operation)
            }
        }
        assertEquals(63, renders)
        assertEquals(49, reviews)
    }
}
