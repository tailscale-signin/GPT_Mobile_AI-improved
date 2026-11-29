package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion

@Composable
internal fun VoicePortugueseProfileChoices(
    value: VoicePortugueseProfile,
    change: (VoicePortugueseProfile) -> Unit,
    enabled: Boolean = true
) {
    Column(Modifier.testTag("voice_portuguese_profile"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        VoiceChoice(
            "Portuguese region",
            value.region.name,
            listOf(VoicePortugueseRegion.STANDARD.name to "Portugal", VoicePortugueseRegion.AZORES.name to "Azores"),
            { selected ->
                val region = VoicePortugueseRegion.valueOf(selected)
                change(
                    if (region == VoicePortugueseRegion.AZORES && value.region != region) {
                        VoicePortugueseProfile(region, VoiceAzoresIsland.SAO_MIGUEL)
                    } else {
                        value.copy(region = region).normalized()
                    }
                )
            },
            enabled
        )
        if (value.region == VoicePortugueseRegion.AZORES) {
            VoiceChoice("Island", value.island.name, VoiceAzoresIsland.entries.map { it.name to it.label }, {
                change(value.copy(island = VoiceAzoresIsland.valueOf(it)))
            }, enabled)
        }
        Text(
            "Replies use European Portuguese spelling and preserve regional vocabulary. A regional preference does not install a speaking voice.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
