package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode

/**
 * An answer loads no pictures from the web, so a Markdown image would leave an empty space.
 * Show its description as a link that opens the picture instead.
 */
internal fun AnnotatedString.Builder.appendPictureLink(source: String, node: ASTNode, styles: TextLinkStyles?): Boolean {
    if (node.type != MarkdownElementTypes.IMAGE) return false
    val address = node.first(MarkdownElementTypes.LINK_DESTINATION)?.let { source.substring(it.startOffset, it.endOffset) }
        ?.removeSurrounding("<", ">")
        ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
    val name = node.first(MarkdownElementTypes.LINK_TEXT)?.let { source.substring(it.startOffset, it.endOffset) }
        ?.removeSurrounding("[", "]")
        ?.trim()
        .orEmpty()
    val label = if (name.isEmpty()) "Picture" else "Picture: $name"
    // A picture inside a link already has that link's target.
    if (address == null || generateSequence(node.parent) { it.parent }.any { it.type == MarkdownElementTypes.INLINE_LINK }) {
        append(label)
    } else {
        withLink(LinkAnnotation.Url(address, styles)) { append(label) }
    }
    return true
}

private fun ASTNode.first(type: IElementType): ASTNode? = if (this.type == type) this else children.firstNotNullOfOrNull { it.first(type) }
