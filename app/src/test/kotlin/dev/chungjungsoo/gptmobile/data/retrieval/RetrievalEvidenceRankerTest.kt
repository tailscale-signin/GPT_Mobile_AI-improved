package dev.chungjungsoo.gptmobile.data.retrieval

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalEvidenceRankerTest {
    private val now = 1_800_000_000_000L
    private val body = "The signed source describes the release on 12 December. It reports 120 measured requests and no authentication bypass. The result applies only to the recorded test conditions."
    private fun candidate(path: String, content: String = "") = RetrievalEvidenceCandidate("https://example.org/$path", content = content)
    private fun list(query: String, engine: String, vararg candidates: RetrievalEvidenceCandidate) = RetrievalRankedList(query, engine, candidates.toList())

    @Test
    fun reciprocalRankFusionRewardsIndependentListsWithoutCountingRepeatedDelivery() {
        val first = candidate("first")
        val shared = candidate("shared")
        val inputs = listOf(list("q1", "e1", first, shared), list("q2", "e2", shared), list("q1", "e1", shared))
        val result = RetrievalEvidenceRanker.rank(inputs, now)
        assertEquals(shared, result.first().candidate)
        assertEquals(2, result.first().contributions.size)
        assertEquals(2.0 / 61, result.first().reciprocalRankScore, 0.00000001)
        assertEquals(1.0 / 61, result.last().reciprocalRankScore, 0.00000001)
    }

    @Test
    fun repeatedUrlWithinOneListOnlyContributesItsBestOriginalRank() {
        val result = RetrievalEvidenceRanker.rank(listOf(list("q", "e", candidate("first"), candidate("same"), candidate("same"))), now)
        val repeated = result.single { it.canonicalUrl.endsWith("/same") }
        assertEquals(2, repeated.contributions.single().rank)
        assertEquals(1.0 / 62, repeated.reciprocalRankScore, 0.00000001)
    }

    @Test
    fun canonicalUrlsRemoveOnlyKnownTrackingAndPreserveNavigation() {
        val original = RetrievalEvidenceCandidate("https://EXAMPLE.org:443/source?id=1&utm_source=one#part")
        val alias = original.copy(url = "https://example.org/source?id=1&utm_source=two#part")
        val distinct = original.copy(url = "https://example.org/source?id=2#part")
        val result = RetrievalEvidenceRanker.rank(listOf(list("q", "e", original, alias, distinct)), now)
        assertEquals(2, result.size)
        assertEquals("https://example.org/source?id=1#part", result.first().canonicalUrl)
        assertEquals(original.url, result.first().candidate.url)
        assertEquals(listOf(alias), result.first().aliases)
    }

    @Test
    fun unsafeLinksAreExcludedWithoutPromotingLaterOriginalRanks() {
        val invalid = listOf("javascript:alert(1)", "file:///private", "https://user:pass@example.org/", "https://example.org\\@other.org/", "https://example.org:0/")
        val result = RetrievalEvidenceRanker.rank(listOf(RetrievalRankedList("q", "e", invalid.map(::RetrievalEvidenceCandidate) + candidate("safe"))), now)
        assertEquals(1, result.size)
        assertEquals(6, result.single().contributions.single().rank)
    }

    @Test
    fun substantialCompleteContentCopiesMergeWithAllSourceProvenance() {
        val first = candidate("original", body)
        val syndicated = candidate("syndicated", body.replace(" ", "\n "))
        val result = RetrievalEvidenceRanker.rank(listOf(list("q1", "e1", first), list("q2", "e2", syndicated)), now)
        assertEquals(1, result.size)
        assertEquals(2, result.single().contributions.size)
        assertEquals(setOf(first.url, syndicated.url), (result.single().aliases + result.single().candidate).map { it.url }.toSet())
        assertEquals(64, result.single().contentHash?.length)
    }

    @Test
    fun shortSnippetsTruncatedBodiesAndChangedFactsDoNotEstablishDuplicateContent() {
        val candidates = listOf(
            candidate("one").copy(snippet = body),
            candidate("two").copy(snippet = body),
            candidate("three", "A short common footer."),
            candidate("four", "A short common footer."),
            candidate("five", body).copy(contentTruncated = true),
            candidate("six", body),
            candidate("seven", body.replace("120", "121")),
            candidate("eight", body.replace("no authentication bypass", "authentication bypass"))
        )
        assertEquals(candidates.size, RetrievalEvidenceRanker.rank(listOf(RetrievalRankedList("q", "e", candidates)), now).size)
    }

    @Test
    fun orderingAndSourceIdsAreDeterministicAcrossListArrivalOrder() {
        val inputs = listOf(list("q1", "e1", candidate("b", body), candidate("a")), list("q2", "e2", candidate("c", body)))
        assertEquals(RetrievalEvidenceRanker.rank(inputs, now), RetrievalEvidenceRanker.rank(inputs.reversed(), now))
        val original = RetrievalEvidenceRanker.rank(listOf(list("q", "e", candidate("one", body))), now).single()
        val changed = RetrievalEvidenceRanker.rank(listOf(list("q", "e", candidate("one", body + " New evidence."))), now).single()
        assertNotEquals(original.sourceId, changed.sourceId)
    }

    @Test
    fun retrievalTimeAndOfficialLookingHostDoNotManufactureFreshnessOrAuthority() {
        val candidate = RetrievalEvidenceCandidate("https://official.example.gov/report", retrievedAtEpochMs = now, authority = RetrievalSourceAuthority.PRIMARY)
        val result = RetrievalEvidenceRanker.rank(listOf(list("q", "e", candidate)), now).single()
        assertEquals(RetrievalFreshness.UNKNOWN, result.freshness)
        assertEquals(RetrievalSourceAuthority.UNKNOWN, result.authority)
    }

    @Test
    fun explicitPublicationDatesAndAuthorityEvidenceRemainVisible() {
        val candidates = listOf(
            candidate("recent").copy(publishedAtEpochMs = now - 1, authority = RetrievalSourceAuthority.PRIMARY, authorityEvidence = "Publisher identifies this as its release specification."),
            candidate("year").copy(publishedAtEpochMs = now - 90 * 86_400_000L),
            candidate("old").copy(publishedAtEpochMs = now - 400 * 86_400_000L),
            candidate("future").copy(publishedAtEpochMs = now + 1)
        )
        val result = RetrievalEvidenceRanker.rank(listOf(RetrievalRankedList("q", "e", candidates)), now)
        assertEquals(listOf(RetrievalFreshness.WITHIN_30_DAYS, RetrievalFreshness.WITHIN_ONE_YEAR, RetrievalFreshness.OLDER, RetrievalFreshness.FUTURE_DATE), result.map { it.freshness })
        assertEquals(RetrievalSourceAuthority.PRIMARY, result.first().authority)
    }

    @Test
    fun pageCaptureRetainsOnlyUnambiguousMetadataForItsExactUrl() {
        val search = candidate("source").copy(title = "Original report", publishedAtEpochMs = now - 1)
        val capture = candidate("source", body)
        val result = RetrievalEvidenceRanker.rank(listOf(list("q", "engine", search), list("capture", "reader", capture)), now).single()
        assertEquals(body, result.candidate.content)
        assertEquals(search.title, result.candidate.title)
        assertEquals(search.publishedAtEpochMs, result.candidate.publishedAtEpochMs)
        assertEquals(RetrievalFreshness.WITHIN_30_DAYS, result.freshness)
    }

    @Test
    fun conflictingAndSyndicatedPublicationMetadataCannotFillAnUnknownCaptureDate() {
        val capture = candidate("source", body)
        val conflicting = listOf(capture.copy(content = "", publishedAtEpochMs = now - 1), capture.copy(content = "", publishedAtEpochMs = now - 2))
        val syndicated = candidate("syndicated", body).copy(publishedAtEpochMs = now - 3)
        val result = RetrievalEvidenceRanker.rank(listOf(RetrievalRankedList("q", "engine", listOf(capture) + conflicting + syndicated)), now).single()
        assertEquals(capture.url, result.candidate.url)
        assertEquals(null, result.candidate.publishedAtEpochMs)
        assertEquals(RetrievalFreshness.UNKNOWN, result.freshness)
    }

    @Test
    fun capturedEvidenceIsNotDiscardedForAnAuthorityLabelOnASnippet() {
        val search = candidate("source").copy(snippet = "A preliminary lead", authority = RetrievalSourceAuthority.PRIMARY, authorityEvidence = "Publisher metadata")
        val capture = candidate("source", body)
        val result = RetrievalEvidenceRanker.rank(listOf(list("q", "engine", search, capture)), now).single()
        assertEquals(body, result.candidate.content)
        assertEquals(listOf(search), result.aliases)
    }

    @Test
    fun quoteValidationPreservesNumbersNegationCaseAndTruncation() {
        assertEquals(RetrievalQuoteMatch.EXACT, RetrievalEvidenceRanker.validateQuote("120 measured requests", body).match)
        assertEquals(RetrievalQuoteMatch.WHITESPACE_NORMALIZED, RetrievalEvidenceRanker.validateQuote("120\n measured\trequests", body).match)
        assertFalse(RetrievalEvidenceRanker.validateQuote("121 measured requests", body).supported)
        assertFalse(RetrievalEvidenceRanker.validateQuote("NO authentication bypass", body).supported)
        assertFalse(RetrievalEvidenceRanker.validateQuote(" ", body).supported)
        assertEquals(RetrievalQuoteMatch.SOURCE_UNAVAILABLE, RetrievalEvidenceRanker.validateQuote("claim", "").match)
        val partial = RetrievalEvidenceRanker.validateQuote("120 measured requests", body, sourceTruncated = true)
        assertTrue(partial.supported)
        assertTrue(partial.sourceTruncated)
    }

    @Test
    fun resultLimitIsExplicitAndZeroMeansNoResults() {
        val inputs = listOf(list("q", "e", candidate("one"), candidate("two")))
        assertEquals(1, RetrievalEvidenceRanker.rank(inputs, now, limit = 1).size)
        assertTrue(RetrievalEvidenceRanker.rank(inputs, now, limit = 0).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun overlargeInputFailsInsteadOfSilentlyDroppingCoverage() {
        RetrievalEvidenceRanker.rank(List(65) { list("q$it", "e", candidate("one")) }, now)
    }
}

class RetrievalClaimSelectionTest {
    private fun source(host: String): RankedRetrievalEvidence =
        RetrievalEvidenceRanker.rank(
            listOf(RetrievalRankedList("q", "engine", listOf(RetrievalEvidenceCandidate("https://$host/article")))),
            1_800_000_000_000L
        ).single()

    private fun claim(id: String, source: RankedRetrievalEvidence, text: String, review: String = "UNREVIEWED") = buildJsonObject {
        put("claimId", id)
        put("sourceId", source.sourceId)
        put("text", text)
        put("quoteVerified", true)
        put("review", review)
        put("sourceKind", "CAPTURED_PASSAGE")
    }

    @Test fun distinctFindingsAndConflictingNumbersSurviveRepeatedReports() {
        val a = source("one.example")
        val b = source("two.example")
        val c = source("three.example")
        val claims = listOf(
            claim("a", a, "The release shipped on 12 December with 120 fixes"),
            claim("b", b, "The release shipped on 12 December with 120 fixes"),
            claim("c", c, "The release shipped on 12 December with 121 fixes"),
            claim("d", a, "The release adds offline search for documents")
        )
        val selected = RetrievalClaimSelection.select("release fixes offline search", claims, listOf(a, b, c), 3)
        assertEquals(setOf("a", "c", "d"), selected.map { (it["claimId"] as kotlinx.serialization.json.JsonPrimitive).content }.toSet())
    }

    @Test fun unsupportedAndUncapturedSourcesAreNotProjected() {
        val a = source("one.example")
        val b = source("two.example")
        val selected = RetrievalClaimSelection.select("release", listOf(claim("a", a, "release", "UNSUPPORTED"), claim("b", b, "release")), listOf(a), 12)
        assertTrue(selected.isEmpty())
    }
}
