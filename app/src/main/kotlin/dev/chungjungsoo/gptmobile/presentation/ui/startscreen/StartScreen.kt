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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.ThemedAppIcon
import dev.chungjungsoo.gptmobile.presentation.ui.setting.BackupRestoreHost
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingViewModelV2

@Composable
fun StartScreen(
    onStartClick: () -> Unit,
    onRestored: (WelcomeDestination) -> Unit = {},
    replay: Boolean = false,
    viewModel: SettingViewModelV2 = hiltViewModel()
) {
    val introduction: OnboardingViewModel = hiltViewModel()
    val state by introduction.state.collectAsStateWithLifecycle()
    val backup by viewModel.backupUi.collectAsStateWithLifecycle()
    var replayPage by rememberSaveable { mutableIntStateOf(0) }
    val progress = state.progress
    val busy = state.saving || backup.isBusy || backup.isWorking
    val page = if (replay) replayPage else progress?.page ?: 0
    val finish = { if (replay) onStartClick() else introduction.finish(onStartClick) }
    val changePage: (Int) -> Unit = { if (replay) replayPage = it else introduction.goToPage(it) }
    BackHandler(enabled = busy || page > 0) { if (!busy) changePage(page - 1) }
    if (progress == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.error == null) {
                CircularProgressIndicator()
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = introduction::reload, enabled = !state.saving) { Text("Retry") }
                }
            }
        }
    } else {
        WelcomeIntroductionContent(
            page = page,
            hasLocalData = state.hasLocalData,
            busy = busy,
            error = state.error,
            replay = replay,
            changePage = changePage,
            finish = finish,
            backupRestore = { introduction.openBackupRestore(viewModel::openBackupRestoreDialog) }
        )
    }
    BackupRestoreHost(
        viewModel,
        onRestored = { introduction.restored(onRestored) },
        restoreOnly = !state.hasLocalData
    )
}

/** No downloads, sign-in, audio, or permission requests occur while viewing the introduction. */
@Composable
internal fun WelcomeIntroductionContent(
    page: Int,
    hasLocalData: Boolean,
    busy: Boolean,
    error: String?,
    replay: Boolean,
    changePage: (Int) -> Unit,
    finish: () -> Unit,
    backupRestore: () -> Unit
) {
    val titles = listOf("Your AI. Your way.", "Choose your connection", "Make it feel like you", "Ready when you are")
    val descriptions = listOf(
        "Bring your conversations with you, or start fresh.",
        "Try a free profile, connect an account, or use a supported model on your phone.",
        "Set your theme, choose the tools your AI can use, and decide what to remember.",
        "Start with one AI profile. Add more or explore voice chat whenever you like."
    )
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("GPT MOBILE", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                TextButton(onClick = finish, enabled = !busy, modifier = Modifier.testTag("introduction_skip")) { Text(if (replay) "Close" else "Skip") }
            }
            AnimatedContent(
                page,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
                label = "introductionPage"
            ) { step ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 24.dp).testTag("introduction_page_$step"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    if (step == 0) {
                        ThemedAppIcon(Modifier.size(88.dp))
                    } else {
                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(28.dp)) {
                            Icon(
                                when (step) {
                                    1 -> Icons.Rounded.SmartToy
                                    2 -> Icons.Rounded.Tune
                                    else -> Icons.Rounded.ChatBubble
                                },
                                null,
                                modifier = Modifier.padding(24.dp).size(40.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    Text(titles[step], style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text(descriptions[step], style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when (step) {
                        0 -> {
                            OutlinedButton(onClick = backupRestore, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("introduction_restore")) {
                                Icon(Icons.Rounded.Restore, null, Modifier.padding(end = 8.dp))
                                Text(if (hasLocalData) "Backup / Restore" else "Restore a backup")
                            }
                            Text("Restore your saved setup before continuing.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        1 -> {
                            TourTile(Icons.Rounded.SmartToy, "Try Free", "Explore without an API key.")
                            TourTile(Icons.Rounded.Cloud, "Connect an account", "Use a provider you already have.")
                            TourTile(Icons.Rounded.Memory, "Run on your phone", "Choose and download a local model during setup.")
                        }
                        2 -> {
                            TourTile(Icons.Rounded.Tune, "Your style", "Choose colors and text that suit you in Appearance.")
                            TourTile(Icons.Rounded.Memory, "Your choices", "Review memory and service permissions in Plugins/Tools.")
                            Text("You can change these settings at any time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        3 -> TourTile(Icons.Rounded.ChatBubble, "Start a conversation", "Pick an AI profile, type a message and send. Find this introduction again in Help & About.")
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 12.dp).semantics { contentDescription = if (page == 0) "Welcome" else "Introduction step $page of 3" }
            ) {
                repeat(4) { index ->
                    Box(Modifier.size(if (index == page) 10.dp else 7.dp).background(if (index == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (page > 0) TextButton(onClick = { changePage(page - 1) }, enabled = !busy) { Text("Back") }
                Button(
                    onClick = { if (page == OnboardingProgress.LAST_PAGE) finish() else changePage(page + 1) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f).testTag("introduction_continue")
                ) {
                    Text(
                        when (page) {
                            0 -> if (replay) "View introduction" else "Start fresh"
                            3 -> if (replay) "Done" else "Set up my AI"
                            else -> "Continue"
                        }
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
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
