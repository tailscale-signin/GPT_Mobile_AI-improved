package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.DebugMetric
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.common.Route
import java.util.Locale

internal enum class SettingsSearchDestination {
    ADVANCED,
    APPEARANCE,
    MEMORY,
    LOCAL_MODELS,
    PROFILES,
    TOOLS,
    GATEWAY,
    DELEGATION,
    DEBUG,
    STATISTICS,
    BENCHMARKS,
    BACKUP,
    WORKSPACE,
    ABOUT
}

internal data class SettingsSearchEntry(
    val key: String,
    val title: String,
    val breadcrumb: String,
    val destination: SettingsSearchDestination,
    val focus: String = "",
    val keywords: String = ""
)

internal val imageStudioEntry = SettingsSearchEntry("image-studio", "Image Studio", "Plugins & Tools › Image Studio", SettingsSearchDestination.TOOLS, "image-studio", "create edit image plugin model ratio resolution style default generation renderer free image providers cloudflare lightcanvas imagekit ai horde")
internal val meshStudioEntry = SettingsSearchEntry("3d-studio", "3D Studio", "Plugins & Tools › 3D Studio", SettingsSearchDestination.TOOLS, "3d-studio", "create mesh model texture GLB plugin profile default turntable")
internal val linkEntry = SettingsSearchEntry("nexus-link", "Nexus Link", "Plugins & Tools › Nexus Link", SettingsSearchDestination.TOOLS, "nexus-link", "3d studio unreal engine mcp paired gateway plugin import mesh glb cinematic")
internal val tripoEntry = SettingsSearchEntry(ToolPluginId.TRIPO, "Tripo 3D", "Plugins & Tools › Tripo 3D", SettingsSearchDestination.TOOLS, ToolPluginId.TRIPO, "3d studio tripo api key plugin image studio multi-view mesh glb")
internal val batchEntry = SettingsSearchEntry("batch-mode", "Batch Mode", "Plugins & Tools › Batch Mode", SettingsSearchDestination.TOOLS, "batch-mode", "OpenRouter batch processing batches plugin new chat queue jobs prompts pricing")
internal val researchEntry = SettingsSearchEntry("research", "Research", "Plugins & Tools › Deep Research", SettingsSearchDestination.TOOLS, "research", "research mode plugin new chat archive article examine evidence appraisal papers study statistics")

internal val virtualAssistEntry = SettingsSearchEntry("virtual-assist", "Virtual Assist", "Plugins & Tools › Virtual Assist", SettingsSearchDestination.TOOLS, "virtual-assist", "assistant reminders follow-up updates highlights greetings holiday calendar interests teams scores spoilers nearby neighbourhood stores local deals")

internal fun toolSettingsRoute(focus: String) = if (focus == virtualAssistEntry.focus) Route.VIRTUAL_ASSIST else Route.TOOL_CONNECTIONS

internal fun matchesAssistSearch(query: String): Boolean = query.isBlank() ||
    SettingsSearchRegistry.search(query, listOf(virtualAssistEntry)).isNotEmpty()

/** Stable keys and concrete route/tab targets. Dynamic profiles are supplied by the owner. */
internal object SettingsSearchRegistry {
    fun group(feature: AppFeature): String = when (feature) {
        AppFeature.NEW_CHAT_SCORES, AppFeature.NEW_CHAT_PRICES, AppFeature.NEW_CHAT_PRICE_REFRESH, AppFeature.NEW_CHAT_COMMUNITY, AppFeature.NEW_CHAT_BACKGROUND_PRICES -> "New Chat — Scores & Prices"
        AppFeature.COMPACT_CHAT_LIST, AppFeature.SMOOTH_STREAMING, AppFeature.CENTER_UNREAD, AppFeature.RESPONSE_ANIMATION,
        AppFeature.EDGE_FADES, AppFeature.MESSAGE_TIMESTAMPS, AppFeature.ARCHIVE_OLDER_REPLIES,
        AppFeature.SHOW_REASONING, AppFeature.SMART_SUGGESTIONS, AppFeature.AUTOMATIC_TITLES -> "Reading & Motion"
        AppFeature.BACKGROUND_GENERATION, AppFeature.RESPONSE_NOTIFICATIONS -> "Background & Notifications"
        AppFeature.LOCAL_MODEL_CACHE, AppFeature.LOCAL_ASSIST, AppFeature.LOCAL_NATIVE_METRICS,
        AppFeature.QNN_AUTO_FALLBACK -> "Local Runtime"
        AppFeature.REMOTE_MCP, AppFeature.SHARED_TOOL_CALLS, AppFeature.DEVICE_LOCATION -> "Tools & Permissions"
        AppFeature.DIAGNOSTICS -> "Diagnostics"
        else -> "Research & Efficiency"
    }

