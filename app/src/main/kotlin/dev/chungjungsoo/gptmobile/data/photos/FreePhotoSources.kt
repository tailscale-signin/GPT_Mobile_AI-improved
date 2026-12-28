package dev.chungjungsoo.gptmobile.data.photos

import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal enum class FreePhotoSource(val label: String) {
    OPENVERSE("Openverse"),
    WORDPRESS("WordPress via Openverse"),
    COMMONS("Wikimedia Commons"),
    NASA("NASA"),
    ART_INSTITUTE("Art Institute of Chicago"),
    LIBRARY_OF_CONGRESS("Library of Congress"),
    TAVILY("Tavily")
}

/** No credential slot. Only Tavily's explicitly keyless operation uses POST. */
internal data class PhotoRequest(
    val url: String,
    val body: String? = null,
    val headers: Map<String, String> = emptyMap()
)

internal object FreePhotoSources {
    const val AGENT = "NexusAI-PhotoSearch/1.0 (https://github.com/tailscale-signin/GPT_Mobile_AI-improved)"
    private const val OPENVERSE = "https://api.openverse.org/v1/images/"
    private val commonsImages = setOf("upload.wikimedia.org", "thumb.wikimedia.org")
    private val libraryImages = setOf("tile.loc.gov", "cdn.loc.gov", "www.loc.gov")
    private val libraryFormats = setOf("jpg", "jpeg", "png", "webp")
    private val wordpressImages = setOf("wordpress.org", "s.w.org")
    private val uuid = Regex("""(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}""")
    private val nasaId = Regex("""[a-zA-Z0-9][a-zA-Z0-9_. ()-]{0,159}""")
    private val publicName = Regex("""(?i)[a-z0-9.-]+\.[a-z]{2,63}""")
    private val stripMarkup = Regex("""<[^>]*>|[\p{Cc}\p{Cf}]""")
    private val whiteSpace = Regex("""\s+""")
    private val creativeCommons = setOf("creativecommons.org", "www.creativecommons.org")
    val searchHosts = setOf("api.openverse.org", "commons.wikimedia.org", "images-api.nasa.gov", "api.artic.edu", "www.loc.gov", "api.tavily.com")
    val previewHosts = commonsImages + libraryImages + wordpressImages + setOf("api.openverse.org", "images-assets.nasa.gov", "www.artic.edu")

    fun request(source: FreePhotoSource, query: String): PhotoRequest {
        val q = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        return when (source) {
            FreePhotoSource.OPENVERSE, FreePhotoSource.WORDPRESS -> {
                val filters = if (source == FreePhotoSource.WORDPRESS) "source=wordpress&license=cc0" else "license=cc0,pdm,by,by-sa"
                // Openverse rejects requests that also supply the legacy mature flag, even when both are false.
                PhotoRequest("$OPENVERSE?q=$q&category=photograph&unstable__include_sensitive_results=false&filter_dead=true&page_size=12&$filters")
            }
            FreePhotoSource.COMMONS -> PhotoRequest(
                "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=search&gsrnamespace=6" +
                    "&gsrsearch=$q&gsrlimit=12&prop=imageinfo&iiprop=url%7Cmime%7Cextmetadata&iiurlwidth=500" +
                    "&iiextmetadatalanguage=en&iiextmetadatafilter=Artist%7CLicenseShortName%7CLicenseUrl%7CAttribution",
                headers = mapOf("User-Agent" to AGENT)
            )
            FreePhotoSource.NASA -> PhotoRequest("https://images-api.nasa.gov/search?q=$q&media_type=image&page_size=12")
            FreePhotoSource.ART_INSTITUTE -> PhotoRequest(
                "https://api.artic.edu/api/v1/artworks/search?q=$q&query%5Bterm%5D%5Bis_public_domain%5D=true" +
                    "&fields=id,title,image_id,is_public_domain,artist_title,artist_display&limit=12",
                headers = mapOf("AIC-User-Agent" to AGENT)
            )
            FreePhotoSource.LIBRARY_OF_CONGRESS -> PhotoRequest("https://www.loc.gov/photos/?fo=json&at=results&c=6&fa=online-format%3Aimage%7Caccess-restricted%3Afalse&q=$q")
            FreePhotoSource.TAVILY -> PhotoRequest(
                "https://api.tavily.com/search",
                body = buildJsonObject {
                    put("query", query)
                    put("search_depth", "basic")
                    put("max_results", 8)
                    put("include_images", true)
                    put("include_image_descriptions", false)
                    put("safe_search", true)
                    put("include_domains", JsonArray(listOf("commons.wikimedia.org", "wordpress.org", "images.nasa.gov", "www.artic.edu", "www.loc.gov").map(::JsonPrimitive)))
                }.toString(),
                headers = mapOf("X-Tavily-Access-Mode" to "keyless", "Content-Type" to "application/json")
            )
        }
    }

