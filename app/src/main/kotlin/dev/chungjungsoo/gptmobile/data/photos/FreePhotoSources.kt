package dev.chungjungsoo.gptmobile.data.photos

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup

internal enum class FreePhotoSource(val label: String, val engine: String) {
    BRAVE("Brave Images", "brave.images"),
    GOOGLE("Google Images", "google images"),
    BING("Bing Images", "bing images"),
    DUCKDUCKGO("DuckDuckGo Images", "duckduckgo images"),
    GOOGLE_CSE("Google CSE Images", "google cse images"),
    QWANT("Qwant Images", "qwant images")
}

/** A provider plus public keywords, never a user-supplied endpoint or credential. */
internal data class PhotoRequest(
    val url: String,
    val source: FreePhotoSource? = null,
    val query: String = ""
)

internal object FreePhotoSources {
    const val AGENT = "NexusAI-PhotoSearch/2.0 (https://github.com/tailscale-signin/GPT_Mobile_AI-improved)"
    private const val CSE = "partner-pub-8993703457585266%3A4862972284"
    private val google = (0..3).flatMap { listOf("encrypted-tbn$it.gstatic.com", "tbn$it.gstatic.com") }.toSet()
    private val bing = (1..4).map { "tse$it.mm.bing.net" }.toSet() + "th.bing.com"
    private val thumbnails = mapOf(
        FreePhotoSource.BRAVE to setOf("imgs.search.brave.com"),
        FreePhotoSource.GOOGLE to google,
        FreePhotoSource.GOOGLE_CSE to google,
        FreePhotoSource.BING to bing,
        FreePhotoSource.DUCKDUCKGO to bing + setOf("external-content.duckduckgo.com", "images.duckduckgo.com"),
        FreePhotoSource.QWANT to bing + (1..4).flatMap { listOf("s$it.qwant.com", "t$it.qwant.com") }
    )
    val previewHosts = thumbnails.values.flatten().toSet()
    val searchHosts = setOf("search.brave.com", "www.google.com", "www.bing.com", "duckduckgo.com", "cse.google.com", "api.qwant.com")

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    // Request strict results even at lower settings. Image indexes are not licenses to republish.
    fun request(source: FreePhotoSource, query: String): PhotoRequest {
        val q = encode(query)
        val url = when (source) {
            FreePhotoSource.BRAVE -> "https://search.brave.com/images/__data.json?q=$q&safesearch=strict&useLocation=false&source=web"
            FreePhotoSource.GOOGLE -> "https://www.google.com/search?q=$q&tbm=isch&asearch=isch&async=_fmt:json,p:1,ijn:0&hl=en&safe=active&tbs=itp:photo"
            FreePhotoSource.BING -> "https://www.bing.com/images/async?q=$q&mmasync=1&first=1&count=24&adlt=strict"
            FreePhotoSource.DUCKDUCKGO -> "https://duckduckgo.com/?q=$q&iar=images&t=h_&kp=1"
            FreePhotoSource.GOOGLE_CSE -> "https://cse.google.com/cse.js?cx=$CSE"
            FreePhotoSource.QWANT -> "https://api.qwant.com/v3/search/images?t=images&q=$q&count=24&locale=en_US&offset=0&tgp=1&device=desktop&safesearch=2"
        }
        return PhotoRequest(url, source, query)
    }

    // The public search widgets issue transient values. Never evaluate received JavaScript,
    // follow a server-provided URL, log bootstrap data or retain it between searches.
    private val vqd = Regex("""\bvqd["']?\s*[:=]\s*["']?([a-zA-Z0-9_-]{5,200})""")

    fun continueSearch(first: PhotoRequest, text: String): PhotoRequest? {
        val q = encode(first.query)
        val url = when (first.source) {
            FreePhotoSource.DUCKDUCKGO -> {
                val id = vqd.find(text)?.groupValues?.get(1) ?: return null
                "https://duckduckgo.com/i.js?o=json&q=$q&u=bing&l=ca-en&bpia=1&vqd=$id&a=h_&ct=EN&p=1"
            }
            FreePhotoSource.GOOGLE_CSE -> {
                val start = text.lastIndexOf("({")
                val end = text.lastIndexOf("})")
                if (start < 0 || end <= start || end - start > 256_000) return null
                val widget = json(text.substring(start + 1, end + 1)) ?: return null
                val id = widget.str("cse_token").takeIf { it.isNotBlank() && it.length <= 1024 } ?: return null
                val library = widget.str("cselibVersion").take(100)
                val experiments = (widget["exp"] as? JsonArray).orEmpty().take(32).filterIsInstance<JsonPrimitive>().joinToString(",") { it.content.take(48) }
                // Request a single compact widget page. No publisher or chat URL is sent as a referrer.
                "https://cse.google.com/cse/element/v1?rsz=filtered_cse&num=10&hl=en&cx=$CSE&q=$q&safe=active" +
                    "&searchtype=image&cse_tok=" + encode(id) + "&cselibv=" + encode(library) + "&callback=_&rurl=" +
                    if (experiments.isEmpty()) "" else "&exp=" + encode(experiments)
            }
            else -> return null
        }
        return first.copy(url = url)
    }

