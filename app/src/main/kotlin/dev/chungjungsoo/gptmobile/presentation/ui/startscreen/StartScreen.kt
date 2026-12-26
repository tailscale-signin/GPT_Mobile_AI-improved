package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.ThemedAppIcon
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalUltraEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.chat.UltraDecoratedSlider
import dev.chungjungsoo.gptmobile.presentation.ui.chat.composerTitle
import dev.chungjungsoo.gptmobile.presentation.ui.setting.BackupRestoreHost
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayControlSettingsDialog
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingViewModelV2
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ThemeSettingsScreen
import kotlin.math.roundToInt

@Composable
fun StartScreen(
    onFinished: (WelcomeDestination) -> Unit,
    onClose: () -> Unit = {},
    onOpenProfiles: () -> Unit = {},
    onOpenLocalModels: () -> Unit = {},
    onOpenTools: () -> Unit = {},
    replay: Boolean = false,
    viewModel: SettingViewModelV2 = hiltViewModel()
) {
    val introduction: OnboardingViewModel = hiltViewModel()
    val state by introduction.state.collectAsStateWithLifecycle()
    val backup by viewModel.backupUi.collectAsStateWithLifecycle()
    var replayPage by rememberSaveable { mutableIntStateOf(0) }
    var appearanceOpen by rememberSaveable { mutableStateOf(false) }
    var gatewayOpen by rememberSaveable { mutableStateOf(false) }
    val activation by viewModel.pendingProviderActivation.collectAsStateWithLifecycle()
    activation?.let { dev.chungjungsoo.gptmobile.presentation.ui.setting.ProviderActivationDialog(it, viewModel::confirmProviderActivation, viewModel::dismissProviderActivation) }
    val progress = state.progress
    val savingModel by viewModel.providerSaving.collectAsStateWithLifecycle()
    val profiles by viewModel.platformState.collectAsStateWithLifecycle()
    val hasData = state.hasLocalData || profiles.isNotEmpty()
    val busy = state.saving || backup.isBusy || backup.isWorking || savingModel || activation != null
    val page = if (replay) replayPage else progress?.page ?: 0
    val finish = { if (replay) onClose() else introduction.finishAndRoute(onFinished) }
    val changePage: (Int) -> Unit = { if (replay) replayPage = it else introduction.goToPage(it) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { introduction.reload() }
    BackHandler(enabled = busy || page > 0) { if (!busy) changePage(tourPages(replay, page).lastOrNull { it < page } ?: 0) }
    if (progress == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.error == null) {
                CircularProgressIndicator()
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = introduction::reload, enabled = !state.saving) { Text(stringResource(R.string.onboarding_retry)) }
                }
            }
        }
    } else {
        WelcomeIntroductionContent(
            page = page,
            hasLocalData = hasData,
            busy = busy,
            error = state.error,
            replay = replay,
            changePage = changePage,
            finish = finish,
            backupRestore = { introduction.openBackupRestore(viewModel::openBackupRestoreDialog) },
            openProfiles = onOpenProfiles,
            openLocalModels = onOpenLocalModels,
            openAppearance = { appearanceOpen = true },
            openGateway = { gatewayOpen = true },
            freeModels = { dev.chungjungsoo.gptmobile.presentation.ui.setting.FreeQuickStart(viewModel, !busy) },
            openTools = onOpenTools
        )
    }
    if (appearanceOpen) {
        ThemeSettingsScreen(onDismiss = {
            appearanceOpen = false
            introduction.reload()
        })
    }
    if (gatewayOpen) {
        GatewayControlSettingsDialog(onDismiss = {
            gatewayOpen = false
            introduction.reload()
        })
    }
    BackupRestoreHost(
        viewModel,
        onRestored = { introduction.restored(onFinished) },
        restoreOnly = !hasData
    )
}

// Preserve the journal IDs for installations that started the longer tour.
private fun tourPages(replay: Boolean, page: Int) =
    if (replay || page in listOf(2, 4, 6)) (0..OnboardingProgress.LAST_PAGE).toList() else listOf(0, 1, 3, 5)

