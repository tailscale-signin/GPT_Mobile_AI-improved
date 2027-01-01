package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.assist.LocalAssistSettingsMigration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Patch only changed known fields; unrelated future fields survive every writer. */
object FeatureSettingsJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun normalize(raw: String): String = JsonObject(normalizedFields(raw)).toString()

    /** Restore can patch device-local fields before materializing a large settings document. */
    internal fun normalizedFields(raw: String): MutableMap<String, JsonElement> {
        // Keep the validated tree through migration. Re-serializing here used to
        // copy and reparse every conversation before even reading the settings.
        val root = LocalAssistSettingsMigration.normalizedObject(raw)
        val normalized = root.toMutableMap()
        // Only pre-plugin records lack both fields. An explicit opt-out always wins.
        if ("localModelsEnabled" !in root && "gatewayPluginEnabled" !in root && root.isNotEmpty()) {
            normalized["legacyLocalPickerPending"] = JsonPrimitive(true)
        } else if ("localModelsEnabled" in root) {
            normalized.remove("legacyLocalPickerPending")
        }
        if (QuestionFrequency.entries.none { it.name == (root["questionFrequency"] as? JsonPrimitive)?.content }) {
            normalized.remove("questionFrequency")
        }
        // An existing record has unknown routing provenance. New installations use the
        // constructor defaults; opening an old record must not silently select Gateway.
        val research = root["researchFeature"] as? JsonObject
        if (research == null || "intelligence" !in research) {
            normalized["researchFeature"] = JsonObject(research.orEmpty() + ("intelligence" to kotlinx.serialization.json.JsonNull))
        }
        // The former profile normalizer capped saved permissions at twenty. A new
        // hundred-page service ceiling must not widen those existing permissions.
        (root["profileBehavior"] as? JsonObject)?.let { profiles ->
            normalized["profileBehavior"] = JsonObject(
                profiles.mapValues { (_, entry) ->
                    val profile = (entry as? JsonObject)?.migrateSpecialistDenial() ?: return@mapValues entry
                    val selection = if ("crawlerSelectionInitialized" in profile) profile else JsonObject(profile + ("crawlerSelectionInitialized" to JsonPrimitive(true)))
                    if ("crawlerSettingsVersion" in profile) return@mapValues selection
                    val pages = (profile["maxCrawlPages"] as? JsonPrimitive)?.intOrNull ?: 5
                    JsonObject(selection + mapOf("crawlerSettingsVersion" to JsonPrimitive(1), "maxCrawlPages" to JsonPrimitive(pages.coerceIn(1, 20))))
                }
            )
        }
        (root["pluginExecution"] as? JsonObject)?.let { plugins ->
            val crawler = plugins[ToolPluginId.CRAWLERS] as? JsonObject
            if (crawler != null && "crawlerIntelligence" !in crawler) {
                val pages = ((crawler["crawlerMaxPages"] as? JsonPrimitive)?.intOrNull ?: 20).coerceIn(1, 100)
                normalized["pluginExecution"] = JsonObject(
                    plugins + (
                        ToolPluginId.CRAWLERS to JsonObject(
                            crawler + mapOf(
                                "crawlerMaxPages" to JsonPrimitive(pages),
                                "crawlerIntelligence" to json.encodeToJsonElement(CrawlerIntelligenceSettingsSerializer, CrawlerIntelligenceSettings(maxPages = pages))
                            )
                        )
                        )
                )
            }
        }
        (root["conversationCombined"] as? JsonObject)?.let { combined ->
            normalized["conversationCombined"] = JsonObject(
                combined.mapValues { (_, entry) ->
                    json.encodeToJsonElement(ConversationCombinedSettingsSerializer, json.decodeFromJsonElement(ConversationCombinedSettingsSerializer, entry))
                }
            )
        }
        (root["settingsHome"] as? JsonObject)?.let { home ->
            val safe = home.toMutableMap()
            for (key in listOf("selectedItems", "selectedProfileUids")) {
                if (key !in safe) continue
                val entries = safe[key] as? JsonArray
                if (entries == null) safe.remove(key) else safe[key] = JsonArray(entries.filter { it is JsonPrimitive && it.isString })
            }
            if ("selectedToolSubjects" in safe) {
                val entries = safe["selectedToolSubjects"] as? JsonArray
                if (entries == null) {
                    safe.remove("selectedToolSubjects")
                } else {
                    safe["selectedToolSubjects"] = JsonArray(
                        entries.filter {
                            runCatching { json.decodeFromJsonElement(HomeToolSubject.serializer(), it) }.isSuccess
                        }
                    )
                }
            }
            if ("schemaVersion" in safe && (safe["schemaVersion"] as? JsonPrimitive)?.intOrNull == null) safe.remove("schemaVersion")
            val sanitized = JsonObject(safe)
            val current = json.decodeFromJsonElement(SettingsHomeConfiguration.serializer(), sanitized)
            normalized["settingsHome"] = mergeElements(
                sanitized,
                json.encodeToJsonElement(SettingsHomeConfiguration.serializer(), current),
                json.encodeToJsonElement(SettingsHomeConfiguration.serializer(), current.normalized())
            )
        }
        return normalized
    }

    // Older profiles had both participation and a second specialist switch.
    // Move an explicit refusal to the remaining control exactly once. The
    // shared plugin can then be toggled without re-enrolling this writer.
    private fun JsonObject.migrateSpecialistDenial(): JsonObject {
        val switches = this["toolPluginStates"] as? JsonObject ?: return this
        if (switches[ToolPluginId.MODEL_DELEGATION] != JsonPrimitive(false)) return this
        return JsonObject(
            this + mapOf(
                "delegationEnabled" to JsonPrimitive(false),
                "toolPluginStates" to JsonObject(switches - ToolPluginId.MODEL_DELEGATION)
            )
        )
    }

    fun decode(raw: String): AppFeatureSettings = json.decodeFromString<AppFeatureSettings>(normalize(raw))

    fun merge(raw: String?, previous: AppFeatureSettings, next: AppFeatureSettings): String {
        val before = json.encodeToJsonElement(AppFeatureSettings.serializer(), previous)
        val after = json.encodeToJsonElement(AppFeatureSettings.serializer(), next)
        val original = raw?.let { JsonObject(normalizedFields(it)) } ?: before
        return mergeElements(original, before, after).toString()
    }

    internal fun mergeElements(original: JsonElement, before: JsonElement, after: JsonElement): JsonElement {
        if (before == after) return original
        if (before is JsonArray && after is JsonArray && original is JsonArray) {
            if (original == before) return after
            val identityKey = listOf("id", "uid", "key", "profileUid", "modelId").firstOrNull { key ->
                listOf(before, after).all { entries ->
                    val identities = entries.mapNotNull { (it as? JsonObject)?.get(key) }
                    identities.size == entries.size && identities.distinct().size == entries.size
                }
            }
            val matched = mutableSetOf<Int>()
            return JsonArray(
                after.map { next ->
                    val candidates = before.indices.filter { index ->
                        index !in matched && if (identityKey == null) before[index] == next else (before[index] as? JsonObject)?.get(identityKey) == (next as JsonObject)[identityKey]
                    }
                    if (candidates.isEmpty()) {
                        check(identityKey != null || before.all { it !is JsonObject } || original == before) { "This list contains newer settings that cannot be safely edited by this app." }
                        next
                    } else {
                        val index = candidates.first()
                        matched += index
                        mergeElements(original[index], before[index], next)
                    }
                }
            )
        }
        if (before !is JsonObject || after !is JsonObject || original !is JsonObject) return after
        val result = original.toMutableMap()
        (before.keys - after.keys).forEach(result::remove)
        after.forEach { (key, next) ->
            val prior = before[key]
            result[key] = if (prior != null && original[key] != null) mergeElements(original.getValue(key), prior, next) else next
        }
        return JsonObject(result)
    }
}
