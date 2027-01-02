package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiDemoSpecTest {
    private val samples = requireNotNull(javaClass.getResourceAsStream("/ui/nexus-ui.json")).bufferedReader().use {
        Json.parseToJsonElement(it.readText()).jsonArray.map { item -> item.toString() }
    }

    @Test fun allDesignsSurviveReplayButDoNotExposeTheirImplementationInSpeechOrCopy() {
        assertEquals(6, samples.size)
        samples.forEach { json ->
            val reply = "Try this.\n\n```nexus-ui\n$json\n```\n\nNext."
            val parsed = requireNotNull(UiDemoProjection.find(reply))
            assertEquals(json, parsed.json)
            assertEquals("```nexus-ui\n$json\n```", reply.substring(requireNotNull(UiDemoProjection.range(reply))))
            assertEquals("Try this.\n\n${parsed.title} — ${parsed.summary}\n\nNext.", UiDemoProjection.readable(reply))
            assertFalse(VoiceSpeechText.project(reply).contains("elements"))
            assertTrue(VoiceSpeechText.project(reply).contains("preview"))
            assertFalse(UiDemoProjection.readable(reply, pending = true).contains("elements"))
        }
    }

    @Test fun partialOrAmbiguousDocumentsDoNotActivate() {
        val json = samples.first()
        val block = "~~~nexus-ui\r\n$json\r\n~~~"
        assertNotNull(UiDemoProjection.find(block))
        for (end in 0 until block.length) assertNull(UiDemoProjection.find(block.take(end)))
        assertNull(UiDemoProjection.find("$block\n$block"))
        assertNull(UiDemoProjection.find("````markdown\n$block\n````"))
        assertNull(UiDemoProjection.find(block.replace("nexus-ui", "gpt-ui")))
        assertNull(UiDemoProjection.find(block.replace("~~~nexus-ui", "> ~~~nexus-ui")))
        assertEquals("example\n", UiDemoProjection.readable("example\n"))
    }

    @Test fun versionTwoExtendsCapacityWithoutRelaxingLegacyAndSafetyLimits() {
        val original = samples.first()
        assertNotNull(UiDemoSpec.parse(original.replace("\"version\":1", "\"version\":2")))
        fun document(version: Int, count: Int): String {
            val tabs = """{"id":"page","type":"tabs","label":"Page","initial":"A","options":["A","B","C","D","E"]}"""
            val rows = (1 until count).joinToString(",") {
                val page = "ABCDE"[it % 5]
                """{"id":"row$it","type":"text","body":"Sample $it","when":{"source":"page","equals":"$page"}}"""
            }
            return """{"version":$version,"type":"nexus-ui","title":"Test","summary":"Test","theme":"mint","elements":[$tabs,$rows],"dialogs":[]}"""
        }
        assertNotNull(UiDemoSpec.parse(document(1, 16)))
        assertNull(UiDemoSpec.parse(document(1, 17)))
        assertNotNull(UiDemoSpec.parse(document(2, 300)))
        assertNull(UiDemoSpec.parse(document(2, 301)))
        assertNull(UiDemoSpec.parse(document(2, 300).replace("\"equals\":\"B\"", "\"equals\":\"A\"")))
        assertNull(UiDemoSpec.parse(document(2, 50).replace("\"type\":\"text\"", "\"type\":\"script\"")))
    }

    @Test fun invalidContractsAndUnsafeFieldsAreRejected() {
        val valid = samples.first()
        val bad = listOf(
            valid.replaceFirst("{", """{"unknown":1,"""),
            valid.replaceFirst("{", """{"\u0074itle":"duplicate","""),
            valid.replace("\"version\":1", "\"version\":3"),
            valid.replace("\"initial\":68", "\"initial\":\"68\""),
            valid.replace("\"initial\":68", "\"initial\":101"),
            valid.replace("\"level\":\"intensity\"", "\"level\":\"spatial\""),
            valid.replace("\"id\":\"wave\"", "\"id\":\"spatial\""),
            valid.replace("\"dialog\":\"save_box\"", "\"dialog\":\"missing\""),
            valid.replace("\"switch\"", "\"openUrl\""),
            samples[2].replace("\"initial\":\"GLB\"", "\"initial\":\"ZIP\""),
            samples[4].replace("\"equals\":\"Work\"", "\"equals\":\"No such page\""),
            "[".repeat(1000) + "]".repeat(1000),
            " ".repeat(UiDemoSpec.MAX_BYTES) + valid
        )
        bad.forEachIndexed { index, invalid -> assertNull("Negative fixture $index", UiDemoSpec.parse(invalid)) }
    }

    @Test fun richControlsHaveTypedDefaultsAndNoExternalAction() {
        val sample = """{"version":1,"type":"nexus-ui","title":"Demo","theme":"mint","summary":"Try this.",
            "elements":[{"id":"head","type":"section","heading":"Sample","body":"Example"},{"id":"line","type":"divider"},
            {"id":"check","type":"checkbox","label":"Remember","initial":false},{"id":"name","type":"field","label":"Nickname","initial":""},
            {"id":"ok","type":"sheet","dialog":"details","label":"View"}],
            "dialogs":[{"id":"details","title":"Details","body":"Demo","confirm":"OK","result":"Done"}]}"""
        assertNotNull(UiDemoSpec.parse(sample))
        assertNull(UiDemoSpec.parse(sample.replace("Nickname", "Password")))
        assertNull(UiDemoSpec.parse(sample.replace("\"id\":\"ok\"", "\"id\":\"ok\",\"url\":\"https://example.org\"")))
    }
}
