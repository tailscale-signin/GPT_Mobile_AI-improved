package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wallet
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterTab
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@Composable
internal fun batchAccent(): Color = MaterialTheme.colorScheme.primary

@Composable
internal fun BatchPanel(
    modifier: Modifier = Modifier,
    hero: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(21.dp)
    val scheme = MaterialTheme.colorScheme
    val fill = if (hero) scheme.surfaceContainerHigh else scheme.surfaceContainer
    Column(
        modifier.fillMaxWidth().clip(shape).background(fill)
            .border(1.dp, if (hero) batchAccent().copy(alpha = 0.28f) else scheme.onSurface.copy(alpha = 0.12f), shape)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        content = content
    )
}

@Composable
internal fun BatchAppTitle() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(Icons.Rounded.Layers, null, Modifier.size(26.dp), tint = batchAccent())
        Text("Batch Mode", maxLines = 1, fontWeight = FontWeight.Bold, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun BatchRunHeader(name: String, subtitle: String, choosing: Boolean = false, onClick: (() -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.onSurface
    val action = if (onClick == null) {
        Modifier
    } else {
        Modifier.testTag(if (choosing) "batch_choose_run" else "batch_rename").clickable(
            onClickLabel = if (choosing) "Choose run" else "Name this run",
            onClick = onClick
        )
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(scheme.surfaceContainer)
            .then(action).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    name.ifBlank { "New batch" },
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleLarge,
                    color = ink,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                if (onClick != null) Icon(if (choosing) Icons.Rounded.ChevronRight else Icons.Rounded.Edit, null, Modifier.size(18.dp), tint = scheme.primary)
            }
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
    }
}

internal val OpenRouterWorkspaceState.batchConnectionVerified: Boolean
    get() = unlocked && !stale && snapshot?.expired == false

@Composable
internal fun BatchConnectionChip(state: OpenRouterWorkspaceState, edit: () -> Unit) {
    val verified = state.batchConnectionVerified
    TextButton(onClick = edit, enabled = !state.batchLoading, modifier = Modifier.testTag("batch_connection")) {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp)).background(batchAccent().copy(alpha = 0.09f)).padding(9.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (verified) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                if (verified) "Verified" else "Connection needs validation",
                Modifier.size(16.dp),
                tint = if (verified) batchAccent() else MaterialTheme.colorScheme.error
            )
            Text(if (verified) state.connection?.name ?: "OpenRouter" else "Check key", Modifier.widthIn(max = 104.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.Tune, "Connection settings", Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun BatchConnectionPanel(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    manage: () -> Unit,
    profile: (String) -> Unit,
    open: (OpenRouterTab) -> Unit
) {
    var all by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable { mutableStateOf(false) }
    val profiles = remember(state.profiles) { state.profiles.sortedByDescending { it.isFavorite } }
    val accent = batchAccent()
    val draft = state.draft
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            BatchPanel(hero = true) {
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val verified = state.batchConnectionVerified
                    val tint = if (verified) accent else MaterialTheme.colorScheme.error
                    Box(Modifier.size(66.dp).background(tint.copy(alpha = 0.10f), CircleShape).border(1.dp, tint, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(if (verified) Icons.Rounded.VerifiedUser else Icons.Rounded.WarningAmber, null, Modifier.size(36.dp), tint = tint)
                    }
                    Column {
                        Text(if (verified) "Connected" else "Check connection", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        state.snapshot?.let { Text("Last verified at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.fetchedAt)), style = MaterialTheme.typography.bodySmall) }
                        TextButton(onClick = { open(OpenRouterTab.SETUP) }) { Text("Manage connection  →") }
                    }
                }
            }
        }
        item {
            if (state.saveError) Text("Couldn’t save. Check your connection and try again.", color = MaterialTheme.colorScheme.error)
            if (state.saved) Text("Changes saved", color = accent)
            Text("Batch settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        item {
            BatchPanel {
                Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Layers, null, tint = accent)
                    Text("Background queue", Modifier.weight(1f))
                    Switch(draft.batchingEnabled, { enabled -> vm.updateDraft { it.copy(batchingEnabled = enabled) } }, enabled = !state.saving)
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { limit = !limit }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Tune, null, tint = accent)
                    Text("Batch limit", Modifier.weight(1f))
                    Text(draft.batchSize.toString())
                    Icon(Icons.Rounded.ChevronRight, "Change batch limit")
                }
                AnimatedVisibility(visible = limit) {
                    Slider(draft.batchSize.toFloat(), { v -> vm.updateDraft { it.copy(batchSize = v.roundToInt()) } }, enabled = !state.saving, valueRange = 1f..100f, steps = 98)
                }
            }
        }
        item {
            Text("Linked profiles  ·  ${profiles.size}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        item {
            BatchPanel {
                (if (all) profiles else profiles.take(2)).forEach { item ->
                    Row(Modifier.fillMaxWidth().clickable { profile(item.uid) }.padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(36.dp).background(if (item.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
                            Text(item.name.take(1).uppercase(), fontWeight = FontWeight.Bold, color = if (item.isFavorite) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondary)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(item.model, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                        if (item.isFavorite) Icon(Icons.Rounded.Star, "Favourite", tint = accent)
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                    HorizontalDivider()
                }
                if (profiles.size > 2) TextButton(onClick = { all = !all }) { Text(if (all) "Show fewer" else "View all ${profiles.size} profiles  →") }
                if (all || profiles.size <= 2) TextButton(onClick = manage) { Text("Manage profiles") }
            }
        }
        item {
            BatchPanel {
                for (tab in listOf(OpenRouterTab.ROUTING, OpenRouterTab.ACCOUNT)) {
                    val routing = tab == OpenRouterTab.ROUTING
                    Row(Modifier.fillMaxWidth().clickable { open(tab) }.heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (routing) Icons.Rounded.Route else Icons.Rounded.Wallet, null, tint = accent)
                        Text(if (routing) "Routing" else "Account", Modifier.weight(1f))
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                    if (routing) HorizontalDivider()
                }
            }
        }
    }
}
