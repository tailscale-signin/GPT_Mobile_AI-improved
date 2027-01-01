package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshCard
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshJobs
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshStudio
import dev.chungjungsoo.gptmobile.studio.mesh.HY_MODEL
import dev.chungjungsoo.gptmobile.studio.mesh.MeshCloudBlocked
import dev.chungjungsoo.gptmobile.studio.mesh.MeshCloudRestriction
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.checkMeshAccess
import dev.chungjungsoo.gptmobile.studio.mesh.discoverMesh
import dev.chungjungsoo.gptmobile.studio.mesh.inspectGlb
import dev.chungjungsoo.gptmobile.studio.mesh.obj
import dev.chungjungsoo.gptmobile.studio.mesh.stagePhoto
import dev.chungjungsoo.gptmobile.studio.mesh.str
import dev.chungjungsoo.gptmobile.studio.mesh.tripoBody
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
import dev.chungjungsoo.gptmobile.studio.mesh.uploadBody
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/**
 * Exercise the same Studio form with the draft and room captured from each live chat.
 * Only the job boundary is offline. Never consult real accounts or post a paid job in CI.
 */
internal class MeshStageScenario(
    private val context: Context,
    private val room: ChatRoomV2,
    private val draft: MeshDraft?,
    private val turn: Int,
    private val model: ByteArray
) {
    private val root = File(context.cacheDir, "mesh-stage-" + UUID.randomUUID())
    private val library = MeshLibrary(root)
    private val photo = File(root, "camera.png")
    private val operations = mutableListOf<String>()
    private val accepted = mutableListOf<MeshRecord>()
    private var qualified = false
    private var probes = 0
    private var tripoChecks = 0
    private var restricted = true

    private val jobs = MeshJobs(
        { library },
        library::load,
        { cloud ->
            probes++
            if (cloud && restricted) throw MeshCloudBlocked(setOf(MeshCloudRestriction.ZERO_RETENTION))
            val id = if (cloud) "cloud" else "local"
            listOf(discoverMesh(offer(cloud), id, "$id.invalid", id, cloud))
        },
        ::complete,
        { error("Unexpected stop") },
        { error("Unexpected resume") },
        {
            tripoChecks++
            tripoEngine("offline-revision")
        },
        tripoAccess = kotlinx.coroutines.flow.flowOf(true)
    )
    private val session = MeshSession(context, jobs)

    @Composable
    fun Panel() {
        MeshStudio(session = session, owner = { room }) { record, _ -> accepted.add(record) }
        if (!session.visible && !session.privateMode) {
            val records by session.records.collectAsStateWithLifecycle()
            records.firstOrNull { it.engine?.tripo == true || it.operation == "generate" && it.engine?.cloud == false }?.let { row ->
                Column(Modifier.verticalScroll(rememberScrollState())) { MeshCard(row, session, inChat = true) }
            }
        }
    }

    private fun offer(cloud: Boolean): JsonObject {
        val doc = if (cloud) {
            """{"data":[{"id":"$HY_MODEL","input_modalities":[{"type":"text"},{"type":"image"}],"pricing":{"request":"1.00","image_request":"1.50"},
                "supported_parameters":{"output_format":{"values":["glb"]},"face_count":{"min":3000,"max":50000}}}]}"""
        } else {
            """{"schemaVersion":1,"operations":["smoke","generate","render"],"comfyui":true,"qualified":$qualified,"blender":true}"""
        }
        return Json.parseToJsonElement(doc).jsonObject
    }

    private suspend fun complete(row: MeshRecord, inputs: List<MeshInput>) {
        val stage = when {
            row.engine?.tripo == true -> "tripo"
            row.engine?.cloud == true -> "cloud"
            else -> row.operation
        }
        if (stage == "cloud" && restricted) throw MeshCloudBlocked(setOf(MeshCloudRestriction.ZERO_RETENTION))
        operations.add(stage)
        withContext(Dispatchers.IO) {
            library.load()
            val folder = library.directory(row.id)
            check(folder.mkdirs())
            val source = row.checkMeshAccess(false, library.records.value) { id -> room.takeIf { it.id == id } }
            val input = File(folder, "ref-0")
            when (stage) {
                "generate" -> stagePhoto(context, inputs.single(), input)
                "render" -> library.artifact(requireNotNull(source)).copyTo(input)
            }
            assertEquals(inputs.size, row.refs)
            val payload = if (stage == "tripo") {
                row.tripoBody(emptyList())
            } else {
                row.uploadBody(folder, JsonObject(emptyMap())) { path ->
                    assertEquals(if (stage == "cloud") "/alpha/3d/models" else "/gateway/3d/models", path)
                    offer(stage == "cloud")
                }
            }
            when (stage) {
                "tripo" -> {
                    assertEquals("v3.5-20261108", payload.str("model"))
                    assertEquals(draft?.text, payload.str("prompt"))
                    assertFalse("provider" in payload)
                }
                "cloud" -> {
                    assertEquals(HY_MODEL, payload.str("model"))
                    assertEquals(draft?.text, payload.str("prompt"))
                    assertEquals("glb", payload.str("output_format"))
                }
                "smoke" -> {
                    assertTrue(inputs.isEmpty())
                    assertEquals(setOf("id", "operation"), payload.keys)
                    qualified = true
                }
                "generate" -> {
                    assertTrue(qualified)
                    assertEquals("generate", payload.str("operation"))
                    assertEquals("42", payload.str("seed"))
                    assertEquals("3000", payload.str("faces"))
                    assertEquals("512", payload.str("texture_size"))
                    assertFalse("prompt" in payload)
                    val decoded = Base64.decode(payload.str("input"), Base64.DEFAULT)
                    assertEquals(128, BitmapFactory.decodeByteArray(decoded, 0, decoded.size).width)
                }
                "render" -> {
                    assertEquals("render", payload.str("operation"))
                    assertEquals("auto", payload.obj("options").str("device"))
                    assertEquals("2048", payload.obj("options").str("size"))
                    assertEquals("32", payload.obj("options").str("samples"))
                    assertArrayEquals(model, Base64.decode(payload.str("input"), Base64.DEFAULT))
                }
                else -> error("Unexpected operation $stage")
            }
            val result = row.copy(phase = "done", status = "Offline $stage complete", file = if (stage == "render") "model.png" else "model.glb")
            val file = library.artifact(result)
            if (stage == "render") {
                photo.copyTo(file)
            } else {
                file.writeBytes(model)
                assertEquals(1, inspectGlb(file).triangles)
            }
            library.insert(result)
            library.purgeInputs(result)
            assertFalse(input.exists())
        }
    }

    fun run(rule: ComposeTestRule, privateChat: Boolean) = with(rule) {
        fun click(tag: String) = onNodeWithTag(tag).performScrollTo().assertIsEnabled().performClick()
        fun review() {
            // Navigation is pinned below the scrollable controls. Opening it must not submit a job.
            onNodeWithTag("mesh.submit").assertDoesNotExist()
            onNodeWithTag("mesh.review").assertIsDisplayed().assertIsEnabled().performClick()
            onNodeWithTag("mesh.submit").assertDoesNotExist()
        }
        fun choosePreset(tag: String) {
            val preset = onNodeWithTag("mesh.preset.$tag")
            preset.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            preset.assertIsSelected()
        }
        fun settled() {
            waitUntil(15000) {
                waitForIdle()
                !session.busy
            }
            waitForIdle()
            assertNull(session.error)
        }
        fun submit(stage: String): MeshRecord {
            click("mesh.submit")
            settled()
            waitUntil(10000) {
                waitForIdle()
                session.records.value.any { it.id == session.detail }
            }
            onNodeWithText("Offline $stage complete").assertExists()
            val row = session.records.value.single { it.id == session.detail }
            assertEquals(room.id, row.roomId)
            assertEquals(room.createdAt, row.roomCreated)
            assertEquals(turn, row.afterTurn)
            assertEquals(row.id, accepted.last().id)
            return row
        }
        runOnIdle {
            session.bind(privateChat)
            session.afterTurn = turn
            session.show(draft)
        }
        if (privateChat) {
            onNodeWithTag("mesh.cloud").assertDoesNotExist()
            onNodeWithTag("mesh.gateway").assertDoesNotExist()
            onNodeWithTag("mesh.submit").assertDoesNotExist()
            runOnIdle {
                session.toggleTripo()
                session.toggleCloud()
                session.discover(false)
                session.submit({ room }) { _, _ -> error("Private job accepted") }
            }
            waitUntil(10000) { !session.busy }
            assertFalse(session.cloudEnabled)
            assertEquals(0, probes)
            assertEquals(0, tripoChecks)
            assertTrue(operations.isEmpty())
            return@with
        }
        requireNotNull(draft)
        review()
        assertEquals(0, probes)
        assertEquals(0, tripoChecks)
        click("mesh.cloud")
        settled()
        onNodeWithTag("mesh.privacy").assertExists()
        onNodeWithTag("mesh.submit").assertDoesNotExist()
        assertFalse(session.cloudEnabled)
        assertEquals(draft, session.draft)
        click("mesh.gateway")
        settled()
        onNodeWithTag("mesh.privacy").assertDoesNotExist()
        assertEquals(false, session.engine?.cloud)
        assertEquals(draft, session.draft)
        // A newly available compatible account still requires explicit selection and confirmation.
        runOnIdle { restricted = false }
        click("mesh.cloud")
        settled()
        assertTrue(operations.isEmpty())
        submit("cloud")
        assertFalse(session.cloudEnabled)

        root.mkdirs()
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff44aacc.toInt())
        photo.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val second = File(root, "camera-back.png")
        bitmap.eraseColor(0xff442233.toInt())
        second.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        val reference = draft.copy(photos = listOf(MeshInput(path = photo.path)))
        val multi = reference.copy(photos = reference.photos + MeshInput(path = second.path))
        val previousProbes = probes
        runOnIdle { session.show(multi) }
        onNodeWithTag("mesh.step.0").assertIsSelected()
        onNodeWithTag("mesh.view.Front").assertExists()
        onNodeWithTag("mesh.view.Back").assertExists()
        onNodeWithTag("mesh.next").assertIsDisplayed().assertIsEnabled().performClick()
        onNodeWithTag("mesh.step.1").assertIsSelected()
        onNodeWithTag("mesh.plan").assertExists()
        review()
        onNodeWithTag("mesh.step.2").assertIsSelected()
        onNodeWithTag("mesh.tripo").assertExists()
        onNodeWithTag("mesh.cloud").assertExists()
        assertEquals(multi, session.draft)
        assertEquals(previousProbes, probes)
        assertEquals(0, tripoChecks)
        assertEquals(listOf("cloud"), operations)
        onNodeWithTag("mesh.close").assertIsEnabled().performClick()
        onNodeWithTag("mesh.studio").assertDoesNotExist()
        runOnIdle { session.show(reference) }
        review()
        click("mesh.cloud")
        settled()
        // Tightening privacy after reviewing a price must leave the reference in the draft.
        runOnIdle { restricted = true }
        click("mesh.submit")
        settled()
        onNodeWithTag("mesh.privacy").assertExists()
        onNodeWithTag("mesh.submit").assertDoesNotExist()
        assertFalse(session.cloudEnabled)
        assertNull(session.engine)
        assertEquals(reference, session.draft)
        assertTrue(photo.isFile)
        assertEquals(listOf("cloud"), operations)
        assertEquals(1, accepted.size)
        click("mesh.gateway")
        settled()
        onNodeWithTag("mesh.privacy").assertDoesNotExist()
        onNodeWithTag("mesh.submit").assertIsNotEnabled()
        click("mesh.test")
        waitUntil(15000) {
            waitForIdle()
            !session.busy && session.testId == null && session.engine?.operations?.contains("generate") == true
        }
        assertEquals(listOf("cloud", "smoke"), operations)
        choosePreset("QUICK")
        assertEquals(listOf("cloud", "smoke"), operations)
        assertEquals(reference.photos, session.draft?.photos)
        val local = submit("generate")
        val ready = hasTestTag("mesh.view.Front") or hasText("3D preview requires OpenGL ES", substring = true)
        waitUntil(10000) { onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { session.returnToChat(local) }
        onNodeWithTag("mesh.gateway.chat").assertExists()
        onNodeWithTag("mesh.gateway.viewer").assertExists()
        waitUntil(10000) { onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { session.previewInChat(local) }
        onNodeWithTag("mesh.gateway.viewer").assertDoesNotExist()
        onNodeWithTag("mesh.gateway.preview").performScrollTo().performClick()
        onNodeWithTag("mesh.gateway.viewer").assertExists()
        runOnIdle { session.show(id = local.id) }
        waitUntil(10000) { onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        click("mesh.tool.render")
        onNodeWithTag("mesh.cloud").assertDoesNotExist()
        click("mesh.gateway")
        settled()
        choosePreset("DETAIL")
        assertEquals(listOf("cloud", "smoke", "generate"), operations)
        val render = submit("render")
        assertEquals(local.id, render.parent)
        assertArrayEquals(model, library.artifact(local).readBytes())
        assertEquals(128, BitmapFactory.decodeFile(library.artifact(render).path).width)
        assertEquals(listOf("cloud", "smoke", "generate", "render"), operations)
        assertEquals(3, accepted.size)
        assertEquals(0, tripoChecks)

        runOnIdle { session.show(draft) }
        review()
        click("mesh.tripo")
        settled()
        onNodeWithTag("mesh.tripo.terms").assertExists()
        assertEquals(draft, session.draft)
        assertEquals(3, accepted.size)
        assertEquals(1, tripoChecks)
        val direct = submit("tripo")
        assertTrue(direct.engine?.tripo == true)
        assertArrayEquals(model, library.artifact(direct).readBytes())
        runOnIdle { session.returnToChat(direct) }
        onNodeWithTag("tripo.chat").assertExists()
        onNodeWithTag("tripo.viewer").assertExists()
        onNodeWithTag("mesh.save").assertExists()
        // Decoding adds controls to the viewer. The action row must stay above it.
        val inlineReady = hasTestTag("mesh.spin") or hasText("3D preview requires OpenGL ES", substring = true)
        waitUntil(10000) { onAllNodes(inlineReady).fetchSemanticsNodes().isNotEmpty() }
        val viewerTop = onNodeWithTag("tripo.viewer").fetchSemanticsNode().positionInRoot.y
        assertTrue(onNodeWithTag("tripo.preview").fetchSemanticsNode().positionInRoot.y < viewerTop)
        fun clickInlineAction(tag: String) {
            val button = onNodeWithTag(tag)
            button.onParent().performScrollTo()
            button.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        }
        clickInlineAction("tripo.preview")
        runOnIdle { assertNull(session.inlineModel) }
        onNodeWithTag("tripo.viewer").assertDoesNotExist()
        clickInlineAction("tripo.preview")
        runOnIdle { assertEquals(direct.id, session.inlineModel) }
        onNodeWithTag("tripo.viewer").assertExists()
        clickInlineAction("tripo.open")
        onNodeWithTag("mesh.studio").assertIsDisplayed()
        assertEquals(direct.id, session.detail)
        assertEquals(1, tripoChecks)
        assertEquals(listOf("cloud", "smoke", "generate", "render", "tripo"), operations)
        assertEquals(4, accepted.size)
    }

    fun dispose() {
        session.viewModelScope.cancel()
        root.deleteRecursively()
    }
}