    private val publicName = Regex("""[a-z0-9.-]+\.[a-z]{2,63}""")
    private val local = setOf("localhost", "local", "internal", "lan", "home", "invalid", "test", "onion", "arpa")
    private val markup = Regex("""<[^>]*>|[\p{Cc}\p{Cf}]""")
    private val spaces = Regex("""\s+""")

    private fun https(value: String, hosts: Set<String>? = null): String? {
        if (value.length !in 10..2048 || '\\' in value) return null
        val url = if (value.startsWith("//")) "https:$value" else value
        if (!url.startsWith("https://")) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (uri.rawAuthority != host || !publicName.matches(host) || host.substringAfterLast('.') in local) return null
        if (hosts != null && (host !in hosts || uri.rawFragment != null)) return null
        return url
    }

    private val sizedPreview = Regex("""(\S+)\s+(?:([1-9]\d{2,3})w|([1-4](?:\.\d{1,2})?)x)""")

    /** Only a larger preview supplied on this result card, on the same approved image host. */
    private fun variants(preview: String, original: String, srcset: String, widthHint: String): Pair<Int, Map<Int, String>> {
        // Only the preview's width can distinguish cards. Never substitute the original's dimensions.
        val displayWidth = widthHint.toIntOrNull()?.takeIf { it in 1..8192 }
        if (srcset.length !in 1..8192) return (displayWidth ?: 0) to emptyMap()
        val hosts = setOf(URI(preview).host)
        val candidates = srcset.split(',', limit = 13).take(12).mapNotNull { entry ->
            val match = sizedPreview.matchEntire(entry.trim()) ?: return@mapNotNull null
            val url = https(match.groupValues[1], hosts) ?: return@mapNotNull null
            val width = match.groupValues[2].toIntOrNull() ?: run {
                val density = match.groupValues[3].toFloatOrNull() ?: return@mapNotNull null
                ((displayWidth ?: return@mapNotNull null) * density).toInt()
            }
            width to url
        }
        val base = candidates.firstOrNull { it.second == preview }?.first ?: displayWidth ?: 0
        return base to candidates.filter { (width, url) ->
            width > base && width in 640..2048 && url != original && url != preview
        }.toMap()
    }

    private fun hit(source: FreePhotoSource, title: String, page: String, thumb: String, original: String = "", srcset: String = "", widthHint: String = ""): PhotoHit? {
        val landing = https(page) ?: return null
        val preview = https(thumb, thumbnails.getValue(source)) ?: return null
        val host = URI(landing).host
        val clean = title.take(1024).replace(markup, " ").replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#39;", "'").replace(spaces, " ").trim().take(200).ifBlank { host }
        val file = https(original).orEmpty()
        // The width hint is for choosing a transfer. Admission replaces both dimensions with decoded file bounds.
        val (baseWidth, alternatives) = variants(preview, file, srcset, widthHint)
        return PhotoHit(
            clean, preview, landing, host, "Check image rights", landing, source.label,
            original = file, previewWidth = baseWidth, previewVariants = alternatives
        )
    }

