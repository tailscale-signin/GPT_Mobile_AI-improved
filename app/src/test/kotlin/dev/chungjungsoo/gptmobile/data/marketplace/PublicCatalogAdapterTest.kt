package dev.chungjungsoo.gptmobile.data.marketplace

import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.MarketplaceRuntime
import dev.chungjungsoo.gptmobile.data.catalog.McpPricingType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

internal data class PublicCatalogFixture(val provider: String, val json: String, val expectedLink: String, val field: String, val value: String)

internal val publicCatalogFixtures = listOf(
    PublicCatalogFixture("polyhaven", """{"results":[{"slug":"rock_01","url":"unrelated"}]}""", "https://polyhaven.com/a/rock_01", "id", "rock_01"),
    PublicCatalogFixture("ambientcg", """{"assets":[{"id":"Brick001","title":"Bricks","downloads":"unrelated"}]}""", "https://ambientcg.com/a/Brick001", "title", "Bricks"),
    PublicCatalogFixture("cleveland-art", """{"data":[{"accession_number":"1998.78.14","title":"Lake","share_license_status":"CC0"}]}""", "https://www.clevelandart.org/art/1998.78.14", "title", "Lake"),
    PublicCatalogFixture("nasa-images", """{"collection":{"items":[{"data":[{"nasa_id":"Apollo 11","center":"JSC"}],"links":["unrelated"]}]}}""", "https://images.nasa.gov/details/Apollo%2011", "center", "JSC"),
    PublicCatalogFixture("wikisource", """{"query":{"search":[{"pageid":1775247,"title":"Water","wordcount":68}]}}""", "https://en.wikisource.org/wiki/Special:Redirect/page/1775247", "title", "Water"),
    PublicCatalogFixture("wikidata", """{"search":[{"id":"Q42","label":"Douglas Adams","url":"unrelated"}]}""", "https://www.wikidata.org/wiki/Q42", "label", "Douglas Adams"),
    PublicCatalogFixture("canada-data", """{"result":{"results":[{"id":"abc-1","title_translated":{"en":"Parks"},"resources":"unrelated"}]}}""", "https://open.canada.ca/data/en/dataset/abc-1", "title", "Parks"),
    PublicCatalogFixture("gbif", """{"results":[{"key":"abc-2","title":"Birds","contacts":"unrelated"}]}""", "https://www.gbif.org/dataset/abc-2", "title", "Birds"),
    PublicCatalogFixture("ror", """{"items":[{"id":"https://ror.org/012345678","names":[{"value":"unrelated"},{"value":"College","types":["ror_display"]}]}]}""", "https://ror.org/012345678", "name", "College"),
    PublicCatalogFixture("usgs", """{"features":[{"id":"abc1","properties":{"time":123,"mag":3.5,"url":"unrelated"}}]}""", "https://earthquake.usgs.gov/earthquakes/eventpage/abc1", "timeEpochMillis", "123")
)

class PublicCatalogAdapterTest {
    private val expected = mapOf(
        "polyhaven" to "api.polyhaven.com/search",
        "ambientcg" to "ambientcg.com/api/v3/assets",
        "cleveland-art" to "openaccess-api.clevelandart.org/api/artworks",
        "nasa-images" to "images-api.nasa.gov/search",
        "wikisource" to "en.wikisource.org/w/api.php",
        "wikidata" to "www.wikidata.org/w/api.php",
        "canada-data" to "open.canada.ca/data/en/api/3/action/package_search",
        "gbif" to "api.gbif.org/v1/dataset/search",
        "ror" to "api.ror.org/v2/organizations",
        "usgs" to "earthquake.usgs.gov/fdsnws/event/1/query"
    )

