package dev.chungjungsoo.gptmobile.studio

import java.util.Locale
import kotlinx.serialization.json.JsonObject

internal data class GatewayImageProgress(
    val downloadedBytes: Long,
    val totalBytes: Long? = null,
    val fileIndex: Int? = null,
    val fileCount: Int? = null,
    val phase: String = ""
) {
    val fraction: Float? get() = totalBytes?.takeIf { it > 0 && downloadedBytes <= it }
        ?.let { (downloadedBytes.toDouble() / it).toFloat() }

    val label: String get() = buildList {
        if (fileIndex != null && fileCount != null) add("File $fileIndex of $fileCount")
        fun gb(bytes: Long) = String.format(Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0)
        add(if (totalBytes == null) "${gb(downloadedBytes)} downloaded" else "${gb(downloadedBytes)} of ${gb(totalBytes)}")
        if (phase == "verifying") add("Verifying files")
    }.joinToString(" · ")
}

internal data class GatewayImageOffer(
    val id: String,
    val name: String,
    val speed: String,
    val memory: String,
    val license: String,
    val state: String,
    val message: String,
    val downloadGB: String,
    val family: String = "",
    val verified: Boolean = false,
    val modelIds: List<String> = emptyList(),
    val compatibility: String = "unverified",
    val compatibilityMessage: String = "",
    val progress: GatewayImageProgress? = null,
    val removable: Boolean = false,
    val verifiable: Boolean = true
) {
    val active: Boolean get() = state in setOf("installing", "pausing")
    val installed: Boolean get() = state == "installed"
    val canInstall: Boolean get() = state in setOf("available", "paused", "failed")
    val canVerify: Boolean get() = installed && !verified && verifiable
    val canSelect: Boolean get() = installed && modelIds.isNotEmpty() && compatibility in setOf("compatible", "unverified")
    val editing: Boolean get() = family in setOf("checkpoint", "flux3", "flux2", "qwen-edit", "rembg", "withoutbg", "realesrgan")
    val accessHelp: String get() = if (family == "flux3" && canInstall) {
        "First, open FLUX 3 access in Windows Image Studio. Accept the Hugging Face terms and save a read token on that PC."
    } else {
        ""
    }
    val downloadLabel: String get() = if (downloadGB.isBlank()) "Download size unavailable" else "About $downloadGB GB"
    val stateLabel: String get() = when (state) {
        "installed" -> if (verified) "Installed · files verified" else "Installed · files detected"
        "installing" -> "Installing"
        "pausing" -> "Pausing download"
        "paused" -> "Download paused"
        "failed" -> "Installation needs attention"
        "available" -> "Available to install"
        else -> "Refresh Gateway to check this model"
    }
}

internal data class GatewayImageMarket(
    val profileUid: String,
    val profileName: String,
    val authority: String,
    val managed: Boolean,
    val hardware: String,
    val offers: List<GatewayImageOffer>,
    val error: String = ""
) {
    val online: Boolean get() = error.isBlank() && authority.isNotBlank()
    val active: Boolean get() = offers.any { it.active }
}

internal enum class GatewayImageFilter(val title: String) {
    ALL("All"),
    INSTALLED("Installed"),
    FLUX("FLUX"),
    FAST("Fast"),
    QUALITY("Quality"),
    EDITING("Editing")
}

/** A disconnected PC must not stop progress updates for another PC. Reset on explicit refresh or foreground entry. */
internal class GatewayImagePolling {
    private var failedReads = emptyMap<String, Int>()
    val exhaustedProfiles: Set<String> get() = failedReads.filterValues { it >= 3 }.keys

    fun observed(markets: List<GatewayImageMarket>): Boolean {
        failedReads = markets.associate { it.profileUid to if (it.online) 0 else ((failedReads[it.profileUid] ?: 0) + 1).coerceAtMost(3) }
        return markets.any { it.online && it.active } || failedReads.values.any { it in 1..2 }
    }
}

internal fun GatewayImageMarket.filteredOffers(query: String, filter: GatewayImageFilter): List<GatewayImageOffer> {
    val search = query.trim().take(160)
    val matches = offers.filter { offer ->
        val matchesFilter = when (filter) {
            GatewayImageFilter.ALL -> true
            GatewayImageFilter.INSTALLED -> offer.installed
            GatewayImageFilter.FLUX -> offer.family in setOf("flux1", "flux2", "flux3")
            GatewayImageFilter.FAST -> offer.speed.equals("Fast", ignoreCase = true)
            GatewayImageFilter.QUALITY -> offer.speed.equals("Quality", ignoreCase = true)
            GatewayImageFilter.EDITING -> offer.editing
        }
        matchesFilter && (search.isBlank() || listOf(offer.name, offer.family, offer.speed).any { it.contains(search, ignoreCase = true) })
    }
    return if (filter == GatewayImageFilter.FLUX || search.startsWith("flux", ignoreCase = true)) {
        matches.sortedByDescending { it.family == "flux3" }
    } else {
        matches
    }
}

