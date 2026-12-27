package dev.chungjungsoo.gptmobile.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioIntentTest {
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
}