    @Test
    fun everyPublicSourceIsOptInAndUsesOnlyTheDeclaredOriginAndArguments() {
        assertEquals(expected.keys, PublicCatalogAdapter.entries.map { it.provider }.toSet())
        val config = NativeProviderConfiguration(NativePluginInstallation(endpoint = "https://evil.invalid", maxResults = 2), "not-authorized")
        expected.forEach { (provider, endpoint) ->
            val entry = requireNotNull(GitHubMarketplaceCatalog.find("optional-$provider"))
            assertEquals(MarketplaceRuntime.NATIVE, entry.runtime)
            assertEquals(McpPricingType.FREE, entry.preset.pricing)
            assertEquals("NONE", entry.preset.suggestedAuthType)
            assertTrue(entry.preset.requiredFields.isEmpty())
            assertFalse(entry.preset.isPreinstalled || NativeMarketplaceCatalog.requiresKey(entry) || NativeMarketplaceCatalog.requiresEndpoint(entry))
            val definition = NativeMarketplaceCatalog.definitions(entry).single()
            val operation = definition.name.substringAfterLast("__")
            assertEquals(entry.id, definition.discoveryPresetId)
            val query = "  Sand &future=true#sample  "
            val args = buildJsonObject {
                if (provider == "usgs") {
                    put("latitude", 44.0)
                    put("longitude", -79.0)
                } else {
                    put("query", query)
                }
            }
            val request = NativeMarketplaceRequests.build(entry, operation, args, config)
            assertEquals("GET", request.method)
            assertTrue(request.url.isHttps)
            assertEquals(endpoint, request.url.host + request.url.encodedPath)
            assertEquals(setOf("Accept", "User-Agent"), request.headers.names())
            assertTrue(request.header("User-Agent").orEmpty().contains("NexusAI"))
            assertFalse(request.url.toString().contains("not-authorized"))
            assertFalse("future" in request.url.queryParameterNames)
            val count = when (provider) {
                "wikisource" -> "srlimit"
                "nasa-images" -> "page_size"
                "canada-data" -> "rows"
                "ror" -> null
                else -> "limit"
            }
            count?.let { assertEquals("2", request.url.queryParameter(it)) }
            when (provider) {
                "polyhaven" -> assertEquals(query.trim().lowercase(), request.url.queryParameter("q"))
                "usgs" -> {
                    assertEquals("44.0", request.url.queryParameter("latitude"))
                    assertEquals("-79.0", request.url.queryParameter("longitude"))
                    assertEquals("200", request.url.queryParameter("maxradiuskm"))
                    assertEquals("earthquake", request.url.queryParameter("eventtype"))
                }
                "wikisource" -> assertEquals(query.trim(), request.url.queryParameter("srsearch"))
                "wikidata" -> assertEquals(query.trim(), request.url.queryParameter("search"))
                "ror" -> assertEquals("""Sand \&future\=true#sample""", request.url.queryParameter("query"))
                else -> assertEquals(query.trim(), request.url.queryParameter("q"))
            }
            if (provider == "cleveland-art") assertEquals("1", request.url.queryParameter("cc0"))
            if (provider == "ambientcg") assertEquals("title,type,shortDescription", request.url.queryParameter("include"))
            val injected = JsonObject(args + ("endpoint" to JsonPrimitive("https://evil.invalid")))
            assertThrows(IllegalArgumentException::class.java) { NativeMarketplaceRequests.build(entry, operation, injected, config) }
        }
        for (invalid in listOf("x".repeat(101), "x".padEnd(101), "İ".repeat(51))) {
            assertThrows(IllegalArgumentException::class.java) { NativeMarketplaceCatalog.validate("polyhaven", "assets", buildJsonObject { put("query", invalid) }) }
        }
    }

    @Test
    fun publicLookupsProjectUsefulMetadataAndConstructLinksFromValidatedIdentifiers() {
        for ((provider, json, expectedLink, field, value) in publicCatalogFixtures) {
            val data = requireNotNull(PublicCatalogAdapter.find(provider)).evidence(Json.parseToJsonElement(json), 2)
            assertFalse(data.truncated)
            assertFalse(data.data.toString().contains("unrelated"))
            val record = data.data.jsonObject.getValue("results").jsonArray.single().jsonObject
            assertEquals(expectedLink, record.getValue("url").jsonPrimitive.content)
            assertEquals(value, record.getValue(field).jsonPrimitive.content)
        }
    }

    @Test
    fun limitsRespectRankingAndInvalidDataCannotBecomeAPublicLinkOrAnEmptySuccess() {
        val adapter = PublicCatalogAdapter.POLY_HAVEN
        val data = adapter.evidence(Json.parseToJsonElement("""{"results":[{"slug":"brick_02"},{"slug":"moss_01"},{"slug":"rock"}]}"""), 2)
        assertTrue(data.truncated)
        assertEquals(listOf("brick_02", "moss_01"), data.data.jsonObject.getValue("results").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertTrue(adapter.evidence(Json.parseToJsonElement("""{"results":[]}"""), 2).data.jsonObject.getValue("results").jsonArray.isEmpty())
        for (invalid in listOf("{}", """{"results":[{"slug":true}]}""", """{"results":[{"slug":12}]}""", """{"results":[{"slug":"../private"}]}""", """{"results":[{"slug":"a%2Fb"}]}""")) {
            assertThrows(NativeMarketplaceFailure::class.java) { adapter.evidence(Json.parseToJsonElement(invalid), 2) }
        }
        assertThrows(NativeMarketplaceFailure::class.java) {
            PublicCatalogAdapter.CLEVELAND.evidence(Json.parseToJsonElement("""{"data":[{"accession_number":"2024.2","share_license_status":"Copyrighted"}]}"""), 2)
        }
    }
}
