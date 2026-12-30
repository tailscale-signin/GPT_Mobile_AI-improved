package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PictureLinkTest {
    private fun images(node: ASTNode): List<ASTNode> = if (node.type == MarkdownElementTypes.IMAGE) listOf(node) else node.children.flatMap(::images)

    private fun rendered(source: String): AnnotatedString {
        val image = images(MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source)).single()
        return AnnotatedString.Builder().apply { appendPictureLink(source, image, null) }.toAnnotatedString()
    }

    private fun AnnotatedString.urls() = getLinkAnnotations(0, length).map { (it.item as LinkAnnotation.Url).url }

    @Test
    fun aPictureBecomesALinkWithItsDescription() {
        val text = rendered("Look: ![Eiffel Tower](https://images.example/a.jpg \"title\")")
        assertEquals("Picture: Eiffel Tower", text.text)
        assertEquals(listOf("https://images.example/a.jpg"), text.urls())
        assertEquals("Picture", rendered("![](https://images.example/a.jpg)").text)
    }

    @Test
    fun otherAddressesAreNamedButNeverOpened() {
        for (address in listOf("file:///data/a.jpg", "javascript:alert(1)", "a.jpg")) {
            val text = rendered("![Local]($address)")
            assertEquals("Picture: Local", text.text)
            assertEquals(address, emptyList<String>(), text.urls())
        }
    }

    @Test
    fun aPictureInsideALinkKeepsThatLink() {
        val text = rendered("[![Badge](https://images.example/b.svg)](https://site.example)")
        assertEquals("Picture: Badge", text.text)
        assertEquals(emptyList<String>(), text.urls())
    }

    @Test
    fun ordinaryTextIsLeftToTheRenderer() {
        val source = "Read [the guide](https://site.example)"
        val root = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source)
        assertFalse(AnnotatedString.Builder().appendPictureLink(source, root, null))
    }
}
