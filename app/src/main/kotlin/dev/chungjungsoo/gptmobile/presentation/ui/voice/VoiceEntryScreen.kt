package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState
import dev.chungjungsoo.gptmobile.data.model.aiProfileDisplayName
import dev.chungjungsoo.gptmobile.presentation.common.DetailsSection
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.home.NewChatRevealPanel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayModelPreparationContent
import kotlin.math.sin

/** One entry surface exposes setup only when requested; installed users keep the ready screen. */
@Composable
internal fun VoiceEntryScreen(
    state: VoiceEntryState,
    origin: Offset,
    select: (String) -> Unit,
    start: () -> Unit,
    back: () -> Unit,
    settings: () -> Unit,
    modelPreparation: GatewayModelPreparationState? = null,
    recheckModel: () -> Unit = {},
    modelsReady: Boolean = true,
    showInstallation: Boolean = false,
    introduction: VoiceIntroductionProgress? = null,
    changePage: (VoiceIntroductionPage) -> Unit = {},
    skip: () -> Unit = back,
    advanced: () -> Unit = {},
    gatewaySpeech: Boolean = false,
    personalize: @Composable () -> Unit = {},
    setup: @Composable () -> Unit = {},
    firstUse: VoiceFirstUse? = null
) {
    val progress = introduction ?: VoiceIntroductionProgress(
        if (modelsReady) VoiceIntroductionPage.READY else VoiceIntroductionPage.SETUP,
        completed = true
    )
    val page = progress.page
    if (firstUse != null && page != VoiceIntroductionPage.PERSONALIZE) {
        BackHandler(onBack = back)
        NewChatRevealPanel(origin) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                if (!state.loaded || state.creating) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else {
                    VoiceFirstUseScreen(
                        voice = firstUse,
                        state = state,
                        select = select,
                        start = start,
                        back = back,
                        skip = skip,
                        connect = settings,
                        modelPreparation = modelPreparation,
                        recheckModel = recheckModel,
                        personalize = { changePage(VoiceIntroductionPage.PERSONALIZE) },
                        gatewaySpeech = gatewaySpeech,
                        setup = setup
                    )
                }
            }
        }
        return
    }
    val canGoBack = page == VoiceIntroductionPage.PERSONALIZE || page == VoiceIntroductionPage.SETUP && progress.completed
    val goBack = { if (canGoBack && introduction != null) changePage(progress.back()) else back() }
    BackHandler(onBack = goBack)
    NewChatRevealPanel(origin) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = goBack) {
                        Icon(
                            if (canGoBack) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.Close,
                            stringResource(if (canGoBack) R.string.voice_intro_back else R.string.voice_intro_close)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (!progress.completed) {
                        TextButton(onClick = skip, enabled = !state.creating, modifier = Modifier.testTag("voice_intro_skip")) {
                            Text(stringResource(R.string.voice_intro_skip))
                        }
                    }
                }
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (!state.loaded || state.creating) {
                        Box(Modifier.fillMaxWidth().heightIn(min = 200.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        AnimatedContent(
                            targetState = page,
                            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
                            label = "Voice introduction page",
                            modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth()
                        ) { visiblePage ->
                            Column(verticalArrangement = Arrangement.spacedBy(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                when (visiblePage) {
                                    VoiceIntroductionPage.WELCOME -> {
                                        VoiceWelcomeHero(stringResource(R.string.voice_intro_title), stringResource(R.string.voice_intro_subtitle))
                                        VoiceIntroductionAction(
                                            stringResource(R.string.voice_intro_start),
                                            stringResource(R.string.voice_intro_recommended),
                                            Icons.Rounded.Mic,
                                            { changePage(if (modelsReady) VoiceIntroductionPage.READY else VoiceIntroductionPage.SETUP) },
                                            primary = true,
                                            modifier = Modifier.testTag("voice_intro_recommended")
                                        )
                                        VoiceIntroductionAction(
                                            stringResource(R.string.voice_intro_choose),
                                            stringResource(R.string.voice_intro_choose_subtitle),
                                            Icons.Rounded.GraphicEq,
                                            { changePage(VoiceIntroductionPage.PERSONALIZE) },
                                            modifier = Modifier.testTag("voice_intro_personalize")
                                        )
                                        TextButton(onClick = advanced, modifier = Modifier.testTag("voice_intro_advanced")) { Text(stringResource(R.string.voice_intro_advanced)) }
                                    }
                                    VoiceIntroductionPage.SETUP -> {
                                        setup()
                                        if (modelsReady) {
                                            if (state.profiles.isEmpty()) {
                                                Button(onClick = settings, modifier = Modifier.fillMaxWidth().testTag("voice_intro_add_profile")) {
                                                    Text(stringResource(R.string.voice_intro_add_profile))
                                                }
                                            } else {
                                                VoiceChoice(stringResource(R.string.voice_intro_profile), state.selected, state.profiles.map { it.uid to aiProfileDisplayName(it.name) }, select)
                                                modelPreparation?.let { GatewayModelPreparationContent(it, recheckModel) }
                                                Button(
                                                    onClick = start,
                                                    enabled = !state.creating && state.selected.isNotBlank(),
                                                    modifier = Modifier.fillMaxWidth().testTag("voice_enable_start")
                                                ) { Text("Start voice chat") }
                                                TextButton(onClick = { changePage(VoiceIntroductionPage.PERSONALIZE) }) {
                                                    Text(stringResource(R.string.voice_intro_choose))
                                                }
                                            }
                                        }
                                    }
                                    VoiceIntroductionPage.PERSONALIZE -> {
                                        VoiceIntroductionHeading(stringResource(R.string.voice_intro_personalize_title))
                                        Text(stringResource(R.string.voice_intro_personalize_subtitle), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                                        personalize()
                                    }
                                    VoiceIntroductionPage.READY -> {
                                        VoiceWelcomeHero(
                                            stringResource(if (modelsReady) R.string.voice_intro_ready_title else R.string.voice_intro_setup_title),
                                            stringResource(if (modelsReady) R.string.voice_intro_subtitle else R.string.voice_intro_setup_needed)
                                        )
                                        if (state.profiles.isEmpty()) {
                                            VoiceIntroductionAction(
                                                stringResource(R.string.voice_intro_add_profile),
                                                stringResource(R.string.voice_intro_add_profile_subtitle),
                                                Icons.Rounded.Tune,
                                                settings,
                                                primary = true
                                            )
                                        } else {
                                            VoiceChoice(stringResource(R.string.voice_intro_profile), state.selected, state.profiles.map { it.uid to aiProfileDisplayName(it.name) }, select)
                                            modelPreparation?.let { GatewayModelPreparationContent(it, recheckModel) }
                                            VoiceIntroductionAction(
                                                stringResource(if (modelsReady) R.string.voice_intro_start else R.string.voice_intro_setup),
                                                stringResource(if (modelsReady) R.string.voice_intro_permission else R.string.voice_intro_setup_subtitle),
                                                Icons.Rounded.Mic,
                                                if (modelsReady) start else ({ changePage(VoiceIntroductionPage.SETUP) }),
                                                primary = true,
                                                enabled = !modelsReady || state.selected.isNotBlank(),
                                                modifier = Modifier.testTag(if (modelsReady) "voice_enable_start" else "voice_intro_setup")
                                            )
                                        }
                                        VoiceIntroductionAction(
                                            stringResource(R.string.voice_intro_choose),
                                            stringResource(R.string.voice_intro_choose_subtitle),
                                            Icons.Rounded.GraphicEq,
                                            { changePage(VoiceIntroductionPage.PERSONALIZE) }
                                        )
                                        if (showInstallation) TextButton(onClick = { changePage(VoiceIntroductionPage.SETUP) }) { Text(stringResource(R.string.voice_intro_downloads)) }
                                        TextButton(onClick = advanced, modifier = Modifier.testTag("voice_intro_advanced")) { Text(stringResource(R.string.voice_intro_advanced)) }
                                    }
                                }
                            }
                        }
                        state.error?.let { Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
                        Spacer(Modifier.height(20.dp))
                        DetailsSection(stringResource(R.string.voice_intro_routing_title)) {
                            Text(stringResource(if (gatewaySpeech) R.string.voice_intro_routing_gateway else R.string.voice_intro_routing_local), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceIntroductionHeading(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
}

@Composable
private fun VoiceWelcomeHero(title: String, subtitle: String) {
    VoiceWelcomeOrb(Modifier.padding(vertical = 8.dp).size(132.dp))
    VoiceIntroductionHeading(title)
    Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    Spacer(Modifier.height(8.dp))
}

@Composable
internal fun VoiceIntroductionAction(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val content = if (primary) colors.onPrimaryContainer else colors.onSurface
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = if (primary) colors.primaryContainer else colors.surfaceContainerLow,
        contentColor = if (enabled) content else colors.onSurfaceVariant,
        border = BorderStroke(1.dp, if (primary) colors.primary.copy(alpha = .28f) else colors.outlineVariant)
    ) {
        Row(Modifier.heightIn(min = 80.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(44.dp).background(colors.primary.copy(alpha = .10f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(26.dp), tint = colors.primary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (primary) content else colors.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(20.dp))
        }
    }
}

/** Decorative motion stops offscreen and honors the shared reduced-motion/performance policy. */
@Composable
private fun VoiceWelcomeOrb(modifier: Modifier = Modifier) {
    val animated = voiceMotionEnabled()
    val phase = if (animated) {
        rememberInfiniteTransition(label = "Voice welcome").animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Reverse),
            label = "Voice welcome breath"
        )
    } else {
        remember { mutableFloatStateOf(.5f) }
    }
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.clearAndSetSemantics {}) {
        val radius = size.minDimension * .37f
        val pulse = phase.value
        drawCircle(Brush.radialGradient(listOf(colors.primary.copy(alpha = .20f), colors.primary.copy(alpha = 0f))), radius = radius * 1.35f)
        drawCircle(colors.primary.copy(alpha = .12f), radius = radius)
        drawCircle(colors.primary.copy(alpha = .18f + pulse * .10f), radius = radius * (1.08f + pulse * .08f), style = Stroke(1.dp.toPx()))
        val barWidth = size.width * .037f
        val gap = size.width * .07f
        repeat(7) { index ->
            val height = radius * (.28f + .70f * sin((index + 1) * Math.PI / 8).toFloat()) * (.85f + pulse * .15f)
            drawRoundRect(
                if (index % 2 == 0) colors.primary else colors.secondary,
                Offset(center.x + (index - 3) * gap - barWidth / 2f, center.y - height / 2f),
                Size(barWidth, height),
                CornerRadius(barWidth / 2f)
            )
        }
    }
}

/** Replaying the tour never resets voice preferences or creates another conversation. */
@Composable
internal fun VoiceIntroductionReplay(done: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    BackHandler { if (page > 0) page-- else done() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = done) { Text(stringResource(R.string.voice_intro_skip)) }
            }
            Text(stringResource(R.string.voice_intro_step, page + 1, 3), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            VoiceWelcomeHero(
                stringResource(
                    when (page) {
                        0 -> R.string.voice_intro_title
                        1 -> R.string.voice_intro_replay_speak_title
                        else -> R.string.voice_intro_replay_listen_title
                    }
                ),
                stringResource(
                    when (page) {
                        0 -> R.string.voice_intro_subtitle
                        1 -> R.string.voice_intro_replay_speak_body
                        else -> R.string.voice_intro_replay_listen_body
                    }
                )
            )
            Button(onClick = { if (page < 2) page++ else done() }, modifier = Modifier.fillMaxWidth().testTag("voice_intro_replay_continue")) {
                Text(stringResource(if (page < 2) R.string.voice_intro_continue else R.string.voice_intro_replay_done))
            }
        }
    }
}