    fun parse(source: FreePhotoSource, text: String): List<PhotoHit> {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return emptyList()
        val hits = when (source) {
            FreePhotoSource.OPENVERSE, FreePhotoSource.WORDPRESS -> root.rows("results").mapNotNull { openverse(it, source) }
            FreePhotoSource.COMMONS -> commonsPages(root).sortedBy { it.field("index").toIntOrNull() ?: Int.MAX_VALUE }.mapNotNull(::commons)
            FreePhotoSource.NASA -> root.obj("collection")?.rows("items").orEmpty().mapNotNull(::nasa)
            FreePhotoSource.ART_INSTITUTE -> {
                val base = root.obj("config")?.field("iiif_url")?.trimEnd('/') ?: return emptyList()
                if (base != "https://www.artic.edu/iiif/2") return emptyList()
                root.rows("data").mapNotNull { art(it, base) }
            }
            FreePhotoSource.LIBRARY_OF_CONGRESS -> root.rows("results").mapNotNull(::library)
            FreePhotoSource.TAVILY -> root.rows("results").flatMap(::tavily)
        }
        return hits.filter { it.title.isNotBlank() }.distinctBy { it.thumbnail }.take(12)
    }

    private fun openverse(row: JsonObject, source: FreePhotoSource): PhotoHit? {
        if (row["mature"] != JsonPrimitive(false) || row.field("category") != "photograph") return null
        when (val sensitivity = row["unstable__sensitivity"]) {
            is JsonObject -> if (sensitivity.values.any { it == JsonPrimitive(true) }) return null
            is JsonArray -> if (sensitivity.isNotEmpty()) return null
            is JsonPrimitive -> if (sensitivity == JsonPrimitive(true)) return null
            null -> Unit
        }
        val id = row.field("id").takeIf(uuid::matches) ?: return null
        val landing = row.field("foreign_landing_url")
        val page = if (source == FreePhotoSource.WORDPRESS) {
            pinned(landing, setOf("wordpress.org"))
        } else {
            https(landing)
        } ?: return null
        val license = row.field("license")
        if (source == FreePhotoSource.WORDPRESS && (row.field("source") != "wordpress" || license != "cc0")) return null
        val label = when (license) {
            "cc0" -> "CC0"
            "pdm" -> "Public domain mark"
            "by" -> "CC BY"
            "by-sa" -> "CC BY-SA"
            else -> return null
        }
        val licenseUrl = ccUrl(row.field("license_url")) ?: return null
        val path = when (license) {
            "cc0" -> "/publicdomain/zero/"
            "pdm" -> "/publicdomain/mark/"
            else -> "/licenses/$license/"
        }
        if (!URI(licenseUrl).path.startsWith(path)) return null
        val author = clean(row.field("creator"))
        if (author.isEmpty() && license.startsWith("by")) return null
        val credit = author.ifEmpty { clean(row.field("source")).ifEmpty { source.label } }
        return PhotoHit(
            clean(row.field("title")).ifEmpty { "Photo by $credit" },
            "$OPENVERSE$id/thumb/",
            page,
            credit,
            "$label ${clean(row.field("license_version")).take(8)}".trim(),
            licenseUrl,
            source.label
        )
    }

