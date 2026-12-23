package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation

/** The last gate before any text reaches a preview row, a summary or the timeline. */
internal object PreviewPrivacy {
    /** Returns null when a protected value survives redaction, so the caller shows a generic label. */
    fun text(value: String, privateValues: List<String>): String? {
        val visible = GitHubProgressPresentation.preview(value.take(MAX_TEXT)).trim()
        if (visible.isEmpty()) return null
        return visible.takeUnless { shown -> privateValues.any { it.length >= MINIMUM_VALUE && shown.contains(it, ignoreCase = true) } }
    }

    private const val MAX_TEXT = 8000
    private const val MINIMUM_VALUE = 3
}
