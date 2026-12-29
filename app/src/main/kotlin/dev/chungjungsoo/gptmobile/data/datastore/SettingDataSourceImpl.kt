package dev.chungjungsoo.gptmobile.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.chungjungsoo.gptmobile.data.assist.advanceAssistEpoch
import dev.chungjungsoo.gptmobile.data.dto.recordPrevious
import dev.chungjungsoo.gptmobile.data.dto.withStableProfileIds
import dev.chungjungsoo.gptmobile.data.model.ApiType
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.FavoriteFolders
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SettingDataSourceImpl @Inject constructor(
    private val dataStore: DataStore<Preferences>
) : SettingDataSource {
    private val featureSnapshots = SettingsSnapshotCache(dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson::decode)

    val apiStatusMap = mapOf(
        ApiType.OPENAI to booleanPreferencesKey("openai_status"),
        ApiType.ANTHROPIC to booleanPreferencesKey("anthropic_status"),
        ApiType.GOOGLE to booleanPreferencesKey("google_status"),
        ApiType.GROQ to booleanPreferencesKey("groq_status"),
        ApiType.OLLAMA to booleanPreferencesKey("ollama_status")
    )
    val apiUrlMap = mapOf(
        ApiType.OPENAI to stringPreferencesKey("openai_url"),
        ApiType.ANTHROPIC to stringPreferencesKey("anthropic_url"),
        ApiType.GOOGLE to stringPreferencesKey("google_url"),
        ApiType.GROQ to stringPreferencesKey("groq_url"),
        ApiType.OLLAMA to stringPreferencesKey("ollama_url")
    )
    val apiTokenMap = mapOf(
        ApiType.OPENAI to stringPreferencesKey("openai_token"),
        ApiType.ANTHROPIC to stringPreferencesKey("anthropic_token"),
        ApiType.GOOGLE to stringPreferencesKey("google_token"),
        ApiType.GROQ to stringPreferencesKey("groq_token"),
        ApiType.OLLAMA to stringPreferencesKey("ollama_token")
    )
    val apiModelMap = mapOf(
        ApiType.OPENAI to stringPreferencesKey("openai_model"),
        ApiType.ANTHROPIC to stringPreferencesKey("anthropic_model"),
        ApiType.GOOGLE to stringPreferencesKey("google_model"),
        ApiType.GROQ to stringPreferencesKey("groq_model"),
        ApiType.OLLAMA to stringPreferencesKey("ollama_model")
    )
    val apiTemperatureMap = mapOf(
        ApiType.OPENAI to floatPreferencesKey("openai_temperature"),
        ApiType.ANTHROPIC to floatPreferencesKey("anthropic_temperature"),
        ApiType.GOOGLE to floatPreferencesKey("google_temperature"),
        ApiType.GROQ to floatPreferencesKey("groq_temperature"),
        ApiType.OLLAMA to floatPreferencesKey("ollama_temperature")
    )
    val apiTopPMap = mapOf(
        ApiType.OPENAI to floatPreferencesKey("openai_top_p"),
        ApiType.ANTHROPIC to floatPreferencesKey("anthropic_top_p"),
        ApiType.GOOGLE to floatPreferencesKey("google_top_p"),
        ApiType.GROQ to floatPreferencesKey("groq_top_p"),
        ApiType.OLLAMA to floatPreferencesKey("ollama_top_p")
    )
    val apiSystemPromptMap = mapOf(
        ApiType.OPENAI to stringPreferencesKey("openai_system_prompt"),
        ApiType.ANTHROPIC to stringPreferencesKey("anthropic_system_prompt"),
        ApiType.GOOGLE to stringPreferencesKey("google_system_prompt"),
        ApiType.GROQ to stringPreferencesKey("groq_system_prompt"),
        ApiType.OLLAMA to stringPreferencesKey("ollama_system_prompt")
    )
    val dynamicThemeKey = intPreferencesKey("dynamic_mode")
    val themeModeKey = intPreferencesKey("theme_mode")
    private val savedThemeProfilesKey = stringPreferencesKey("saved_theme_profiles")
    private val customPaletteKey = stringPreferencesKey("custom_theme_palette")
    val customPrimaryArgbKey = longPreferencesKey("custom_primary_argb")
    val localRuntimeBackendKey = stringPreferencesKey("local_runtime_backend")
    val debugModeKey = booleanPreferencesKey("debug_mode")
    val featureSettingsKey = stringPreferencesKey("advanced_feature_settings_json")
    val favoriteGroupsKey = stringPreferencesKey("favorite_groups_json")
    val favoriteMessageGroupsKey = stringPreferencesKey("favorite_message_groups_json")

    private val json = Json { ignoreUnknownKeys = true }

    private fun readTheme(pref: Preferences): dev.chungjungsoo.gptmobile.data.dto.ThemeSetting {
        var malformed = false
        val palette = pref[customPaletteKey]?.let { raw ->
            runCatching { json.decodeFromString<dev.chungjungsoo.gptmobile.data.dto.CustomThemePalette>(raw) }.onFailure { malformed = true }.getOrNull()
        }
        val profiles = pref[savedThemeProfilesKey]?.let { raw ->
            runCatching {
                val rows = json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonArray
                rows.mapNotNull { row -> runCatching { json.decodeFromString<dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile>(row.toString()) }.onFailure { malformed = true }.getOrNull() }
            }.onFailure { malformed = true }.getOrDefault(emptyList())
        }.orEmpty()
        val history = pref[stringPreferencesKey("theme_history")]?.let { raw ->
            runCatching {
                val rows = json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonArray
                rows.takeLast(10).mapNotNull { row -> runCatching { json.decodeFromString<dev.chungjungsoo.gptmobile.data.dto.ThemeSnapshot>(row.toString()) }.onFailure { malformed = true }.getOrNull() }
            }.onFailure { malformed = true }.getOrDefault(emptyList())
        }.orEmpty()
        return dev.chungjungsoo.gptmobile.data.dto.ThemeSetting(
            dynamicTheme = pref[dynamicThemeKey]?.let { DynamicTheme.entries.getOrNull(it) } ?: DynamicTheme.OFF,
            themeMode = pref[themeModeKey]?.let { ThemeMode.entries.getOrNull(it) } ?: ThemeMode.DARK,
            customPrimaryArgb = pref[customPrimaryArgbKey],
            customPalette = palette,
            savedProfiles = profiles,
            textScale = pref[floatPreferencesKey("accessibility_text_scale")]?.takeIf { it.isFinite() }?.coerceIn(1f, 1.5f) ?: 1f,
            adaptiveAnswerText = pref[booleanPreferencesKey("adaptive_answer_text")] ?: true,
            hapticsEnabled = pref[booleanPreferencesKey("accessibility_haptics")] ?: true,
            hapticStrength = pref[floatPreferencesKey("accessibility_haptic_strength")]?.takeIf { it.isFinite() }?.coerceIn(0.1f, 1f) ?: 0.5f,
            themeHistory = history,
            activeProfileId = pref[stringPreferencesKey("active_theme_profile_id")],
            overlayMaterial = pref[stringPreferencesKey("overlay_material")]?.takeIf { it in setOf("glass", "solid") } ?: "glass",
            overlayBlur = pref[stringPreferencesKey("overlay_blur")]?.takeIf { it in setOf("auto", "off") } ?: "auto",
            recoveryWarning = if (malformed) "Some saved appearance data could not be read. Valid themes remain available; the original data is preserved on the next edit." else null
        ).withStableProfileIds()
    }

    override fun observeThemes() = dataStore.data.map(::readTheme)
    override suspend fun getThemes() = readTheme(dataStore.data.first())

    override suspend fun mutateThemes(transform: (dev.chungjungsoo.gptmobile.data.dto.ThemeSetting) -> dev.chungjungsoo.gptmobile.data.dto.ThemeSetting): dev.chungjungsoo.gptmobile.data.dto.ThemeSetting {
        var result: dev.chungjungsoo.gptmobile.data.dto.ThemeSetting? = null
        dataStore.edit { pref ->
            val previous = readTheme(pref)
            if (previous.recoveryWarning != null) {
                pref[savedThemeProfilesKey]?.let { pref[stringPreferencesKey("saved_theme_profiles_recovery")] = it }
                pref[customPaletteKey]?.let { pref[stringPreferencesKey("custom_theme_palette_recovery")] = it }
                pref[stringPreferencesKey("theme_history")]?.let { pref[stringPreferencesKey("theme_history_recovery")] = it }
            }
            val next = transform(previous).copy(recoveryWarning = null).recordPrevious(previous).withStableProfileIds()
            pref[booleanPreferencesKey("adaptive_answer_text")] = next.adaptiveAnswerText
            pref[floatPreferencesKey("accessibility_text_scale")] = next.textScale
            pref[booleanPreferencesKey("accessibility_haptics")] = next.hapticsEnabled
            pref[floatPreferencesKey("accessibility_haptic_strength")] = next.hapticStrength
            pref[stringPreferencesKey("theme_history")] = json.encodeToString(next.themeHistory)
            pref[dynamicThemeKey] = next.dynamicTheme.ordinal
            pref[themeModeKey] = next.themeMode.ordinal
            next.customPrimaryArgb?.let { pref[customPrimaryArgbKey] = it } ?: pref.remove(customPrimaryArgbKey)
            next.customPalette?.let { pref[customPaletteKey] = json.encodeToString(it) } ?: pref.remove(customPaletteKey)
            pref[savedThemeProfilesKey] = json.encodeToString(next.savedProfiles)
            next.activeProfileId?.let { pref[stringPreferencesKey("active_theme_profile_id")] = it } ?: pref.remove(stringPreferencesKey("active_theme_profile_id"))
            pref[stringPreferencesKey("overlay_material")] = next.overlayMaterial.takeIf { it in setOf("glass", "solid") } ?: "glass"
            pref[stringPreferencesKey("overlay_blur")] = next.overlayBlur.takeIf { it in setOf("auto", "off") } ?: "auto"
            result = next
        }
        return checkNotNull(result)
    }

    override suspend fun mutateFeatureSettings(transform: (AppFeatureSettings) -> AppFeatureSettings): AppFeatureSettings {
        var result: AppFeatureSettings? = null
        dataStore.edit { pref ->
            // Do not overwrite malformed/future configuration with defaults on an edit.
            val raw = pref[featureSettingsKey]
            val current = raw?.let { featureSnapshots.read(it) } ?: AppFeatureSettings()
            val next = transform(current).advanceAssistEpoch(current)
            // Recovery commonly finds no dangling conversations. Keep the original bytes,
            // including unknown fields, and avoid re-encoding the entire settings history.
            if (raw != null && next == current) {
                result = current
            } else {
                val encoded = dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson.merge(raw, current, next)
                pref[featureSettingsKey] = encoded
                result = featureSnapshots.read(encoded)
            }
        }
        return checkNotNull(result)
    }

    override fun observePreferences(): Flow<Preferences> = dataStore.data

    override suspend fun getPreferencesSnapshot(): Preferences = dataStore.data.first()

    override suspend fun updateDynamicTheme(theme: DynamicTheme) {
        dataStore.edit { pref ->
            pref[dynamicThemeKey] = theme.ordinal
        }
    }

    override suspend fun getSavedThemeProfiles(): List<dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile> =
        dataStore.data.first()[savedThemeProfilesKey]?.let { raw ->
            runCatching { json.decodeFromString<List<dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile>>(raw) }.getOrNull()
        }.orEmpty()

    override suspend fun updateSavedThemeProfiles(profiles: List<dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile>) {
        dataStore.edit { it[savedThemeProfilesKey] = json.encodeToString(profiles) }
    }

    override suspend fun getCustomPalette(): dev.chungjungsoo.gptmobile.data.dto.CustomThemePalette? =
        dataStore.data.first()[customPaletteKey]?.let { raw ->
            runCatching {
                json.decodeFromString<dev.chungjungsoo.gptmobile.data.dto.CustomThemePalette>(raw)
            }.getOrNull()
        }

    override suspend fun updateCustomPalette(palette: dev.chungjungsoo.gptmobile.data.dto.CustomThemePalette?) {
        dataStore.edit { pref ->
            if (palette == null) pref.remove(customPaletteKey) else pref[customPaletteKey] = json.encodeToString(palette)
        }
    }

    override suspend fun updateCustomPrimaryArgb(argb: Long?) {
        dataStore.edit { pref ->
            if (argb == null) pref.remove(customPrimaryArgbKey) else pref[customPrimaryArgbKey] = argb
        }
    }

    override suspend fun getCustomPrimaryArgb(): Long? = dataStore.data.map { pref -> pref[customPrimaryArgbKey] }.first()

    override suspend fun updateThemeMode(themeMode: ThemeMode) {
        dataStore.edit { pref ->
            pref[themeModeKey] = themeMode.ordinal
        }
    }

    override suspend fun updateLocalRuntimeBackend(backend: LocalRuntimeBackend) {
        dataStore.edit { pref ->
            pref[localRuntimeBackendKey] = backend.name
        }
    }

    override suspend fun updateDebugMode(enabled: Boolean) {
        dataStore.edit { pref ->
            pref[debugModeKey] = enabled
        }
    }

    override suspend fun getDebugMode(): Boolean = observeDebugMode().first()

    // A previous restore may have installed a differently typed legacy value.
    // Never start diagnostic capture without an explicit Boolean preference.
    override fun observeDebugMode(): Flow<Boolean> = dataStore.data.map { pref ->
        pref.asMap()[debugModeKey] as? Boolean ?: false
    }.distinctUntilChanged()

    override suspend fun updateFeatureSettings(settings: AppFeatureSettings) {
        mutateFeatureSettings { settings }
    }

    override suspend fun updateResearchSettings(settings: dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings) {
        val validated = settings.migrated()
        mutateFeatureSettings { current ->
            current.copy(delegation = current.delegation.copy(deepResearch = validated))
        }
    }

    override suspend fun getFeatureSettings(): AppFeatureSettings = observeFeatureSettings().first()

    // A debug toggle or unrelated preference edit must not reparse every restored
    // conversation in each UI collector. Decode changed settings off the UI thread.
    override fun observeFeatureSettings(): Flow<AppFeatureSettings> = dataStore.data
        .map { it[featureSettingsKey] }
        .distinctUntilChanged()
        .map { raw -> raw?.let { featureSnapshots.read(it) } ?: AppFeatureSettings() }
        .flowOn(Dispatchers.Default)

    override suspend fun updateStatus(apiType: ApiType, status: Boolean) {
        dataStore.edit { pref ->
            pref[apiStatusMap[apiType]!!] = status
        }
    }

    override suspend fun updateAPIUrl(apiType: ApiType, url: String) {
        dataStore.edit { pref ->
            pref[apiUrlMap[apiType]!!] = url
        }
    }

    override suspend fun updateToken(apiType: ApiType, token: String) {
        dataStore.edit { pref ->
            pref[apiTokenMap[apiType]!!] = token
        }
    }

    override suspend fun clearToken(apiType: ApiType) {
        dataStore.edit { pref ->
            pref.remove(apiTokenMap[apiType]!!)
        }
    }

    override suspend fun updateModel(apiType: ApiType, model: String) {
        dataStore.edit { pref ->
            pref[apiModelMap[apiType]!!] = model
        }
    }

    override suspend fun updateTemperature(apiType: ApiType, temperature: Float) {
        dataStore.edit { pref ->
            pref[apiTemperatureMap[apiType]!!] = temperature
        }
    }

    override suspend fun updateTopP(apiType: ApiType, topP: Float) {
        dataStore.edit { pref ->
            pref[apiTopPMap[apiType]!!] = topP
        }
    }

    override suspend fun updateSystemPrompt(apiType: ApiType, prompt: String) {
        dataStore.edit { pref ->
            pref[apiSystemPromptMap[apiType]!!] = prompt
        }
    }

    override suspend fun getDynamicTheme(): DynamicTheme? {
        val mode = dataStore.data.map { pref ->
            pref[dynamicThemeKey]
        }.first() ?: return null

        return DynamicTheme.getByValue(mode)
    }

    override suspend fun getThemeMode(): ThemeMode? {
        val mode = dataStore.data.map { pref ->
            pref[themeModeKey]
        }.first() ?: return null

        return ThemeMode.getByValue(mode)
    }

    override suspend fun getLocalRuntimeBackend(): LocalRuntimeBackend {
        val backendStr = dataStore.data.map { pref ->
            pref[localRuntimeBackendKey]
        }.first()
        return deviceBackend(backendStr)
    }

    override fun observeLocalRuntimeBackend(): Flow<LocalRuntimeBackend> = dataStore.data.map { pref ->
        deviceBackend(pref[localRuntimeBackendKey])
    }

    private fun deviceBackend(value: String?): LocalRuntimeBackend {
        val selected = LocalRuntimeBackend.fromString(value)
        return if (selected == LocalRuntimeBackend.QUALCOMM_QNN && dev.chungjungsoo.gptmobile.data.localruntime.QualcommSocSupport.htpVersion(android.os.Build.SOC_MODEL.orEmpty()) == null) LocalRuntimeBackend.LITERT_LM else selected
    }

    override suspend fun getStatus(apiType: ApiType): Boolean? = dataStore.data.map { pref ->
        pref[apiStatusMap[apiType]!!]
    }.first()

    override suspend fun getAPIUrl(apiType: ApiType): String? = dataStore.data.map { pref ->
        pref[apiUrlMap[apiType]!!]
    }.first()

    override suspend fun getToken(apiType: ApiType): String? = dataStore.data.map { pref ->
        pref[apiTokenMap[apiType]!!]
    }.first()

    override suspend fun getModel(apiType: ApiType): String? = dataStore.data.map { pref ->
        pref[apiModelMap[apiType]!!]
    }.first()

    override suspend fun getTemperature(apiType: ApiType): Float? = dataStore.data.map { pref ->
        pref[apiTemperatureMap[apiType]!!]
    }.first()

    override suspend fun getTopP(apiType: ApiType): Float? = dataStore.data.map { pref ->
        pref[apiTopPMap[apiType]!!]
    }.first()

    override suspend fun getSystemPrompt(apiType: ApiType): String? = dataStore.data.map { pref ->
        pref[apiSystemPromptMap[apiType]!!]
    }.first()

    override suspend fun mutateFavoriteFolders(transform: (FavoriteFolders) -> FavoriteFolders) {
        dataStore.edit { pref ->
            val groups = pref[favoriteGroupsKey]?.let { json.decodeFromString<List<String>>(it) }.orEmpty()
            val assignments = pref[favoriteMessageGroupsKey]?.let { json.decodeFromString<Map<Int, String>>(it) }.orEmpty()
            val next = transform(FavoriteFolders.fromStored(groups, assignments))
            pref[favoriteGroupsKey] = json.encodeToString(next.storedGroups())
            if (assignments != next.assignments) pref[favoriteMessageGroupsKey] = json.encodeToString(next.assignments)
        }
    }

    override suspend fun getFavoriteGroups(): List<String> = dataStore.data.map { pref ->
        val raw = pref[favoriteGroupsKey]
        if (!raw.isNullOrBlank()) {
            runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }.first()

    override suspend fun saveFavoriteGroups(groups: List<String>) {
        val raw = json.encodeToString(groups)
        dataStore.edit { pref ->
            pref[favoriteGroupsKey] = raw
        }
    }

    override fun observeFavoriteGroups(): Flow<List<String>> = dataStore.data.map { pref ->
        val raw = pref[favoriteGroupsKey]
        if (!raw.isNullOrBlank()) {
            runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    override suspend fun getFavoriteMessageGroups(): Map<Int, String> = dataStore.data.map { pref ->
        val raw = pref[favoriteMessageGroupsKey]
        if (!raw.isNullOrBlank()) {
            runCatching { json.decodeFromString<Map<Int, String>>(raw) }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
    }.first()

    override suspend fun saveFavoriteMessageGroups(messageGroups: Map<Int, String>) {
        val raw = json.encodeToString(messageGroups)
        dataStore.edit { pref ->
            pref[favoriteMessageGroupsKey] = raw
        }
    }

    override fun observeFavoriteMessageGroups(): Flow<Map<Int, String>> = dataStore.data.map { pref ->
        val raw = pref[favoriteMessageGroupsKey]
        if (!raw.isNullOrBlank()) {
            runCatching { json.decodeFromString<Map<Int, String>>(raw) }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
    }
}
