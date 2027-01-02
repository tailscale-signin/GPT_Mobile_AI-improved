package dev.chungjungsoo.gptmobile.data.photos

import java.net.URI
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreePhotoSourcesTest {
    private val fixtures = FreePhotoSearchTest()

    @Test
    fun sixKeylessRequestsPinSearchHostsAndEscapeSubjects() {
        val engines = listOf("brave.images", "google images", "bing images", "duckduckgo images", "google cse images", "qwant images")
        assertEquals(engines, FreePhotoSource.entries.map { it.engine })
        for (source in FreePhotoSource.entries) {
            val request = FreePhotoSources.request(source, "Paris & São Miguel")
            assertEquals(source, request.source)
            assertTrue(URI(request.url).host in FreePhotoSources.searchHosts)
            assertFalse(request.url.contains("api_key"))
            if (source != FreePhotoSource.GOOGLE_CSE) assertTrue(request.url.contains("Paris%20%26%20S%C3%A3o%20Miguel"))
            val hit = FreePhotoSources.parse(source, fixtures.fixture(source)).single()
            assertEquals(source.label, hit.provider)
            assertEquals("Picture 1", hit.title)
            assertEquals("https://example.org/1", hit.page)
            assertEquals("https://example.org/1.jpg", hit.original)
            assertTrue(URI(hit.thumbnail).host in FreePhotoSources.previewHosts)
            assertEquals(hit.page, hit.licenseUrl)
            assertEquals("Check image rights", hit.license)
            val saved = Json.encodeToString(hit)
            // The preview's address is kept to load it again. The full-size file's address is not.
            assertEquals(hit.thumbnail, Json.decodeFromString<PhotoHit>(saved).thumbnail)
            assertFalse(saved.contains(hit.original))
            assertFalse(saved.contains("CC0"))
        }
    }

    @Test
    fun parsesIndexedBraveResultsAndSkipsDanglingOrCyclicReferences() {
        val data = """{"nodes":[{},{"data":[{"body":1},{"response":2},{"results":3},[4,42,0],{"title":5,"url":6,"thumbnail":7,"properties":9},"Lake","https://example.org/lake",{"src":8},"https://imgs.search.brave.com/x",{"url":10},"https://example.org/lake.jpg"]}]}"""
        assertEquals("Lake", FreePhotoSources.parse(FreePhotoSource.BRAVE, data).single().title)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.BRAVE, data.replace("\"body\":1", "\"body\":0")).isEmpty())
    }

    @Test
    fun parsesGoogleImageMetadataAndCseCallbackWithoutExecutingScripts() {
        val data = """)]}'
            {"ischj":{"metadata":[{"result":{"page_title":"<b>Paris</b>","referrer_url":"https://example.org/Paris"},"thumbnail":{"url":"https://encrypted-tbn2.gstatic.com/images?q=123"},"original_image":{"url":"https://example.org/Paris.jpg"}}]}}
        """.trimIndent()
        val photo = FreePhotoSources.parse(FreePhotoSource.GOOGLE, data).single()
        assertEquals("Paris", photo.title)
        assertEquals("https://example.org/Paris", photo.page)
        val cse = FreePhotoSource.GOOGLE_CSE
        assertEquals("Picture 1", FreePhotoSources.parse(cse, "_(" + fixtures.fixture(cse) + ");").single().title)
    }

    @Test
    fun widgetContinuationsUseFixedOriginsAndRetainSafeSearch() {
        val ddg = FreePhotoSources.request(FreePhotoSource.DUCKDUCKGO, "Toronto skyline")
        val cse = FreePhotoSources.request(FreePhotoSource.GOOGLE_CSE, "Toronto skyline")
        assertTrue(cse.url.startsWith("https://cse.google.com/cse.js?cx="))
        assertFalse(cse.url.contains("Toronto"))
        for (request in listOf(ddg, cse)) {
            assertNull(FreePhotoSources.continueSearch(request, "<html>Challenge</html>"))
        }
        val next = requireNotNull(FreePhotoSources.continueSearch(ddg, "vqd='4-abc_xyz'"))
        assertTrue(next.url.startsWith("https://duckduckgo.com/i.js?"))
        assertTrue("p=1" in next.url && "q=Toronto%20skyline" in next.url)
        val script = """widget({"cse_token":"ABC1234_56","cselibVersion":"123abc","url":"https://example.org/"})"""
        val lookup = requireNotNull(FreePhotoSources.continueSearch(cse, script))
        assertTrue(lookup.url.startsWith("https://cse.google.com/cse/element/v1?"))
        assertTrue("safe=active" in lookup.url && "searchtype=image" in lookup.url && "q=Toronto%20skyline" in lookup.url)
        assertTrue("&num=10&" in lookup.url)
        assertEquals("", lookup.url.substringAfter("&rurl=", "missing").substringBefore('&'))
        assertFalse("example.org" in lookup.url)
    }

    @Test
    fun handlesWidgetVariationsQwantRefusalsAndDirectImageLinks() {
        val first = FreePhotoSources.request(FreePhotoSource.GOOGLE_CSE, "Paris")
        val script = """init({"cse_token":"obsolete"});init({"cse_token":"current-123","exp":[1,2]});"""
        val next = requireNotNull(FreePhotoSources.continueSearch(first, script))
        assertTrue("current-123" in next.url && "obsolete" !in next.url && "exp=1%2C2" in next.url)
        assertEquals(429, FreePhotoSources.qwantRefusal("""{"status":"error","data":{"error_code":24}}"""))
        assertEquals(403, FreePhotoSources.qwantRefusal("""{"url":"https://example.org/challenge"}"""))
        assertNull(FreePhotoSources.qwantRefusal(fixtures.fixture(FreePhotoSource.QWANT)))
        val html = """<a href="/imgres?imgrefurl=https%3A%2F%2Fexample.org%2Flake&amp;imgurl=https%3A%2F%2Fexample.org%2Flake.jpg"><img alt="Lake" src="https://encrypted-tbn0.gstatic.com/images?q=123"></a>"""
        val hit = FreePhotoSources.parse(FreePhotoSource.GOOGLE, html).single()
        assertEquals("https://example.org/lake", hit.page)
        assertEquals("https://example.org/lake.jpg", hit.original)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.GOOGLE, html.replace("encrypted-tbn0.gstatic.com", "localhost")).isEmpty())
    }

    @Test
    fun cseWidgetRefusalsAreDistinctFromResultsAndUnrelatedErrors() {
        for (code in listOf(403, 429, 503)) {
            assertEquals(code, FreePhotoSources.cseRefusal("""_({"error":{"code":$code}});"""))
        }
        assertNull(FreePhotoSources.cseRefusal("""_({"results":[{"error":{"code":403}}]});"""))
        assertNull(FreePhotoSources.cseRefusal("""_({"error":{"code":400}});"""))
        assertNull(FreePhotoSources.cseRefusal("""invalid "error" """))
        assertNull(FreePhotoSources.cseRefusal(fixtures.fixture(FreePhotoSource.GOOGLE_CSE)))
    }

    @Test
    fun bingUsesOnlyApprovedPreviewsFromTheSameResultCard() {
        val engine = FreePhotoSource.BING
        val thumb = "https://tse2.mm.bing.net/th?id=OIP.photo"
        val page = "https://example.org/Paris"
        val start = """<a class="iusc" m='{"purl":"$page","murl":"https://example.org/full.jpg"}'"""
        val lazy = """<img class="mimg" alt="Paris" src="data:image/gif;base64,AAAA" data-src="$thumb">"""
        val cards = listOf(
            """$start mad='{"turl":"$thumb"}'></a>""",
            "$start>$lazy</a>",
            """$start><img src="$thumb"></a>"""
        )
        for (card in cards) {
            val result = FreePhotoSources.parse(engine, card).single()
            assertEquals(thumb, result.thumbnail)
            assertEquals(page, result.page)
            assertEquals("https://example.org/full.jpg", result.original)
        }
        assertTrue(FreePhotoSources.parse(engine, "$start></a><a>$lazy</a>").isEmpty())
        assertTrue(FreePhotoSources.parse(engine, """<a class="iusc" m='bad'>$lazy</a>""").isEmpty())
        assertTrue(FreePhotoSources.parse(engine, "$start>$lazy</a>".replace(thumb, "https://example.org/other.jpg")).isEmpty())
        assertTrue(FreePhotoSources.parse(engine, "$start>$lazy</a>".replace(page, "http://localhost/page")).isEmpty())
    }

    @Test
    fun everyParserRejectsUnsafeSourcesAndHostilePreviews() {
        for (source in FreePhotoSource.entries) {
            val data = fixtures.fixture(source)
            val hit = FreePhotoSources.parse(source, data).single()
            for (bad in listOf("http://example.org/x", "https://localhost/x", "https://127.0.0.1/x", "https://example.org:444/x", "https://a@b.org/x")) {
                assertTrue(source.name, FreePhotoSources.parse(source, data.replace(hit.page, bad)).isEmpty())
            }
            for (bad in listOf("https://example.org/photo.jpg", hit.thumbnail.replace("https://", "https://user@"), hit.thumbnail + "#fragment")) {
                assertTrue(source.name, FreePhotoSources.parse(source, data.replace(hit.thumbnail, bad)).isEmpty())
            }
            for (bad in listOf("", "{", "[]", "<html>Challenge</html>", """{"error":"unavailable"}""", "x".repeat(2_000_001))) {
                assertTrue(source.name, FreePhotoSources.parse(source, bad).isEmpty())
            }
        }
    }
}
