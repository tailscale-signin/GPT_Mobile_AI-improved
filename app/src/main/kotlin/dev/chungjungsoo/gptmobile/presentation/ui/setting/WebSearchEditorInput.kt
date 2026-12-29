package dev.chungjungsoo.gptmobile.presentation.ui.setting

import java.math.BigDecimal

private val likelyPrivate = Regex(
    """(?i)(?:https?://|file:/+|content://)\S+|[\w.%+\-]+@[\w.\-]+\.[a-z]{2,}|(?:[a-z]:[\\/]|[~/]+|\\\\)\S+|(?:api[_ -]?key|token|password|account|secret)\s*[:=]\s*\S+|\b(?:sk-|gh[pousr]_)[\w.\-]{6,}|\b\d[\d -]{6,}\d\b"""
)

/** Local suggestion only. Names and arbitrary secrets require review. */
internal fun publicQuerySuggestion(draft: String): String =
    likelyPrivate.replace(draft.take(4_096), " ").replace(Regex("""\s+"""), " ").trim().take(512)

internal fun parseWebCost(raw: String): Long? {
    val cost = raw.trim()
    if (!Regex("""[0-9]{1,13}(?:\.[0-9]{1,6})?""").matches(cost)) return null
    return runCatching { BigDecimal(cost).movePointRight(6).longValueExact() }.getOrNull()
}
