package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioChatDraft
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.studio.StudioConversation
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.freeModels
import dev.chungjungsoo.gptmobile.studio.freeSource
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.meshCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class StudioTurnMatrixTest(private val mode: String, private val depth: String) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} / {1}")
        fun cases(): List<Array<String>> = StudioSurface.entries.flatMap { mode ->
            IntelligenceEffort.entries.map { effort -> arrayOf(mode.name, effort.name) }
        }.also { assertEquals(54, it.size) }
    }

    @Test fun freeProfileHonorsChatEffortAndPrivateDeviceOnlyRouting() {
        val renderer = freeModels(freeSource("cloudflare")).first()
        val effort = IntelligenceEffort.valueOf(depth)
        val saved = StudioDefaults(
            image = StudioForm(route = renderer.route, key = renderer.key),
            freeProviders = true,
            freeOnly = true,
            followChatQuality = true
        ).sanitized()
        val turn = StudioTurn(StudioSurface.valueOf(mode), effort, saved)
        val draft = StudioChatDraft()
        val form = requireNotNull(turn.image(draft, "/image A stone gate", emptyList(), null, false))
        val offline = mode == "PRIVATE" || mode == "TEMPORARY"
        val model = if (offline) StudioModel(StudioRoute.DEVICE, "local", "Local") else renderer
        assertEquals(if (offline) null else renderer.key, form.key)
        assertEquals(model.route, form.route)
        assertEquals(StudioQuality.entries[effort.ordinal], form.quality)
        assertEquals("A stone gate", form.prompt)
        StudioPolicy.validate(form.request(model), offline)
        draft.configure(form.copy(quality = StudioQuality.FAST))
        assertEquals(StudioQuality.FAST, turn.image(draft, "/image New scene", emptyList(), null, false)?.quality)
    }

    @Test fun savedOptionsPrivacyAndIndependentGatesReachReview() {
        val privateChat = mode == "PRIVATE" || mode == "TEMPORARY"
        val surface = studioSurface(
            mode == "TEMPORARY",
            privateChat,
            mode == "VOICE",
            mode == "GITHUB",
            mode == "RESEARCH",
            mode == "GATEWAY",
            mode == "COMBINED",
            mode == "MULTI" || mode == "COMBINED"
        )
        assertEquals(mode, surface.name)
        val renderer = StudioModel(StudioRoute.OPENROUTER, "image", "Image", profileUid = "saved")
        val saved = StudioDefaults(
            image = StudioForm(route = renderer.route, key = renderer.key, style = "Cinematic", quality = StudioQuality.ADVANCED),
            mesh = MeshOptions(faces = 32000, texture = 2048, pbr = false)
        ).sanitized()
        fun turn(options: StudioDefaults) = StudioTurn(surface, IntelligenceEffort.valueOf(depth), options)
        val enabled = turn(saved)
        val draft = StudioChatDraft()
        val form = requireNotNull(enabled.image(draft, "/image A glass bird", emptyList(), null, false))
        val model = if (privateChat) StudioModel(StudioRoute.DEVICE, "local", "Local") else renderer
        assertEquals(model.route, form.route)
        assertEquals(if (privateChat) null else renderer.key, form.key)
        val request = form.request(model)
        StudioPolicy.validate(request, privateChat)
        assertEquals(StudioQuality.ADVANCED, request.quality)
        assertEquals("A glass bird", request.prompt)
        assertTrue(StudioPolicy.prepare(request).prompt.contains("Cinematic"))
        assertNull(enabled.image(draft, "Describe this photo", listOf("ref"), null, false))
        val edit = requireNotNull(enabled.image(draft, "Edit this image", listOf("ref"), null, false))
        assertEquals(StudioOperation.EDIT, edit.operation)
        assertEquals(listOf("ref"), edit.references)
        assertTrue(meshCommand("Create a 3D model of this image"))
        assertFalse(meshCommand("Make a 3D render"))
        assertEquals(saved.mesh.takeUnless { privateChat }, enabled.meshOptions)
        enabled.meshOptions?.let { options ->
            val engine = MeshEngine("local", "reviewed", "Gateway", false, listOf("generate"))
            val job = MeshDraft(photos = listOf(MeshInput(path = "bird.png")), options = options).proposal(engine, 5)
            assertEquals(1, job.refs)
            assertEquals(saved.mesh, job.options)
            assertEquals(5, job.afterTurn)
            val remote = engine.copy(cloud = true, tripo = true, multi = true, imagePrice = "Review")
            val views = listOf("a", "b", "c", "d").map { MeshInput(path = it) }
            val tripo = MeshDraft(photos = views, options = options).proposal(remote, 5)
            assertEquals(4, tripo.refs)
            assertEquals(listOf("Front", "Back", "Left", "Right"), tripo.tripoViews)
            assertEquals(saved.mesh, tripo.options)
        }
        if (mode == "VOICE") {
            assertTrue(spokenStudioIntent("Is this a mountain? Make an image."))
            assertTrue(spokenStudioIntent("Create a 3D model of a bird"))
            assertFalse(spokenStudioIntent("Describe this image"))
        }
        val noImage = turn(saved.copy(imageEnabled = false))
        assertNull(noImage.image(draft, "/image A bird", emptyList(), null, true))
        assertEquals(!privateChat, noImage.canGenerateModel)
        val noModel = turn(saved.copy(meshEnabled = false))
        assertNull(noModel.meshOptions)
        assertEquals(form, noModel.image(draft, "/image A glass bird", emptyList(), null, false))
        val brief = requireNotNull(StudioConversation.mixed("Where is Algonquin Park? Make an image."))
        assertTrue(brief.prompt().contains("Algonquin Park"))
        val changed = StudioChatDraft().apply { configure(form.copy(style = "Watercolour")) }
        val resumed = changed.illustrationDraft()
        changed.clear()
        val illustration = requireNotNull(enabled.image(resumed, brief.prompt(), emptyList(), null, true))
        assertEquals("Watercolour", illustration.style)
        assertEquals(model.route, illustration.route)
        assertEquals("Cinematic", enabled.image(changed, brief.prompt(), emptyList(), null, true)?.style)
        assertNull(noImage.image(resumed, brief.prompt(), emptyList(), null, true))
    }
}