    val entries: List<SettingsSearchEntry> = AppFeature.entries.filterNot { it in setOf(AppFeature.OPENROUTER_BATCH, AppFeature.LOCAL_ASSIST) }.map {
        SettingsSearchEntry("feature.${it.name}", it.title, "Advanced Settings › ${group(it)}", SettingsSearchDestination.ADVANCED, it.name, it.description)
    } + listOf(SettingsSearchEntry("local-assist", "Local Assist", "AI › Local Models", SettingsSearchDestination.LOCAL_MODELS, "assist", "helper local research sources")) + DebugMetric.entries.map {
        SettingsSearchEntry("debug.${it.name}", it.title, "Debug › Display", SettingsSearchDestination.DEBUG, it.name, it.description)
    } + listOf(
        virtualAssistEntry,
        SettingsSearchEntry("web-search", "Web Search", "Plugins & Tools › Web Search", SettingsSearchDestination.TOOLS, "web-search", "Web Intelligence Web Pages page reading engines SafeSearch"),
        SettingsSearchEntry("web-crawling", "Crawling", "Plugins & Tools › Web Search › Crawling", SettingsSearchDestination.TOOLS, "web-crawling", "crawlers scrape pages readers depth jobs"),
        SettingsSearchEntry("amazon", "Amazon", "Plugins & Tools › Web Search › Amazon", SettingsSearchDestination.TOOLS, "amazon", "Amazon Research Free Amazon Search shopping deals prices history products SerpApi"),
        researchEntry,
        batchEntry,
        imageStudioEntry,
        meshStudioEntry,
        linkEntry,
        tripoEntry,
        SettingsSearchEntry("appearance.reading", "Reading Comfort", "Appearance › Reading Comfort", SettingsSearchDestination.APPEARANCE, keywords = "font size spacing reader contrast animations"),
        SettingsSearchEntry("appearance.presets", "Theme Styles", "Appearance › Style", SettingsSearchDestination.APPEARANCE, "0", "theme colours colors graphite cyan midnight"),
        SettingsSearchEntry("appearance.custom", "Custom Colours", "Appearance › Colours", SettingsSearchDestination.APPEARANCE, "1", "palette contrast accent secondary background cards hex save theme"),
        SettingsSearchEntry("appearance.saved", "Saved Themes", "Appearance › Saved", SettingsSearchDestination.APPEARANCE, "3", "saved theme rename duplicate delete backup colours colors"),
        SettingsSearchEntry("appearance.display", "Display", "Appearance › Display", SettingsSearchDestination.APPEARANCE, "2", "dark light system wallpaper dynamic colours"),
        SettingsSearchEntry("memory.facts", "Saved Memories", "Plugins › Memory › Saved", SettingsSearchDestination.MEMORY, "Memories", "saved facts recall edit delete pin private memory vault"),
        SettingsSearchEntry("memory.documents", "Document Indexing", "Plugins › Memory › Sources", SettingsSearchDestination.MEMORY, "Documents", "attachments indexing import retry remove"),
        SettingsSearchEntry("memory.controls", "Memory Controls", "Plugins › Memory › Settings", SettingsSearchDestination.MEMORY, "Controls", "confidence sensitivity semantic angurvadal recall cloud"),
        SettingsSearchEntry("local.library", "Local Models", "AI › Local Models › Library", SettingsSearchDestination.LOCAL_MODELS, "library", "downloaded on device models litert qnn genie"),
        SettingsSearchEntry("local.runtime", "Runtime Settings", "AI › Local Models › Settings", SettingsSearchDestination.LOCAL_MODELS, "runtime", "threads cache cpu gpu npu fallback speculative idle"),
        SettingsSearchEntry("profiles", "AI Profile Settings", "AI › Profiles", SettingsSearchDestination.PROFILES, keywords = "AI Profiles ULTRA agents platform providers connections remote free models labels"),
        SettingsSearchEntry("gateway", "Gateway", "Connection & workspace › Gateway", SettingsSearchDestination.GATEWAY, keywords = "Nexus AI Windows PC connect phone nearby pairing code private Wi-Fi local network plugins marketplace starter packs installed tools Docker"),
        SettingsSearchEntry("tools", "Plugins & Tools", "Plugins & Tools", SettingsSearchDestination.TOOLS, keywords = "tool connections marketplace mcp endpoint permissions revoke data access"),
        SettingsSearchEntry("delegation", "Ultra mode", "Connection & workspace › Ultra mode", SettingsSearchDestination.DELEGATION, keywords = "delegation agents profile team planner critic analyst reviewer local assist worker budget research cloud recall"),
        SettingsSearchEntry("privacy", "Privacy & Storage", "Advanced Settings › Privacy & Storage", SettingsSearchDestination.ADVANCED, "privacy", "biometric device unlock screenshots cleanup storage"),
        SettingsSearchEntry("debug.switch", "Debug mode", "Advanced › Debug & Diagnostics", SettingsSearchDestination.DEBUG, keywords = "enable disable troubleshooting"),
        SettingsSearchEntry("overview", "Show overview", "Advanced Settings › Settings", SettingsSearchDestination.ADVANCED, "overview", "home summary dashboard"),
        SettingsSearchEntry("health", "Connection & Runtime Health", "Diagnostics › Health", SettingsSearchDestination.DEBUG, "health", "connection online offline provider local backend accelerator fallback"),
        SettingsSearchEntry("debug.live", "Live Diagnostics", "Debug › Live", SettingsSearchDestination.DEBUG, "live", "health runtime connectivity hardware logs tools"),
        SettingsSearchEntry("debug.logs", "Diagnostic Logs", "Debug › Logs", SettingsSearchDestination.DEBUG, "logs", "redacted export events compact network detailed headers timing"),
        SettingsSearchEntry("statistics", "Usage Statistics", "Diagnostics › Statistics", SettingsSearchDestination.STATISTICS, keywords = "tokens cost spending accounting"),
        SettingsSearchEntry("benchmarks", "Benchmarks", "Diagnostics › Benchmarks", SettingsSearchDestination.BENCHMARKS, keywords = "scores ranking cohort local remote throughput speed delegation history"),
        SettingsSearchEntry("visual-intelligence", "Visual Intelligence", "Advanced › Visual Intelligence", SettingsSearchDestination.ADVANCED, "visual-intelligence", "graph chart diagram timeline visual automatic frequency"),
        SettingsSearchEntry("question-frequency", "Question frequency", "Advanced › Questions", SettingsSearchDestination.ADVANCED, "question-frequency", "clarification choices prompts more fewer balanced"),
        SettingsSearchEntry("smart-readiness", "Smart Readiness", "Advanced › Performance", SettingsSearchDestination.ADVANCED, "smart-readiness", "preload cache memory typing latency warmup"),
        SettingsSearchEntry("backup", "Backup & Restore", "Data › Backup & Restore", SettingsSearchDestination.BACKUP, keywords = "encryption recovery password statistics plugins export import"),
        SettingsSearchEntry("about", "About", "Settings › About", SettingsSearchDestination.ABOUT, keywords = "version beta")
    )

    fun search(query: String, candidates: List<SettingsSearchEntry> = entries): List<SettingsSearchEntry> {
        val words = query.lowercase(Locale.ROOT).trim().split(Regex("\\s+")).filter(String::isNotBlank)
        if (words.isEmpty()) return emptyList()
        val localAvailable = dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.available
        return candidates.filter { entry ->
            if (entry.destination == SettingsSearchDestination.LOCAL_MODELS && !localAvailable) return@filter false
            val text = "${entry.title} ${entry.breadcrumb} ${entry.keywords}".lowercase(Locale.ROOT)
            words.all { it in text }
        }.sortedWith(compareByDescending<SettingsSearchEntry> { it.title.equals(query.trim(), true) }.thenBy { it.title })
    }
}

internal fun SettingsSearchEntry.visibleForDebug(debugEnabled: Boolean, memoryEnabled: Boolean = false): Boolean = when (destination) {
    SettingsSearchDestination.DEBUG -> key == "debug.switch" || (debugEnabled && (memoryEnabled || focus != DebugMetric.MEMORY_RECALL.name))
    SettingsSearchDestination.BENCHMARKS, SettingsSearchDestination.STATISTICS -> debugEnabled
    else -> true
}
