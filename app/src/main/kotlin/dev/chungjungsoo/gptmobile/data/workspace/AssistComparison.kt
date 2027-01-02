package dev.chungjungsoo.gptmobile.data.workspace

import java.math.BigDecimal

internal fun AssistHighlight.withPrevious(previous: AssistHighlight?): AssistHighlight {
    if (previous == null || kind != "topic" || previous.followId != followId || previous.id == id) return this
    return copy(
        previousTitle = previous.title.take(140),
        previousDetail = previous.detail.take(240),
        previousUrl = previous.url,
        previousDate = previous.publishedDate
    )
}

private val memoryFigure = Regex("""(?i)(?<![\d.,-])(\d{1,3}(?:\.\d{1,2})?)\s*GB\s+(?:of\s+)?VRAM\b""")

internal fun AssistHighlight.memoryComparison(limitGB: Int): String? {
    if (kind != "topic" || limitGB <= 0 || detail.contains(Regex("""\d\s*(?:[-–—]|to)\s*\d"""))) return null
    val value = memoryFigure.findAll(detail).singleOrNull()?.groupValues?.get(1)?.toBigDecimalOrNull() ?: return null
    if (value <= BigDecimal.ZERO) return null
    val difference = value - limitGB.toBigDecimal()
    val distance = difference.abs().stripTrailingZeros().toPlainString()
    val relation = when (difference.signum()) {
        -1 -> "$distance GB below"
        1 -> "$distance GB above"
        else -> "equal to"
    }
    return "The reported $value GB of VRAM is $relation your $limitGB GB limit. Actual memory use depends on the workload."
}
