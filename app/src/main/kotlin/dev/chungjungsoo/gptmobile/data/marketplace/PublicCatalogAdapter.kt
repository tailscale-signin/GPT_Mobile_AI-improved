package dev.chungjungsoo.gptmobile.data.marketplace

import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.McpCategory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** Read-only catalog lookups. No secondary requests, arbitrary endpoints, credentials or file downloads. */
internal enum class PublicCatalogAdapter(
    val provider: String,
    val operation: String,
    val title: String,
    val description: String,
    val docs: String,
    val notice: String,
    private val endpoint: String,
    private val collection: String,
    val category: McpCategory = McpCategory.DATABASE,
    val intervalMs: Long = 1_000
) {
    POLY_HAVEN(
        "polyhaven", "assets", "Poly Haven",
        "Find CC0 3D models, textures and HDRIs. Powered by Poly Haven.",
        "https://polyhaven.com/our-api",
        "Powered by Poly Haven. Ranked suggestions can include approximate matches. Credit Poly Haven when sharing the results.",
        "https://api.polyhaven.com/search", "results", McpCategory.PRODUCTIVITY
    ),
    AMBIENT_CG(
        "ambientcg", "assets", "ambientCG",
        "Search CC0 materials, decals and other assets for your scene.",
        "https://docs.ambientcg.com/api/v3/assets/",
        "Public ambientCG asset links only. Open a result to choose a format or resolution.",
        "https://ambientcg.com/api/v3/assets", "assets", McpCategory.PRODUCTIVITY
    ),
    CLEVELAND(
        "cleveland-art", "artworks", "Cleveland Museum of Art",
        "Explore CC0 artwork records by artist, subject or title.",
        "https://openaccess-api.clevelandart.org/api/docs",
        "Credit the artist and the Cleveland Museum of Art. Check the work's record before reusing images.",
        "https://openaccess-api.clevelandart.org/api/artworks", "data", McpCategory.PRODUCTIVITY
    ),
    NASA(
        "nasa-images", "images", "NASA Image Library",
        "Find space and mission photographs by keyword, with dates and credits.",
        "https://images.nasa.gov/docs/images.nasa.gov_api_docs.pdf",
        "Credit NASA and the named creators. Check individual rights, including any third-party restrictions.",
        "https://images-api.nasa.gov/search", "collection.items", McpCategory.PRODUCTIVITY
    ),
    WIKISOURCE(
        "wikisource", "texts", "Wikisource",
        "Find English books, historical documents and transcribed texts by keyword.",
        "https://www.mediawiki.org/wiki/API:Search",
        "Link to the original Wikisource page and check its credits and licence before reuse.",
        "https://en.wikisource.org/w/api.php", "query.search", intervalMs = 4_000
    ),
    WIKIDATA(
        "wikidata",
        "entities",
        "Wikidata",
        "Look up English names, short descriptions and Wikidata identifiers.",
        "https://www.wikidata.org/wiki/Wikidata:Data_access",
        "CC0 data from Wikidata. Similar names can refer to different items. Check the linked record.",
        "https://www.wikidata.org/w/api.php",
        "search"
    ),
    CANADA(
        "canada-data",
        "datasets",
        "Canada Open Government",
        "Search Canada's open government catalogue for datasets and publications.",
        "https://open.canada.ca/en/access-our-application-programming-interface-api",
        "Government of Canada. Contains information licensed under the Open Government Licence – Canada. " +
            "https://open.canada.ca/en/open-government-licence-canada/ Check each record's licence.",
        "https://open.canada.ca/data/en/api/3/action/package_search",
        "result.results"
    ),
    GBIF(
        "gbif",
        "datasets",
        "GBIF Biodiversity",
        "Find biodiversity datasets and checklists by species, region or keyword.",
        "https://techdocs.gbif.org/en/openapi/v1/registry-principal-methods",
        "Metadata from GBIF. Follow the linked dataset's citation and licence before reusing its records.",
        "https://api.gbif.org/v1/dataset/search",
        "results"
    ),
    ROR(
        "ror", "organizations", "Research Organization Registry",
        "Match universities, research institutions and funders to their ROR identifiers.",
        "https://ror.readme.io/docs/api-query",
        "CC0 records from ROR. Confirm the name and location when multiple organizations match.",
        "https://api.ror.org/v2/organizations", "items", intervalMs = 7_000
    ),
    USGS(
        "usgs",
        "earthquakes",
        "USGS Earthquakes",
        "Find recent earthquakes within 200 km of supplied coordinates.",
        "https://earthquake.usgs.gov/fdsnws/event/1/",
        "USGS catalogue for the past 30 days, newest first. Use only supplied coordinates. No alerts or safety assessments.",
        "https://earthquake.usgs.gov/fdsnws/event/1/query",
        "features"
    );

    val fields: List<String> get() = if (this == USGS) listOf("latitude", "longitude") else listOf("query")

    fun request(args: JsonObject, count: String): Request {
        val query = args.text("query").orEmpty().trim()
        val parameters = when (this) {
            POLY_HAVEN -> mapOf("q" to query.lowercase(), "limit" to count)
            AMBIENT_CG -> mapOf("q" to query, "limit" to count, "include" to "title,type,shortDescription")
            CLEVELAND -> mapOf(
                "q" to query,
                "limit" to count,
                "cc0" to "1",
                "fields" to "id,accession_number,title,creation_date,technique,creditline,tombstone,share_license_status"
            )
            NASA -> mapOf("q" to query, "media_type" to "image", "page_size" to count)
            WIKISOURCE -> mapOf(
                "action" to "query",
                "list" to "search",
                "srsearch" to query,
                "srlimit" to count,
                "srprop" to "wordcount",
                "format" to "json"
            )
            WIKIDATA -> mapOf("action" to "wbsearchentities", "search" to query, "type" to "item", "language" to "en", "limit" to count, "format" to "json")
            CANADA -> mapOf("q" to query, "rows" to count)
            GBIF -> mapOf("q" to query, "limit" to count)
            // Escape the name as literal text before OkHttp encodes it for the ROR query parser.
            ROR -> mapOf("query" to ROR_SYNTAX.replace(query) { "\\" + it.value })
            USGS -> mapOf(
                "format" to "geojson",
                "eventtype" to "earthquake",
                "orderby" to "time",
                "limit" to count,
                "maxradiuskm" to "200",
                "latitude" to args.getValue("latitude").toString(),
                "longitude" to args.getValue("longitude").toString()
            )
        }
        val url = endpoint.toHttpUrl().newBuilder().apply { parameters.forEach { (name, value) -> addQueryParameter(name, value) } }.build()
        return Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "NexusAI-Android/${BuildConfig.VERSION_NAME} (https://github.com/${GitHubMarketplaceCatalog.SOURCE_REPOSITORY}; marketplace search)")
            .tag(PublicCatalogAdapter::class.java, this)
            .build()
    }

    /** Discard unrelated fields, untrusted links and embedded files. Keep the server's ranking. */
    fun evidence(response: JsonElement, maxResults: Int): BoundedMarketplaceEvidence {
        val rows = collection.split('.').fold<String, JsonElement?>(response) { parent, key -> (parent as? JsonObject)?.get(key) } as? JsonArray
            ?: throw NativeMarketplaceFailure("The provider returned an unexpected catalogue response.")
        val results = rows.take(maxResults.coerceIn(1, 10)).mapNotNull { (it as? JsonObject)?.let(::record) }
        if (rows.isNotEmpty() && results.isEmpty()) throw NativeMarketplaceFailure("No readable records in the provider response.")
        val bounded = boundMarketplaceEvidence(buildJsonObject { put("results", JsonArray(results)) }, maxResults)
        return bounded.copy(truncated = bounded.truncated || results.size < rows.size)
    }

    private fun record(row: JsonObject): JsonObject? {
        val item = when (this) {
            NASA -> row.firstObject("data")
            USGS -> row["properties"] as? JsonObject
            else -> row
        } ?: return null
        val id = when (this) {
            POLY_HAVEN -> item.text("slug")
            CLEVELAND -> item.text("accession_number")
            NASA -> item.text("nasa_id")
            WIKISOURCE -> (item["pageid"] as? JsonPrimitive)?.contentOrNull
            GBIF -> item.text("key")
            ROR -> item.text("id")?.removePrefix("https://ror.org/")
            USGS -> row.text("id")
            else -> item.text("id")
        } ?: return null
        val valid = when (this) {
            CLEVELAND, NASA -> DISPLAY_ID
            WIKISOURCE -> PAGE_ID
            WIKIDATA -> WIKIDATA_ID
            ROR -> ROR_ID
            else -> SLUG
        }
        if (!valid.matches(id)) return null
        if (this == CLEVELAND && item.text("share_license_status") != "CC0") return null
        val base = when (this) {
            POLY_HAVEN -> "https://polyhaven.com/a/"
            AMBIENT_CG -> "https://ambientcg.com/a/"
            CLEVELAND -> "https://www.clevelandart.org/art/"
            NASA -> "https://images.nasa.gov/details/"
            WIKISOURCE -> "https://en.wikisource.org/wiki/Special:Redirect/page/"
            WIKIDATA -> "https://www.wikidata.org/wiki/"
            CANADA -> "https://open.canada.ca/data/en/dataset/"
            GBIF -> "https://www.gbif.org/dataset/"
            ROR -> "https://ror.org/"
            USGS -> "https://earthquake.usgs.gov/earthquakes/eventpage/"
        }
        val link = base.toHttpUrl().newBuilder().addPathSegment(id)
        return buildJsonObject {
            put("id", id)
            put("url", link.build().toString())
            fun keep(vararg names: String) {
                names.forEach { name -> (item[name] as? JsonPrimitive)?.takeIf { it.contentOrNull != null }?.let { put(name, it) } }
            }
            when (this@PublicCatalogAdapter) {
                POLY_HAVEN -> put("title", id.replace('_', ' '))
                AMBIENT_CG -> keep("title", "type", "shortDescription")
                CLEVELAND -> keep("title", "creation_date", "technique", "creditline", "tombstone", "share_license_status")
                NASA -> keep("title", "date_created", "center", "photographer", "secondary_creator")
                WIKISOURCE -> keep("title", "wordcount")
                WIKIDATA -> keep("label", "description")
                CANADA -> {
                    keep("title", "license_id", "license_title", "metadata_modified")
                    (item["title_translated"] as? JsonObject)?.text("en")?.let { put("title", it) }
                    (item["organization"] as? JsonObject)?.text("title")?.let { put("publisher", it) }
                }
                GBIF -> keep("title", "type", "doi", "license", "publishingCountry", "publishingOrganizationKey")
                ROR -> {
                    val names = (item["names"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                    val name = names.firstOrNull { (it["types"] as? JsonArray)?.contains(JsonPrimitive("ror_display")) == true } ?: names.firstOrNull()
                    name?.text("value")?.let { put("name", it) }
                    val location = item.firstObject("locations")?.get("geonames_details") as? JsonObject
                    location?.text("name")?.let { put("city", it) }
                    location?.text("country_name")?.let { put("country", it) }
                    keep("status", "established")
                }
                USGS -> {
                    keep("title", "place", "mag", "magType", "status")
                    (item["time"] as? JsonPrimitive)?.let { put("timeEpochMillis", it) }
                }
            }
        }
    }

    companion object {
        private val SLUG = Regex("[A-Za-z0-9_-]{1,180}")
        private val DISPLAY_ID = Regex("[A-Za-z0-9][A-Za-z0-9_. ()-]{0,179}")
        private val PAGE_ID = Regex("[1-9][0-9]{0,15}")
        private val WIKIDATA_ID = Regex("Q[1-9][0-9]{0,17}")
        private val ROR_ID = Regex("0[a-z0-9]{8}")
        private val ROR_SYNTAX = Regex("""[+\-=&|><!(){}\[\]^"~*?:\\/]""")
        private val byProvider = entries.associateBy { it.provider }

        fun find(provider: String): PublicCatalogAdapter? = byProvider[provider]
    }
}

private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
private fun JsonObject.firstObject(name: String): JsonObject? = (get(name) as? JsonArray)?.firstOrNull() as? JsonObject
