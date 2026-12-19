package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Crawler processing effort is independent of the primary conversation's reasoning effort. */
@Serializable
enum class CrawlerProcessingStrategy { FAST, ADAPTIVE, DEEP }

/** Preferences never grant source access, profile sharing, cloud routing or additional parent budget. */
@Serializable(with = CrawlerIntelligenceSettingsSerializer::class)
data class CrawlerIntelligenceSettings(
    val schemaVersion: Int = CURRENT_SCHEMA,
    val enabled: Boolean = true,
    /** An absent UID resolves a unique eligible saved Gateway; it never creates a profile. */
    val defaultProfileUid: String? = null,
    val deterministicOnly: Boolean = false,
    val fallbackProfileUid: String? = null,
    val strategy: CrawlerProcessingStrategy = CrawlerProcessingStrategy.ADAPTIVE,
    val acquisitionWorkers: Int = 8,
    val inferenceSlots: Int = 2,
    val maxPages: Int = 100,
    val cloudBudgetMicros: Long = 500_000,
    val caching: Boolean = true,
    val verification: Boolean = true,
    val allowCloudProcessing: Boolean = false,
    val persistentJobs: Boolean = true,
    val sharedBudgets: Boolean = true,
    val adaptiveEarlyStopping: Boolean = true,
    val interactivePriority: Boolean = true,
    val gatewayFirst: Boolean = true,
    /** Unsupported settings remain round-trippable and cannot dispatch work. */
    val unsupported: Boolean = false,
    val preservedFields: JsonObject = JsonObject(emptyMap())
) {
    val isSupported: Boolean get() = schemaVersion == CURRENT_SCHEMA &&
        !unsupported &&
        listOfNotNull(defaultProfileUid, fallbackProfileUid).all { uid -> uid.length <= 256 && uid.none(Char::isISOControl) }

    fun normalized(): CrawlerIntelligenceSettings = copy(
        enabled = enabled && isSupported,
        defaultProfileUid = defaultProfileUid?.trim()?.takeIf(String::isNotEmpty),
        fallbackProfileUid = fallbackProfileUid?.trim()?.takeIf(String::isNotEmpty),
        acquisitionWorkers = acquisitionWorkers.coerceIn(1, 8),
        inferenceSlots = inferenceSlots.coerceIn(1, 2),
        maxPages = maxPages.coerceIn(1, 100),
        cloudBudgetMicros = cloudBudgetMicros.coerceIn(0, MAX_CLOUD_BUDGET_MICROS),
        allowCloudProcessing = allowCloudProcessing && isSupported,
        sharedBudgets = true
    )

    companion object {
        const val CURRENT_SCHEMA = 1
        const val MAX_CLOUD_BUDGET_MICROS = 500_000L
    }
}

/** Explicit profile choices may lower shared ceilings; they cannot enlarge the global allowance. */
fun effectiveCrawlerIntelligence(global: CrawlerIntelligenceSettings, profile: CrawlerIntelligenceSettings?): CrawlerIntelligenceSettings {
    val shared = global.normalized()
    val selected = profile?.normalized() ?: return shared
    return selected.copy(
        enabled = shared.enabled && selected.enabled,
        deterministicOnly = shared.deterministicOnly || selected.deterministicOnly,
        acquisitionWorkers = minOf(shared.acquisitionWorkers, selected.acquisitionWorkers),
        inferenceSlots = minOf(shared.inferenceSlots, selected.inferenceSlots),
        maxPages = minOf(shared.maxPages, selected.maxPages),
        cloudBudgetMicros = minOf(shared.cloudBudgetMicros, selected.cloudBudgetMicros),
        allowCloudProcessing = shared.allowCloudProcessing && selected.allowCloudProcessing,
        caching = shared.caching && selected.caching,
        verification = shared.verification || selected.verification,
        persistentJobs = shared.persistentJobs && selected.persistentJobs,
        interactivePriority = shared.interactivePriority || selected.interactivePriority,
        gatewayFirst = shared.gatewayFirst || selected.gatewayFirst,
        sharedBudgets = true
    ).normalized()
}

/** Existing saved profile page permissions continue to cap every new crawler job. */
fun AppFeatureSettings.crawlerIntelligenceFor(profileUid: String): CrawlerIntelligenceSettings {
    val plugin = (pluginExecution[ToolPluginId.CRAWLERS] ?: PluginExecutionSettings()).normalized()
    val behavior = (profileBehavior[profileUid] ?: ProfileBehaviorSettings()).normalized()
    val selected = effectiveCrawlerIntelligence(plugin.crawlerIntelligence, behavior.crawlerIntelligence)
    return selected.copy(maxPages = minOf(selected.maxPages, plugin.crawlerMaxPages, behavior.maxCrawlPages))
}

