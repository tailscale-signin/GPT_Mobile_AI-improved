package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.presentation.common.BatchPrivacyControl

@Composable
internal fun BatchExecutionSelector(execution: BatchExecution, enabled: Boolean, select: (BatchExecution) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val privateJob = execution == BatchExecution.PRIVATE
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(16.dp))
                .background(scheme.surfaceContainerHigh).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            BatchExecution.entries.forEach { option ->
                val selected = execution == option
                val standard = option == BatchExecution.PRIVATE
                val tint = if (selected) scheme.onPrimary else scheme.onSurface
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .background(if (selected) scheme.primary else Color.Transparent)
                        .alpha(if (enabled) 1f else 0.55f)
                        .testTag(if (standard) "batch_private" else "batch_discounted")
                        .selectable(selected, enabled, Role.RadioButton) { select(option) }
                        .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(if (standard) Icons.Rounded.VerifiedUser else Icons.Rounded.LocalOffer, null, Modifier.size(18.dp), tint)
                    Text(if (standard) "Private" else "Discounted", fontWeight = FontWeight.SemiBold, color = tint, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Text(
            if (privateJob) {
                "Standard cloud rates · Requests zero data retention. Account rules apply."
            } else {
                "Batch rates for this run only · No zero retention. OpenRouter may keep data for 30 days."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (scheme.surface.luminance() < 0.35f) Color.White else scheme.onSurface
        )
        BatchPrivacyControl()
    }
}
