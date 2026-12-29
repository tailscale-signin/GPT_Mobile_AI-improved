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
}
