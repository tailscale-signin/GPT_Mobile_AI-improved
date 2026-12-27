package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.data.model.UiDemoSpec
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiDemoStateTest {
    private val spec = requireNotNull(
        UiDemoSpec.parse(
            """{"type":"nexus-ui","version":1,"title":"Design","summary":"Try it","theme":"mint","elements":[
            {"type":"switch","id":"audio","label":"Spatial audio","initial":false},
            {"type":"menu","id":"quality","label":"Quality","options":["High","Low"],"initial":"Low"},
            {"type":"sheet","id":"show","label":"Review","dialog":"confirm","when":{"source":"quality","equals":"High"}},
            {"type":"field","id":"name","label":"Sample name","initial":"Sample"},
            {"type":"slider","id":"level","label":"Volume","initial":60}
            ],"dialogs":[{"id":"confirm","title":"Simulate?","body":"No changes","confirm":"Yes","result":"Done"}]}"""
        )
    )

    @Test
    fun onlyExplicitCompatibleChoicesCarryOverInThisChat() {
        val session = UiDemoSession()
        val owner = UiDemoOwner(1, 8, "a", "turn1")
        val first = owner.key(spec)
        val changed = requireNotNull(UiDemoSpec.parse(spec.json.replace("mint", "lilac")))
        val second = owner.copy(message = 9, run = "turn2").key(changed)
        val original = UiDemoState(spec)
        original.bind(emptyMap()) { session.write(first, it) }
        original.change("name", "local sample")
        original.change("quality", "High")
        original.change("audio", "true")
        original.change("level", "80")
        assertFalse("name" in session.read(second, first))
        assertTrue(session.read(second, null).isEmpty())
        assertTrue(session.read(second.copy(owner = owner.copy(profile = "b")), first).isEmpty())
        assertTrue(session.read(second.copy(owner = owner.copy(chat = 2)), first).isEmpty())
        val revised = UiDemoState(changed)
        revised.bind(session.read(second, first)) { session.write(second, it) }
        assertEquals("High", revised.read("quality"))
        assertEquals("true", revised.read("audio"))
        assertEquals("80", revised.read("level"))
        assertEquals("Sample", revised.read("name"))
        val incompatible = UiDemoState(changed)
        incompatible.bind(mapOf("level" to UiDemoChoice("checkbox", "70"), "quality" to UiDemoChoice("menu", "Other")))
        assertEquals("60", incompatible.read("level"))
        assertEquals("Low", incompatible.read("quality"))
        revised.reset()
        assertEquals("60", session.read(second, first)["level"]?.value)
        assertEquals("80", original.read("level"))
    }

    @Test
    fun quotedFencesCannotBorrowTheRealPreviewsControls() {
        val quote = "> ~~~nexus-ui\n> {}\n> ~~~\n\n"
        val answer = "  ~~~nexus-ui\n${spec.json}\n  ~~~"
        val preview = requireNotNull(PreparedUiDemo.prepare(quote + answer))
        assertNull(preview.at(quote.indexOf("~~~")))
        assertEquals(spec.json, preview.at(quote.length)?.json)
        assertEquals(spec.json, preview.at(quote.length + 2)?.json)
        assertNull(PreparedUiDemo.prepare("$answer\n\n$answer"))
    }

    @Test
    fun loginPreviewDropsSensitiveDefaultsAndBlocksEditsWithoutDisablingOtherControls() {
        for (label in listOf("Password", "PIN", "token", "API-key", "Ｐａｓｓｗｏｒｄ", "パスワード", "Senha", "Passwort")) {
            val payload = spec.json.replace("Sample name", label).replace("Sample", "hidden value")
            val preview = requireNotNull(UiDemoProjection.find("~~~nexus-ui\n$payload\n~~~"))
            assertFalse("hidden value" in preview.json)
            val state = UiDemoState(preview)
            state.change("name", "attempted secret")
            state.change("audio", "true")
            assertEquals("", state.read("name"))
            assertEquals("true", state.read("audio"))
            assertFalse("name" in state.choices())
            assertNull(UiDemoProjection.find("~~~nexus-ui\n" + payload.replace("\"field\"", "\"placeholder\"") + "\n~~~"))
        }
    }

    @Test
    fun interactiveStateIsIsolatedBoundedAndResettable() {
        val a = UiDemoState(spec)
        val b = UiDemoState(spec)
        val sheet = spec.elements[2]
        a.open(sheet)
        assertNull(a.overlay)
        a.change("quality", "High")
        a.change("quality", "unsupported")
        a.change("audio", "true")
        a.change("level", "0")
        a.change("level", "200")
        assertTrue(a.visible(sheet))
        assertFalse(b.visible(sheet))
        assertEquals("0", a.read("level"))
        a.open(sheet)
        a.dismiss()
        a.confirm()
        assertEquals("", a.result)
        a.open(sheet)
        a.confirm()
        assertEquals("Done", a.result)
        a.reset()
        assertEquals("false", a.read("audio"))
        assertEquals("60", a.read("level"))
        assertEquals("", a.result)
        assertFalse(a.visible(sheet))
    }

    @Test
    fun savedStateContainsOnlyFiniteSelections() {
        val state = UiDemoState(spec)
        state.change("name", "never send or store")
        state.change("quality", "High")
        state.change("level", "85")
        state.open(spec.elements[2])
        assertEquals(listOf(0, 0, -1, -1, 85), state.save())
        val new = UiDemoState(spec).apply { restore(state.save()) }
        assertNull(new.overlay)
        assertTrue(new.visible(spec.elements[2]))
        assertEquals("Sample", new.read("name"))
        assertEquals("85", new.read("level"))
        assertFalse(spec.json.contains("never send or store"))
    }

    @Test
    fun exportedStringsAreDataAndCannotChangeTheTrustedScript() {
        val label = "</script><b>\\\"一</b>"
        val json = requireNotNull(UiDemoSpec.parse(spec.json.replace("Design", label))).json
        val html = UiDemoExport.html(json, 768)
        assertTrue(html.contains("width=768"))
        assertFalse(html.contains("<b>"))
        assertFalse(html.contains("unsafe-inline"))
        assertFalse(html.contains("innerHTML"))
        assertTrue(html.contains("connect-src 'none'"))
        val script = html.substringAfter("<script>").substringBefore("</script>")
        val expected = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray()))
        assertTrue(html.contains("script-src 'sha256-$expected'"))
        assertEquals(script, UiDemoExport.html(spec.json).substringAfter("<script>").substringBefore("</script>"))
        val encoded = html.substringAfter("id=\"snapshot\">").substringBefore("</span>")
        assertEquals(json, Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8))
        assertTrue(UiDemoExport.compose(json).contains(encoded))
        assertFalse(UiDemoExport.compose(json).contains("<b>"))
    }
}
