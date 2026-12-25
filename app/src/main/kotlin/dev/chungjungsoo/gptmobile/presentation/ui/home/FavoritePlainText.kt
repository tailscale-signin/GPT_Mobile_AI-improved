package dev.chungjungsoo.gptmobile.presentation.ui.home

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser

/** Remove parsed formatting, leaving literal punctuation and code intact. */
internal fun favoritePlainText(source: String): String {
    if (source.isBlank()) return source
    val root = try {
        MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source)
    } catch (_: IllegalArgumentException) {
        return source
    }
    val out = StringBuilder(source.length)
    fun appendNode(node: ASTNode, depth: Int = 0) {
        if (depth > 128) {
            out.append(source, node.startOffset, node.endOffset)
            return
        }
        val children = node.children
        fun raw() = source.substring(node.startOffset, node.endOffset)
        when (node.type) {
            MarkdownElementTypes.CODE_FENCE -> {
                val lines = raw().lines()
                val fence = lines.first().trimStart().takeWhile { it == '`' || it == '~' }
                val closing = lines.last().trim()
                val closed = lines.size > 1 && closing.startsWith(fence) && closing.all { it == fence.firstOrNull() }
                out.append(lines.drop(1).dropLast(if (closed) 1 else 0).joinToString("\n"))
            }
            MarkdownElementTypes.CODE_SPAN -> out.append(raw().trim('`'))
            MarkdownElementTypes.INLINE_LINK, MarkdownElementTypes.IMAGE -> {
                val link = raw()
                out.append(link.substringAfter('[').substringBeforeLast("]("))
                val destination = link.substringAfterLast("](", "").removeSuffix(")")
                if (destination.isNotBlank()) out.append(" (").append(destination).append(')')
            }
            MarkdownElementTypes.STRONG, MarkdownElementTypes.EMPH -> {
                children.filterNot { it.type == MarkdownTokenTypes.EMPH }.forEach { appendNode(it, depth + 1) }
            }
            MarkdownTokenTypes.ATX_HEADER, MarkdownTokenTypes.SETEXT_1, MarkdownTokenTypes.SETEXT_2 -> Unit
            MarkdownTokenTypes.LIST_BULLET -> out.append("• ")
            MarkdownTokenTypes.BLOCK_QUOTE -> Unit
            else -> if (children.isEmpty()) {
                out.append(source, node.startOffset, node.endOffset)
            } else {
                children.forEach { appendNode(it, depth + 1) }
            }
        }
    }
    appendNode(root)
    return out.toString().lineSequence().joinToString("\n") { it.trimEnd() }.trim()
}
