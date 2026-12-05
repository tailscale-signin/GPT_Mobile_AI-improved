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
            if (value.island == VoiceAzoresIsland.SAO_MIGUEL) {
                val level = when {
                    value.normalized().accentStrength >= .75f -> "1.0"
                    value.normalized().accentStrength >= .25f -> "0.5"
                    else -> "0.0"
                }
                Column(Modifier.testTag("voice_portuguese_strength")) {
                    VoiceChoice(
                        "Experimental pronunciation",
                        level,
                        listOf("0.0" to "Mainland", "0.5" to "Light", "1.0" to "Expanded"),
                        { change(value.copy(accentStrength = it.toFloat()).normalized()) },
                        enabled
                    )
                }
            }
        }
        Text(
            if (value.region == VoicePortugueseRegion.AZORES && value.island == VoiceAzoresIsland.SAO_MIGUEL) {
                "European Portuguese speech with experimental São Miguel pronunciation. Light and Expanded apply different sets of supported sound adjustments; authenticity has not been validated by native listeners."
            } else if (value.region == VoicePortugueseRegion.AZORES) {
                "Replies preserve the selected island preference. Speech uses the Portuguese base voice; a distinct accent for this island is not implemented."
            } else {
                "European Portuguese speech uses the downloaded Portugal voice pack."
            },
            style = MaterialTheme.typography.bodySmall
        )
    }
}