    private fun googleResponse(text: String): JsonObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) json(text.substring(start, end + 1)) else null
    }

    fun cseRefusal(text: String): Int? {
        if ("\"error\"" !in text) return null
        val code = googleResponse(text)?.obj("error")?.str("code")?.toIntOrNull()
        return code?.takeIf { it == 403 || it == 429 || it == 503 }
    }

    fun qwantRefusal(text: String): Int? {
        val root = json(text) ?: return null
        if (root.str("status") == "success") return null
        if (root.obj("data")?.str("error_code") == "24") return 429
        return if (root.str("url").isNotEmpty()) 403 else null
    }

    // Parse static links only. The search document never runs in a browser.
    private fun googleLinks(text: String): List<PhotoHit> =
        Jsoup.parse(text).select("a[href*=/imgres?]").take(36).mapNotNull { link ->
            val image = link.selectFirst("img[src]") ?: return@mapNotNull null
            val query = link.attr("href").substringAfter('?', "").take(8192).split('&', limit = 64)
            fun value(key: String): String {
                val raw = query.firstOrNull { it.startsWith("$key=") } ?: return ""
                return runCatching { URLDecoder.decode(raw.substringAfter('='), "UTF-8") }.getOrDefault("")
            }
            hit(FreePhotoSource.GOOGLE, image.attr("alt"), value("imgrefurl"), image.attr("src"), value("imgurl"), image.attr("srcset").ifBlank { image.attr("data-srcset") }, image.attr("width"))
        }

    fun parse(source: FreePhotoSource, text: String): List<PhotoHit> {
        if (text.length !in 2..2_000_000) return emptyList()
        if (source == FreePhotoSource.GOOGLE && text.trimStart().startsWith('<')) {
            return googleLinks(text).distinctBy { it.thumbnail }.take(12)
        }
        val results = when (source) {
            FreePhotoSource.BING -> Jsoup.parse(text).select("a.iusc[m]").take(36).mapNotNull { link ->
                val row = json(link.attr("m")) ?: return@mapNotNull null
                // Some cards defer the preview to a second metadata object or a lazy image.
                // Keep the publisher and thumbnail on the same card. Never fetch the original.
                val image = link.selectFirst("img.mimg") ?: link.selectFirst("img")
                val preview = https(row.str("turl"), bing)
                    ?: link.attr("mad").takeIf { it.length in 2..16_384 }?.let { https(json(it)?.str("turl").orEmpty(), bing) }
                    ?: https(image?.attr("data-src").orEmpty(), bing)
                    ?: https(image?.attr("src").orEmpty(), bing)
                    ?: return@mapNotNull null
                hit(source, row.str("t").ifBlank { image?.attr("alt").orEmpty() }, row.str("purl"), preview, row.str("murl"), image?.attr("srcset").orEmpty().ifBlank { image?.attr("data-srcset").orEmpty() }, image?.attr("width").orEmpty())
            }
            FreePhotoSource.BRAVE -> brave(json(text) ?: return emptyList())
            FreePhotoSource.GOOGLE, FreePhotoSource.GOOGLE_CSE -> {
                val root = googleResponse(text) ?: return emptyList()
                val metadata = root.obj("ischj")?.rows("metadata")
                metadata?.mapNotNull { row ->
                    val info = row.obj("result") ?: return@mapNotNull null
                    hit(source, info.str("page_title"), info.str("referrer_url"), row.obj("thumbnail")?.str("url").orEmpty(), row.obj("original_image")?.str("url").orEmpty(), row.obj("thumbnail")?.str("srcset").orEmpty(), row.obj("thumbnail")?.str("width").orEmpty())
                } ?: root.rows("results").mapNotNull {
                    hit(source, it.str("titleNoFormatting").ifBlank { it.str("title") }, it.str("originalContextUrl"), it.str("tbUrl"), it.str("unescapedUrl"), widthHint = it.str("tbWidth"))
                }
            }
            FreePhotoSource.DUCKDUCKGO -> json(text)?.rows("results").orEmpty().mapNotNull {
                hit(source, it.str("title"), it.str("url"), it.str("thumbnail"), it.str("image"))
            }
            FreePhotoSource.QWANT -> {
                val root = json(text)?.takeIf { it.str("status") == "success" } ?: return emptyList()
                root.obj("data")?.obj("result")?.rows("items").orEmpty().mapNotNull {
                    hit(source, it.str("title"), it.str("url"), it.str("thumbnail"), it.str("media"))
                }
            }
        }
        return results.distinctBy { it.original.ifEmpty { it.thumbnail } }.take(12)
    }

    // Brave can send a SvelteKit node table. Follow only the expected fields, never walk
    // the whole graph recursively, since the response can contain cycles or repeated nodes.
    private fun brave(root: JsonObject): List<PhotoHit> {
        val table = ((root["nodes"] as? JsonArray)?.getOrNull(1) as? JsonObject)?.get("data") as? JsonArray
        fun resolve(value: JsonElement?): JsonElement? {
            if (table == null) return value
            val index = (value as? JsonPrimitive)?.content?.toIntOrNull() ?: return value
            return table.getOrNull(index)
        }
        fun JsonElement?.field(key: String) = resolve((this as? JsonObject)?.get(key))
        fun JsonElement?.value() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
        val data = table?.firstOrNull() ?: root
        val response = data.field("body").field("response") ?: data
        val rows = response.field("results") as? JsonArray ?: return emptyList()
        return rows.take(36).mapNotNull { entry ->
            val row = resolve(entry)
            hit(
                FreePhotoSource.BRAVE,
                row.field("title").value(),
                row.field("url").value(),
                row.field("thumbnail").field("src").value(),
                row.field("properties").field("url").value(),
                row.field("thumbnail").field("srcset").value(),
                row.field("thumbnail").field("width").value()
            )
        }
    }

    fun gatewayHit(source: FreePhotoSource, row: JsonObject) = hit(source, row.str("title"), row.str("url"), row.str("thumbnail_src"))

    private fun json(text: String) = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.obj(key: String) = get(key) as? JsonObject
    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().take(36).filterIsInstance<JsonObject>()
}
