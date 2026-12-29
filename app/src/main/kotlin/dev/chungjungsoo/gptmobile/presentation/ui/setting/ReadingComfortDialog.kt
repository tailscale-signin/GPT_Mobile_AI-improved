package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.model.ReadingColors
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.model.ReadingMotion
import dev.chungjungsoo.gptmobile.data.model.ReadingTextSize
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet
import dev.chungjungsoo.gptmobile.presentation.theme.palette

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun ReadingComfortDialog(
    settings: ReadingComfortSettings,
    update: ((ReadingComfortSettings) -> ReadingComfortSettings) -> Unit,
    onClose: () -> Unit
) {
    FadingModalBottomSheet(onDismissRequest = onClose) {
        val height = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val scrollTogether = height < 620 * fontScale || (settings.size == ReadingTextSize.LARGE && height < 760)
        val sheetScroll = rememberScrollState()
        val controlsScroll = rememberScrollState()
        Column(
            Modifier.fillMaxWidth()
                .then(if (scrollTogether) Modifier.verticalScroll(sheetScroll) else Modifier)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
                .testTag("reading_comfort_settings"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Reading comfort", style = MaterialTheme.typography.headlineSmall)
            val palette = settings.colors.palette(MaterialTheme.colorScheme)
            Surface(color = palette.surface, contentColor = palette.onSurface, shape = RoundedCornerShape(18.dp), tonalElevation = 2.dp) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(settings.paragraphGapDp.coerceIn(0, 16).dp)
                ) {
                    val lineHeight = (settings.size.lineSp + settings.lineHeightAdjustment.coerceIn(-2, 8)).sp
                    Text(
                        "Live preview · ${settings.size.bodySp} sp · ${lineHeight.value.toInt()} sp line height",
                        color = palette.onSurface,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        "Your latest results",
                        color = palette.onSurface,
                        fontSize = (settings.size.bodySp + 2).sp,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "The latest build passed its checks.",
                        color = palette.onSurface,
                        fontSize = settings.size.bodySp.sp,
                        lineHeight = lineHeight
                    )
                    Text(
                        "Review the changes before merging your pull request.",
                        color = palette.onSurface,
                        fontSize = settings.size.bodySp.sp,
                        lineHeight = lineHeight
                    )
                }
            }
            Column(
                if (scrollTogether) Modifier else Modifier.weight(1f, fill = false).verticalScroll(controlsScroll),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ComfortChoices("Text size", ReadingTextSize.entries, settings.size, { it.label }) { value -> update { it.copy(size = value) } }
                ComfortChoices("Reading colors", ReadingColors.entries, settings.colors, { it.label }) { value -> update { it.copy(colors = value) } }
                ComfortChoices("Line spacing", listOf(-2, 0, 4, 8), settings.lineHeightAdjustment, {
                    if (it == 0) {
                        "Standard"
                    } else if (it > 0) {
                        "+$it sp"
                    } else {
                        "$it sp"
                    }
                }) { value -> update { it.copy(lineHeightAdjustment = value) } }
                ComfortChoices("Paragraph spacing", listOf(0, 4, 8, 12), settings.paragraphGapDp, { "$it dp" }) { value -> update { it.copy(paragraphGapDp = value) } }
                ComfortChoices("Motion", ReadingMotion.entries, settings.motion, { it.label }) { value -> update { it.copy(motion = value) } }
                ComfortSwitch("Limit line width on wide screens", settings.limitLineWidth) { value -> update { it.copy(limitLineWidth = value) } }
                ComfortSwitch("Follow new text as it streams", settings.followWhileGenerating) { value -> update { it.copy(followWhileGenerating = value) } }
                ComfortSwitch("Always show response actions", settings.alwaysShowActions) { value -> update { it.copy(alwaysShowActions = value) } }
                ComfortSwitch("Reduce decorative effects", settings.reduceDecorativeEffects) { value -> update { it.copy(reduceDecorativeEffects = value) } }
                TextButton(onClick = { update { ReadingComfortSettings() } }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Reset reading settings")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ComfortChoices(title: String, options: List<T>, selected: T, label: (T) -> String, onChange: (T) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
                FilterChip(selected = selected == option, onClick = { onChange(option) }, label = { Text(label(option)) })
            }
        }
    }
}

@Composable
private fun ComfortSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    androidx.compose.material3.ListItem(
        headlineContent = { Text(label) },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                modifier = Modifier.semantics { contentDescription = label }
            )
        }
    )
}
