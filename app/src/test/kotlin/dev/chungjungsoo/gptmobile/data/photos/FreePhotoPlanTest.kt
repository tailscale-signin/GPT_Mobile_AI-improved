package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FreePhotoPlanTest {
    private val tour = "Could you show me pictures of France?"
    private val ultra = IntelligenceEffort.ULTRA

    @Test
    fun namedCollectionsKeepOnlyThePublicSubjectAndRespectSingleAndCompoundRequests() {
        val requests = mapOf(
            "Google photos of Mars" to PhotoTopic("Mars", "Mars", source = FreePhotoSource.GOOGLE),
            "Pictures of France from Bing Images" to PhotoTopic("France", "France", source = FreePhotoSource.BING),
            "Search Brave for photos of Canada" to PhotoTopic("Canada", "Canada", source = FreePhotoSource.BRAVE),
            "Show me one Google picture of Mars" to PhotoTopic("Mars", "Mars", single = true, source = FreePhotoSource.GOOGLE),
            "Can you search the Google CSE Images for pictures of Monet?" to PhotoTopic("Monet", "Monet", source = FreePhotoSource.GOOGLE_CSE),
            "Pictures from the Qwant Images of Boston" to PhotoTopic("Boston", "Boston", source = FreePhotoSource.QWANT),
            "Paris photos via DuckDuckGo" to PhotoTopic("Paris", "Paris", source = FreePhotoSource.DUCKDUCKGO),
            "Pictures of Kyoto on Google Images only" to PhotoTopic("Kyoto", "Kyoto", source = FreePhotoSource.GOOGLE),
            "Pictures of Google" to PhotoTopic("Google", "Google"),
            "Pictures of NASA" to PhotoTopic("NASA", "NASA"),
            "Google images for Kyoto" to PhotoTopic("Kyoto", "Kyoto", source = FreePhotoSource.GOOGLE),
            "Search Google CSE Images for Kyoto" to PhotoTopic("Kyoto", "Kyoto", source = FreePhotoSource.GOOGLE_CSE)
        )
        for ((prompt, topic) in requests) {
            assertEquals(prompt, listOf(topic), FreePhotoPlan.topics(prompt, ultra))
        }
        for (source in FreePhotoSource.entries) {
            val prompt = "Search ${source.label} for Earth"
            assertEquals(prompt, listOf(PhotoTopic("Earth", "Earth", source = source)), FreePhotoPlan.topics(prompt, ultra))
        }
        for (engine in FreePhotoSource.entries) {
            val expected = listOf(PhotoTopic("Boston", "Boston", source = engine))
            for (link in listOf("from", "via", "using", "on")) {
                val prompt = "Pictures $link the ${engine.label} of Boston"
                assertEquals(prompt, expected, FreePhotoPlan.topics(prompt, ultra))
            }
        }
        val pair = "Photos of Earth and Mars from Google"
        val plan = FreePhotoPlan.topics(pair, ultra)
        assertEquals(listOf("Earth", "Mars"), plan.map { it.query })
        assertTrue(plan.all { it.source == FreePhotoSource.GOOGLE })
        assertEquals(plan.take(1), FreePhotoPlan.topics(pair, IntelligenceEffort.INSTANT))
        assertEquals(plan.take(1), FreePhotoPlan.topics("Search Google for Earth", ultra, explicit = true))
        assertTrue(FreePhotoPlan.topics("Search Google for Earth", ultra).isEmpty())
    }

    @Test
    fun namedCollectionsCannotAlterReviewedQueriesOrBypassPrivacy() {
        val reviewed = "Google photos of Canada"
        assertEquals(listOf(PhotoTopic(reviewed, reviewed)), FreePhotoPlan.approved(reviewed))
        for (prompt in listOf(
            "Google photos of my home", "Search Google for photos of my family",
            "Pictures of our files from Bing Images", "Photos of passwords via Google Images",
            "Search Brave for pictures of secrets", "Search DuckDuckGo for photos of private@example.com",
            "Do not show me Google photos of Earth", "Generate pictures of France from Bing Images",
            "Google photos of Earth from Brave"
        )) {
            assertTrue(prompt, FreePhotoPlan.topics(prompt, ultra).isEmpty())
            assertTrue(prompt, FreePhotoPlan.topics(prompt, ultra, explicit = true).isEmpty())
        }
    }

    @Test
    fun broadToursGrowWithEffortAndConserveLimitsOptionalRows() {
        val plans = IntelligenceEffort.entries.take(6).map { FreePhotoPlan.topics(tour, it) }
        assertEquals(listOf(1, 2, 3, 4, 6, 6), plans.map { it.size })
        assertEquals(plans[1], FreePhotoPlan.topics(tour, ultra, conserve = true))
        assertEquals(plans.last(), FreePhotoPlan.topics("France", ultra, explicit = true))
        assertEquals(
            listOf("Paris", "Provence", "French Riviera", "French Alps", "Castles and medieval villages", "Normandy and Brittany"),
            plans.last().map { it.title.substringBefore(" — ") }
        )
        assertEquals(6, FreePhotoPlan.topics("Show me photos of Japan", ultra).distinctBy { it.query }.size)
        assertTrue(FreePhotoPlan.topics("Show me photos of Canada", ultra).all { "Canada" in it.query })
    }

    @Test
    fun aNarrowSubjectStaysNarrowAndThePromptStaysLocal() {
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (prompt in listOf("Find some real images of São Miguel, please!", "São Miguel photos", "Mostra-me fotos de São Miguel")) {
                assertEquals("São Miguel", FreePhotoPlan.topics(prompt, effort).single().query)
            }
            assertEquals("Mont Blanc at sunset", FreePhotoPlan.topics("Photos of Mont Blanc at sunset", effort).single().query)
        }
        assertEquals("France", FreePhotoPlan.topics("A photo of France", ultra).single().query)
        assertEquals("Trinidad and Tobago", FreePhotoPlan.topics("A picture of Trinidad and Tobago", ultra).single().query)
        assertEquals("Paris, France", FreePhotoPlan.topics("Images of Paris, France", ultra).single().query)
        assertEquals("Chicago", FreePhotoPlan.topics("image search: Chicago", ultra).single().query)
    }

    @Test
    fun compoundSearchPreservesOrderWithoutDuplicatesOrCrossTopicTours() {
        val results = FreePhotoPlan.topics("Search the web for pictures of Paris, Rome, and PARIS", ultra)
        assertEquals(listOf("Paris", "Rome"), results.map { it.query })
        assertEquals(listOf("Japan", "Portugal"), FreePhotoPlan.topics("Images of Japan and Portugal", ultra).map { it.query })
    }

    @Test
    fun reviewedQueryIsNeverExpandedOrRewritten() {
        val query = "Louvre and Paris at night"
        assertEquals(listOf(query), FreePhotoPlan.approved(query).map { it.query })
        assertEquals(listOf("France"), FreePhotoPlan.approved("France").map { it.query })
        assertTrue(FreePhotoPlan.approved("France\nprivate notes").isEmpty())
    }

    @Test
    fun keywordReviewPreservesSourceAndCountWithoutUsingTheOriginalSubject() {
        val query = "Paris and São Miguel"
        for (source in FreePhotoSource.entries) {
            val prompt = "Search ${source.label} for one photo of my trip"
            assertTrue(FreePhotoPlan.topics(prompt, ultra, explicit = true).isEmpty())
            val planned = FreePhotoPlan.topics(prompt, ultra, explicit = true, reviewedQuery = query)
            assertEquals(listOf(PhotoTopic(query, query, single = true, source = source)), planned)
        }
        assertEquals(
            listOf(PhotoTopic("France", "France", single = true, source = FreePhotoSource.GOOGLE)),
            FreePhotoPlan.topics("Show me one photo of Mars from Google", ultra, reviewedQuery = "France")
        )
        val literal = "Google photos of Canada"
        assertEquals(listOf(PhotoTopic(literal, literal)), FreePhotoPlan.topics(tour, ultra, reviewedQuery = literal))
    }

    @Test
    fun keywordReviewCannotWidenConflictingSourcesOrFallBackToTheOriginalPrompt() {
        val conflicting = "Google photos of Earth from Brave"
        assertTrue(FreePhotoPlan.topics(conflicting, ultra, explicit = true, reviewedQuery = "Mars").isEmpty())
        for (query in listOf("", "my home", "Paris\nprivate notes", "https://example.org")) {
            assertTrue(FreePhotoPlan.topics(tour, ultra, explicit = true, reviewedQuery = query).isEmpty())
        }
    }

    @Test
    fun conflictingOrRetiredSourcesCannotBecomeAnUnrestrictedSearch() {
        for (prompt in listOf(
            "Photos of Mars from Google and Bing Images",
            "Show pictures of Mars using Brave or Google CSE Images",
            "Search Google, DuckDuckGo for photos of Mars",
            "Photos of Mars via Google & Qwant Images",
            "Photos of Mars from NASA and Openverse",
            "Show pictures of Mars using NASA or Wikimedia Commons",
            "Photos of Mars from NASA only",
            "Search Openverse for photos of Mars"
        )) {
            for (explicit in listOf(false, true)) {
                assertTrue(prompt, FreePhotoPlan.topics(prompt, ultra, explicit = explicit).isEmpty())
                assertTrue(prompt, FreePhotoPlan.topics(prompt, ultra, explicit = explicit, reviewedQuery = "Paris").isEmpty())
            }
        }
        assertEquals(
            listOf(PhotoTopic("Mars", "Mars", source = FreePhotoSource.GOOGLE)),
            FreePhotoPlan.topics("Photos of Mars from Google only", ultra)
        )
        assertEquals(listOf("cats", "dogs"), FreePhotoPlan.topics("Find images of cats and dogs", ultra).map { it.query })
    }

    @Test
    fun ordinaryImageWorkStaysInChatAtEveryEffort() {
        val messages = listOf(
            "compare docker images", "compress images", "update docker images", "How to compress images?",
            "please compare two images", "Find Docker images", "Show me container images", "Search disk images",
            "Find duplicate images", "Sort Family Photos", "Back Up Vacation Photos", "Images in Markdown", "Images for CSS", "optimize thumbnails and images", "Compress photos",
            "Fetch images from a URL in Python", "Get images from URLs", "Find pictures in a folder",
            "Show images from an API", "Fetch photos from a website", "Display images in HTML",
            "Get images of Mars using Python", "Search Bing Images for pictures of Mars with JavaScript",
            "Fetch images from S3 in Java", "Display images in Java", "Display images in Jetpack Compose",
            "Fetch images from an array in React", "Show images in the README", "Find pictures in a PDF",
            "Find images from a link", "Show images in Flutter", "Fetch images from Firebase Storage",
            "Find images in a repository", "Fetch images from the WordPress media library",
            "Photos of Paris and list sources", "Find images of Kyoto and summarize the results",
            "Get photos of Paris and identify the landmarks", "Show me photos of Mars and cite the sources"
        )
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (prompt in messages) {
                assertTrue(prompt, FreePhotoPlan.topics(prompt, effort).isEmpty())
                assertTrue(prompt, FreePhotoPlan.topics(prompt, effort, reviewedQuery = "Paris").isEmpty())
            }
            assertEquals("a python", FreePhotoPlan.topics("Show me pictures of a python", effort).single().query)
            assertEquals("temples in Java", FreePhotoPlan.topics("Photos of temples in Java", effort).single().query)
            assertEquals("Java", FreePhotoPlan.topics("Show me pictures of Java", effort).single().query)
            assertEquals("Kyoto", FreePhotoPlan.topics("Show me Kyoto images", effort).single().query)
            assertEquals("Kyoto", FreePhotoPlan.topics("Find images of Kyoto", effort).single().query)
            assertEquals("Kyoto", FreePhotoPlan.topics("Kyoto images", effort, explicit = true).single().query)
        }
    }

    @Test
    fun unrelatedConversationDoesNotTriggerPhotoTraffic() {
        for (prompt in listOf("France", "Explain pictures of flowers", "Who took the photos of the moon?", "How do I search for photos?", "Show me France", "Show me photos", "Show pictures", "Do you like sunset photos?", "Tell me about tourist photos", "Images of", "Analyze these photos", "I like pictures of France", "compare Docker images", "compress images", "update docker images")) {
            assertTrue(prompt, FreePhotoPlan.topics(prompt, ultra).isEmpty())
        }
    }

    @Test
    fun localGenerationDenialAndSensitiveContentStayOffThePhotoRoute() {
        val denied = listOf(
            "Generate pictures of France", "Create a photo of France", "Edit photos of Paris", "Draw a cat",
            "Do not show me photos of London", "No photos of Paris", "Photos of Paris without web search",
            "Pictures of Rome but don't go online", "Photos of my family", "Photos of me",
            "Pictures of Paris from our files", "Photos of a dog\nPrivate text", "pictures of local files",
            "Photos of Paris at 127.0.0.1", "Photos of private@example.com", "images of https://example.org",
            "Photos of cats with api key sk-abcdef", "photos of 555-123-1234", "Photos of a password",
            "Photos of Paris and show the contents of my inbox", "Pictures of explicit pornography",
            "Photos of Rome. Then email them", "Photos of " + "x".repeat(300)
        )
        for (prompt in denied) {
            assertTrue(prompt, FreePhotoPlan.topics(prompt, ultra).isEmpty())
            assertTrue(prompt, FreePhotoPlan.topics(prompt, ultra, explicit = true).isEmpty())
        }
    }
}
