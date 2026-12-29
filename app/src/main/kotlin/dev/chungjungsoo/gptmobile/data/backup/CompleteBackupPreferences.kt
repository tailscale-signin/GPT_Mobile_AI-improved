package dev.chungjungsoo.gptmobile.data.backup

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import java.io.File
import java.util.Base64
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal class CompleteBackupPreferences(private val context: Context, private val dataStore: DataStore<Preferences>) {
    private val debugMode = booleanPreferencesKey("debug_mode")
    private val features = stringPreferencesKey(ConversationCombinedPortable.FEATURE_KEY)
    private val localJson = Json { ignoreUnknownKeys = true }

    // Skip unrelated conversation data while reading this device's two independent opt-ins.
    @Serializable
    private data class NetworkChoices(val diagnosticsCollection: JsonElement? = null, val diagnosticNetworkHeaders: JsonElement? = null)

    private fun networkChoices(raw: String?): NetworkChoices = try {
        if (raw == null) NetworkChoices() else localJson.decodeFromString<NetworkChoices>(raw)
    } catch (_: IllegalArgumentException) {
        NetworkChoices()
    }

    private fun enabled(value: JsonElement?) = value is JsonPrimitive && !value.isString && value.booleanOrNull == true

    suspend fun read() = dataStore.data.first().asMap()
        .filterKeys { it.name != debugMode.name }
        .map { (key, value) -> key.name to encode(value) }.toMap()
    fun readShared() = sharedNames().associateWith { name ->
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all.mapValues { (_, value) -> encode(requireNotNull(value)) }
    }

    fun readSectionOwnedShared(name: String): Map<String, BackupValue> =
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all.mapValues { (_, value) -> encode(requireNotNull(value)) }

    suspend fun captureConversationSettings(chatIds: Set<Int>): ConversationCombinedPortableSnapshot {
        var result: ConversationCombinedPortableSnapshot? = null
        dataStore.edit { prefs ->
            val raw = ConversationCombinedPortable.ensureIdentities(prefs[features], chatIds)
            val decoded = FeatureSettingsJson.decode(raw)
            check(decoded.combinedSettingsJournal.values.none { !it.roomSettled }) { "Finish or recover the conversation settings save before backing up." }
            prefs[features] = raw
            result = ConversationCombinedPortable.capture(raw, chatIds)
        }
        return checkNotNull(result)
    }

    // Startup recovery for devices that restored stale draft pins in an older version.
    suspend fun repairRestoredGatewayDrafts(rooms: ChatRoomV2Dao) {
        val raw = dataStore.data.first()[features] ?: return
        val repaired = repairedGatewayDraftSettings(raw, rooms::unboundStandardDraftIds) ?: return
        dataStore.edit { prefs ->
            // A concurrent settings change must never lose a newly accepted owner.
            if (prefs[features] == raw) prefs[features] = repaired
        }
    }

    suspend fun normalizeAssist() {
        dataStore.edit { prefs ->
            prefs[features]?.let { raw ->
                val next = FeatureSettingsJson.normalize(raw)
                if (next != raw) {
                    prefs[stringPreferencesKey("advanced_feature_settings_before_assist_v1")] = raw
                    prefs[features] = next
                }
            }
        }
    }

    suspend fun replace(
        values: Map<String, BackupValue>,
        shared: Map<String, Map<String, BackupValue>>,
        draftRooms: ChatRoomV2Dao? = null
    ) {
        validate(values, shared)
        // Restored settings are not a new, informed disclosure acknowledgement.
        dev.chungjungsoo.gptmobile.data.permissions.ProviderActivationStore(context).clear()
        DEVICE_LOCAL_CONSENT_PREFERENCES.forEach { name ->
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val editor = prefs.edit().clear()
            if (name == "privacy_personal_setup_v1") {
                editor.putString("revision", java.util.UUID.randomUUID().toString())
            } else {
                editor.putLong("revision", prefs.getLong("revision", 0) + 1)
            }
            check(editor.commit()) { "Could not reset restored data-sharing permissions." }
        }
        val restored = values[features.name]?.takeIf { it.type == "string" }?.let { feature ->
            // Resolve pins before publishing settings. Keep Room queries outside the DataStore
            // edit and avoid a second read/write while restore holds the chat transaction.
            val repaired = draftRooms?.let { rooms -> repairedGatewayDraftSettings(feature.value, rooms::unboundStandardDraftIds) }
            FeatureSettingsJson.normalizedFields(repaired ?: feature.value)
        }
        dataStore.edit { prefs ->
            // Read local choices inside the edit, so restore and rollback both honor
            // changes made on this device after preview or recovery journal creation.
            val localDebug = prefs.asMap()[debugMode] as? Boolean
            val choices = networkChoices(prefs.asMap()[features] as? String)
            val collection = enabled(choices.diagnosticsCollection)
            val headers = enabled(choices.diagnosticNetworkHeaders)
            prefs.clear()
            if (localDebug != null) prefs[debugMode] = localDebug
            if (restored != null || collection || headers) {
                val fields = restored ?: mutableMapOf()
                fields["diagnosticsCollection"] = JsonPrimitive(collection)
                fields["diagnosticNetworkHeaders"] = JsonPrimitive(headers)
                prefs[features] = JsonObject(fields).toString()
            }
            values.forEach { (name, value) ->
                if (name == debugMode.name || name == features.name) return@forEach
                when (val decoded = decode(value)) {
                    is Boolean -> prefs[booleanPreferencesKey(name)] = decoded
                    is Int -> prefs[intPreferencesKey(name)] = decoded
                    is Long -> prefs[longPreferencesKey(name)] = decoded
                    is Float -> prefs[floatPreferencesKey(name)] = decoded
                    is Double -> prefs[doublePreferencesKey(name)] = decoded
                    is String -> prefs[stringPreferencesKey(name)] = decoded
                    is ByteArray -> prefs[byteArrayPreferencesKey(name)] = decoded
                    is Set<*> -> prefs[stringSetPreferencesKey(name)] = decoded.filterIsInstance<String>().toSet()
                }
            }
        }
        (sharedNames() + shared.keys).filterNot { it in SECTION_OWNED_SHARED_PREFERENCES && it != PROFILE_STATISTICS_PREFERENCES }.forEach { name ->
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            shared[name].orEmpty().forEach { (key, value) ->
                when (val decoded = decode(value)) {
                    is Boolean -> editor.putBoolean(key, decoded)
                    is Int -> editor.putInt(key, decoded)
                    is Long -> editor.putLong(key, decoded)
                    is Float -> editor.putFloat(key, decoded)
                    is String -> editor.putString(key, decoded)
                    is Set<*> -> editor.putStringSet(key, decoded.filterIsInstance<String>().toSet())
                }
            }
            check(editor.commit()) { "Could not save restored settings." }
        }
    }

    fun validate(values: Map<String, BackupValue>, shared: Map<String, Map<String, BackupValue>>) {
        values.forEach { (key, value) -> if (key != debugMode.name) decode(value) }
        shared.forEach { (name, entries) ->
            if (name in LOCAL_DIAGNOSTIC_PREFERENCES) return@forEach
            require(name.isNotBlank() && name !in setOf(".", "..") && name.none { it == '/' || it == '\\' || it == '\u0000' }) { "Invalid preferences name." }
            entries.values.forEach {
                require(it.type !in setOf("double", "bytes"))
                decode(it)
            }
        }
    }

    private fun sharedNames(): Set<String> = File(context.applicationInfo.dataDir, "shared_prefs").listFiles().orEmpty()
        .filter { it.name.endsWith(".xml") }.map { it.name.removeSuffix(".xml") }.filterNot { it in SECTION_OWNED_SHARED_PREFERENCES }.toSet() + "llama_settings"

    private fun encode(value: Any): BackupValue = when (value) {
        is Boolean -> BackupValue("boolean", value.toString())
        is Int -> BackupValue("int", value.toString())
        is Long -> BackupValue("long", value.toString())
        is Float -> BackupValue("float", value.toString())
        is Double -> BackupValue("double", value.toString())
        is String -> BackupValue("string", value)
        is ByteArray -> BackupValue("bytes", Base64.getEncoder().encodeToString(value))
        is Set<*> -> {
            require(value.all { it is String })
            BackupValue("strings", values = value.filterIsInstance<String>().toSet())
        }
        else -> error("Unsupported preference type.")
    }

    private fun decode(value: BackupValue): Any = when (value.type) {
        "boolean" -> value.value.toBooleanStrict()
        "int" -> value.value.toInt()
        "long" -> value.value.toLong()
        "float" -> value.value.toFloat()
        "double" -> value.value.toDouble()
        "string" -> value.value
        "bytes" -> Base64.getDecoder().decode(value.value)
        "strings" -> value.values
        else -> error("Unsupported backup preference type.")
    }
}

// History and qualification mirrors belong to Statistics, never generic Settings.
internal val DEVICE_LOCAL_CONSENT_PREFERENCES = setOf("free_model_tool_consent_v1", "free_model_tool_consent_v2", "privacy_personal_setup_v1")
internal const val PROFILE_STATISTICS_PREFERENCES = "profile_statistics"

// Personal authority is never imported; pending provider writes stay on this device until reconciled.
// Process identity, log tracking and automatic report approvals belong to this installation.
private val LOCAL_DIAGNOSTIC_PREFERENCES = setOf("app_diagnostics", "issue_report_process", "issue_report_receipts")
internal val SECTION_OWNED_SHARED_PREFERENCES = DEVICE_LOCAL_CONSENT_PREFERENCES + LOCAL_DIAGNOSTIC_PREFERENCES + setOf("privacy_authority", "privacy_setup_mutations_v1", "complete_backup_ui_v1", "welcome_introduction", "profile_benchmarks_v1", "generation_completion_inbox_v1", "conversation_read_state_v1", PROFILE_STATISTICS_PREFERENCES)
