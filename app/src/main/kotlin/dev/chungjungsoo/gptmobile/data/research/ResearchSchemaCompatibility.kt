package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** An intact newer record is incompatible with this reader; it is not corrupt or undispatched. */
internal class ResearchSchemaIncompatible(val recordKind: String, val observedVersion: Int, val supportedVersion: Int = 1) :
    IllegalStateException(
        "RESEARCH_SCHEMA_UPGRADE_REQUIRED: Saved research uses $recordKind schema $observedVersion; this app supports $supportedVersion. Update the app to continue. Original evidence is retained."
    )

internal object ResearchSchemaCompatibility {
    fun requireSupported(kind: String, version: Int) {
        if (version > 1) throw ResearchSchemaIncompatible(kind, version)
        require(version == 1) { "Invalid research $kind schema version" }
    }

    /** Check versions before decoding newer states, enums or fields that this app cannot interpret. */
    fun requireSupportedEnvelope(body: String, kind: String) {
        val envelope = Json.parseToJsonElement(body) as? JsonObject ?: error("Research record must be an object")
        fun version(value: JsonObject): Int {
            val raw = value["schemaVersion"] ?: return 1
            require(raw is JsonPrimitive && !raw.isString && raw.intOrNull != null) { "Research schema version must be an integer" }
            return requireNotNull(raw.intOrNull)
        }
        requireSupported(kind, version(envelope))
        if (kind == "execution") {
            val accepted = envelope["accepted"] as? JsonObject ?: error("Accepted research task is missing")
            requireSupported("accepted-task", version(accepted))
        }
    }
}