    // Some MediaWiki installations return a page-id map instead of the formatversion=2 array.
    private fun commonsPages(root: JsonObject): List<JsonObject> {
        val query = root.obj("query") ?: return emptyList()
        return query.obj("pages")?.values?.take(24)?.filterIsInstance<JsonObject>() ?: query.rows("pages")
    }

    private fun commons(row: JsonObject): PhotoHit? {
        val info = row.rows("imageinfo").firstOrNull() ?: return null
        if (info.field("mime") !in setOf("image/jpeg", "image/png", "image/webp")) return null
        val thumb = pinned(info.field("thumburl"), commonsImages) ?: return null
        val page = pinned(info.field("descriptionurl"), setOf("commons.wikimedia.org")) ?: return null
        val meta = info.obj("extmetadata") ?: return null
        fun field(name: String) = meta.obj(name)?.field("value").orEmpty()
        val label = clean(field("LicenseShortName")).ifBlank { return null }
        val author = clean(field("Attribution")).ifEmpty { clean(field("Artist")) }
        val publicDomain = label.equals("Public domain", true) || label.startsWith("CC0")
        val license = ccUrl(field("LicenseUrl")) ?: page.takeIf { publicDomain } ?: return null
        if (!publicDomain && (author.isEmpty() || !(label.startsWith("CC BY ") || label.startsWith("CC BY-SA ")))) return null
        return PhotoHit(clean(row.field("title").removePrefix("File:").substringBeforeLast('.')), thumb, page, author.ifEmpty { "Wikimedia Commons" }, label, license, FreePhotoSource.COMMONS.label)
    }

    private fun nasa(row: JsonObject): PhotoHit? {
        val data = row.rows("data").firstOrNull { it.field("media_type") == "image" } ?: return null
        val id = data.field("nasa_id").trim().takeIf(nasaId::matches)?.replace(" ", "%20") ?: return null
        val thumb = row.rows("links").firstNotNullOfOrNull {
            if (it.field("rel") == "preview" && it.field("render") in setOf("", "image")) pinned(it.field("href"), setOf("images-assets.nasa.gov")) else null
        } ?: return null
        val author = clean(data.field("photographer")).ifEmpty { clean(data.field("secondary_creator")) }
        val credit = if (author.isEmpty() || author.startsWith("NASA", true)) author.ifEmpty { "NASA" } else "NASA / $author"
        return PhotoHit(clean(data.field("title")), thumb, "https://images.nasa.gov/details/$id", credit, "Check usage", "https://www.nasa.gov/nasa-brand-center/images-and-media/", FreePhotoSource.NASA.label)
    }

    private fun art(row: JsonObject, base: String): PhotoHit? {
        if (row["is_public_domain"] != JsonPrimitive(true)) return null
        val id = row.field("id").toLongOrNull()?.takeIf { it > 0 } ?: return null
        val image = row.field("image_id").takeIf(uuid::matches) ?: return null
        val source = FreePhotoSource.ART_INSTITUTE.label
        val page = "https://www.artic.edu/artworks/$id"
        val creator = clean(row.field("artist_title")).ifEmpty { clean(row.field("artist_display").substringBefore('\n')) }
        return PhotoHit(clean(row.field("title")), "$base/$image/full/600,/0/default.jpg", page, creator.ifEmpty { source }, "Public domain", page, source)
    }

