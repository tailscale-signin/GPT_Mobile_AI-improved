package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FreePhotoSearchTest {
    private fun photo(id: Int, page: String = "https://wordpress.org/$id") = """{
        "id":"d6d47189-0835-49cc-916d-${id.toString().padStart(12, '0')}",
        "title":"Picture $id","category":"photograph","creator":"Photographer","source":"wordpress","mature":false,
        "foreign_landing_url":"$page","license":"cc0","license_url":"https://creativecommons.org/publicdomain/zero/1.0/"
    }"""

    private fun result(vararg photos: String) = """{"results":[${photos.joinToString(",")}]}"""
    private fun series(start: Int, count: Int = 4) = result(*(start until start + count).map { photo(it) }.toTypedArray())
    private fun topics(vararg names: String) = names.map { PhotoTopic(it, it) }
    private fun ready(hit: PhotoHit) = hit.copy(thumbnail = "", previewId = hit.title)

    private fun engine(
        strict: Boolean = false,
        limit: Int = 24,
        perSearch: Int = 4,
        parallelism: Int = 3,
        allowed: (FreePhotoSource) -> Boolean = { true },
        accepts: (String) -> Boolean = { true },
        reserve: suspend () -> Boolean = { true },
        preview: suspend (PhotoHit) -> PhotoHit? = { ready(it) },
        search: suspend (PhotoRequest) -> String?
    ) = FreePhotoSearch(perSearch, strict, limit, parallelism, allowed, accepts, reserve, search, preview)

    internal fun fixture(source: FreePhotoSource): String = when (source) {
        FreePhotoSource.OPENVERSE, FreePhotoSource.WORDPRESS -> series(1, 1)
        FreePhotoSource.COMMONS ->
            """
            {"query":{"pages":[{"title":"File:Mars.jpg","imageinfo":[{"mime":"image/jpeg",
            "thumburl":"https://upload.wikimedia.org/Mars.jpg","descriptionurl":"https://commons.wikimedia.org/wiki/File:Mars.jpg",
            "extmetadata":{"LicenseShortName":{"value":"Public domain"}}}]}]}}
        """
        FreePhotoSource.NASA ->
            """
            {"collection":{"items":[{"data":[{"title":"Mars","media_type":"image","nasa_id":"MSL1"}],
            "links":[{"rel":"preview","href":"https://images-assets.nasa.gov/image/MSL1/MSL1~thumb.jpg"}]}]}}
        """
        FreePhotoSource.ART_INSTITUTE ->
            """
            {"config":{"iiif_url":"https://www.artic.edu/iiif/2"},"data":[
            {"title":"Mars","image_id":"94cec95f-7b39-426c-8782-364f26f0243d","id":123,"is_public_domain":true}]}
        """
        FreePhotoSource.LIBRARY_OF_CONGRESS ->
            """
            {"results":[{"id":"https://www.loc.gov/item/123/","title":"Mars","image_url":["//tile.loc.gov/mars.jpg"]}]}
        """
        FreePhotoSource.TAVILY ->
            """
            {"results":[{"url":"https://commons.wikimedia.org/wiki/File:Mars.jpg","title":"Mars","images":["https://upload.wikimedia.org/Mars.jpg"]}]}
        """
    }

    @Test
    fun everySourceCanDeliverTheFirstPreviewAtEveryEffortWithoutOverridingStrictSearch() = runBlocking {
        val filtered = setOf(FreePhotoSource.OPENVERSE, FreePhotoSource.WORDPRESS, FreePhotoSource.TAVILY)
        for (effort in IntelligenceEffort.entries) {
            for (source in FreePhotoSource.entries) {
                val prompt = "Search ${source.label} for pictures of Mars"
                val topics = FreePhotoPlan.topics(prompt, effort)
                for (strict in listOf(false, true)) {
                    val case = "$prompt ($effort, strict=$strict)"
                    val expected = if (!strict || source in filtered) 1 else 0
                    val requests = mutableListOf<PhotoRequest>()
                    val photos = mutableListOf<PhotoHit>()
                    var reservations = 0
                    val collector = engine(
                        strict = strict,
                        limit = effort.budget.results,
                        parallelism = effort.budget.parallelism,
                        reserve = { ++reservations <= effort.budget.searches }
                    ) {
                        requests.add(it)
                        fixture(source)
                    }
                    assertEquals(case, expected, collector.collect(topics) { photos.addAll(it.photos) })
                    assertEquals(case, expected, reservations)
                    assertEquals(case, expected, requests.size)
                    assertEquals(case, expected, photos.size)
                    if (expected == 1) {
                        assertEquals(case, FreePhotoSources.request(source, "Mars"), requests.single())
                        assertEquals(case, source.label, photos.single().provider)
                        assertTrue(case, photos.single().previewId.isNotBlank())
                    }
                }
            }
        }
    }

    @Test
    fun namedSourceIsNeverSilentlySubstituted() = runBlocking {
        val requested = FreePhotoPlan.topics("NASA photos of Earth", IntelligenceEffort.INSTANT)
        for (available in listOf(false, true)) {
            val requests = mutableListOf<PhotoRequest>()
            val search = engine(allowed = { available || it != FreePhotoSource.NASA }) {
                requests.add(it)
                null
            }
            assertEquals(0, search.collect(requested) { fail() })
            assertEquals(if (available) 1 else 0, requests.size)
        }
    }

    @Test
    fun requestTimeoutFallsBackAndPreviewTimeoutLeavesOtherPreviewsUsable() = runBlocking {
        val requests = mutableListOf<PhotoRequest>()
        val photos = mutableListOf<PhotoHit>()
        var active = 0
        var peak = 0
        val search = engine(preview = {
            if (it.title == "Picture 1") withTimeout(0L) { fail() }
            peak = maxOf(peak, ++active)
            delay(2)
            active--
            ready(it)
        }) {
            requests.add(it)
            if (requests.size == 1) withTimeout(0L) { fail() }
            series(1, 5)
        }
        assertEquals(4, search.collect(topics("Mars")) { photos.addAll(it.photos) })
        assertEquals(listOf("images-api.nasa.gov", "api.openverse.org"), requests.map { URI(it.url).host })
        assertEquals(listOf("Picture 2", "Picture 3", "Picture 4", "Picture 5"), photos.map { it.title })
        assertEquals(2, peak)
    }

    @Test
    fun strictFilteringExcludesUnfilteredSourcesEvenForSpecialistTopics() = runBlocking {
        for ((topic, host) in listOf("Mars" to "images-api.nasa.gov", "Monet" to "api.artic.edu", "Vintage photos" to "www.loc.gov")) {
            val calls = mutableListOf<String>()
            val normal = engine {
                calls.add(URI(it.url).host)
                null
            }
            assertEquals(0, normal.collect(topics(topic)) { fail() })
            assertEquals(listOf(host, "api.openverse.org", "commons.wikimedia.org", "api.openverse.org", "api.tavily.com"), calls)
            val strict = mutableListOf<PhotoRequest>()
            engine(strict = true) {
                strict.add(it)
                null
            }.collect(topics(topic)) { fail() }
            assertEquals(listOf("api.openverse.org", "api.openverse.org", "api.tavily.com"), strict.map { URI(it.url).host })
            assertTrue("source=wordpress" in strict[1].url)
            assertEquals("keyless", strict.last().headers["X-Tavily-Access-Mode"])
        }
    }

    @Test
    fun failedEngineAndEmptyPagesFallThroughToAnEligibleSource() = runBlocking {
        val calls = mutableListOf<PhotoRequest>()
        val groups = mutableListOf<PhotoGroup>()
        val search = engine {
            calls.add(it)
            when (calls.size) {
                1 -> throw IOException("offline")
                2 -> "not JSON"
                else -> series(1)
            }
        }
        assertEquals(4, search.collect(topics("Rivers")) { groups.add(it) })
        assertEquals(3, calls.size)
        assertTrue(groups.single().photos.all { it.provider == FreePhotoSource.WORDPRESS.label })
    }

    @Test
    fun partialRowsUseRemainingReservationsAfterEveryTopicGetsItsTurn() = runBlocking {
        var reservations = 0
        val calls = mutableListOf<String>()
        val groups = mutableListOf<PhotoGroup>()
        val search = engine(
            strict = true,
            parallelism = 1,
            reserve = { ++reservations <= 3 }
        ) {
            calls.add(it.url)
            when {
                "q=Rome" in it.url -> series(40)
                "source=wordpress" in it.url -> series(20)
                else -> series(1, 1)
            }
        }
        assertEquals(8, search.collect(topics("Paris", "Rome")) { groups.add(it) })
        assertTrue("q=Paris" in calls[0] && "q=Rome" in calls[1] && "source=wordpress" in calls[2])
        assertEquals(3, reservations)
        assertEquals(listOf("Paris", "Rome"), groups.map { it.title })
        assertEquals(listOf("Picture 1", "Picture 20", "Picture 21", "Picture 22"), groups[0].photos.map { it.title })
    }

    @Test
    fun sourceAndPagePolicyApplyBeforeAnyRetrievalOrPreview() = runBlocking {
        var reservations = 0
        val seen = mutableListOf<String>()
        val groups = mutableListOf<PhotoGroup>()
        val search = engine(
            allowed = { it == FreePhotoSource.OPENVERSE },
            accepts = { "wordpress.org" in it },
            reserve = {
                reservations++
                true
            },
            preview = {
                seen.add(it.title)
                ready(it)
            }
        ) {
            result(photo(1, "https://excluded.org/file"), photo(2), photo(3, "https://wordpress.org/2/#section"), photo(4))
        }
        assertEquals(2, search.collect(topics("Moon")) { groups.add(it) })
        assertEquals(listOf("Picture 2", "Picture 4"), seen)
        assertEquals(1, reservations)
        val none = engine(allowed = { false }, reserve = {
            fail()
            true
        }) {
            fail()
            null
        }
        assertEquals(0, none.collect(topics("Paris")) { fail() })
    }

    @Test
    fun duplicateThumbnailsAndEqualBytesDoNotHideNewCandidates() = runBlocking {
        val seen = mutableListOf<String>()
        val groups = mutableListOf<PhotoGroup>()
        val search = engine(
            strict = true,
            parallelism = 1,
            preview = { hit ->
                seen.add(hit.title)
                when (hit.title) {
                    "Picture 4" -> ready(hit).copy(previewId = "Picture 2")
                    "Picture 5" -> hit
                    "Picture 6" -> null
                    else -> ready(hit)
                }
            }
        ) {
            if ("q=Paris" in it.url) series(1, 2) else result(photo(1, "https://wordpress.org/other"), photo(3), photo(4), photo(5), photo(6), photo(7))
        }
        assertEquals(4, search.collect(topics("Paris", "Rome")) { groups.add(it) })
        assertEquals(7, seen.size)
        assertEquals(listOf("Picture 1", "Picture 2", "Picture 3", "Picture 7"), groups.flatMap { it.photos }.map { it.title })
    }

    @Test
    fun grantExhaustionKeepsApprovedResultsAndStopsAllFutureSearches() = runBlocking {
        var reservations = 0
        var calls = 0
        val titles = mutableListOf<String>()
        val search = engine(reserve = { ++reservations <= 2 }) { series(++calls * 10, 1) }
        assertEquals(2, search.collect(topics("A", "B", "C", "D", "E")) { titles.add(it.title) })
        assertEquals(3, reservations)
        assertEquals(2, calls)
        assertEquals(listOf("A", "B"), titles)
    }

    @Test
    fun flowEmissionIsOrderedOnTheParentAndParallelWorkIsBounded() = runBlocking {
        val active = AtomicInteger()
        var peak = 0
        val groups = flow<PhotoGroup> {
            val parent = currentCoroutineContext()[Job]
            val search = engine(
                limit = 5,
                parallelism = 20,
                reserve = {
                    assertTrue(currentCoroutineContext()[Job] === parent)
                    true
                }
            ) {
                peak = maxOf(peak, active.incrementAndGet())
                val index = it.url.substringAfter("q=").substringBefore('&').toInt()
                delay(if (index == 1) 20L else 2L)
                active.decrementAndGet()
                series(index * 10)
            }
            assertEquals(5, search.collect(topics("1", "2", "3", "4", "4")) { emit(it) })
        }.toList()
        assertEquals(3, peak)
        assertEquals(listOf("1", "2", "3", "4"), groups.map { it.title })
        assertEquals(listOf(2, 1, 1, 1), groups.map { it.photos.size })
    }

    @Test
    fun singlePhotoIntentKeepsOnePreviewEvenAtUltra() = runBlocking {
        val requested = FreePhotoPlan.topics("Show me one photo of France", IntelligenceEffort.ULTRA)
        assertTrue(requested.single().single)
        var attempts = 0
        val search = engine(preview = {
            attempts++
            ready(it)
        }) { series(1, 12) }
        assertEquals(1, search.collect(requested) { assertEquals(1, it.photos.size) })
        assertEquals(1, attempts)
    }

    @Test
    fun resultCapsLeaveRoomForBreadthAndRedistributeUnusedSlots() = runBlocking {
        for (perSearch in 1..4) {
            val one = engine(limit = 20, perSearch = perSearch, allowed = { it == FreePhotoSource.OPENVERSE }) { series(1, 12) }
            assertEquals(perSearch, one.collect(topics("A")) {})
        }
        val search = engine(limit = 4, allowed = { it == FreePhotoSource.OPENVERSE }) { if ("q=A" in it.url) series(1) else null }
        assertEquals(4, search.collect(topics("A", "B")) {})
        val capped = engine(limit = 100) { series(it.url.substringAfter("q=").substringBefore('&').toInt() * 12, 12) }
        assertEquals(24, capped.collect(topics("1", "2", "3", "4", "5", "6", "7")) { assertEquals(4, it.photos.size) })
        assertEquals(
            0,
            engine(limit = 0) {
                fail()
                null
            }.collect(topics("A")) { fail() }
        )
    }

    @Test
    fun brokenPreviewsAreBoundedAndExternalCancellationAlwaysPropagates() = runBlocking {
        var attempts = 0
        var calls = 0
        val broken = engine(strict = true, preview = {
            attempts++
            throw IOException("missing")
        }) { series(++calls * 12, 12) }
        assertEquals(0, broken.collect(topics("Paris")) { fail() })
        assertEquals(8, attempts)
        for (cancel in listOf(
            engine { throw CancellationException("search cancelled") },
            engine(preview = { throw CancellationException("preview cancelled") }) { series(1) }
        )) {
            try {
                cancel.collect(topics("Paris")) { fail() }
                fail("cancelled collection returned normally")
            } catch (expected: CancellationException) {
                assertTrue(expected.message.orEmpty().endsWith("cancelled"))
            }
        }
    }
}
