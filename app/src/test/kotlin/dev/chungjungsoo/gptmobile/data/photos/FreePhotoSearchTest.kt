package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.io.IOException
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
    private fun photo(id: Int, page: String = "https://example.org/$id", source: FreePhotoSource = FreePhotoSource.BRAVE): String {
        val original = "https://example.org/$id.jpg"
        val title = "Picture $id"
        val bingThumb = "https://tse1.mm.bing.net/th?id=OIP.$id"
        return when (source) {
            FreePhotoSource.BRAVE ->
                """{"title":"$title","url":"$page","thumbnail":{"src":"https://imgs.search.brave.com/$id"},"properties":{"url":"$original"}}"""
            FreePhotoSource.GOOGLE, FreePhotoSource.GOOGLE_CSE ->
                """{"titleNoFormatting":"$title","originalContextUrl":"$page","tbUrl":"https://encrypted-tbn0.gstatic.com/images?q=tbn:$id","unescapedUrl":"$original"}"""
            FreePhotoSource.BING -> {
                val metadata = """{"purl":"$page","turl":"$bingThumb","murl":"$original","t":"$title"}"""
                val encoded = metadata.replace("\"", "&quot;")
                """<a class="iusc" m="$encoded" href="/images/search"><img alt="$title" src="$bingThumb"></a>"""
            }
            FreePhotoSource.DUCKDUCKGO ->
                """{"title":"$title","url":"$page","image":"$original","thumbnail":"$bingThumb"}"""
            FreePhotoSource.QWANT ->
                """{"title":"$title","url":"$page","media":"$original","thumbnail":"https://s1.qwant.com/thumbr/$id"}"""
        }
    }

    private fun result(vararg photos: String) = """{"results":[${photos.joinToString(",")}]}"""

    internal fun series(start: Int, count: Int = 4, source: FreePhotoSource = FreePhotoSource.BRAVE): String {
        val items = (start until start + count).map { photo(it, source = source) }
        return when (source) {
            FreePhotoSource.BING -> items.joinToString("", "<html><body>", "</body></html>")
            FreePhotoSource.QWANT ->
                """{"status":"success","data":{"result":{"items":[${items.joinToString(",")}]}}}"""
            else -> result(*items.toTypedArray())
        }
    }

    internal fun fixture(source: FreePhotoSource): String = series(1, 1, source)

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

    @Test
    fun everySourceCanDeliverTheFirstPreviewAtEveryEffortWithoutOverridingStrictSearch() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (source in FreePhotoSource.entries) {
                val prompt = "Search ${source.label} for pictures of Mars"
                val topics = FreePhotoPlan.topics(prompt, effort)
                for (strict in listOf(false, true)) {
                    val case = "$prompt ($effort, strict=$strict)"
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
                    assertEquals(case, 1, collector.collect(topics) { photos.addAll(it.photos) })
                    assertEquals(case, 1, reservations)
                    assertEquals(case, listOf(FreePhotoSources.request(source, "Mars")), requests)
                    val hit = photos.single()
                    assertEquals(case, source.label, hit.provider)
                    assertEquals(case, "https://example.org/1", hit.page)
                    assertTrue(case, hit.previewId.isNotBlank())
                }
            }
        }
    }

    @Test
    fun portraitRankingRunsBeforeTheSinglePreviewLimit() = runBlocking {
        val query = "Orion Example portrait"
        val candidates = listOf(
            PhotoHit("Orion Example wallpaper", "https://example.org/w.jpg", "https://example.org/w", "", "", "", "Archive"),
            PhotoHit("Portrait of Orion Example", "https://example.org/art.jpg", "https://example.org/promotional-art/portrait", "", "", "", "Archive"),
            PhotoHit("Group portrait of Orion Example", "https://example.org/g.jpg", "https://example.org/g", "", "", "", "Archive"),
            PhotoHit("Portrait of Orion Example", "https://example.org/p.jpg", "https://example.org/p", "", "", "", "Archive")
        )
        val groups = mutableListOf<PhotoGroup>()
        val search = FreePhotoSearch(
            perSearch = 1,
            strict = false,
            maxResults = 1,
            parallelism = 1,
            allowed = { true },
            accepts = { true },
            reserve = { true },
            search = { "fixture" },
            preview = { ready(it) },
            parse = { _, _ -> candidates }
        )
        assertEquals(1, search.collect(listOf(PhotoTopic(query, query))) { groups += it })
        assertEquals("Portrait of Orion Example", groups.single().photos.single().title)
        assertEquals("https://example.org/p", groups.single().photos.single().page)
    }

    @Test
    fun anUnavailableEngineCannotConsumeTheNextTopicsLastSearchGrant() = runBlocking {
        val denied = FreePhotoSource.BING
        val other = FreePhotoSource.BRAVE
        for (workers in 1..3) {
            var available = true
            var reservations = 0
            val requests = mutableListOf<FreePhotoSource>()
            val search = engine(
                parallelism = workers,
                allowed = { it != denied || available },
                reserve = { ++reservations <= 2 }
            ) { request ->
                val source = requireNotNull(request.source)
                requests.add(source)
                if (source == denied) {
                    available = false
                    null
                } else {
                    fixture(source)
                }
            }
            val topics = listOf(
                PhotoTopic("Paris", "Paris", source = denied),
                PhotoTopic("Rome", "Rome", source = denied),
                PhotoTopic("Mars", "Mars", source = other)
            )
            assertEquals(1, search.collect(topics) {})
            assertEquals(2, reservations)
            assertEquals(listOf(denied, other), requests)
        }
    }

    @Test
    fun namedSourceIsNeverSilentlySubstituted() = runBlocking {
        for (source in FreePhotoSource.entries) {
            val requested = FreePhotoPlan.topics("Search ${source.label} for pictures of Earth", IntelligenceEffort.INSTANT)
            for (available in listOf(false, true)) {
                val requests = mutableListOf<PhotoRequest>()
                val search = engine(allowed = { available || it != source }) {
                    requests.add(it)
                    null
                }
                assertEquals(0, search.collect(requested) { fail() })
                val expected = if (available) listOf(FreePhotoSources.request(source, "Earth")) else emptyList()
                assertEquals(expected, requests)
            }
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
            series(1, 5, FreePhotoSource.GOOGLE)
        }
        assertEquals(4, search.collect(topics("Mars")) { photos.addAll(it.photos) })
        assertEquals(listOf(FreePhotoSource.BRAVE, FreePhotoSource.GOOGLE).map { FreePhotoSources.request(it, "Mars") }, requests)
        assertEquals(listOf("Picture 2", "Picture 3", "Picture 4", "Picture 5"), photos.map { it.title })
        assertEquals(2, peak)
    }

    @Test
    fun providerOrderIsStableAcrossSubjectsAndStrictSettings() = runBlocking {
        val order = listOf(
            FreePhotoSource.BRAVE,
            FreePhotoSource.GOOGLE,
            FreePhotoSource.BING,
            FreePhotoSource.DUCKDUCKGO,
            FreePhotoSource.GOOGLE_CSE,
            FreePhotoSource.QWANT
        )
        assertEquals(order, FreePhotoSource.entries.toList())
        for (subject in listOf("Mars", "Monet", "Vintage photos")) {
            for (strict in listOf(false, true)) {
                val calls = mutableListOf<PhotoRequest>()
                val search = engine(strict = strict) {
                    calls.add(it)
                    null
                }
                assertEquals(0, search.collect(topics(subject)) { fail() })
                assertEquals(order.map { FreePhotoSources.request(it, subject) }, calls)
            }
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
                else -> series(1, source = FreePhotoSource.BING)
            }
        }
        assertEquals(4, search.collect(topics("Rivers")) { groups.add(it) })
        assertEquals(3, calls.size)
        assertTrue(groups.single().photos.all { it.provider == FreePhotoSource.BING.label })
    }

    @Test
    fun partialRowsUseRemainingReservationsAfterEveryTopicGetsItsTurn() = runBlocking {
        var reservations = 0
        val firstParis = FreePhotoSources.request(FreePhotoSource.BRAVE, "Paris")
        val firstRome = FreePhotoSources.request(FreePhotoSource.GOOGLE, "Rome")
        val secondParis = FreePhotoSources.request(FreePhotoSource.GOOGLE, "Paris")
        val calls = mutableListOf<PhotoRequest>()
        val groups = mutableListOf<PhotoGroup>()
        val search = engine(
            strict = true,
            parallelism = 1,
            reserve = { ++reservations <= 3 }
        ) {
            calls.add(it)
            when (it) {
                firstParis -> series(1, 1)
                firstRome -> series(40, source = FreePhotoSource.GOOGLE)
                secondParis -> series(20, source = FreePhotoSource.GOOGLE)
                else -> error("Unexpected subject or provider")
            }
        }
        assertEquals(8, search.collect(topics("Paris", "Rome")) { groups.add(it) })
        assertEquals(listOf(firstParis, firstRome, secondParis), calls)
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
            allowed = { it == FreePhotoSource.BRAVE },
            accepts = { "example.org" in it },
            reserve = {
                reservations++
                true
            },
            preview = {
                seen.add(it.title)
                ready(it)
            }
        ) {
            result(photo(1, "https://excluded.org/file"), photo(2), photo(3, "https://example.org/2/#section"), photo(4))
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
            allowed = { it == FreePhotoSource.BRAVE },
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
            if (it == FreePhotoSources.request(FreePhotoSource.BRAVE, "Paris")) {
                series(1, 2)
            } else {
                result(photo(1, "https://example.org/other"), photo(3), photo(4), photo(5), photo(6), photo(7))
            }
        }
        assertEquals(4, search.collect(topics("Paris", "Rome")) { groups.add(it) })
        assertEquals(7, seen.size)
        assertEquals(listOf("Picture 1", "Picture 2", "Picture 3", "Picture 7"), groups.flatMap { it.photos }.map { it.title })
    }

    @Test
    fun pendingSharedPageDoesNotBlockIndependentPreviewInAnotherRow() = runBlocking {
        val shared = PhotoHit("Paris Rome photo", "https://example.org/shared.jpg", "https://example.org/shared", "", "", "", "Archive")
        val alternate = PhotoHit("Rome photo", "https://example.org/rome.jpg", "https://example.org/rome", "", "", "", "Archive")
        for (firstSucceeds in listOf(true, false)) {
            val groups = mutableListOf<PhotoGroup>()
            var reservations = 0
            var active = 0
            var peak = 0
            val search = FreePhotoSearch(
                perSearch = 4,
                strict = false,
                maxResults = 2,
                parallelism = 2,
                allowed = { it in setOf(FreePhotoSource.BRAVE, FreePhotoSource.GOOGLE) },
                accepts = { true },
                reserve = { ++reservations <= 2 },
                search = { "fixture" },
                preview = { hit ->
                    peak = maxOf(peak, ++active)
                    delay(2)
                    active--
                    if (!firstSucceeds && hit == shared) null else ready(hit)
                },
                parse = { provider, _ ->
                    if (provider == FreePhotoSource.BRAVE) {
                        listOf(shared)
                    } else {
                        listOf(shared, alternate)
                    }
                }
            )
            val count = search.collect(topics("Paris", "Rome")) { groups.add(it) }
            assertEquals(if (firstSucceeds) 2 else 1, count)
            assertEquals(2, peak)
            assertEquals(listOf("Rome photo"), groups.last().photos.map { it.title })
        }
    }

    @Test
    fun duplicateOriginalAcrossPagesDoesNotConsumeAnotherPreviewWorker() = runBlocking {
        val primary = PhotoHit("Paris Rome photo", "https://example.org/a.jpg", "https://example.org/a", "", "", "", "Archive", original = "https://example.org/shared.jpg")
        val duplicate = primary.copy(thumbnail = "https://example.org/b.jpg", page = "https://example.org/b")
        val alternative = PhotoHit("Rome photo", "https://example.org/c.jpg", "https://example.org/c", "", "", "", "Archive", original = "https://example.org/other.jpg")
        val attempted = mutableListOf<String>()
        val groups = mutableListOf<PhotoGroup>()
        var reservations = 0
        val collector = FreePhotoSearch(
            perSearch = 4,
            strict = false,
            maxResults = 2,
            parallelism = 2,
            allowed = { it in setOf(FreePhotoSource.BRAVE, FreePhotoSource.GOOGLE) },
            accepts = { true },
            reserve = { ++reservations <= 2 },
            search = { "fixture" },
            preview = { hit ->
                attempted += hit.page
                ready(hit)
            },
            parse = { provider, _ ->
                if (provider == FreePhotoSource.BRAVE) listOf(primary) else listOf(duplicate, alternative)
            }
        )
        assertEquals(2, collector.collect(topics("Paris", "Rome")) { groups += it })
        assertEquals(listOf(primary.page, alternative.page), attempted)
        assertEquals(listOf(primary.page, alternative.page), groups.flatMap { it.photos }.map { it.page })
    }

    @Test
    fun failedOriginalReservationAllowsAnotherPageToSupplyTheImage() = runBlocking {
        val primary = PhotoHit("Paris Rome photo", "https://example.org/a.jpg", "https://example.org/a", "", "", "", "Archive", original = "https://example.org/shared.jpg")
        val fallback = primary.copy(thumbnail = "https://example.org/b.jpg", page = "https://example.org/b")
        val attempted = mutableListOf<String>()
        val groups = mutableListOf<PhotoGroup>()
        var reservations = 0
        val collector = FreePhotoSearch(
            perSearch = 4,
            strict = false,
            maxResults = 2,
            parallelism = 2,
            allowed = { it in setOf(FreePhotoSource.BRAVE, FreePhotoSource.GOOGLE) },
            accepts = { true },
            reserve = { ++reservations <= 2 },
            search = { "fixture" },
            preview = { hit ->
                attempted += hit.page
                if (hit == primary) null else ready(hit)
            },
            parse = { provider, _ ->
                if (provider == FreePhotoSource.BRAVE) listOf(primary) else listOf(fallback)
            }
        )
        assertEquals(1, collector.collect(topics("Paris", "Rome")) { groups += it })
        assertEquals(listOf(primary.page, fallback.page), attempted)
        assertEquals(listOf(fallback.page), groups.flatMap { it.photos }.map { it.page })
    }

    @Test
    fun grantExhaustionKeepsApprovedResultsAndStopsAllFutureSearches() = runBlocking {
        var reservations = 0
        var calls = 0
        val titles = mutableListOf<String>()
        val search = engine(reserve = { ++reservations <= 2 }) { series(++calls * 10, 1, requireNotNull(it.source)) }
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
            ) { request ->
                peak = maxOf(peak, active.incrementAndGet())
                val index = (1..4).single { request == FreePhotoSources.request(FreePhotoSource.entries[it - 1], it.toString()) }
                delay(if (index == 1) 20L else 2L)
                active.decrementAndGet()
                series(index * 10, source = requireNotNull(request.source))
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
            val one = engine(limit = 20, perSearch = perSearch, allowed = { it == FreePhotoSource.BRAVE }) { series(1, 12) }
            assertEquals(perSearch, one.collect(topics("A")) {})
        }
        val search = engine(limit = 4, allowed = { it == FreePhotoSource.BRAVE }) {
            if (it == FreePhotoSources.request(FreePhotoSource.BRAVE, "A")) series(1) else null
        }
        assertEquals(4, search.collect(topics("A", "B")) {})
        val capped = engine(limit = 100) { request ->
            val index = (1..6).single { request == FreePhotoSources.request(FreePhotoSource.entries[it - 1], it.toString()) }
            series(index * 12, 12, requireNotNull(request.source))
        }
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
        }) {
            val source = FreePhotoSource.entries[calls++]
            series(calls * 12, 12, source)
        }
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

    private fun titled(id: Int, title: String, page: String) =
        """{"title":"$title","url":"$page","image":"https://example.org/$id.jpg","thumbnail":"https://tse1.mm.bing.net/th?id=OIP.$id"}"""

    @Test
    fun aReplyAboutSomethingElseGivesTheNextEngineItsTurn() = runBlocking {
        val asked = mutableListOf<FreePhotoSource>()
        val photos = mutableListOf<PhotoHit>()
        val engines = setOf(FreePhotoSource.BRAVE, FreePhotoSource.DUCKDUCKGO)
        engine(allowed = { it in engines }) { request ->
            val source = requireNotNull(request.source)
            asked += source
            if (source == FreePhotoSource.BRAVE) {
                """{"results":[{"title":"Golf talks live","url":"https://golf.example/talks","thumbnail":{"src":"https://imgs.search.brave.com/3"},"properties":{"url":"https://example.org/3.jpg"}}]}"""
            } else {
                result(titled(1, "Lavender fields in Provence", "https://travel.example/provence"), titled(2, "Sports channel launch", "https://stream.example/launch"))
            }
        }.collect(listOf(PhotoTopic("Provence", "Provence lavender fields"))) { photos.addAll(it.photos) }
        assertEquals(engines.toList(), asked)
        assertEquals(listOf("Lavender fields in Provence"), photos.map { it.title })
    }

    @Test
    fun aPartialMatchIsShownOnlyWhenNoEngineHasABetterOne() = runBlocking {
        val photos = mutableListOf<PhotoHit>()
        engine { request ->
            result(titled(1, "Zaanse windmill village", "https://travel.example/zaanse")).takeIf { request.source == FreePhotoSource.DUCKDUCKGO }
        }.collect(topics("Zaanse Schans")) { photos.addAll(it.photos) }
        assertEquals(listOf("Zaanse windmill village"), photos.map { it.title })
    }
}