    private fun library(row: JsonObject): PhotoHit? {
        val page = listOf("url", "id").firstNotNullOfOrNull { pinned(row.field(it), setOf("www.loc.gov")) } ?: return null
        // LoC lists small duplicates, a GIF, then medium and large JPEGs. Select a
        // decodable rendition from the record before removing the size fragments.
        val images = row.array("image_url").mapNotNull { element ->
            val raw = element.scalar()
            val link = pinned(raw, libraryImages) ?: return@mapNotNull null
            val path = URI(link).path.lowercase(Locale.ROOT)
            if ("/images/" in path || "/static/" in path || path.substringAfterLast('.') !in libraryFormats) return@mapNotNull null
            val medium = path.endsWith("r.jpg") ||
                path.endsWith("_640px.jpg") ||
                raw.substringAfter('#', "").split('&').any { it == "w=640" || it == "h=640" }
            link to medium
        }
        val thumb = images.firstOrNull { it.second }?.first ?: images.map { it.first }.distinct().let { it.getOrNull(1) ?: it.firstOrNull() } ?: return null
        val author = row.array("contributor").firstNotNullOfOrNull { it.scalar().ifBlank { null } }
            ?: row.rows("contributors").firstOrNull()?.keys?.firstOrNull().orEmpty()
        val source = FreePhotoSource.LIBRARY_OF_CONGRESS.label
        return PhotoHit(clean(row.field("title")), thumb, page, author.ifEmpty { source }, "Check rights", page, source)
    }

    /** Only the page-scoped images have a reliable source page. Do not associate top-level images by rank. */
    private fun tavily(row: JsonObject): List<PhotoHit> {
        val page = https(row.field("url")) ?: return emptyList()
        val host = URI(page).host
        val allowed = when (host) {
            "commons.wikimedia.org" -> commonsImages
            "wordpress.org" -> wordpressImages
            "images.nasa.gov" -> setOf("images-assets.nasa.gov")
            "www.artic.edu" -> setOf("www.artic.edu")
            "www.loc.gov" -> libraryImages
            else -> return emptyList()
        }
        return row.array("images").take(8).mapNotNull {
            val image = it as? JsonObject
            val thumb = pinned(image?.field("url") ?: it.scalar(), allowed) ?: return@mapNotNull null
            val title = clean(image?.field("description").orEmpty()).ifBlank { clean(row.field("title")) }
            PhotoHit(title, thumb, page, host, "Check rights", page, FreePhotoSource.TAVILY.label)
        }
    }

    private fun ccUrl(raw: String) = pinned(raw, creativeCommons)

    /** Normalize legacy provider fields only for a fixed host list. Never follow a redirect. */
    private fun pinned(raw: String, hosts: Set<String>): String? {
        val secure = when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http://") -> "https://" + raw.removePrefix("http://")
            else -> raw
        }
        val url = https(secure.replace(" ", "%20").substringBefore('#'), hosts) ?: return null
        // MediaWiki moved thumbnails to thumb.wikimedia.org. Originals stay on upload.wikimedia.org.
        return if (url.startsWith("https://upload.wikimedia.org/wikipedia/commons/thumb/")) {
            url.replaceFirst("https://upload.wikimedia.org/", "https://thumb.wikimedia.org/")
        } else {
            url
        }
    }

    /** External source links are only for explicit navigation. All automatically fetched images are host-pinned. */
    private fun https(raw: String, hosts: Set<String>? = null): String? {
        if (raw.length !in 10..2048 || !raw.startsWith("https://") || '\\' in raw) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (uri.rawUserInfo != null || uri.rawAuthority != host || !publicName.matches(host)) return null
        if (hosts != null && host !in hosts) return null
        if (host.substringAfterLast('.') in setOf("localhost", "local", "internal", "lan", "home", "invalid", "test", "onion")) return null
        return raw
    }

    private fun clean(value: String): String = value.take(1024).replace(stripMarkup, " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace(whiteSpace, " ").trim().take(200)
    private fun JsonElement.scalar() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.field(name: String) = get(name)?.scalar().orEmpty()
    private fun JsonObject.obj(name: String) = get(name) as? JsonObject
    private fun JsonObject.array(name: String) = (get(name) as? JsonArray).orEmpty().take(24)
    private fun JsonObject.rows(name: String) = array(name).filterIsInstance<JsonObject>()
}
