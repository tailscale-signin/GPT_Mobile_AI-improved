package dev.chungjungsoo.gptmobile.data.backup

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSourceImpl
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BackupDebugModeTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val debug = booleanPreferencesKey("debug_mode")
    private val theme = intPreferencesKey("theme_mode")
    private val features = stringPreferencesKey(ConversationCombinedPortable.FEATURE_KEY)

    private fun fixture(block: suspend DataStore<Preferences>.(CompleteBackupPreferences, SettingDataSourceImpl) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File(context.cacheDir, "${UUID.randomUUID()}.preferences_pb")
        val data = PreferenceDataStoreFactory.create(scope = scope) { file }
        try {
            withTimeout(30_000L) {
                data.block(CompleteBackupPreferences(context, data), SettingDataSourceImpl(data))
                assertEquals(2, data.data.first()[theme])
            }
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun recoveryReusesUnchangedSettingsAndReadsRestoredValuesImmediately() = fixture { _, settings ->
        val raw = """{ "freeCatalogVersion": 3, "futureOption": true }"""
        edit {
            it[theme] = 2
            it[features] = raw
        }
        val first = settings.getFeatureSettings()
        assertEquals(3, first.freeCatalogVersion)
        assertTrue(first === settings.mutateFeatureSettings { it.copy() })
        assertEquals(raw, data.first()[features])
        edit { it[features] = """{"freeCatalogVersion":7}""" }
        assertEquals(7, settings.getFeatureSettings().freeCatalogVersion)
        edit { it[features] = "{" }
        assertTrue(runCatching { settings.mutateFeatureSettings { it.copy(freeCatalogVersion = 9) } }.isFailure)
        assertEquals("{", data.first()[features])
    }

    @Test
    fun restoringOldSettingsKeepsTheLocalSwitchInAllFourCombinations() = fixture { backup, settings ->
        for (local in listOf(true, false)) {
            for (archived in listOf(false, true)) {
                settings.updateDebugMode(local)
                val file = File(context.cacheDir, "old.gptbackup")
                val archive = CompleteBackupManifest(
                    version = 2,
                    sections = setOf("settings"),
                    preferences = mapOf(debug.name to BackupValue("boolean", archived.toString()), theme.name to BackupValue("int", "2"))
                )
                CompleteBackupArchive.write(file, archive, emptyMap())
                val manifest = CompleteBackupArchive.read(file, context.cacheDir, 1024)
                backup.replace(manifest.preferences, manifest.sharedPreferences)
                assertEquals(local, settings.getDebugMode())
                assertEquals(local, settings.observeDebugMode().first())
                assertFalse(debug.name in backup.read())
            }
        }
    }

    @Test
    fun absentAndMistypedDebugValuesCannotDisableOrBreakTheBooleanReader() = fixture { backup, settings ->
        settings.updateDebugMode(true)
        for (archived in listOf(null, BackupValue("int", "1"), BackupValue("string", "false"), BackupValue("boolean", "0"))) {
            val incoming = mutableMapOf(theme.name to BackupValue("int", "2"))
            if (archived != null) incoming[debug.name] = archived
            backup.validate(incoming, emptyMap())
            backup.replace(incoming, emptyMap())
            assertTrue(settings.getDebugMode())
        }
    }

    @Test
    fun restoredFeaturesKeepBothNetworkChoicesLocalWithoutDroppingFutureSettings() = fixture { backup, _ ->
        for (collection in listOf(false, true)) {
            for (headers in listOf(false, true)) {
                edit { it[features] = """{"diagnosticsCollection":$collection,"diagnosticNetworkHeaders":$headers}""" }
                for (flags in listOf(
                    """"diagnosticsCollection":${!collection},"diagnosticNetworkHeaders":${!headers},""",
                    """"diagnosticsCollection":"invalid","diagnosticNetworkHeaders":{"enabled":true},""",
                    ""
                )) {
                    val incoming = """{$flags"compactChatList":true,"future":{"diagnosticsCollection":"nested"}}"""
                    backup.replace(mapOf(features.name to BackupValue("string", incoming), theme.name to BackupValue("int", "2")), emptyMap())
                    val result = Json.parseToJsonElement(requireNotNull(data.first()[features])).jsonObject
                    assertEquals(JsonPrimitive(collection), result["diagnosticsCollection"])
                    assertEquals(JsonPrimitive(headers), result["diagnosticNetworkHeaders"])
                    assertEquals(JsonPrimitive(true), result["compactChatList"])
                    assertEquals(JsonObject(mapOf("diagnosticsCollection" to JsonPrimitive("nested"))), result["future"])
                }
            }
        }
    }

    @Test
    fun missingAndMistypedLocalChoicesFailClosedAndRollbackHonoursLaterToggles() = fixture { backup, _ ->
        val enabled = """{"diagnosticNetworkHeaders":true,"diagnosticsCollection":true}"""
        val incoming = mapOf(features.name to BackupValue("string", enabled), theme.name to BackupValue("int", "2"))
        backup.replace(incoming, emptyMap())
        val old = backup.read()
        val stored = Json.parseToJsonElement(old.getValue(features.name).value).jsonObject
        assertEquals(JsonPrimitive(false), stored["diagnosticNetworkHeaders"])
        assertEquals(JsonPrimitive(false), stored["diagnosticsCollection"])

        edit { it[features] = """{"diagnosticNetworkHeaders":"true","diagnosticsCollection":true}""" }
        backup.replace(incoming - features.name, emptyMap())
        val partial = Json.parseToJsonElement(requireNotNull(data.first()[features])).jsonObject
        assertEquals(JsonPrimitive(false), partial["diagnosticNetworkHeaders"])
        assertEquals(JsonPrimitive(true), partial["diagnosticsCollection"])

        edit { it[features] = enabled }
        backup.replace(old, emptyMap())
        val rolledBack = Json.parseToJsonElement(requireNotNull(data.first()[features])).jsonObject
        assertEquals(JsonPrimitive(true), rolledBack["diagnosticNetworkHeaders"])
        assertEquals(JsonPrimitive(true), rolledBack["diagnosticsCollection"])
    }

    @Test
    fun localTrackingProcessAndAutomaticReportStateAreNeverReplaced() = fixture { backup, _ ->
        val records = mapOf("app_diagnostics" to "tracking", "issue_report_process" to "private", "issue_report_receipts" to "automatic_report_route")
        val shared = records.mapValues { (name, key) ->
            val local = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (key == "automatic_report_route") local.edit().putString(key, "local").commit() else local.edit().putBoolean(key, true).commit()
            mapOf(key to BackupValue("string", "imported"))
        }
        backup.replace(mapOf(theme.name to BackupValue("int", "2")), shared)
        val saved = backup.readShared()
        for ((name, key) in records) {
            assertFalse(name in saved)
            val local = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (key == "automatic_report_route") assertEquals("local", local.getString(key, null)) else assertTrue(local.getBoolean(key, false))
        }
    }

    @Test
    fun anAlreadyMistypedLocalFlagIsSafeToReadAndCanBeCorrected() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File(context.cacheDir, "${UUID.randomUUID()}.preferences_pb")
        val data = PreferenceDataStoreFactory.create(scope = scope) { file }
        try {
            data.edit { it[stringPreferencesKey(debug.name)] = "true" }
            val settings = SettingDataSourceImpl(data)
            assertFalse(settings.getDebugMode())
            assertFalse(settings.observeDebugMode().first())
            settings.updateDebugMode(true)
            assertTrue(settings.getDebugMode())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun debugAndThemeEditsDoNotReemitLargeConversationSettings() = runBlocking {
        val store = object : DataStore<Preferences> {
            override val data = flowOf(
                preferencesOf(debug to false),
                preferencesOf(debug to true),
                preferencesOf(debug to true, theme to 2),
                preferencesOf(debug to false, theme to 2)
            )
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = error("Unexpected write")
        }
        val settings = SettingDataSourceImpl(store)
        assertEquals(listOf(false, true, false), settings.observeDebugMode().toList())
        assertEquals(1, settings.observeFeatureSettings().toList().size)
    }
}