/** Retain the last observation through a read failure; it never authorizes another action. */
internal fun mergeGatewayImageMarkets(previous: List<GatewayImageMarket>, current: List<GatewayImageMarket>): List<GatewayImageMarket> =
    current.map { market ->
        if (market.online) {
            market
        } else {
            previous.singleOrNull { it.profileUid == market.profileUid }
                ?.copy(profileName = market.profileName, error = market.error.ifBlank { "Gateway is unavailable. Refresh its connection." }) ?: market
        }
    }

/** Catalog IDs are not render IDs. Select only the current server's exact, same-connection match. */
internal fun GatewayImageMarket.modelsFor(offer: GatewayImageOffer, models: List<StudioModel>): List<StudioModel> {
    if (!online || !offer.canSelect || offers.singleOrNull { it.id == offer.id } != offer) return emptyList()
    return models.filter {
        it.route == StudioRoute.GATEWAY &&
            it.profileUid == profileUid &&
            it.authority == authority &&
            it.id in offer.modelIds &&
            it.unavailableReason.isBlank()
    }.distinctBy { it.key }
}

private fun JsonObject.marketText(key: String, max: Int): String = textAt(key).orEmpty().filterNot(Char::isISOControl).take(max)

internal fun GatewayImageMarket.permits(offer: GatewayImageOffer, action: String): Boolean {
    if (!online || !managed || offers.singleOrNull { it.id == offer.id } != offer) return false
    return when (action) {
        "install" -> (offer.canInstall || offer.canVerify) && !active
        "pause" -> offer.state == "installing"
        "remove" -> offer.installed && offer.removable && !active
        else -> false
    }
}

internal fun parseGatewayImageMarket(document: JsonObject, uid: String, name: String, authority: String): GatewayImageMarket {
    check(document.intAt("schemaVersion") == 1) { "Update Windows Gateway for the image marketplace." }
    val offers = document.listAt("catalog").take(200).mapNotNull { item ->
        val id = item.textAt("id")?.takeIf { it.matches(Regex("[a-z0-9-]{1,40}")) } ?: return@mapNotNull null
        val progress = item.objectAt("progress")
        val downloaded = progress.longAt("downloadedBytes")?.takeIf { it in 0..1_000_000_000_000L }
        val total = progress.longAt("totalBytes")?.takeIf { downloaded != null && it in maxOf(1L, downloaded)..1_000_000_000_000L }
        val fileCount = progress.intAt("fileCount")?.takeIf { it in 1..100 }
        val fileIndex = progress.intAt("fileIndex")?.takeIf { fileCount != null && it in 1..fileCount }
        GatewayImageOffer(
            id = id,
            name = item.marketText("name", 160).ifBlank { id },
            speed = item.marketText("speed", 40),
            memory = item.marketText("memory", 100),
            license = item.marketText("license", 100),
            state = item.marketText("state", 32),
            message = item.marketText("message", 200),
            downloadGB = item.textAt("downloadGB")?.takeIf {
                it.length <= 16 && it.toDoubleOrNull()?.let { value -> value.isFinite() && value > 0 && value <= 1000 } == true
            }.orEmpty(),
            family = item.marketText("family", 40),
            verified = item.flagAt("verified"),
            modelIds = item.stringsAt("modelIds").filter {
                it.isNotBlank() &&
                    it.length <= 256 &&
                    it.none(Char::isISOControl) &&
                    it.split('/', '\\').none { part -> part.isBlank() || part == "." || part == ".." }
            }.distinct().take(200),
            compatibility = item.marketText("compatibility", 32).ifBlank { "unverified" },
            compatibilityMessage = item.marketText("compatibilityMessage", 200),
            progress = downloaded?.let { GatewayImageProgress(it, total, fileIndex, fileCount, progress.marketText("phase", 32)) },
            removable = item.flagAt("removable"),
            verifiable = "verifiable" !in item || item.flagAt("verifiable")
        )
    }.groupBy { it.id }.values.mapNotNull { it.singleOrNull() }
    val hardware = document.objectAt("hardware")
    val totalVram = hardware.longAt("totalVramMiB")?.takeIf { it in 1..1_048_576 }
    val freeVram = hardware.longAt("freeVramMiB")?.takeIf { it in 0..(totalVram ?: 1_048_576) }
    val storage = hardware.textAt("freeGiB")?.takeIf { it.length <= 16 && it.toDoubleOrNull()?.let { n -> n.isFinite() && n >= 0 } == true }
    val summary = listOfNotNull(
        hardware.marketText("device", 160).takeIf(String::isNotBlank),
        totalVram?.let { "$it MiB VRAM" },
        freeVram?.let { "$it MiB free VRAM" },
        storage?.let { "$it GiB free storage" }
    ).joinToString(" · ")
    return GatewayImageMarket(uid, name.take(160), authority, document.flagAt("managed"), summary, offers)
}
