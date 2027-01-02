package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Tools-only restores preserve plugin choices without replacing unrelated UI/AI settings. */
internal object PluginBackupPreferences {
    private const val KEY = "advanced_feature_settings_json"
    private val fields = setOf(
        "toolPluginStates",
        "pluginExecution",
        "remoteMcpConnections",
        "gatewayPluginEnabled",
        "localModelsEnabled",
        "ultraIntelligenceEnabled",
        "openRouterBatchProcessing"
    )

    fun capture(preferences: Map<String, BackupValue>): Map<String, BackupValue> {
        // Opt-in flags can be omitted when false. Save explicit choices for tools-only restores.
        val raw = preferences[KEY]?.value ?: return emptyMap()
        val values = Json.parseToJsonElement(raw) as JsonObject
        val choices = values.filterKeys { it in fields }.toMutableMap()
        // Only current records identify the plugin schema. A missing field in an older
        // archive is not permission to replace choices on the destination device.
        if ("gatewayPluginEnabled" in choices || "localModelsEnabled" in choices) {
            choices.putIfAbsent("ultraIntelligenceEnabled", JsonPrimitive(false))
        }
        // Profile overrides share storage with unrelated chats and model preferences.
        // Project only the fields consumed by a tools-only restore.
        val profileFields = setOf("toolPluginStates", "researchDepthOverride", "crawlerIntelligence", "maxCrawlPages", "crawlerSettingsVersion")
        val profiles = (values["profileBehavior"] as? JsonObject).orEmpty().mapNotNull { (id, value) ->
            val selected = (value as? JsonObject).orEmpty().filterKeys { it in profileFields }
            if (selected.isEmpty()) null else id to JsonObject(selected)
        }.toMap()
        if (profiles.isNotEmpty()) choices["profileBehavior"] = JsonObject(profiles)
        return mapOf(KEY to BackupValue("string", JsonObject(choices).toString()))
    }

    fun merge(current: Map<String, BackupValue>, incoming: Map<String, BackupValue>): Map<String, BackupValue> {
        val raw = incoming[KEY]?.value ?: return current
        val restoredRaw = Json.parseToJsonElement(sanitizeAcademic(incoming).getValue(KEY).value) as? JsonObject ?: error("Invalid plugin settings.")
        if (restoredRaw.isEmpty()) return current
        val restored = Json.parseToJsonElement(FeatureSettingsJson.normalize(restoredRaw.toString())) as JsonObject
        val existing = current[KEY]?.value?.let { Json.parseToJsonElement(FeatureSettingsJson.normalize(it)) as? JsonObject } ?: JsonObject(emptyMap())
        val profiles = (existing["profileBehavior"] as? JsonObject).orEmpty().toMutableMap()
        (restored["profileBehavior"] as? JsonObject).orEmpty().forEach { (id, value) ->
            val profile = (value as? JsonObject).orEmpty()
            val previous = (profiles[id] as? JsonObject).orEmpty()
            val selected = profile.filterKeys { it in setOf("toolPluginStates", "researchDepthOverride", "crawlerIntelligence") }
            val originalProfile = (restoredRaw["profileBehavior"] as? JsonObject)?.get(id) as? JsonObject
            val crawlerLimit = if (originalProfile?.keys.orEmpty().any { it in setOf("crawlerIntelligence", "maxCrawlPages", "crawlerSettingsVersion") }) {
                val currentPages = (previous["maxCrawlPages"] as? JsonPrimitive)?.intOrNull ?: 5
                val incomingPages = (profile["maxCrawlPages"] as? JsonPrimitive)?.intOrNull ?: 5
                mapOf("maxCrawlPages" to JsonPrimitive(minOf(currentPages, incomingPages).coerceIn(1, 100)), "crawlerSettingsVersion" to JsonPrimitive(1))
            } else {
                emptyMap()
            }
            profiles[id] = JsonObject(previous + selected + crawlerLimit)
        }
        val updated = JsonObject(existing + restored.filterKeys { it in fields } + ("profileBehavior" to JsonObject(profiles)))
        return current + (KEY to BackupValue("string", updated.toString()))
    }

    /** Restore nonsecret preferences, but never reopen academic network access or a gateway grant. */
    fun sanitizeAcademic(preferences: Map<String, BackupValue>): Map<String, BackupValue> {
        val raw = preferences[KEY]?.value ?: return preferences
        val original = Json.parseToJsonElement(raw) as? JsonObject ?: return preferences
        // Restored chat/profile/connection IDs are not proof of the original account
        // binding. Re-select a GitHub workspace after restore; never attach its scope
        // to an unrelated room that happens to reuse a numeric ID.
        val saved = JsonObject(original.filterKeys { it !in setOf("conversationGitHub", "conversationGateway", "gatewayExclusiveChats", "githubMainProfiles", "githubPrepareIndex", "gatewayEngineeringJobs", "gatewayVerifiedConnections") })
        val sanitized = if (saved == original) preferences else preferences + (KEY to BackupValue("string", saved.toString()))
        if ("conversationResearch" !in saved && "deep_research" !in raw) return sanitized
        val states = JsonObject((saved["toolPluginStates"] as? JsonObject).orEmpty() + ("deep_research" to JsonPrimitive(false)))
        val conversations = JsonObject(
            (saved["conversationResearch"] as? JsonObject).orEmpty().mapValues { (_, value) ->
                JsonObject((value as? JsonObject).orEmpty().filterKeys { it != "gatewayConnectionUid" } + mapOf("researchToggle" to JsonPrimitive(false), "allowNativeFallback" to JsonPrimitive(false)))
            }
        )
        val profiles = JsonObject(
            (saved["profileBehavior"] as? JsonObject).orEmpty().mapValues { (_, value) ->
                val profile = (value as? JsonObject).orEmpty()
                JsonObject(profile + ("toolPluginStates" to JsonObject((profile["toolPluginStates"] as? JsonObject).orEmpty() + ("deep_research" to JsonPrimitive(false)))))
            }
        )
        val updated = JsonObject(saved + mapOf("toolPluginStates" to states, "conversationResearch" to conversations, "profileBehavior" to profiles))
        return preferences + (KEY to BackupValue("string", updated.toString()))
    }
}
