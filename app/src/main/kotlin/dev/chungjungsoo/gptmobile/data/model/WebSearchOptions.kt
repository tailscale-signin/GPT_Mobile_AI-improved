package dev.chungjungsoo.gptmobile.data.model

import java.net.IDN
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
enum class WebSearchMode(val title: String) {
    AUTO("Auto"),
    SEARCH("Search"),
    LINKS_ONLY("Read links only"),
    OFF("Off")
}

@Serializable
enum class WebPhotoMode(val title: String) { AUTO("Auto"), PHOTOS("Photos"), OFF("Off") }

/** Preferences narrow a query. They never authorize a provider, page read or paid request. */
@Serializable
data class WebSearchOptions(
    val mode: WebSearchMode = WebSearchMode.AUTO,
    val query: String = "",
    val languageTag: String = "",
    val includeDomains: List<String> = emptyList(),
    val excludeDomains: List<String> = emptyList(),
    val startDate: String = "",
    val endDate: String = "",
    val zoneId: String = ZoneId.systemDefault().id,
    val includeUndated: Boolean = true,
    val narrowMobile: Boolean = false,
    val narrowMetered: Boolean = false,
    val narrowBattery: Boolean = false,
    val maxCostMicrousd: Long? = null,
    val avoidEngines: List<String> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val photoMode: WebPhotoMode = WebPhotoMode.AUTO
) {
    fun normalized(): WebSearchOptions = copy(
        query = query.trim(),
        languageTag = languageTag.trim().let { tag ->
            if (tag.isEmpty()) "" else runCatching { Locale.Builder().setLanguageTag(tag).build().toLanguageTag() }.getOrDefault(tag)
        },
        includeDomains = includeDomains.map(::canonicalWebDomain).distinct(),
        excludeDomains = excludeDomains.map(::canonicalWebDomain).distinct(),
        startDate = startDate.trim(),
        endDate = endDate.trim(),
        zoneId = zoneId.trim(),
        avoidEngines = avoidEngines.map(String::trim).filter(String::isNotEmpty).distinct()
    )

    fun forProfile(): WebSearchOptions = normalized().copy(
        query = "",
        avoidEngines = emptyList(),
        photoMode = if (photoMode == WebPhotoMode.PHOTOS) WebPhotoMode.AUTO else photoMode
    )

    fun limitedBy(mobile: Boolean, metered: Boolean, batterySaver: Boolean): Boolean =
        narrowMobile && mobile || narrowMetered && metered || narrowBattery && batterySaver

    fun validationError(): String? {
        if (query.length > 512 || query.any { it.isISOControl() }) return "Use a single line of up to 512 characters."
        if (languageTag.isNotEmpty() && !LANGUAGE_REGION.matches(languageTag)) return "Enter a language and optional region, such as pt-PT."
        if (includeDomains.isNotEmpty() && excludeDomains.isNotEmpty()) return "Choose either allowed sites or excluded sites."
        val domains = includeDomains + excludeDomains
        if (domains.size > 20) return "Use up to 20 sites per list."
        if (domains.any { it.length !in 3..253 || !DOMAIN.matches(it) }) return "Use website domains such as canada.ca, without paths or wildcards."
        if (startDate.isNotEmpty() && !validDate(startDate) || endDate.isNotEmpty() && !validDate(endDate)) return "Use valid calendar dates in YYYY-MM-DD format."
        if (startDate.isNotEmpty() && endDate.isNotEmpty() && startDate > endDate) return "Start date must be on or before the end date."
        if (runCatching { ZoneId.of(zoneId) }.isFailure) return "Use a time zone such as America/Toronto or UTC."
        if (maxCostMicrousd != null && maxCostMicrousd < 0L) return "Enter a nonnegative spending limit."
        return null
    }

    companion object {
        private val LANGUAGE_REGION = Regex("[a-zA-Z]{2,3}(?:-[a-zA-Z]{4})?(?:-[a-zA-Z]{2}|-[0-9]{3})?")
        private val DOMAIN = Regex("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?""")
        private fun validDate(date: String) = date.length == 10 && runCatching { LocalDate.parse(date) }.isSuccess
    }
}

private fun canonicalWebDomain(raw: String): String {
    val host = raw.trim().removeSuffix(".").lowercase(Locale.ROOT)
    return runCatching { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) }.getOrDefault(host)
}

@Serializable
data class WebSourcePreset(val name: String, val domains: List<String>, val exclude: Boolean = false) {
    fun applyTo(options: WebSearchOptions) = options.copy(
        includeDomains = if (exclude) emptyList() else domains,
        excludeDomains = if (exclude) domains else emptyList()
    )

    companion object {
        val examples = listOf(
            WebSourcePreset("Official", listOf("canada.ca", "ontario.ca", "toronto.ca")),
            WebSourcePreset("Documentation", listOf("developer.android.com", "kotlinlang.org", "learn.microsoft.com")),
            WebSourcePreset("Academic", listOf("arxiv.org", "pubmed.ncbi.nlm.nih.gov", "openalex.org")),
            WebSourcePreset("News", listOf("cbc.ca", "reuters.com", "apnews.com")),
            WebSourcePreset("Forums", listOf("reddit.com", "stackoverflow.com", "discourse.org"))
        )
    }
}
