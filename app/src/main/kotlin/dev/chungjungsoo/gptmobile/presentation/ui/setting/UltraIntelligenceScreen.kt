package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSliderLabels
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSliderTrack
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalUltraEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ultraPurple
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled

internal fun ultraTeamSummary(settings: AppFeatureSettings): String {
    val team = settings.delegation.normalized()
    return when {
        !settings.isToolPluginEnabled(ToolPluginId.MODEL_DELEGATION) -> "Specialist access is paused. Your assignments are saved."
        !team.orchestrationEnabled -> "Resume specialist runs in Permissions."
        !team.enabled -> "Off · Assignments are saved"
        settings.profileBehavior.none { (uid, behavior) ->
            behavior.delegationEnabled && settings.isToolPluginEnabledForProfile(uid, ToolPluginId.MODEL_DELEGATION)
        } -> "Choose a participating AI profile in Profiles → Ultra."
        team.remoteWorkersAllowed() -> "Remote helpers permitted"
        else -> "Local helpers only · Includes private servers"
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun UltraIntelligenceScreen(
    settings: AppFeatureSettings,
    onChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    teamContent: @Composable () -> Unit = { ModelDelegationSettingsPanel(settings = settings) }
) {
    BackHandler(onBack = onClose)
    Scaffold(
        modifier = modifier.fillMaxSize().testTag("ultra_settings_page"),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ultra_slider_title)) },
                navigationIcon = {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("ultra_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.go_back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            UltraIntelligencePreference(settings.ultraIntelligenceEnabled, onChange, showPreview = true)
            Text(
                "Team and limits",
                modifier = Modifier.padding(start = 4.dp, top = 6.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge
            )
            teamContent()
        }
    }
}

@Composable
private fun UltraModePreview(enabled: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val purple = ultraPurple(scheme.surface)
    IntelligenceSliderTrack(
        effort = IntelligenceEffort.ULTRA,
        last = IntelligenceEffort.orderedLevels.lastIndex,
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        motionEnabled = enabled && voiceMotionEnabled()
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        if (enabled && LocalUltraEnabled.current && maxWidth >= (240f * LocalDensity.current.fontScale).dp) {
            IntelligenceSliderLabels(
                effort = IntelligenceEffort.ULTRA,
                surface = scheme.surfaceContainerHigh,
                enabled = false,
                motionEnabled = false,
                tagPrefix = "ultra_preview_",
                onSelect = {},
                compact = true
            )
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.ultra_preview_instant), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                Text(stringResource(R.string.ultra_slider_title), style = MaterialTheme.typography.labelMedium, color = purple)
            }
        }
    }
}

@Composable
internal fun UltraIntelligencePreference(enabled: Boolean, onChange: (Boolean) -> Unit, showPreview: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val purple = ultraPurple(scheme.surface)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = if (enabled) purple.copy(alpha = 0.12f) else scheme.surfaceContainerHigh
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp)
                    .toggleable(value = enabled, role = Role.Switch, onValueChange = onChange)
                    .padding(16.dp).testTag("ultra_intelligence_enabled"),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(40.dp).background(purple.copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(22.dp), tint = purple)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.ultra_slider_enable), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.ultra_slider_cost), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = purple, checkedThumbColor = scheme.surface)
                )
            }
            if (showPreview && enabled) {
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                    UltraModePreview(enabled)
                }
            } else if (showPreview) {
                Text(
                    stringResource(R.string.ultra_slider_enable_hint),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }
    }
}
