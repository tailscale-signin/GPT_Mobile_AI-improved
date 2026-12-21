package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ultraPurple

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun UltraIntelligenceDialog(enabled: Boolean, onChange: (Boolean) -> Unit, onClose: () -> Unit, onAdvanced: () -> Unit) {
    FadingModalBottomSheet(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val surface = MaterialTheme.colorScheme.surfaceContainerHigh
            Surface(shape = RoundedCornerShape(24.dp), color = surface) {
                Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(32.dp), tint = ultraPurple(surface))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.ultra_slider_title), style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.ultra_slider_summary), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            UltraIntelligencePreference(enabled, onChange)
            TextButton(onClick = onAdvanced, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.ultra_slider_advanced))
            }
        }
    }
}

@Composable
internal fun UltraIntelligencePreference(enabled: Boolean, onChange: (Boolean) -> Unit) {
    PreferenceListSwitch(
        modifier = Modifier.testTag("ultra_intelligence_enabled"),
        title = stringResource(R.string.ultra_slider_enable),
        description = stringResource(R.string.ultra_slider_enable_hint),
        icon = Icons.Rounded.AutoAwesome,
        isChecked = enabled,
        onCheckedChange = onChange
    )
    if (enabled) Text(stringResource(R.string.ultra_slider_cost), style = MaterialTheme.typography.bodySmall)
}