/** Unknown versions, strategies and incompatible field shapes are retained as inactive settings. */
object CrawlerIntelligenceSettingsSerializer : KSerializer<CrawlerIntelligenceSettings> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("CrawlerIntelligenceSettings")
    private val booleanFields = setOf("enabled", "deterministicOnly", "caching", "verification", "allowCloudProcessing", "persistentJobs", "sharedBudgets", "adaptiveEarlyStopping", "interactivePriority", "gatewayFirst")
    private val integerFields = setOf("schemaVersion", "acquisitionWorkers", "inferenceSlots", "maxPages", "cloudBudgetMicros")
    private val uidFields = setOf("defaultProfileUid", "fallbackProfileUid")
    private val knownFields = booleanFields + integerFields + uidFields + "strategy"

    override fun deserialize(decoder: Decoder): CrawlerIntelligenceSettings {
        val raw = (decoder as JsonDecoder).decodeJsonElement() as? JsonObject
            ?: return CrawlerIntelligenceSettings(enabled = false, unsupported = true)
        val version = (raw["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: CrawlerIntelligenceSettings.CURRENT_SCHEMA
        val strategy = (raw["strategy"] as? JsonPrimitive)?.contentOrNull?.let { name -> CrawlerProcessingStrategy.entries.firstOrNull { it.name == name } }
        val incompatible = raw.any { (key, value) ->
            when (key) {
                in booleanFields -> value !is JsonPrimitive || value.isString || value.booleanOrNull == null
                in integerFields -> value !is JsonPrimitive || value.isString || value.longOrNull == null || (key != "cloudBudgetMicros" && value.intOrNull == null)
                in uidFields -> value != JsonNull && (value !is JsonPrimitive || !value.isString)
                "strategy" -> value !is JsonPrimitive || !value.isString || strategy == null
                else -> false
            }
        }
        if (version != CrawlerIntelligenceSettings.CURRENT_SCHEMA || incompatible) {
            return CrawlerIntelligenceSettings(schemaVersion = version, enabled = false, unsupported = true, preservedFields = raw)
        }
        fun flag(key: String, default: Boolean) = (raw[key] as? JsonPrimitive)?.booleanOrNull ?: default
        fun number(key: String, default: Int) = (raw[key] as? JsonPrimitive)?.intOrNull ?: default
        fun uid(key: String) = (raw[key] as? JsonPrimitive)?.contentOrNull
        return CrawlerIntelligenceSettings(
            schemaVersion = version,
            enabled = flag("enabled", true),
            defaultProfileUid = uid("defaultProfileUid"),
            deterministicOnly = flag("deterministicOnly", false),
            fallbackProfileUid = uid("fallbackProfileUid"),
            strategy = strategy ?: CrawlerProcessingStrategy.ADAPTIVE,
            acquisitionWorkers = number("acquisitionWorkers", 8),
            inferenceSlots = number("inferenceSlots", 2),
            maxPages = number("maxPages", 100),
            cloudBudgetMicros = (raw["cloudBudgetMicros"] as? JsonPrimitive)?.longOrNull ?: 500_000,
            caching = flag("caching", true),
            verification = flag("verification", true),
            allowCloudProcessing = flag("allowCloudProcessing", false),
            persistentJobs = flag("persistentJobs", true),
            sharedBudgets = true,
            adaptiveEarlyStopping = flag("adaptiveEarlyStopping", true),
            interactivePriority = flag("interactivePriority", true),
            gatewayFirst = flag("gatewayFirst", true),
            preservedFields = JsonObject(raw.filterKeys { it !in knownFields })
        ).normalized()
    }

    override fun serialize(encoder: Encoder, value: CrawlerIntelligenceSettings) {
        val current = value.normalized()
        val payload = if (!current.isSupported && current.preservedFields.isNotEmpty()) {
            current.preservedFields
        } else {
            JsonObject(
                current.preservedFields + mapOf(
                    "schemaVersion" to JsonPrimitive(current.schemaVersion),
                    "enabled" to JsonPrimitive(current.enabled),
                    "defaultProfileUid" to (current.defaultProfileUid?.let(::JsonPrimitive) ?: JsonNull),
                    "deterministicOnly" to JsonPrimitive(current.deterministicOnly),
                    "fallbackProfileUid" to (current.fallbackProfileUid?.let(::JsonPrimitive) ?: JsonNull),
                    "strategy" to JsonPrimitive(current.strategy.name),
                    "acquisitionWorkers" to JsonPrimitive(current.acquisitionWorkers),
                    "inferenceSlots" to JsonPrimitive(current.inferenceSlots),
                    "maxPages" to JsonPrimitive(current.maxPages),
                    "cloudBudgetMicros" to JsonPrimitive(current.cloudBudgetMicros),
                    "caching" to JsonPrimitive(current.caching),
                    "verification" to JsonPrimitive(current.verification),
                    "allowCloudProcessing" to JsonPrimitive(current.allowCloudProcessing),
                    "persistentJobs" to JsonPrimitive(current.persistentJobs),
                    "sharedBudgets" to JsonPrimitive(true),
                    "adaptiveEarlyStopping" to JsonPrimitive(current.adaptiveEarlyStopping),
                    "interactivePriority" to JsonPrimitive(current.interactivePriority),
                    "gatewayFirst" to JsonPrimitive(current.gatewayFirst)
                )
            )
        }
        (encoder as JsonEncoder).encodeJsonElement(payload)
    }
}
