package dev.chungjungsoo.gptmobile.presentation.ui.benchmark

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.service.AgentRunForegroundService
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatFollower
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubScrollMode
import dev.chungjungsoo.gptmobile.presentation.ui.chat.OpponentChatBubble
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberChatViewportAnchor
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingsDiscoveryPanel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingsSearchRegistry
import kotlinx.coroutines.delay

/** Benchmark-only entry point. No accounts, user data or model/network requests. */
class ChatBenchmarkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val streaming = intent.getBooleanExtra("stream", false)
        setContent {
            MaterialTheme {
                if (intent.getStringExtra("screen") == "startup-chat") {
                    StartupChatBenchmarkFixture()
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "voice") {
                    VoiceRenderingBenchmarkFixture()
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "diagnostic-export") {
                    DiagnosticExportFixture()
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "settled-markdown") {
                    SettledMarkdownBenchmarkFixture()
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "streaming-markdown") {
                    SettledMarkdownBenchmarkFixture(streaming = true)
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "saved-combined") {
                    SavedCombinedDocumentFixture(intent.getIntExtra("profiles", 10), intent.getIntExtra("characters", 100_000))
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "combined") {
                    FiveProfileStreamingFixture()
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "interactive-answer") {
                    val raw = """{"version":1,"type":"bars","title":"Sample runs","columns":["Run","Seconds"],"rows":[["Cold","12"],["Warm","2"]]}"""
                    val fence = "`".repeat(3)
                    dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatMarkdown(content = "$fence" + "gpt-ui\n$raw\n$fence")
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "logs") {
                    AppLogBenchmarkFixture()
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "gateway-reconnect") {
                    GatewayReconnectBenchmarkFixture()
                    return@MaterialTheme
                }
                if (intent.getStringExtra("screen") == "settings") {
                    var search by remember { mutableStateOf("") }
                    LazyColumn(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("benchmark_settings")) {
                        item { SettingsDiscoveryPanel(search, { search = it }, SettingsSearchRegistry.entries, {}, Modifier.padding(16.dp)) }
                    }
                    return@MaterialTheme
                }
                var chunks by remember { mutableIntStateOf(1) }
                var input by remember { mutableStateOf("") }
                var serviceRaceDone by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    if (intent.getBooleanExtra("serviceRace", false)) {
                        repeat(20) {
                            AgentRunForegroundService.start(this@ChatBenchmarkActivity)
                            startService(Intent(this@ChatBenchmarkActivity, AgentRunForegroundService::class.java).setAction(AgentRunForegroundService.ACTION_CANCEL_ALL))
                            delay(30)
                            AgentRunForegroundService.start(this@ChatBenchmarkActivity)
                            delay(30)
                        }
                        delay(1000)
                        serviceRaceDone = true
                    }
                }
                val state = rememberLazyListState(initialFirstVisibleItemIndex = if (streaming) 999 else 0)
                LaunchedEffect(streaming) {
                    if (streaming) {
                        repeat(160) {
                            delay(25)
                            chunks++
                        }
                    }
                }
                Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    LazyColumn(state = state, modifier = Modifier.weight(1f).fillMaxWidth().testTag("benchmark_chat")) {
                        items(1000, key = { it }) { index ->
                            if (index % 2 == 0) {
                                Text("Question $index: explain this Kotlin example.")
                            } else {
                                OpponentChatBubble(canRetry = true, isLoading = streaming && index == 999, text = if (index == 999 && streaming) "Observed streaming text. ".repeat(chunks) else "## Answer $index\nA measured fixture with **formatting**, [a reference](https://example.com), and code.\n```kotlin\nval answer = 42\n```", contentIdentity = index)
                            }
                        }
                    }
                    OutlinedTextField(input, { input = it }, modifier = Modifier.fillMaxWidth().testTag("benchmark_input"), singleLine = true)
                    if (serviceRaceDone) Text("Startup race completed", Modifier.testTag("benchmark_service_done"))
                    ChatFollower(rememberChatViewportAnchor(state), if (streaming) GitHubScrollMode.FOLLOW_BOTTOM else GitHubScrollMode.USER_HISTORY)
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun FiveProfileStreamingFixture() {
    val texts = remember { androidx.compose.runtime.mutableStateListOf("", "", "", "", "") }
    val ids = remember { (1..5).map { "profile-$it" } }
    var selected by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    repeat(5) { profile ->
        LaunchedEffect(profile) {
            repeat(120) { index ->
                delay(35L + profile)
                texts[profile] += "Profile ${profile + 1} evidence chunk ${index + 1}. "
            }
        }
    }
    Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        LazyColumn(Modifier.weight(1f).testTag("benchmark_combined_streams")) {
            items(5) { index ->
                OpponentChatBubble(canRetry = false, isLoading = true, text = texts[index], contentIdentity = "combined-fixture-$index")
            }
        }
        OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().testTag("benchmark_input"))
        dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatProfileDock(
            ids, ids.associateWith { it }, selected, emptySet(), ids.toSet(), true, true,
            onSelect = { selected = it }, onPause = {}
        )
    }
}
