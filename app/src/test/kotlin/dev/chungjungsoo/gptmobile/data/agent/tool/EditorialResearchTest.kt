package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.photos.PhotoDeliveryTrace
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.data.photos.PhotoIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorialResearchTest {
    @Test
    fun photoDeliveryDiagnosticsUseOnlyOpaqueTurnSaltedKeys() {
        val preview = "Abcdef012345" + "x".repeat(31)
        assertEquals("Abcdef012345", PhotoDeliveryTrace.key(preview))
        assertEquals(null, PhotoDeliveryTrace.key("https://example.org/private"))
        assertEquals(null, PhotoDeliveryTrace.key("a".repeat(42)))
        assertEquals(null, PhotoDeliveryTrace.key("a".repeat(42) + "/"))
        assertEquals(null, PhotoDeliveryTrace.key(""))
    }

    @Test
    fun mediaToolsNeverOccupyTextEvidenceSlots() {
        assertFalse(textSearchEligible("search_images"))
        assertFalse(textSearchEligible("brave-image-search"))
        assertTrue(textSearchEligible("search_web"))
        assertTrue(textSearchEligible("news_search"))
    }

    @Test
    fun communitySearchRetainsPrimaryEvidence() {
        val topics = SearchTopicPlan.statusTopics(IntelligenceEffort.ULTRA)
        assertEquals(SearchTopicPlan.statusTopics(IntelligenceEffort.PRO).take(2), topics.take(2))
        assertTrue(topics.take(4).any { "community" in it })
        assertEquals(PhotoIntent.HELPFUL, PhotoIntent.of("Is Orion Example dead?"))
        assertEquals(PhotoIntent.NONE, PhotoIntent.of("Who was Orion Example? No photos"))
    }

    @Test
    fun shortLookupKeepsOnlyEligiblePhotoRoutes() {
        val intent = PhotoIntent.of("Is Orion Example dead?")
        assertTrue(intent.keepPhotoTool(ultra = true, available = true))
        assertFalse(intent.keepPhotoTool(ultra = true, available = false))
        assertTrue(intent.keepPhotoTool(ultra = false, available = true))
        assertFalse(PhotoIntent.of("Who was Orion Example? Text only").keepPhotoTool(ultra = true, available = true))
        assertTrue(PhotoIntent.REQUESTED.keepPhotoTool(ultra = false, available = true))
    }

    @Test
    fun decodedQualityBreaksTiesWithoutReplacingTheCorrectSubject() {
        fun hit(title: String, id: String) = PhotoHit(title, id, "https://example.org/$id", "", "", "", "Archive")
        val blurry = hit("Orion Example portrait", "blur")
        val clear = hit("Orion Example portrait", "clear")
        val unrelated = hit("Orion portrait", "wrong")
        val group = PhotoGroup("Orion Example portrait", listOf(blurry, unrelated, clear))
        val selected = EditorialPhotoReview.select(listOf(group), 1) { photo, portrait ->
            assertTrue(portrait)
            if (photo == blurry) 0 else 12
        }
        assertEquals(listOf(clear), selected.single().photos)
    }

    @Test
    fun cleanPortraitBeatsAnAgencyPreviewButNeverAnUnrelatedSubject() {
        val stock = PhotoHit("Orion Example portrait", "a", "https://www.gettyimages.com/detail/1", "", "", "", "Archive")
        val clean = stock.copy(title = "Orion Example at an event", thumbnail = "b", page = "https://example.org/event")
        val other = clean.copy(title = "Orion portrait", thumbnail = "c", page = "https://example.org/other")
        fun first(vararg hits: PhotoHit) = EditorialPhotoReview.select(listOf(PhotoGroup("Orion Example portrait", hits.toList())), 1) { hit, _ ->
            if (hit == clean) 3 else 12
        }.single().photos.single()
        assertEquals(clean, first(stock, clean, other))
        assertEquals(stock, first(stock, other))
        assertEquals(stock, first(stock))
    }

    @Test
    fun portraitComesFirstAndRepeatedPreviewsAreRemoved() {
        fun hit(title: String, id: String) = PhotoHit(title, id, "https://example.org/$id", "", "", "", "Archive")
        val event = hit("Orion Example at a concert", "stage")
        val portrait = hit("Portrait of Orion Example", "face")
        val groups = listOf(
            PhotoGroup("Orion Example", listOf(event, portrait)),
            PhotoGroup("Concert", listOf(event.copy(page = "https://example.org/duplicate")))
        )
        assertEquals(
            listOf(
                PhotoGroup("Orion Example", listOf(portrait)),
                PhotoGroup("Concert", listOf(event.copy(page = "https://example.org/duplicate")))
            ),
            EditorialPhotoReview.select(groups, 2)
        )
    }

    @Test
    fun flexibleEarlierSubjectDoesNotConsumeTheOnlyPreviewOfALaterSubject() {
        fun hit(title: String, id: String) = PhotoHit(title, id, "https://example.org/$id", "", "", "", "Archive")
        val shared = hit("Orion Example portrait career", "shared")
        val alternate = hit("Orion Example interview", "alternate")
        val groups = listOf(
            PhotoGroup("Orion Example portrait", listOf(shared, alternate)),
            PhotoGroup("Orion Example career", listOf(shared.copy(page = "https://example.org/other-page")))
        )
        val selected = EditorialPhotoReview.select(groups, 1)
        assertEquals(2, selected.size)
        assertEquals(listOf(alternate), selected[0].photos)
        assertEquals(listOf(groups[1].photos.single()), selected[1].photos)
        assertEquals(2, selected.flatMap { it.photos }.map { it.thumbnail }.distinct().size)
    }

    @Test
    fun equallyConstrainedSubjectsPreserveTheOriginalEditorialOrder() {
        val shared = PhotoHit("Orion Example portrait", "shared", "https://example.org/shared", "", "", "", "Archive")
        val groups = listOf(
            PhotoGroup("Orion Example portrait", listOf(shared)),
            PhotoGroup("Orion Example career", listOf(shared))
        )
        assertEquals(listOf(groups.first()), EditorialPhotoReview.select(groups, 1))
    }

    @Test
    fun everySubjectGetsAUniquePrimaryPhotoBeforeOptionalSecondaryImages() {
        fun hit(title: String, id: String) = PhotoHit(title, id, "https://example.org/$id", "", "", "", "Archive")
        val primary = hit("Orion Example portrait", "face")
        val shared = hit("Orion Example career concert", "career")
        val alternate = hit("Orion Example interview", "interview")
        val groups = listOf(
            PhotoGroup("Orion Example portrait", listOf(primary, shared, alternate)),
            PhotoGroup("Orion Example career", listOf(shared))
        )
        val selected = EditorialPhotoReview.select(groups, 2)
        assertEquals(listOf(primary, alternate), selected.first().photos)
        assertEquals(listOf(shared), selected.last().photos)
        assertEquals(3, selected.flatMap { it.photos }.map { it.thumbnail }.distinct().size)
        assertTrue(EditorialPhotoReview.select(groups, 0).isEmpty())
    }
}
