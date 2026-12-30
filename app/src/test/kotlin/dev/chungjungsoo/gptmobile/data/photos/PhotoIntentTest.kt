package dev.chungjungsoo.gptmobile.data.photos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoIntentTest {
    private fun check(expected: PhotoIntent, vararg prompts: String) {
        for (prompt in prompts) assertEquals(prompt, expected, PhotoIntent.of(prompt))
    }

    @Test
    fun looseWordingAndFollowUpsStillAskForPhotos() = check(
        PhotoIntent.REQUESTED,
        "Could you show me photos?",
        "Show me picture france paris",
        "Search france photos",
        "show pics",
        "any pictures of that?",
        "photos please",
        "Kyoto images",
        "I want to see some images of the northern lights",
        "Tell me about Lisbon and include a few photos",
        "Mostra-me fotos dos Açores",
        "Muéstrame imágenes de Madrid",
        "montre-moi des photos de Lyon"
    )

    @Test
    fun visualQuestionsOfferPhotosWithoutDemandingThem() = check(
        PhotoIntent.HELPFUL,
        "How does paris look like?",
        "What does a pangolin look like?",
        "Best beaches in Portugal",
        "Plan a 3 day itinerary for Rome",
        "Which dog breeds are good with kids?",
        "What is brutalist architecture?",
        "À quoi ressemble Marseille ?"
    )

    @Test
    fun helpfulPublicFigurePhotosRemainEligibleAtEveryEffort() {
        val intent = PhotoIntent.of("Is Hulk Hogan dead?")
        assertEquals(PhotoIntent.HELPFUL, intent)
        for (ultra in listOf(false, true)) {
            assertTrue(intent.keepPhotoTool(ultra, available = true))
            assertEquals(false, intent.keepPhotoTool(ultra, available = false))
            assertEquals(false, PhotoIntent.NONE.keepPhotoTool(ultra, available = true))
        }
    }

    @Test
    fun workOnFilesCodeOrOwnPicturesNeverBecomesAPhotoSearch() = check(
        PhotoIntent.NONE,
        "Generate an image of a cat",
        "Edit this photo",
        "Describe the attached picture",
        "What does this photo mean?",
        "compress images",
        "Show me docker images",
        "Show images in HTML",
        "Fetch images from a URL in Python",
        "Who took the photos of the moon?",
        "How do I search for photos?",
        "Do you like sunset photos?",
        "Explain pictures of flowers"
    )

    @Test
    fun ordinaryRequestsAndRefusalsStayTextOnly() {
        check(
            PhotoIntent.NONE,
            "Hello",
            "What does the code look like?",
            "How does my resume look?",
            "What does this look like to you?",
            "Show me how to boil an egg",
            "Tell me about Paris without photos",
            "Beaches in Portugal, text only",
            "What's 17% of 240?",
            "Summarize the article"
        )
        assertEquals(PhotoIntent.NONE, PhotoIntent.of("Show me photos of Rome. " + "x".repeat(700)))
        assertEquals("", PhotoIntent.NONE.guidance())
        assertTrue("show_photos" in PhotoIntent.REQUESTED.guidance() && "show_photos" in PhotoIntent.HELPFUL.guidance())
    }

    private val asked = listOf("Show me photos of Lisbon")

    @Test
    fun aReplyToARequestForPhotosIsStillThatRequest() {
        val replies = listOf(
            "For the previous question, I choose Porto",
            "For the previous question, my answer is the old town",
            "You arent showing any",
            "I can't see them",
            "They are not loading",
            "nothing shows up",
            "where are they?",
            "Display it in app",
            "Can you show them here please?",
            "show me",
            "more",
            "try again"
        )
        for (reply in replies) {
            assertEquals(reply, PhotoIntent.NONE, PhotoIntent.of(reply))
            assertEquals(reply, PhotoIntent.REQUESTED, PhotoIntent.of(reply, asked))
            assertTrue(reply, PhotoIntent.isOnlyPhotos(reply, asked))
        }
        // Each complaint in a row keeps the first request open.
        assertEquals(PhotoIntent.REQUESTED, PhotoIntent.of("Display it in app", asked + "For the previous question, I choose Porto" + "You arent showing any"))
        // A question the model may choose to illustrate becomes a request once the user asks to see it.
        assertEquals(PhotoIntent.REQUESTED, PhotoIntent.of("show me", listOf("What does a pangolin look like?")))
        assertEquals(PhotoIntent.HELPFUL, PhotoIntent.of("what about Porto?", asked))
        // A bare "yes" depends on what was offered.
        assertEquals(PhotoIntent.REQUESTED, PhotoIntent.of("yes please", asked, "Would you like more of the coast?"))
        assertEquals(PhotoIntent.NONE, PhotoIntent.of("yes please", asked, "Here is the old town."))
    }

    @Test
    fun anotherTopicClosesTheRequestForPhotos() {
        for (reply in listOf("Display it in app", "I can't see them", "more", "show me")) {
            assertEquals(reply, PhotoIntent.NONE, PhotoIntent.of(reply, emptyList()))
            assertEquals(reply, PhotoIntent.NONE, PhotoIntent.of(reply, asked + "What's 17% of 240?"))
            assertEquals(reply, PhotoIntent.NONE, PhotoIntent.of(reply, listOf("Write a haiku about rain")))
        }
        for (reply in listOf("Thanks, that is lovely", "How old is that tower?", "Show the code", "I can't see my uploaded picture", "no more photos", "what about its history?", "Translate that to French")) {
            assertEquals(reply, PhotoIntent.NONE, PhotoIntent.of(reply, asked))
        }
    }

    @Test
    fun onlyARequestWithoutOtherWorkCountsAsPhotosAlone() {
        for (prompt in listOf("Show me pictures", "Could you show me photos of Rome?", "pictures of the northern lights please", "Kyoto images", "Search france photos")) {
            assertTrue(prompt, PhotoIntent.isOnlyPhotos(prompt))
        }
        for (prompt in listOf("Tell me about Lisbon and include a few photos", "Explain volcanoes and show me pictures", "Compare Rome and Paris with photos", "What does a pangolin look like?", "What's 17% of 240?", "Show me docker images")) {
            assertEquals(prompt, false, PhotoIntent.isOnlyPhotos(prompt))
        }
    }
}
