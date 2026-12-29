package dev.chungjungsoo.gptmobile.studio

import dev.chungjungsoo.gptmobile.studio.mesh.meshCommand
import dev.chungjungsoo.gptmobile.studio.mesh.meshHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioIntentTest {
    @Test fun theComposerAndSendChooseTheSameStudioFor3dArtworkAndPhotoConversions() {
        listOf("/image low poly arch", "Create a 3D render", "Make a 3D poster", "Create a portrait of a 3D knight").forEach {
            assertFalse(it, meshHint(it))
            assertFalse(it, meshCommand(it))
            assertEquals(it, StudioOperation.CREATE, StudioPolicy.intent(it, false))
        }
        listOf("Build a 3D viewer", "Create a 3D modelling tutorial", "Design a 3D plugin").forEach {
            assertFalse(it, meshCommand(it))
            assertNull(it, StudioPolicy.intent(it, false))
        }
        listOf("/3d a 3D render", "Turn this image of a lighthouse into a 3D model", "Would you please create a 3D model?").forEach {
            assertTrue(it, meshHint(it))
            assertTrue(it, meshCommand(it))
        }
    }

    @Test fun settingsRecogniseVisualTermsAnywhereInTheDraft() {
        listOf(
            "IMAGE", "Make a picture.", "Photo", "Concept!", "Photo-realistic", "Can you illustrate this?",
            "Please draw a render", "Make a sketch", "a headshot?", "/image", "CONCEPT ART", "Generate a Logo",
            "design a mascot", "3D model", "mood board", "storybook illustration", "Character design",
            "My favourite photos", "Make a storyboard", "A cinematic portrait", "a newly painted wall",
            "an icon", "new textures", "What’s in the image?", "can you recolour this?", "image,photo",
            "A sunset wallpaper", "a selfie", "image-prompt", "A new avatar"
        ).forEach { assertTrue(it, StudioPolicy.showImageSettings(it)) }
    }

    @Test fun partialWordsAndOrdinaryTextHideSettings() {
        listOf(
            "", "    ", "   pictu", "photocopy", "conceptual", "reimage", "metadata", "Explain photosynthesis",
            "photoelectric", "imageryx", "imagine this", "Send me a recipe", "we will create a plan",
            "Write code", "conceptually this works", "It’s a good idea", "Design a class plan", "counterpart", "counterfeit"
        ).forEach { assertFalse(it, StudioPolicy.showImageSettings(it)) }
    }

    @Test fun pastedUnicodeTextAndDeletionUseTheCurrentWholeDraft() {
        val prefix = "A longer text message. ".repeat(30)
        assertTrue(StudioPolicy.showImageSettings(prefix + "ＩＭＡＧＥ!"))
        assertTrue(StudioPolicy.showImageSettings("📸 Change the\nlighting"))
        assertTrue(StudioPolicy.showImageSettings("Design me a game environment"))
        listOf("photos_1", "_photo", "photo2", "éphoto", "photo語", "photo\u0301", prefix + "imag", prefix).forEach {
            assertFalse(it, StudioPolicy.showImageSettings(it))
        }
    }

    @Test fun settingsDoNotDivertQuestionsOrTextTasksEvenAfterANewImage() {
        listOf(
            "Explain this concept", "What’s in this photo?", "Describe this photograph", "Make a photo editor",
            "Generate an image prompt", "Build an image generator", "Create an image viewer", "Create an image API",
            "Create an essay about art", "Give me a history of photography", "Create a guide to painting",
            "Make a test about concept art", "Can you explain this illustration?", "A portrait?", "Image metadata",
            "Make a list of images", "Draw a conclusion from this photograph", "Edit this image prompt"
        ).forEach {
            assertTrue(it, StudioPolicy.showImageSettings(it))
            assertNull(it, StudioPolicy.intent(it, false))
            assertNull(it, StudioPolicy.intent(it, true))
        }
        listOf("", "Add logging", "Make me a test", "Help me plan my weekend", "Create a lesson plan", "/images").forEach {
            assertNull(it, StudioPolicy.intent(it, false))
            assertNull(it, StudioPolicy.intent(it, true))
        }
    }

    @Test fun directRequestsAndNaturalImagePromptsOpenReview() {
        listOf(
            "A cinematic portrait", "A portrait at dusk", "Create a concept sketch", "Make an image of a man",
            "Draw a skyline at sunset", "Please generate an image of Toronto", "Make a picture.", "Can you illustrate this?",
            "Create a new logo", "Design a mascot", "A photorealistic headshot", "Would you please paint me a landscape?",
            "Render a 3D image", "Design a book cover", "Please draw a render", "A concept art sketch"
        ).forEach {
            assertTrue(it, StudioPolicy.showImageSettings(it))
            assertEquals(it, StudioOperation.CREATE, StudioPolicy.intent(it, false))
            assertEquals(it, StudioOperation.EDIT, StudioPolicy.intent(it, true))
        }
        listOf("/image", "  /IMAGE garden", "/image a prompt on a computer screen").forEach {
            assertEquals(it, StudioOperation.CREATE, StudioPolicy.intent(it, false))
            assertEquals(it, StudioOperation.CREATE, StudioPolicy.intent(it, true))
        }
    }

    @Test fun imageEditsRequireAnAttachedOrCurrentTurnImage() {
        mapOf(
            "Change the lighting to sunset" to StudioOperation.EDIT,
            "Can you recolour this?" to StudioOperation.EDIT,
            "Turn this into a painting" to StudioOperation.EDIT,
            "Make it cinematic" to StudioOperation.EDIT,
            "Add a bird" to StudioOperation.EDIT,
            "Remove the background" to StudioOperation.REMOVE_BACKGROUND,
            "Upscale this image" to StudioOperation.UPSCALE,
            "Enhance the details" to StudioOperation.ENHANCE,
            "Restore this photo" to StudioOperation.RESTORE,
            "Please extend the sky" to StudioOperation.EXPAND
        ).forEach { (text, operation) ->
            assertNull(text, StudioPolicy.intent(text, false))
            assertEquals(text, operation, StudioPolicy.intent(text, true))
        }
    }

    @Test fun separateQuestionsAndExplicitVisualTestsKeepTheirSubject() {
        val question = "Is Hulk Hogan dead?"
        listOf(
            "$question Make an image.",
            "$question Can you make a picture?",
            "Make an image. $question",
            "$question\nDraw a poster",
            "Is Hulk Hogan dead and make an image?"
        ).forEach {
            val brief = requireNotNull(StudioConversation.mixed(it)) { it }
            assertTrue(brief.prompt().contains("Hulk Hogan"))
            assertEquals(StudioOperation.CREATE, StudioPolicy.intent(it, false))
            assertEquals(StudioOperation.EDIT, StudioPolicy.intent(it, true))
        }
        assertTrue(requireNotNull(StudioConversation.mixed("$question Image")).ambiguous)
        assertEquals(StudioOperation.CREATE, StudioPolicy.intent("Make an image test", false))
        assertEquals("Make an image test\nVisual test image", StudioConversation.clarification("Make an image test", "Visual test image"))
        assertNull(StudioConversation.clarification("Make an image test", "Multiple choice quiz"))
        assertNull(StudioConversation.clarification("Explain gravity", "Visual test image"))
        listOf(
            "Is this a test? Do not create an image",
            "Is it true? Make an image prompt",
            "What is this? Write a quiz about images",
            "What is this? `Make an image`",
            "What happened? ```Make a picture```",
            "Can you tell me how to make a picture?"
        ).forEach { assertNull(it, StudioPolicy.intent(it, false)) }
    }

    @Test fun focusedLookupOnlyWithinCurrentTurnAndRecentEvidence() {
        val brief = requireNotNull(StudioConversation.mixed("Where is Toronto? Make a poster"))
        val answer = "**Toronto** is in [Ontario](https://example.test/page)"
        assertEquals("Toronto is in Ontario", StudioConversation.caption(answer))
        assertEquals("", StudioConversation.caption("data:image/svg+xml;base64,abc"))
        assertTrue(StudioConversation.reusable(brief, brief.answerRequest(), answer, 300))
        assertFalse(StudioConversation.reusable(brief, brief.question, answer, 301))
        assertFalse(StudioConversation.reusable(brief, "Different question", answer, 10))
        assertFalse(StudioConversation.reusable(brief, brief.question, "No source", 10))
        assertNull(dev.chungjungsoo.gptmobile.data.agent.StudioLookup.forRequest(brief.answerRequest(), true))
        assertNull(dev.chungjungsoo.gptmobile.data.agent.StudioLookup.forRequest(brief.question, false))
        val ledger = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.StudioLookup.forRequest(brief.answerRequest(), false))
        fun args(k: String, value: String) = kotlinx.serialization.json.JsonObject(mapOf(k to kotlinx.serialization.json.JsonPrimitive(value)))
        assertTrue(ledger.admit("web_search", args("query", "Where is Toronto?")))
        assertFalse(ledger.admit("web_search", args("query", "where  is TORONTO?")))
        assertTrue(ledger.admit("web_search", args("query", "City of Toronto")))
        assertFalse(ledger.admit("web_search", args("query", "Third query")))
        assertTrue(ledger.admit("read_url", args("url", "https://source.test/a#top")))
        assertFalse(ledger.admit("read_url", args("url", "https://source.test/a#another")))
        for (index in 1..3) assertTrue(ledger.admit("read_url", args("url", "https://source.test/$index")))
        assertFalse(ledger.admit("read_url", args("url", "https://source.test/4")))
    }
}
