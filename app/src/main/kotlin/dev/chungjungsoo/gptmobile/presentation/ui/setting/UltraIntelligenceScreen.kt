package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ProNavy
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ProTint
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ultraPurple
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ultraStars

internal fun ultraTeamSummary(settings: AppFeatureSettings): String {
    val team = settings.delegation.normalized()
    return when {
        !settings.isToolPluginEnabled(ToolPluginId.MODEL_DELEGATION) -> "Specialist access is paused. Your assignments are saved."
        !team.enabled || !team.orchestrationEnabled -> "Specialists are off. Ultra can still use the selected model."
        settings.profileBehavior.none { (uid, behavior) ->
            behavior.delegationEnabled && settings.isToolPluginEnabledForProfile(uid, ToolPluginId.MODEL_DELEGATION)
        } -> "Choose a participating AI profile to use your team."
        else -> {
            val route = if (team.remoteWorkersAllowed()) "Remote helpers permitted" else "Local helpers only"
            "$route · Up to ${team.maxConcurrentDelegates} at once · ${team.preparationTimeoutSeconds}s preparation limit"
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun UltraIntelligenceScreen(
    settings: AppFeatureSettings,
    onChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    teamContent: @Composable () -> Unit = { ModelDelegationSettingsPanel() }
) {
    var team by rememberSaveable { mutableStateOf(false) }
    val overviewScroll = rememberScrollState()
    val back: () -> Unit = { if (team) team = false else onClose() }
    BackHandler(onBack = back)
    val enabled = settings.ultraIntelligenceEnabled
    val scheme = MaterialTheme.colorScheme
    val purple = ultraPurple(scheme.surface)
    Scaffold(
        modifier = modifier.fillMaxSize().testTag("ultra_settings_page"),
        topBar = {
            TopAppBar(
                title = { Text(if (team) "Team and limits" else stringResource(R.string.ultra_slider_title)) },
                navigationIcon = {
                    IconButton(onClick = back, modifier = Modifier.testTag("ultra_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.go_back))
                    }
                }
            )
        }
    ) { padding ->
        val body = Modifier.fillMaxSize().padding(padding).imePadding()
        if (team) {
            Column(body.verticalScroll(rememberScrollState()).testTag("ultra_team")) { teamContent() }
            return@Scaffold
        }
        Column(
            body.verticalScroll(overviewScroll).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            UltraIntelligencePreference(enabled, onChange)
            Column(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.linearGradient(listOf(scheme.surfaceContainerHigh, purple.copy(alpha = 0.20f))),
                        RoundedCornerShape(28.dp)
                    )
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(stringResource(R.string.ultra_slider_preview), style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
                Text(stringResource(R.string.ultra_slider_enable_hint), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                UltraModePreview(enabled)
            }
            if (enabled) {
                Text("Automatic", style = MaterialTheme.typography.titleMedium)
                Text("For harder questions, the selected model can check its approach and look for gaps before it answers.", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
            Surface(shape = RoundedCornerShape(22.dp), color = scheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("My team", style = MaterialTheme.typography.titleMedium)
                    Text(ultraTeamSummary(settings), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    OutlinedButton(onClick = { team = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Tune, null, Modifier.size(18.dp))
                        Text("Team and limits", Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun UltraModePreview(enabled: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val purple = ultraPurple(scheme.surface)
    Canvas(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(48.dp)
            .ultraStars(IntelligenceEffort.ULTRA, purple, enabled)
    ) {
        val rtl = layoutDirection == LayoutDirection.Rtl
        fun x(fraction: Float) = size.width * if (rtl) 1f - fraction else fraction
        val y = size.height / 2f
        drawLine(
            Brush.horizontalGradient(if (rtl) listOf(purple, ProNavy) else listOf(ProNavy, purple)),
            Offset(x(0f), y),
            Offset(x(1f), y),
            6.dp.toPx(),
            StrokeCap.Round
        )
        repeat(6) { index ->
            val point = Offset(x(index / 5f), y)
            val markerColor = when (index) {
                4 -> ProTint
                5 -> purple
                else -> scheme.surface
            }
            drawCircle(markerColor, 3.dp.toPx(), point)
        }
        drawCircle(purple, 9.dp.toPx(), Offset(x(1f), y))
        drawCircle(scheme.surface, 3.dp.toPx(), Offset(x(1f), y))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.ultra_preview_instant), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        Text("PRO", Modifier.background(ProTint, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium, color = ProNavy)
        Text(stringResource(R.string.ultra_slider_title), style = MaterialTheme.typography.labelMedium, color = purple)
    }
}

@Composable
internal fun UltraIntelligencePreference(enabled: Boolean, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val purple = ultraPurple(scheme.surface)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = if (enabled) purple.copy(alpha = 0.12f) else scheme.surfaceContainerHigh
    ) {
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
    }
}
