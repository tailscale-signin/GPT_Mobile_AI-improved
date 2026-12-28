package dev.chungjungsoo.gptmobile.data.photos

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreePhotoSourcesTest {
    private val id = "94cec95f-7b39-426c-8782-364f26f0243d"
    private val openverse = """
        {"results":[{"id":"$id","title":"<b>Paris</b>","creator":"Camille","category":"photograph","mature":false,
        "foreign_landing_url":"https://wordpress.org/photos/photo/123/","source":"wordpress",
        "license":"cc0","license_version":"1.0","license_url":"https://creativecommons.org/publicdomain/zero/1.0/",
        "thumbnail":"https://untrusted.example.com/thumbnail.jpg"}]}
    """.trimIndent()

    @Test
    fun requestsAreKeylessAndEncodeTheWholeSubject() {
        val subject = "café & France"
        for (source in FreePhotoSource.entries) {
            val request = FreePhotoSources.request(source, subject)
            val uri = URI(request.url)
            assertEquals("https", uri.scheme)
            assertTrue(uri.host in FreePhotoSources.searchHosts)
            assertFalse(request.headers.containsKey("Authorization"))
            if (source == FreePhotoSource.TAVILY) {
                assertEquals("keyless", request.headers["X-Tavily-Access-Mode"])
                val body = Json.parseToJsonElement(requireNotNull(request.body)).jsonObject
                assertEquals(subject, body["query"]?.jsonPrimitive?.content)
                assertEquals("true", body["safe_search"]?.jsonPrimitive?.content)
                assertEquals("true", body["include_images"]?.jsonPrimitive?.content)
            } else {
                assertTrue(request.url.contains("caf%C3%A9%20%26%20France"))
            }
        }
        assertTrue(FreePhotoSources.request(FreePhotoSource.WORDPRESS, subject).url.contains("source=wordpress&license=cc0"))
        assertTrue(FreePhotoSources.request(FreePhotoSource.COMMONS, subject).url.contains("iiurlwidth=500"))
    }

    @Test
    fun openverseAndWordpressSendExactlyOneSensitivityParameterAndCheckBothResponseFields() {
        for (source in listOf(FreePhotoSource.OPENVERSE, FreePhotoSource.WORDPRESS)) {
            val request = FreePhotoSources.request(source, "Paris")
            val controls = URI(request.url).rawQuery.split('&').filter {
                it.substringBefore('=') in setOf("mature", "unstable__include_sensitive_results")
            }
            assertEquals(listOf("unstable__include_sensitive_results=false"), controls)
            val safe = openverse.replace("false", "false,\"unstable__sensitivity\":[]")
            assertEquals(1, FreePhotoSources.parse(source, safe).size)
            assertTrue(FreePhotoSources.parse(source, safe.replace("false", "true")).isEmpty())
            assertTrue(FreePhotoSources.parse(source, safe.replace("[]", "[\"sensitive_text\"]")).isEmpty())
        }
    }

    @Test
    fun openverseUsesItsOwnThumbnailAndCreditsTheCreator() {
        val hit = FreePhotoSources.parse(FreePhotoSource.OPENVERSE, openverse).single()
        assertEquals("Paris", hit.title)
        assertEquals("Camille", hit.creator)
        assertEquals("CC0 1.0", hit.license)
        assertEquals("https://api.openverse.org/v1/images/$id/thumb/", hit.thumbnail)
    }

    @Test
    fun openverseRejectsSensitiveUnlicensedAndUnsafeResults() {
        val invalid = listOf(
            openverse.replace("false", "true"),
            openverse.replace("false", "false,\"unstable__sensitivity\":[\"sensitive\"]"),
            openverse.replace("photograph", "illustration"),
            openverse.replace("cc0", "by-nc"),
            openverse.replace("creativecommons.org", "invalid.example.com"),
            openverse.replace("wordpress.org", "127.0.0.1"),
            openverse.replace(id, "../path")
        )
        invalid.forEach { assertTrue(FreePhotoSources.parse(FreePhotoSource.OPENVERSE, it).isEmpty()) }
    }

    @Test
    fun wordpressRequiresDirectorySourceLandingPageAndCc0() {
        assertEquals("WordPress via Openverse", FreePhotoSources.parse(FreePhotoSource.WORDPRESS, openverse).single().provider)
        val legacy = openverse.replace("https://wordpress.org", "//wordpress.org")
        assertEquals("https://wordpress.org/photos/photo/123/", FreePhotoSources.parse(FreePhotoSource.WORDPRESS, legacy).single().page)
        val invalid = listOf(
            openverse.replace("wordpress.org", "example.com"),
            openverse.replace("\"wordpress\"", "\"flickr\""),
            openverse.replace("cc0", "by").replace("publicdomain/zero", "licenses/by")
        )
        invalid.forEach { assertTrue(FreePhotoSources.parse(FreePhotoSource.WORDPRESS, it).isEmpty()) }
    }

    @Test
    fun commonsSupportsPageMapsAndPinsTheFileLandingPage() {
        val response = """
            {"query":{"pages":{"123":{"title":"File:Paris.jpg","imageinfo":[{
                "thumburl":"https://thumb.wikimedia.org/Paris.jpg","mime":"image/jpeg",
                "descriptionurl":"//commons.wikimedia.org/wiki/File:Paris.jpg",
                "extmetadata":{"LicenseShortName":{"value":"Public domain"}}
            }]}}}}
        """
        val hit = FreePhotoSources.parse(FreePhotoSource.COMMONS, response).single()
        assertEquals("https://commons.wikimedia.org/wiki/File:Paris.jpg", hit.page)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.COMMONS, response.replace("commons.wikimedia.org", "example.com")).isEmpty())
    }

    @Test
    fun commonsRequiresLicenseAndThumbnailAndCleansTheAttribution() {
        val response = """
            {"query":{"pages":[{"index":1,"title":"File:Paris.jpg","imageinfo":[{
            "thumburl":"https://thumb.wikimedia.org/Paris.jpg","mime":"image/jpeg",
            "descriptionurl":"https://commons.wikimedia.org/wiki/File:Paris.jpg",
            "extmetadata":{"Artist":{"value":"<a>Camille</a>"},"LicenseShortName":{"value":"CC BY-SA 4.0"},
            "LicenseUrl":{"value":"http://creativecommons.org/licenses/by-sa/4.0/"}}}]}]}}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.COMMONS, response).single()
        assertEquals("Paris", hit.title)
        assertEquals("Camille", hit.creator)
        assertEquals("https://creativecommons.org/licenses/by-sa/4.0/", hit.licenseUrl)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.COMMONS, response.replace("thumb.wikimedia.org", "example.com")).isEmpty())
        assertTrue(FreePhotoSources.parse(FreePhotoSource.COMMONS, response.replace("LicenseUrl", "unknown")).isEmpty())
        val path = "/wikipedia/commons/thumb/a/ab/Paris.jpg/500px-Paris.jpg"
        val legacy = response.replace("https://thumb.wikimedia.org/Paris.jpg", "//upload.wikimedia.org$path")
        assertEquals("https://thumb.wikimedia.org$path", FreePhotoSources.parse(FreePhotoSource.COMMONS, legacy).single().thumbnail)
    }

    @Test
    fun nasaOnlyUsesPreviewImagesAndRetainsPhotographer() {
        val response = """
            {"collection":{"items":[{"data":[{"title":"Moon","media_type":"image","nasa_id":"AS11","photographer":"Alex"}],
            "links":[{"rel":"preview","href":"https://images-assets.nasa.gov/image/AS11/AS11~thumb.jpg"}]}]}}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.NASA, response).single()
        assertEquals("NASA / Alex", hit.creator)
        assertEquals("https://images.nasa.gov/details/AS11", hit.page)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.NASA, response.replace("preview", "alternate")).isEmpty())
        assertTrue(FreePhotoSources.parse(FreePhotoSource.NASA, response.replace("AS11", "../path")).isEmpty())
    }

    @Test
    fun nasaEscapesSpacesAndAcceptsOnlyImagePreviewLinksFromItsOwnHost() {
        val response = """
            {"collection":{"items":[{"data":[{"title":"Mission","media_type":"image","nasa_id":"Apollo 11"}],
            "links":[{"rel":"preview","render":"video","href":"https://images-assets.nasa.gov/movie.mp4"},
            {"rel":"preview","render":"image","href":"http://images-assets.nasa.gov/image/Apollo 11/Apollo 11~thumb.jpg"}]}]}}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.NASA, response).single()
        assertEquals("https://images.nasa.gov/details/Apollo%2011", hit.page)
        assertEquals("https://images-assets.nasa.gov/image/Apollo%2011/Apollo%2011~thumb.jpg", hit.thumbnail)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.NASA, response.replace("gov/image", "gov@other.example/image")).isEmpty())
    }

    @Test
    fun instituteRequiresPublicDomainAndKnownIiifEndpoint() {
        val response = """
            {"config":{"iiif_url":"https://www.artic.edu/iiif/2"},"data":[
            {"title":"Paris","image_id":"$id","id":123,"artist_title":"Artist","is_public_domain":true}]}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.ART_INSTITUTE, response).single()
        assertEquals("https://www.artic.edu/iiif/2/$id/full/600,/0/default.jpg", hit.thumbnail)
        val display = response.replace("artist_title", "artist_display").replace("Artist", "Artist\\nFrance, 1820-1897")
        assertEquals("Artist", FreePhotoSources.parse(FreePhotoSource.ART_INSTITUTE, display).single().creator)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.ART_INSTITUTE, response.replace("true", "false")).isEmpty())
        assertTrue(FreePhotoSources.parse(FreePhotoSource.ART_INSTITUTE, response.replace("www.artic.edu", "example.com")).isEmpty())
    }

    @Test
    fun libraryUsesTheSecondPreviewAndLinksToRights() {
        val response = """
            {"results":[{"id":"http://www.loc.gov/item/123/","title":"Paris","contributor":["Author"],
            "image_url":["//tile.loc.gov/small.jpg","//tile.loc.gov/medium.jpg","//tile.loc.gov/large.jpg"]}]}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.LIBRARY_OF_CONGRESS, response).single()
        assertEquals("https://tile.loc.gov/medium.jpg", hit.thumbnail)
        assertEquals("https://www.loc.gov/item/123/", hit.licenseUrl)
        assertEquals("Check rights", hit.license)
    }

    @Test
    fun librarySkipsTheGifAfterDuplicateSmallJpegsAndPicksTheOfferedMediumRendition() {
        val response = """
            {"results":[{"url":"https://www.loc.gov/item/123/","title":"Paris",
            "image_url":["//cdn.loc.gov/service/pnp/123_150px.jpg","//cdn.loc.gov/service/pnp/123_150px.jpg#h=150&w=100",
            "//cdn.loc.gov/service/pnp/123t.gif#h=150&w=100","//cdn.loc.gov/service/pnp/123r.jpg#h=640&w=425",
            "//cdn.loc.gov/service/pnp/123v.jpg#h=1024&w=680","//cdn.loc.gov/service/pnp/123u.tif"]}]}
        """.trimIndent()
        fun selected(data: String) = FreePhotoSources.parse(FreePhotoSource.LIBRARY_OF_CONGRESS, data).singleOrNull()?.thumbnail
        assertEquals("https://cdn.loc.gov/service/pnp/123r.jpg", selected(response))
        assertEquals("https://cdn.loc.gov/service/pnp/123.JPG", selected(response.replace("r.jpg", ".JPG")))
        assertEquals(null, selected(response.replace(".jpg", ".gif")))
    }

    @Test
    fun libraryDiscardsPlaceholderAndDuplicateImagesAndFindsAlternateCredits() {
        val response = """
            {"results":[{"url":"https://other.example/item/","id":"//www.loc.gov/item/3/","title":"Paris",
            "contributor":[null],"contributors":[{"Photographer":"url"}],
            "image_url":["//www.loc.gov/static/icon.jpg","//cdn.loc.gov/a.jpg","//cdn.loc.gov/a.jpg","//tile.loc.gov/b.jpg"]}]}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.LIBRARY_OF_CONGRESS, response).single()
        assertEquals("https://www.loc.gov/item/3/", hit.page)
        assertEquals("Photographer", hit.creator)
        assertEquals("https://tile.loc.gov/b.jpg", hit.thumbnail)
    }

    @Test
    fun tavilyDoesNotGuessSourcesForTopLevelImages() {
        val response = """
            {"images":["https://upload.wikimedia.org/unrelated.jpg"],"results":[
            {"url":"https://commons.wikimedia.org/wiki/File:Paris.jpg","title":"Paris","images":[
            "https://upload.wikimedia.org/Paris.jpg","https://cdn.loc.gov/other.jpg","https://example.com/track.jpg"]}]}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.TAVILY, response).single()
        assertEquals("https://upload.wikimedia.org/Paris.jpg", hit.thumbnail)
        assertEquals("Check rights", hit.license)
        assertTrue(FreePhotoSources.parse(FreePhotoSource.TAVILY, response.replace("commons.wikimedia.org", "example.com")).isEmpty())
    }

    @Test
    fun tavilyUnderstandsPageScopedImageObjectsAndKeepsTheOriginalImageHost() {
        val response = """
            {"results":[{"url":"https://commons.wikimedia.org/wiki/File:Paris.jpg","title":"Paris","images":[
            {"description":"Photo of Paris","url":"//upload.wikimedia.org/wikipedia/commons/a/ab/Paris.jpg#fragment"},
            {"url":"https://upload.wikimedia.org:8443/file.jpg"},{"url":"https://upload.wikimedia.org@other.example/file.jpg"}]}]}
        """.trimIndent()
        val hit = FreePhotoSources.parse(FreePhotoSource.TAVILY, response).single()
        assertEquals("https://upload.wikimedia.org/wikipedia/commons/a/ab/Paris.jpg", hit.thumbnail)
        assertEquals("Photo of Paris", hit.title)
    }

    @Test
    fun malformedAndEmptyResultsDoNotBreakTheOtherSources() {
        for (source in FreePhotoSource.entries) {
            for (text in listOf("{}", "[]", "not json", """{"results":[{},null,2]}""")) {
                assertTrue(FreePhotoSources.parse(source, text).isEmpty())
            }
        }
    }
}
