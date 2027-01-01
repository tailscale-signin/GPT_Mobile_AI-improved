package dev.chungjungsoo.gptmobile.data.photos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoRelevanceTest {
    private fun hit(title: String, page: String) = PhotoHit(title, "https://preview.example/1", page, page.substringAfter("://").substringBefore('/'), "Unknown", "", "Fixture")

    private fun titles(hits: List<PhotoHit>) = hits.map { it.title }

    @Test
    fun aPageOfUnrelatedResultsShowsNothing() {
        val unrelated = listOf(
            hit("Golf talks live: digital series", "https://golf.example/media-centre/talks-live-digital-series"),
            hit("Sports channel launches for new customers", "https://stream.example/sports-channel-launches"),
            hit("Shows", "https://radio.example/ottawa/shows")
        )
        assertEquals(emptyList<PhotoHit>(), PhotoRelevance.select("Provence lavender fields", unrelated).relevant)
        assertEquals(emptyList<PhotoHit>(), PhotoRelevance.select("Provence lavender fields", unrelated).doubtful)
    }

    @Test
    fun oneSharedWordIsNotTheSubject() {
        val french = listOf(
            hit("15 beginning French phrases to learn", "https://blog.example/french-phrases"),
            hit("Importance of the French language", "https://language.example/importance-french-language/"),
            hit("French lemon tart", "https://food.example/recipe/french-lemon-tart"),
            hit("French alphabet: pronunciation and tips", "https://learn.example/french-alphabet")
        )
        val good = hit("Aerial view of Nice on the French Riviera", "https://travel.example/nice")
        assertEquals(emptyList<PhotoHit>(), PhotoRelevance.select("French Riviera", french).relevant)
        assertEquals(listOf(good.title), titles(PhotoRelevance.select("French Riviera", french + good).relevant))
    }

    @Test
    fun realResultsSurviveLooseTitlesAccentsPluralsAndSpelling() {
        val paris = listOf(
            hit("Arc de triomphe at dawn, paris, france", "https://stock.example/photos/paris-landmark"),
            hit("View of Eiffel Tower and river Seine at sunrise", "https://stock.example/search?k=paris+landmark"),
            hit("City skyline at sunset", "https://stock.example/photos/paris-landmarks")
        )
        assertEquals(titles(paris), titles(PhotoRelevance.select("Paris landmarks", paris).relevant))
        val azores = listOf(hit("Sete Cidades, Azores", "https://travel.example/sete-cidades"), hit("Lagoa do Fogo nos Açores", "https://viagem.example/lagoa"))
        assertEquals(2, PhotoRelevance.select("Açores", azores).relevant.size)
        assertEquals(2, PhotoRelevance.select("azores", azores).relevant.size)
        val castle = listOf(hit("Neuschwanstein Castle in winter", "https://travel.example/castle"))
        assertEquals(1, PhotoRelevance.select("Neuschwanstien castle", castle).relevant.size)
        val tokyo = listOf(hit("東京タワーの夜景", "https://photo.example/1"))
        assertEquals(1, PhotoRelevance.select("東京タワー", tokyo).relevant.size)
    }

    @Test
    fun resultsWithoutADescriptionStayBecauseNothingSpeaksAgainstThem() {
        val bare = (1..4).map { hit("Picture $it", "https://photo.example/$it") }
        assertEquals(titles(bare), titles(PhotoRelevance.select("Mars", bare).relevant))
        assertTrue(PhotoRelevance.select("photos", bare).relevant.size == 4)
        assertTrue(PhotoRelevance.select("Mars", emptyList()).relevant.isEmpty())
    }

    @Test
    fun aNameTheIndexSpellsDifferentlyWaitsForTheOtherEngines() {
        val hits = (1..3).map { hit("Zaanse village windmill $it", "https://travel.example/zaanse-$it") }
        val selection = PhotoRelevance.select("Zaanse Schans", hits)
        assertEquals(emptyList<PhotoHit>(), selection.relevant)
        assertEquals(titles(hits), titles(selection.doubtful))
    }
}
