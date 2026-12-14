package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Unknown schemas and values round-trip unchanged and remain unavailable for execution. */
object ResearchIntelligenceSettingsSerializer : KSerializer<ResearchIntelligenceSettings> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ResearchIntelligenceSettings")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val booleanFields = setOf("enabled", "caching", "verification")
    private val integerFields = setOf("schemaVersion", "acquisitionWorkers", "inferenceSlots", "pageAttemptLimit", "cloudBudgetMicros", "wallDeadlineSeconds", "completionReservePercent")
    private val routeFields = setOf("defaultProfile", "fallbackProfile", "examinerProfile", "reviewerProfile", "writerProfile")
    private val knownFields = booleanFields + integerFields + routeFields + setOf("provenance", "reviewRequirement", "strategy")

    override fun deserialize(decoder: Decoder): ResearchIntelligenceSettings {
        val raw = (decoder as JsonDecoder).decodeJsonElement() as? JsonObject ?: error("Research settings must be a JSON object")
        val version = (raw["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: ResearchIntelligenceSettings.CURRENT_SCHEMA
        val parsed = runCatching {
            check(version == ResearchIntelligenceSettings.CURRENT_SCHEMA)
            raw.forEach { (key, value) ->
                when (key) {
                    in booleanFields -> check(value is JsonPrimitive && !value.isString && value.booleanOrNull != null)
                    in integerFields -> check(value is JsonPrimitive && !value.isString && if (key == "cloudBudgetMicros") value.longOrNull != null else value.intOrNull != null)
                    in routeFields -> {
                        check(value == JsonNull && key != "defaultProfile" || value is JsonObject)
                        if (value is JsonObject) check(value.keys.all { it in setOf("mode", "profileUid") })
                    }
                }
            }
            fun int(name: String, fallback: Int) = (raw[name] as? JsonPrimitive)?.intOrNull ?: fallback
            fun bool(name: String, fallback: Boolean) = (raw[name] as? JsonPrimitive)?.booleanOrNull ?: fallback
            fun route(name: String): RetrievalProfileSelection? = raw[name]?.takeUnless { it == JsonNull }?.let { json.decodeFromJsonElement(RetrievalProfileSelection.serializer(), it) }
            fun enum(name: String) = (raw[name] as? JsonPrimitive)?.contentOrNull
            ResearchIntelligenceSettings(
                schemaVersion = version,
                enabled = bool("enabled", true),
                provenance = enum("provenance")?.let(ResearchPolicyProvenance::valueOf) ?: ResearchPolicyProvenance.EXPLICIT,
                defaultProfile = route("defaultProfile") ?: RetrievalProfileSelection(),
                fallbackProfile = route("fallbackProfile"),
                examinerProfile = route("examinerProfile"),
                reviewerProfile = route("reviewerProfile"),
                writerProfile = route("writerProfile"),
                reviewRequirement = enum("reviewRequirement")?.let(ResearchReviewRequirement::valueOf) ?: ResearchReviewRequirement.PREFERRED_INDEPENDENT,
                strategy = enum("strategy")?.let(RetrievalStrategy::valueOf) ?: RetrievalStrategy.ADAPTIVE,
                acquisitionWorkers = int("acquisitionWorkers", 8),
                inferenceSlots = int("inferenceSlots", 2),
                pageAttemptLimit = int("pageAttemptLimit", 100),
                cloudBudgetMicros = (raw["cloudBudgetMicros"] as? JsonPrimitive)?.longOrNull ?: 500_000L,
                caching = bool("caching", true),
                verification = bool("verification", true),
                wallDeadlineSeconds = int("wallDeadlineSeconds", 900),
                completionReservePercent = int("completionReservePercent", 20),
                preservedFields = JsonObject(raw.filterKeys { it !in knownFields })
            ).validated()
        }.getOrNull()
        return parsed ?: ResearchIntelligenceSettings(schemaVersion = version, enabled = false, provenance = ResearchPolicyProvenance.UNSUPPORTED_FUTURE, preservedFields = raw)
    }

    override fun serialize(encoder: Encoder, value: ResearchIntelligenceSettings) {
        val payload = if (!value.supported) {
            check(value.preservedFields.isNotEmpty()) { "Unsupported Research settings cannot be reconstructed." }
            value.preservedFields
        } else {
            fun route(selected: RetrievalProfileSelection?) = selected?.let { json.encodeToJsonElement(RetrievalProfileSelection.serializer(), it) } ?: JsonNull
            JsonObject(
                value.preservedFields + mapOf(
                    "schemaVersion" to JsonPrimitive(value.schemaVersion),
                    "enabled" to JsonPrimitive(value.enabled),
                    "provenance" to JsonPrimitive(value.provenance.name),
                    "defaultProfile" to route(value.defaultProfile),
                    "fallbackProfile" to route(value.fallbackProfile),
                    "examinerProfile" to route(value.examinerProfile),
                    "reviewerProfile" to route(value.reviewerProfile),
                    "writerProfile" to route(value.writerProfile),
                    "reviewRequirement" to JsonPrimitive(value.reviewRequirement.name),
                    "strategy" to JsonPrimitive(value.strategy.name),
                    "acquisitionWorkers" to JsonPrimitive(value.acquisitionWorkers),
                    "inferenceSlots" to JsonPrimitive(value.inferenceSlots),
                    "pageAttemptLimit" to JsonPrimitive(value.pageAttemptLimit),
                    "cloudBudgetMicros" to JsonPrimitive(value.cloudBudgetMicros),
                    "caching" to JsonPrimitive(value.caching),
                    "verification" to JsonPrimitive(value.verification),
                    "wallDeadlineSeconds" to JsonPrimitive(value.wallDeadlineSeconds),
                    "completionReservePercent" to JsonPrimitive(value.completionReservePercent)
                )
            )
        }
        (encoder as JsonEncoder).encodeJsonElement(payload)
    }
}
