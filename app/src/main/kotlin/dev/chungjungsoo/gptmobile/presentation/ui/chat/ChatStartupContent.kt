package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.aiProfileDisplayName
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility
import dev.chungjungsoo.gptmobile.presentation.common.FeatureMaturityBadge
import dev.chungjungsoo.gptmobile.presentation.common.NewChatPrivacyControl
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.ThemedAppIcon
import dev.chungjungsoo.gptmobile.presentation.ui.home.conversationTypeIcon

/** Empty-chat controls only. The conversation continues to own its composer and dispatch. */
@Composable
internal fun ChatStartupContent(
    mode: NewChatType,
    modes: List<NewChatType>,
    profiles: List<PlatformV2>,
    selectedProfileUids: List<String>,
    onModeSelected: (NewChatType) -> Unit,
    onProfileSelected: (String) -> Unit,
    onManageProfiles: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    animate: Boolean = true,
    notice: String? = null,
    onConfigureMode: (() -> Unit)? = null,
    configurationLabel: String? = null,
    configurationContent: (@Composable () -> Unit)? = null,
    profileModifier: Modifier = Modifier,
    savingSelection: Boolean = false,
    onRemoveUnavailable: (() -> Unit)? = null,
    privacySelected: Boolean = false,
    privacyLocked: Boolean = false,
    onPrivacyChanged: ((Boolean) -> Unit)? = null,
    onPrivacySettings: (() -> Unit)? = null,
    privacyChecks: Map<String, PrivacyProfileEligibility.Decision> = emptyMap(),
    onRecheckPrivacy: (() -> Unit)? = null
) {
    val motionEnabled = startupMotionEnabled(animate)
    val fontScale = LocalDensity.current.fontScale
    val haptics = LocalHapticFeedback.current
    var entered by remember { mutableStateOf(false) }
    val emblemScale by animateFloatAsState(if (!motionEnabled || entered) 1f else 0.9f, if (motionEnabled) spring(dampingRatio = 0.9f, stiffness = 260f) else snap(), label = "Startup emblem entrance")
    LaunchedEffect(Unit) { entered = true }
    BoxWithConstraints(modifier.testTag("chat_startup_content"), contentAlignment = Alignment.Center) {
        // The navigation viewport already accounts for the IME. Use these actual bounds,
        // including split windows and folds, rather than adding a second keyboard inset.
        val compact = maxHeight < 380.dp
        val contentWidth = maxWidth.coerceAtMost(560.dp)
        val horizontalPadding = if (contentWidth < 340.dp) 12.dp else 20.dp
        val usableWidth = (contentWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
        val columns = when {
            fontScale >= 1.8f || usableWidth < 220.dp -> 1
            fontScale >= 1.3f || usableWidth < 300.dp -> 2
            else -> 3
        }
        val gap = 10.dp
        val cardWidth = ((usableWidth - gap * (columns - 1)) / columns).coerceAtLeast(0.dp)
        Column(
            Modifier.width(contentWidth)
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = horizontalPadding, vertical = if (compact) 8.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp, Alignment.CenterVertically)
        ) {
            if (!compact) {
                Box(
                    Modifier.size(80.dp).background(
                        Brush.radialGradient(listOf(startupModeAccent(mode).copy(alpha = 0.13f), Color.Transparent)),
                        CircleShape
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    ThemedAppIcon(
                        Modifier.size(52.dp).graphicsLayer {
                            scaleX = emblemScale
                            scaleY = emblemScale
                        }.clearAndSetSemantics {}
                    )
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.chat_startup_welcome),
                    modifier = Modifier.semantics { heading() },
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )
                if (!compact) {
                    Text(
                        stringResource(R.string.chat_startup_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (onPrivacyChanged != null) {
                NewChatPrivacyControl(
                    selected = privacySelected,
                    enabled = enabled,
                    onChanged = onPrivacyChanged,
                    locked = privacyLocked,
                    onSettings = onPrivacySettings,
                    tag = "chat_startup_privacy",
                    modifier = Modifier.widthIn(max = 420.dp)
                )
            }
            StartupProfileDropdown(
                mode = mode,
                profiles = profiles,
                selectedProfileUids = selectedProfileUids,
                enabled = enabled,
                onProfileSelected = onProfileSelected,
                onManageProfiles = onManageProfiles,
                savingSelection = savingSelection,
                onRemoveUnavailable = onRemoveUnavailable,
                modifier = profileModifier,
                privacySelected = privacySelected,
                privacyChecks = privacyChecks
            )
            if (privacySelected && notice == null && selectedProfileUids.isNotEmpty()) {
                Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    selectedProfileUids.forEach { uid ->
                        val profile = profiles.firstOrNull { it.uid == uid } ?: return@forEach
                        val decision = privacyChecks[uid]
                        Text(
                            "${aiProfileDisplayName(profile.name)} · ${privacyLabel(decision)}",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (decision?.eligible == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("chat_startup_privacy_status_$uid").semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        decision?.takeUnless { it.eligible }?.let {
                            Text(it.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (onRecheckPrivacy != null && privacyChecks.values.any { !it.eligible }) {
                        TextButton(onClick = onRecheckPrivacy, enabled = enabled) { Text("Recheck profiles") }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                modes.distinct().chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally)) {
                        row.forEach { option ->
                            StartupModeCard(
                                mode = option,
                                selected = mode == option,
                                compact = compact,
                                enabled = enabled,
                                animate = motionEnabled,
                                modifier = Modifier.width(cardWidth),
                                onClick = {
                                    if (mode != option) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onModeSelected(option)
                                }
                            )
                        }
                    }
                }
            }
            if (notice.isNullOrBlank() && mode in setOf(NewChatType.MULTI_CHAT, NewChatType.COMBINED, NewChatType.RESEARCH)) {
                Text(
                    stringResource(
                        if (mode == NewChatType.RESEARCH) R.string.chat_startup_research_profiles else R.string.chat_startup_multiple_profiles
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            notice?.takeIf(String::isNotBlank)?.let { message ->
                Text(
                    message,
                    modifier = Modifier.fillMaxWidth().testTag("chat_startup_notice").semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
            if (onConfigureMode != null) {
                TextButton(onClick = onConfigureMode, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag("chat_startup_configure_mode")) {
                    Icon(Icons.Rounded.Settings, null, Modifier.padding(end = 8.dp).size(18.dp))
                    Text(configurationLabel ?: stringResource(R.string.chat_startup_mode_options, startupModeLabel(mode)))
                }
            }
            configurationContent?.invoke()
        }
    }
}

/** Theme-only, static-at-rest ambient light. No network work, blur layer or idle animation. */
@Composable
internal fun ChatStartupBackdrop(mode: NewChatType, modifier: Modifier = Modifier, animate: Boolean = true) {
    val motionEnabled = startupMotionEnabled(animate)
    val accent by animateColorAsState(startupModeAccent(mode), if (motionEnabled) tween(250) else snap(), label = "Startup ambient accent")
    val secondary = MaterialTheme.colorScheme.secondary
    Canvas(modifier.clearAndSetSemantics {}) {
        if (size.minDimension <= 0f) return@Canvas
        drawRect(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.09f), Color.Transparent),
                center = Offset(size.width * 0.52f, size.height * 0.43f),
                radius = size.maxDimension * 0.62f
            )
        )
        drawRect(
            Brush.radialGradient(
                listOf(secondary.copy(alpha = 0.035f), Color.Transparent),
                center = Offset(size.width * 0.12f, size.height * 0.66f),
                radius = size.maxDimension * 0.48f
            )
        )
    }
}

@Composable
internal fun startupMotionEnabled(animate: Boolean): Boolean =
    animate && (rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f

@Composable
internal fun startupModeAccent(mode: NewChatType): Color {
    val colors = MaterialTheme.colorScheme
    return when (mode) {
        NewChatType.SINGLE -> colors.primary
        NewChatType.MULTI_CHAT -> colors.secondary
        NewChatType.COMBINED -> colors.tertiary
        NewChatType.GITHUB -> colors.primary
        NewChatType.RESEARCH -> lerp(colors.primary, colors.tertiary, 0.65f)
    }
}

@Composable
internal fun startupModeLabel(mode: NewChatType): String = stringResource(
    when (mode) {
        NewChatType.SINGLE -> R.string.chat_startup_single
        NewChatType.MULTI_CHAT -> R.string.chat_startup_multi
        NewChatType.COMBINED -> R.string.chat_startup_combined
        NewChatType.GITHUB -> R.string.chat_startup_github
        NewChatType.RESEARCH -> R.string.chat_startup_research
    }
)

/** Noninteractive shared visual; its owning toolbar or selector supplies accessibility. */
@Composable
internal fun ChatStartupProfileToken(profileName: String, mode: NewChatType, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.clearAndSetSemantics {},
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceContainer.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(conversationTypeIcon(mode), null, Modifier.size(22.dp), tint = startupModeAccent(mode))
            Text(
                profileName,
                modifier = Modifier.weight(1f, fill = false),
                color = startupModeAccent(mode),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StartupModeCard(
    mode: NewChatType,
    selected: Boolean,
    compact: Boolean,
    enabled: Boolean,
    animate: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val accent = startupModeAccent(mode)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && animate) 0.97f else 1f, if (animate) spring(dampingRatio = 0.8f, stiffness = 650f) else snap(), label = "Startup mode press")
    val selection by animateFloatAsState(if (selected) 1f else 0f, if (animate) tween(220) else snap(), label = "Startup mode selection")
    Surface(
        modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
            .testTag("chat_startup_mode_${mode.name}")
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick
            ),
        shape = RoundedCornerShape(22.dp),
        color = colors.surfaceContainerLow.copy(alpha = 0.84f),
        border = BorderStroke(1.dp + 0.5.dp * selection, lerp(colors.outlineVariant, accent, selection)),
        shadowElevation = 3.dp * selection
    ) {
        Box(
            Modifier.background(
                Brush.linearGradient(
                    listOf(accent.copy(alpha = 0.04f + 0.10f * selection), Color.Transparent)
                )
            )
        ) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = if (compact) 64.dp else 96.dp).padding(horizontal = 8.dp, vertical = if (compact) 8.dp else 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 9.dp, Alignment.CenterVertically)
            ) {
                Icon(conversationTypeIcon(mode), null, Modifier.size(if (compact) 22.dp else 28.dp), tint = accent)
                Text(
                    startupModeLabel(mode),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) accent else colors.onSurface,
                    textAlign = TextAlign.Center
                )
                FeatureMaturityBadge(mode.maturity, accent = accent)
            }
            if (selected) {
                Surface(Modifier.align(Alignment.TopEnd).padding(7.dp).size(16.dp), color = accent, shape = CircleShape) {
                    Icon(Icons.Rounded.Check, null, Modifier.padding(2.dp), tint = if (mode == NewChatType.GITHUB) colors.surface else colors.background)
                }
            }
        }
    }
}

@Composable
internal fun StartupProfileDropdown(
    mode: NewChatType,
    profiles: List<PlatformV2>,
    selectedProfileUids: List<String>,
    enabled: Boolean,
    onProfileSelected: (String) -> Unit,
    onManageProfiles: () -> Unit,
    savingSelection: Boolean,
    onRemoveUnavailable: (() -> Unit)?,
    modifier: Modifier = Modifier,
    privacySelected: Boolean = false,
    privacyChecks: Map<String, PrivacyProfileEligibility.Decision> = emptyMap()
) {
    var expanded by rememberSaveable(mode) { mutableStateOf(false) }
    val selectedProfiles = remember(profiles, selectedProfileUids) { selectedProfileUids.mapNotNull { uid -> profiles.firstOrNull { it.uid == uid } } }
    val primary = selectedProfiles.firstOrNull()
    val multiple = mode in setOf(NewChatType.MULTI_CHAT, NewChatType.COMBINED, NewChatType.RESEARCH)
    val unavailable = selectedProfileUids.any { uid -> profiles.none { it.uid == uid && it.enabled } }
    val selectedNames = selectedProfiles.joinToString { aiProfileDisplayName(it.name) }
    val summary = when {
        unavailable -> stringResource(R.string.chat_startup_profile_unavailable)
        selectedProfiles.isNotEmpty() -> selectedNames
        else -> stringResource(R.string.chat_startup_choose_profile)
    }
    val state = if (unavailable) stringResource(R.string.chat_startup_profile_unavailable) else selectedNames
    val accent = startupModeAccent(mode)
    // Persisting one participant briefly locks edits. Keep the same popup and scroll position.
    val canShowMenu = enabled || multiple && savingSelection
    LaunchedEffect(canShowMenu) { if (!canShowMenu) expanded = false }
    Box(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
        Surface(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("chat_startup_profile_picker").semantics { stateDescription = state }.then(modifier),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StartupProfileIcon(primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.chat_startup_profile_label), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    Text(
                        summary,
                        color = if (selectedProfiles.isNotEmpty() && !unavailable) accent else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (selectedProfiles.isNotEmpty()) FontWeight.SemiBold else FontWeight.Medium,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(
            expanded = expanded && canShowMenu,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 220.dp, max = 420.dp).heightIn(max = 360.dp).testTag("chat_startup_profile_menu")
        ) {
            if (profiles.isEmpty()) {
                Text(stringResource(R.string.chat_startup_no_profiles), Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            }
            if (multiple && unavailable && onRemoveUnavailable != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_startup_remove_unavailable)) },
                    enabled = enabled,
                    onClick = onRemoveUnavailable,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("chat_startup_remove_unavailable")
                )
            }
            profiles.forEach { profile ->
                val checked = profile.uid in selectedProfileUids
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                aiProfileDisplayName(profile.name),
                                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (checked) accent else MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (privacySelected) {
                                val decision = privacyChecks[profile.uid]
                                Text(
                                    if (decision == null && !checked) "Check on selection" else privacyLabel(decision),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    },
                    leadingIcon = { StartupProfileIcon(profile) },
                    trailingIcon = if (checked) ({ Icon(Icons.Rounded.Check, null, tint = accent) }) else null,
                    onClick = {
                        onProfileSelected(profile.uid)
                        if (!multiple) expanded = false
                    },
                    enabled = enabled && profile.enabled,
                    modifier = Modifier.heightIn(min = 56.dp)
                        .background(if (checked) accent.copy(alpha = 0.10f) else Color.Transparent, RoundedCornerShape(12.dp))
                        .testTag("chat_startup_profile_${profile.uid}").semantics {
                            selected = checked
                        }
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            if (multiple) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_startup_done), fontWeight = FontWeight.SemiBold) },
                    leadingIcon = { Icon(Icons.Rounded.Check, null) },
                    onClick = { expanded = false },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("chat_startup_done")
                )
            }
            DropdownMenuItem(
                enabled = enabled,
                text = { Text(stringResource(R.string.chat_startup_manage_profiles)) },
                leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                onClick = {
                    expanded = false
                    onManageProfiles()
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("chat_startup_manage_profiles")
            )
        }
    }
}

@Composable
private fun StartupProfileIcon(profile: PlatformV2?) {
    val local = profile?.compatibleType in setOf(ClientType.LLAMA, ClientType.LITERT_LM, ClientType.OLLAMA)
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)) {
        Icon(if (local) Icons.Rounded.Memory else Icons.Rounded.CloudQueue, null, Modifier.padding(8.dp).size(20.dp))
    }
}

private fun privacyLabel(decision: PrivacyProfileEligibility.Decision?): String = when (decision?.status) {
    PrivacyProfileEligibility.Status.AVAILABLE -> "Verified"
    PrivacyProfileEligibility.Status.INCOMPATIBLE -> "Incompatible · Send blocked"
    PrivacyProfileEligibility.Status.NOT_VERIFIED -> "Not verified · Send blocked"
    PrivacyProfileEligibility.Status.CHECKING, null -> "Checking privacy…"
}
