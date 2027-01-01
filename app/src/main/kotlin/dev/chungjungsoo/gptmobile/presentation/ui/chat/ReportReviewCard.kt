package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

@Composable
internal fun ReportReviewCard(summary: ReportSummary) {
    var expanded by rememberSaveable(summary) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            Modifier
                .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide page details" else "Show page details") { expanded = !expanded }
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(summary.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                Text("${summary.count} / ${summary.total}", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                Text(if (expanded) "−" else "+", style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
            }
            LinearProgressIndicator(
                progress = { summary.count.toFloat() / summary.total },
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
            )
            AnimatedVisibility(visible = expanded) {
                Column {
                    val map = remember(summary) { summary.pageMap() }
                    if (map.isNotEmpty()) {
                        val scans = map.count { it == ReportSummary.Page.OCR }
                        val legend = buildString {
                            append("Solid squares show checked text")
                            if (scans > 0) append(". Outlined squares show $scans unverified scans")
                            if (ReportSummary.Page.MISSING in map) append(". A slash marks unread pages")
                            if (ReportSummary.Page.SKIPPED in map) append(". Muted squares were skipped")
                        }
                        Text(legend, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        val rows = (map.size + 11) / 12
                        Canvas(Modifier.fillMaxWidth().padding(vertical = 8.dp).height((rows * 14).dp)) {
                            val cell = size.width / 12
                            val line = size.height / rows
                            map.forEachIndexed { index, status ->
                                val origin = Offset(index % 12 * cell, index / 12 * line)
                                val extent = Size((cell - 4.dp.toPx()).coerceAtLeast(1f), line - 3.dp.toPx())
                                val color = when (status) {
                                    ReportSummary.Page.CHECKED -> colors.primary
                                    ReportSummary.Page.OCR -> colors.tertiary
                                    ReportSummary.Page.MISSING -> colors.error
                                    ReportSummary.Page.SKIPPED -> colors.outlineVariant
                                }
                                drawRoundRect(color, origin, extent, CornerRadius(2.dp.toPx()))
                                if (status == ReportSummary.Page.OCR) {
                                    val inset = 2.dp.toPx()
                                    if (extent.width > 2 * inset && extent.height > 2 * inset) {
                                        drawRoundRect(
                                            colors.surfaceContainer,
                                            origin + Offset(inset, inset),
                                            Size(extent.width - 2 * inset, extent.height - 2 * inset),
                                            CornerRadius(inset / 2)
                                        )
                                    }
                                } else if (status == ReportSummary.Page.MISSING) {
                                    drawLine(colors.onError, origin, origin + Offset(extent.width, extent.height), strokeWidth = 2.dp.toPx())
                                }
                            }
                        }
                    }
                    Text(
                        summary.details + "\nThe answer uses selected passages. Page links follow the PDF’s page order.",
                        Modifier.padding(vertical = 6.dp),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
