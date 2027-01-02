package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class LegacyDebugPreferenceTest {
    // Match the legacy backup reader, including its stream-decoding path.
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun archivedBooleanDebugChoicesAreIgnoredWithoutLosingOtherPreferences() {
        assertIgnoredDebugValues(listOf(null, "true", "false"))
    }

    @Test
    fun mistypedRetiredDebugValuesDoNotInvalidateOtherPreferences() {
        assertIgnoredDebugValues(listOf("null", "1", "\"true\"", "{\"enabled\":true}", "[true,false,null]"))
    }

    private fun assertIgnoredDebugValues(values: List<String?>) {
        for (value in values) {
            val field = value?.let { ",\"debugMode\":$it" }.orEmpty()
            val raw = """{"themeMode":2,"dynamicTheme":true,"textScale":1.25,"hapticsEnabled":false$field}"""
            val decoded = listOf(
                json.decodeFromString<UiPreferencesBackupDto>(raw),
                raw.byteInputStream().use { json.decodeFromStream<UiPreferencesBackupDto>(it) }
            )
            for (preferences in decoded) {
                assertFalse("Archived debug value $value must not be restored", preferences.debugMode)
                assertEquals(2, preferences.themeMode)
                assertTrue(preferences.dynamicTheme)
                assertEquals(1.25f, preferences.textScale, 0f)
                assertFalse(preferences.hapticsEnabled)
            }
        }
    }

    @Test
    fun newExportsOmitDebugModeEvenWhenAnOlderCallerSetsIt() {
        val source = UiPreferencesBackupDto(themeMode = 2, debugMode = true)
        val encoded = json.encodeToString(source)
        assertFalse("debugMode" in Json.parseToJsonElement(encoded).jsonObject)
        assertEquals(json.encodeToString(source.copy(debugMode = false)), encoded)
        assertEquals(2, json.decodeFromString<UiPreferencesBackupDto>(encoded).themeMode)
        assertFalse(json.decodeFromString<UiPreferencesBackupDto>(encoded).debugMode)
    }

    @Test
    fun unrelatedMalformedPreferencesStillFailValidation() {
        val invalid = listOf(
            """{"themeMode":"night","debugMode":{"enabled":true}}""",
            """{"dynamicTheme":[],"debugMode":true}""",
            """{"textScale":{},"debugMode":null}""",
            """{"hapticsEnabled":{},"debugMode":"true"}"""
        )
        for (raw in invalid) {
            assertThrows(SerializationException::class.java) { json.decodeFromString<UiPreferencesBackupDto>(raw) }
            assertThrows(SerializationException::class.java) {
                raw.byteInputStream().use { json.decodeFromStream<UiPreferencesBackupDto>(it) }
            }
        }
    }

    @Test
    fun truncatedLegacyJsonStillFailsWithAnIgnoredDebugField() {
        val raw = """{"themeMode":2,"debugMode":{"enabled":true}"""
        assertThrows(SerializationException::class.java) { json.decodeFromString<UiPreferencesBackupDto>(raw) }
        assertThrows(SerializationException::class.java) {
            raw.byteInputStream().use { json.decodeFromStream<UiPreferencesBackupDto>(it) }
        }
    }
}