/** Viewing the tour never downloads a model, signs in, or requests permissions. */
@Composable
internal fun WelcomeIntroductionContent(
    page: Int,
    hasLocalData: Boolean,
    busy: Boolean,
    error: String?,
    replay: Boolean,
    changePage: (Int) -> Unit,
    finish: () -> Unit,
    backupRestore: () -> Unit,
    openProfiles: () -> Unit = {},
    openLocalModels: () -> Unit = {},
    openAppearance: () -> Unit = {},
    openGateway: () -> Unit = {},
    freeModels: @Composable () -> Unit = {},
    openTools: () -> Unit = {}
) {
    val titles = listOf(
        R.string.onboarding_welcome_title,
        R.string.onboarding_connection_title,
        R.string.onboarding_appearance_title,
        R.string.onboarding_effort_title,
        R.string.onboarding_modes_title,
        R.string.onboarding_privacy_title,
        R.string.onboarding_ready_title
    )
    val descriptions = listOf(
        R.string.onboarding_welcome_description,
        R.string.onboarding_connection_description,
        R.string.onboarding_appearance_description,
        R.string.onboarding_effort_description,
        R.string.onboarding_modes_description,
        R.string.onboarding_privacy_description,
        R.string.onboarding_ready_description
    )
    val selectedPage = page.coerceIn(0, OnboardingProgress.LAST_PAGE)
    val pages = tourPages(replay, selectedPage)
    val position = pages.indexOf(selectedPage)
    Scaffold { padding ->
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.36f), MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.surface))
            ).padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.onboarding_brand), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    TextButton(onClick = finish, enabled = !busy, modifier = Modifier.testTag("introduction_skip")) {
                        Text(stringResource(if (replay) R.string.onboarding_close else R.string.onboarding_skip))
                    }
                }
                AnimatedContent(
                    selectedPage,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "introductionPage"
                ) { step ->
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp).testTag("introduction_page_$step"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (step == 0) 12.dp else 20.dp)
                    ) {
                        WelcomeHero(step)
                        Text(
                            stringResource(titles[step]),
                            style = if (step == 0) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(stringResource(descriptions[step]), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        when (step) {
                            0 -> {
                                TourAction(
                                    Icons.Rounded.Restore,
                                    stringResource(if (hasLocalData) R.string.onboarding_backup_restore else R.string.onboarding_restore),
                                    stringResource(R.string.onboarding_restore_description),
                                    !busy,
                                    backupRestore,
                                    Modifier.testTag("introduction_restore")
                                )
                                freeModels()
                                TextButton(onClick = openProfiles, enabled = !busy, modifier = Modifier.testTag("introduction_advanced")) {
                                    Text(stringResource(R.string.onboarding_advanced))
                                }
                            }
                            1 -> {
                                TourAction(Icons.Rounded.Cloud, stringResource(R.string.onboarding_cloud_title), stringResource(R.string.onboarding_cloud_description), !busy, openProfiles, Modifier.testTag("introduction_profiles"))
                                TourAction(Icons.Rounded.Memory, stringResource(R.string.onboarding_phone_title), stringResource(R.string.onboarding_phone_description), !busy, openLocalModels, Modifier.testTag("introduction_local"))
                                TourAction(Icons.Rounded.Computer, stringResource(R.string.onboarding_gateway_title), stringResource(R.string.onboarding_gateway_description), !busy, openGateway, Modifier.testTag("introduction_gateway"))
                            }
                            2 -> {
                                TourAction(Icons.Rounded.Palette, stringResource(R.string.onboarding_choose_appearance), stringResource(R.string.onboarding_appearance_action_description), !busy, openAppearance, Modifier.testTag("introduction_appearance"))
                                TourTile(Icons.Rounded.Tune, stringResource(R.string.onboarding_accessibility_title), stringResource(R.string.onboarding_accessibility_description))
                            }
                            3 -> {
                                IntelligencePractice(!busy)
                                if (!replay) {
                                    TourAction(Icons.Rounded.Palette, stringResource(R.string.onboarding_choose_appearance), stringResource(R.string.onboarding_appearance_action_description), !busy, openAppearance, Modifier.testTag("introduction_appearance"))
                                    TourTile(Icons.Rounded.Tune, stringResource(R.string.onboarding_work_title), stringResource(R.string.onboarding_work_description))
                                }
                            }
                            4 -> {
                                TourTile(Icons.Rounded.ChatBubble, stringResource(R.string.onboarding_single_title), stringResource(R.string.onboarding_single_description))
                                TourTile(Icons.Rounded.AutoAwesome, stringResource(R.string.onboarding_multi_title), stringResource(R.string.onboarding_multi_description))
                                TourTile(Icons.Rounded.Tune, stringResource(R.string.onboarding_work_title), stringResource(R.string.onboarding_work_description))
                            }
                            5 -> {
                                TourTile(Icons.Rounded.Security, stringResource(R.string.onboarding_routing_title), stringResource(R.string.onboarding_routing_description))
                                TourTile(Icons.Rounded.Tune, stringResource(R.string.onboarding_permission_title), stringResource(R.string.onboarding_permission_description))
                                TourAction(Icons.Rounded.Tune, stringResource(R.string.onboarding_tools_title), stringResource(R.string.onboarding_tools_description), !busy, openTools, Modifier.testTag("introduction_tools"))
                            }
                            6 -> TourTile(Icons.Rounded.ChatBubble, stringResource(R.string.onboarding_ready_action_title), stringResource(R.string.onboarding_ready_action_description))
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                val pageDescription = stringResource(R.string.onboarding_step, position + 1, pages.size)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 12.dp).semantics { contentDescription = pageDescription }
                ) {
                    repeat(pages.size) { index ->
                        val width by androidx.compose.animation.core.animateDpAsState(if (index == position) 30.dp else 8.dp, tween(200), label = "Tour progress")
                        Box(Modifier.size(width, 7.dp).background(if (index == position) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selectedPage > 0) TextButton(onClick = { changePage(pages[position - 1]) }, enabled = !busy) { Text(stringResource(R.string.onboarding_back)) }
                    Button(
                        onClick = { if (position == pages.lastIndex) finish() else changePage(pages[position + 1]) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("introduction_continue")
                    ) {
                        Text(
                            stringResource(
                                when {
                                    selectedPage == 0 && replay -> R.string.onboarding_view_tour
                                    selectedPage == 0 -> R.string.onboarding_get_started
                                    position == pages.lastIndex && replay -> R.string.onboarding_done
                                    position == pages.lastIndex -> R.string.onboarding_start_chatting
                                    else -> R.string.onboarding_continue
                                }
                            )
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun WelcomeHero(page: Int) {
    Box(
        Modifier.size(if (page == 0) 96.dp else 112.dp).background(
            Brush.radialGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), MaterialTheme.colorScheme.background.copy(alpha = 0f))),
            CircleShape
        ),
        contentAlignment = Alignment.Center
    ) {
        if (page == 0) {
            val primary = MaterialTheme.colorScheme.primary
            val secondary = MaterialTheme.colorScheme.tertiary
            androidx.compose.foundation.Canvas(Modifier.size(92.dp)) {
                for (ring in 0..2) {
                    drawArc(Brush.sweepGradient(listOf(primary, secondary, primary)), 32f + ring * 112f, 92f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
            }
            ThemedAppIcon(Modifier.size(66.dp))
        } else {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(28.dp)) {
                Icon(
                    when (page) {
                        1 -> Icons.Rounded.Cloud
                        2 -> Icons.Rounded.Palette
                        3 -> Icons.Rounded.FlashOn
                        5 -> Icons.Rounded.Security
                        else -> Icons.Rounded.ChatBubble
                    },
                    null,
                    modifier = Modifier.padding(22.dp).size(36.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

@Composable
private fun TourAction(
    icon: ImageVector,
    title: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilledTonalButton(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(24.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, Modifier.size(26.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(description, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(22.dp))
        }
    }
}

@Composable
private fun TourTile(icon: ImageVector, title: String, description: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, modifier = Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun IntelligencePractice(enabled: Boolean) {
    var selected by rememberSaveable { mutableIntStateOf(IntelligenceEffort.INSTANT.ordinal) }
    val ultraEnabled = LocalUltraEnabled.current
    val levels = IntelligenceEffort.availableLevels(ultraEnabled)
    val effort = IntelligenceEffort.fromSlider(selected, ultraEnabled)
    val description = when (effort) {
        IntelligenceEffort.INSTANT -> R.string.onboarding_effort_instant
        IntelligenceEffort.FAST -> R.string.onboarding_effort_fast
        IntelligenceEffort.BALANCED -> R.string.onboarding_effort_high
        IntelligenceEffort.DEEP -> R.string.onboarding_effort_extra_high
        IntelligenceEffort.PRO -> R.string.onboarding_effort_pro
        IntelligenceEffort.ULTRA -> R.string.ultra_slider_summary
    }
    val sliderDescription = stringResource(R.string.onboarding_effort_practice)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                effort.composerTitle(),
                modifier = if (effort == IntelligenceEffort.PRO) Modifier.background(dev.chungjungsoo.gptmobile.presentation.ui.chat.ProTint, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp) else Modifier,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = when (effort) {
                    IntelligenceEffort.PRO -> dev.chungjungsoo.gptmobile.presentation.ui.chat.ProNavy
                    IntelligenceEffort.ULTRA -> dev.chungjungsoo.gptmobile.presentation.ui.chat.ultraPurple(MaterialTheme.colorScheme.surface)
                    else -> MaterialTheme.colorScheme.primary
                }
            )
            Text(stringResource(description), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            UltraDecoratedSlider(
                effort = effort,
                value = effort.ordinal.toFloat(),
                onValueChange = { selected = it.roundToInt() },
                valueRange = 0f..levels.lastIndex.toFloat(),
                steps = levels.size - 2,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("introduction_effort_slider").semantics { contentDescription = sliderDescription }
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(IntelligenceEffort.INSTANT.title, style = MaterialTheme.typography.labelMedium)
                Text(levels.last().composerTitle(), style = MaterialTheme.typography.labelMedium)
            }
            Text(stringResource(R.string.onboarding_effort_demo_only), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
