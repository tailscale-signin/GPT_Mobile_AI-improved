package dev.chungjungsoo.gptmobile.presentation.ui.studio

import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StudioChatDraftTest {
    private val draft = StudioChatDraft()
    private val model = StudioModel(
        StudioRoute.OPENROUTER, "image", "Portrait", "profile",
        operations = listOf(StudioOperation.CREATE, StudioOperation.EDIT),
        maxReferences = 2, ratios = listOf("1:1"), resolutions = listOf("2K"),
        supportsSeed = true, supportsSize = true, supportsNegative = true, supportsGuidance = true, supportsSteps = true
    )
    private val job = StudioRequest(
        model, "Draw a portrait", quality = StudioQuality.PRO, style = "Cinematic", ratio = "1:1",
        resolution = "2K", seed = 781, negative = "blur", steps = 20, guidance = 5f
    )
    private val image = StudioImage("one", 1, "file.webp", job, StudioReceipt("image", "provider"), 512, 512, 3000, 1)

    private fun resolve(
        text: String,
        files: List<String> = emptyList(),
        latest: StudioImage? = null,
        privateMode: Boolean = false,
        explicit: Boolean = false
    ) = draft.resolve(text, files, latest, StudioQuality.FAST, privateMode, explicit)

    @Test
    fun changingThePopupDoesNotTurnAQuestionIntoARender() {
        val text = "What does this picture show?"
        draft.configure(requireNotNull(resolve(text, explicit = true)).copy(style = "Cinematic"))
        assertNull(resolve(text))
        assertNull(resolve(text, listOf("reference")))
        assertNull(resolve("Explain the concept of time", latest = image))
    }

    @Test
    fun popupAndReviewUseTheCurrentPromptAndTheSamePinnedModel() {
        draft.configure(job.retryForm().copy(references = listOf("stale"), parent = "old", mask = "private"))
        val form = requireNotNull(resolve("  /IMAGE   winter coast "))
        assertNull(form.mask)
        assertEquals(model, form.select(form.available(listOf(model, model.copy(profileUid = "other")), false)))
        assertEquals(job.copy(prompt = "winter coast"), form.request(model))
        draft.clear()
        assertEquals(StudioForm(prompt = "Draw a portrait", quality = StudioQuality.FAST), resolve("Draw a portrait"))
    }

    @Test
    fun currentPhotoWinsOverThePreviousTurnAndOldReferences() {
        val followUp = requireNotNull(resolve("Make it cinematic", latest = image))
        assertEquals(listOf(image.path), followUp.references)
        assertEquals(image.id, followUp.parent)
        assertEquals(StudioOperation.EDIT, followUp.operation)
        draft.configure(followUp.copy(style = "Anime"))
        val replacement = requireNotNull(resolve("Make it cinematic", listOf("new"), image))
        assertEquals(listOf("new"), replacement.references)
        assertNull(replacement.parent)
        assertNull(resolve("Make it cinematic"))
        assertEquals(emptyList<String>(), resolve("Draw a portrait", latest = image)?.references)
    }

    @Test
    fun privateDraftClearsCloudIdentityAndProviderSpecificOptions() {
        draft.configure(job.retryForm())
        val secured = requireNotNull(resolve("Draw a portrait", privateMode = true))
        assertEquals(StudioRoute.DEVICE, secured.route)
        assertNull(secured.key)
        assertEquals("", secured.resolution)
        assertEquals("", secured.seed)
        assertEquals(emptyList<StudioModel>(), secured.available(listOf(model), true))
    }

    @Test
    fun editingFailedPromptKeepsSeedAndCustomDimensionsUntilCancelled() {
        val original = job.copy(ratio = "", resolution = "1024x768")
        draft.beginRetry(original)
        assertEquals(model.label, draft.editingPrompt)
        val form = requireNotNull(resolve("A winter morning"))
        assertEquals(original.copy(prompt = "A winter morning"), form.request(model))
        draft.clear()
        assertNull(draft.editingPrompt)
        assertNull(resolve("A winter morning"))
    }

    @Test
    fun answeringFirstPreservesOnlyTheReviewedOptionsForTheIllustration() {
        draft.configure(job.retryForm().copy(references = listOf("discard"), mask = "discard", localCaption = "discard"))
        val next = draft.illustrationDraft()
        draft.clear()
        draft.configure(StudioForm(style = "Anime"))
        val form = requireNotNull(next.resolve("Draw a mountain", emptyList(), null, StudioQuality.FAST, false, true))
        assertEquals(job.copy(prompt = "Draw a mountain"), form.request(model))
        val privateForm = requireNotNull(next.resolve("Draw a mountain", emptyList(), null, StudioQuality.FAST, true, true))
        assertEquals(StudioRoute.DEVICE, privateForm.route)
        assertNull(privateForm.key)
    }

    @Test
    fun retryCaptionSurvivesQuickSettingsButIsNotReusedByFreshRequests() {
        val original = job.copy(localCaption = "Keep only for this retry")
        draft.beginRetry(original)
        draft.configure(original.retryForm().copy(style = "Anime"))
        assertEquals(original.copy(style = "Anime"), requireNotNull(resolve(job.prompt)).request(model))
        val other = draft.illustrationDraft().resolve("Draw the ocean", emptyList(), null, StudioQuality.FAST, false, true)
        assertEquals("", other?.localCaption)
        assertNull(other?.key)
    }

    @Test(expected = IllegalArgumentException::class)
    fun retriesWithFilesRequireAVisibleReviewOfThoseFiles() {
        draft.beginRetry(job.copy(operation = StudioOperation.EDIT, references = listOf("photo")))
    }
}
