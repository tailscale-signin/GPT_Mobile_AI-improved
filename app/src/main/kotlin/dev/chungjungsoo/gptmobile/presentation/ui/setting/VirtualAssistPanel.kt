package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistOptions
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.eligible
import dev.chungjungsoo.gptmobile.data.workspace.recentQuestion
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistCalendar

private enum class AssistPage(val title: String) {
    MAIN("Virtual Assistant"),
    TOPICS("Topics you follow"),
    DATES("Greetings & dates"),
    NEARBY("Around you"),
    HOME("Home highlights"),
    VOICE("Voice highlights"),
    TASKS("Reminders & follow-ups"),
    DELIVERY("Delivery & alerts"),
    PRIVACY("Memory & privacy")
}

/** The shortcut, plugin list and Home all use the same saved preferences and navigation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VirtualAssistPanel(onBack: () -> Unit, vm: VirtualAssistViewModel = hiltViewModel()) {
    val options by vm.options.collectAsStateWithLifecycle()
    val privateMode by vm.privateMode.collectAsStateWithLifecycle()
    LaunchedEffect(vm, options.enabled, privateMode) {
        if (!options.enabled && !privateMode) vm.prepareSetup()
    }
    val ready by vm.feedReady.collectAsStateWithLifecycle()
    val feed by vm.feed.collectAsStateWithLifecycle()
    var page by rememberSaveable(options.enabled, privateMode) { mutableStateOf(AssistPage.MAIN) }
    val accessible = options.enabled && !privateMode && ready
    val active = if (accessible) page else AssistPage.MAIN
    val memoryReady by vm.memoryReady.collectAsStateWithLifecycle()
    LaunchedEffect(vm, accessible, memoryReady) {
        if (accessible && memoryReady) vm.visit()
    }
    val setup = ready && !options.enabled && !feed.configured && !privateMode
    fun back() {
        if (active == AssistPage.MAIN) onBack() else page = AssistPage.MAIN
    }
    BackHandler { back() }
    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("virtual_assist"),
        topBar = {
            TopAppBar(
                title = { Text(if (setup) "Set up Virtual Assistant" else active.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
                actions = {
                    if (accessible && active == AssistPage.MAIN) {
                        Switch(options.enabled, { vm.configure(options.copy(enabled = it)) }, Modifier.padding(end = 18.dp).testTag("assistant_enabled"))
                    }
                },
                navigationIcon = {
                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                }
            )
        }
    ) { padding ->
        key(active, options.enabled, privateMode) {
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (vm.error.isNotBlank()) {
                    Text(vm.error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
                when {
                    privateMode -> {
                        if (options.enabled) {
                            AssistBanner("Paused", "Privacy Mode is on", true) { vm.configure(options.copy(enabled = false)) }
                        } else {
                            AssistBanner("Assist is off", "Privacy Mode is on")
                        }
                        AssistNote("Learning, public checks and reminders are paused. Your topics and highlights stay hidden.")
                        AssistPrivacyControl()
                    }
                    !ready -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    setup -> AssistSetup(vm, onBack)
                    !options.enabled -> {
                        AssistBanner("Assist is off", "Resume saved preferences", false) { vm.configure(options.copy(enabled = it)) }
                        AssistNote("Your topics and tasks are paused. Enabling Virtual Assist will resume your saved choices and restore its Settings shortcut.")
                    }
                    else -> when (active) {
                        AssistPage.MAIN -> AssistOverview(vm, options, feed) { page = it }
                        AssistPage.TOPICS -> AssistTopics(vm, feed)
                        AssistPage.DATES -> AssistGreetingSettings(vm, feed.preferences)
                        AssistPage.NEARBY -> AssistNearby(vm, feed.preferences)
                        AssistPage.HOME -> AssistHomeOptions(vm, feed)
                        AssistPage.VOICE -> VoiceHighlightSettings(vm, feed, options)
                        AssistPage.TASKS -> AssistTasks(vm, feed.preferences.profile)
                        AssistPage.DELIVERY -> AssistDelivery(vm, options)
                        AssistPage.PRIVACY -> AssistMemory(vm, feed)
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistSetup(vm: VirtualAssistViewModel, cancel: () -> Unit) {
    val memoryReady by vm.memoryReady.collectAsStateWithLifecycle()
    val vault by vm.vault.collectAsStateWithLifecycle()
    val interestsReady = memoryReady && vault.settings.learnInterests
    var draft by remember { mutableStateOf(AssistPreferences(holidays = true)) }
    val profiles by vm.profiles.collectAsStateWithLifecycle(emptyList())
    var topic by remember { mutableStateOf("") }
    var hours by rememberSaveable { mutableStateOf(24) }
    var unmetered by rememberSaveable { mutableStateOf(true) }
    AssistBanner("Personalize Virtual Assist", "Get a short brief on Home, even when Voice Chat is off.")
    AssistGroup("Your first highlight") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedTextField(
                topic,
                { topic = it.take(80) },
                Modifier.fillMaxWidth(),
                label = { Text("Public topic (optional)") },
                placeholder = { Text("e.g. On-device inference") },
                singleLine = true
            )
            if (topic.isNotBlank()) {
                AssistCadence(hours) { hours = it }
                val now = System.currentTimeMillis()
                val source = dev.chungjungsoo.gptmobile.data.workspace.AssistFollow("preview", topic.trim(), now, pinned = true, team = false, intervalHours = hours)
                AssistNote(dev.chungjungsoo.gptmobile.data.workspace.AssistPublicChecks.preview(source, draft, now))
                AssistNote("This query goes to public search. Keep personal information out. Android may delay checks.")
                if (profiles.isEmpty()) {
                    AssistNote("Checks wait for a reply profile with Web Search.")
                } else {
                    AssistNote("Use this profile for search access and replies")
                    AssistChoices(profiles.map { it.uid to "${it.name} · ${it.model}" }, draft.profile) { uid ->
                        profiles.firstOrNull { it.uid == uid }?.let { draft = dev.chungjungsoo.gptmobile.data.workspace.AssistProfileResolver.select(draft, it) }
                    }
                    if (draft.profile.isBlank()) AssistNote("Select a profile before enabling this topic.")
                }
            } else {
                AssistNote("Leave blank for reminders and any optional updates you choose below.")
            }
        }
        AssistToggle("Unmetered only", "Wait for an unmetered connection such as Wi-Fi", unmetered) { unmetered = it }
    }
    AssistGroup("On your device") {
        AssistToggle("Time of day", "Follow the device clock", draft.greeting) { draft = draft.copy(greeting = it) }
        AssistToggle("Holiday greetings", "Christmas and New Year", draft.holidays) { draft = draft.copy(holidays = it) }
        AssistToggle("Learn from chats", "Rank interests from voice and text questions, searches and updates you open", draft.learning) { draft = draft.withLearning(it) }
    }
    AssistGroup("Optional public updates") {
        AssistToggle("Voice highlights", "Listen on Home after adding a topic or team. Alerts start silent.", draft.voiceHighlights) {
            draft = draft.voiceAlerts(it)
        }
        RecurringInterestSwitch(draft, interestsReady) { draft = draft.copy(autoTopics = it, expandedTopics = it) }
        AssistToggle(
            "Follow teams automatically",
            if (!draft.learning) {
                "Turn on Learn from chats first"
            } else if (!memoryReady) {
                ASSIST_MEMORY_HINT
            } else {
                "Check team names and leagues for the next three games and news"
            },
            draft.autoTeams && memoryReady,
            enabled = draft.learning && memoryReady
        ) { draft = draft.copy(autoTeams = it) }
        AssistToggle("Nearby openings", "Use the area you enter in public searches", draft.nearby) { draft = draft.copy(nearby = it, area = "") }
    }
    if (draft.learning && !interestsReady) AssistMemoryLink()
    if (draft.nearby) AssistAreaField(draft.area) { draft = draft.copy(area = it) }
    AssistNote("Private and temporary chats are excluded. Deals and notifications start off. You can change all of this later.")
    Button(
        onClick = { vm.enable(draft.forSetup(memoryReady, interestsReady), topic, hours, unmetered) },
        enabled = (!draft.nearby || validAssistArea(draft.area)) && (topic.isBlank() || profiles.isEmpty() || profiles.any { it.uid == draft.profile }),
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("assist_enable")
    ) { Text("Enable Virtual Assist") }
    TextButton(onClick = { vm.enable(AssistPreferences(publicChecks = false), unmetered = unmetered) }, modifier = Modifier.fillMaxWidth()) { Text("Reminders only · No public searches") }
    TextButton(onClick = cancel, modifier = Modifier.fillMaxWidth()) { Text("Leave off") }
}

@Composable
private fun AssistOverview(vm: VirtualAssistViewModel, options: AssistOptions, feed: AssistFeedState, navigate: (AssistPage) -> Unit) {
    val items by vm.items.collectAsStateWithLifecycle()
    val p = feed.preferences
    val memoryReady by vm.memoryReady.collectAsStateWithLifecycle()
    val vault by vm.vault.collectAsStateWithLifecycle()
    val activeCount = feed.follows.count {
        val ready = memoryReady && (it.team || vault.settings.learnInterests)
        it.eligible(p, System.currentTimeMillis()) && (!it.learned || ready)
    }
    val navigation = dev.chungjungsoo.gptmobile.presentation.common.LocalMemoryNavigation.current
    AssistSourceControls(vm, feed) { navigate(AssistPage.TOPICS) }
    AssistMemoryHeader(vm, p)
    AssistProfileDropdown(vm, p)
    AssistPersonalization(vm, feed) { navigation.source(it, null) }
    AssistIntelligence(vm, p)
    AssistGroup("Headlines & sources") {
        AssistBriefingControls(vm, p)
        val recent = feed.recentQuestion(System.currentTimeMillis())?.first
        val interests = when {
            recent != null -> "Recently discussed · ${recent.name}"
            activeCount > 0 -> "$activeCount active"
            else -> "Choose interests and teams"
        }
        AssistLink(Icons.Rounded.AutoAwesome, AssistPage.TOPICS.title, interests) { navigate(AssistPage.TOPICS) }
        AssistLink(
            Icons.Rounded.WbSunny,
            AssistPage.DATES.title,
            when {
                !p.greeting -> "Greeting off"
                p.stackedHome -> AssistCalendar.welcome(p, java.time.LocalDateTime.now()).title
                else -> AssistCalendar.greeting(p)
            }
        ) { navigate(AssistPage.DATES) }
        AssistLink(Icons.Rounded.LocationOn, AssistPage.NEARBY.title, if (p.nearby) p.area else "Neighbourhood off") { navigate(AssistPage.NEARBY) }
    }
    AssistGroup("Delivery & privacy") {
        AssistLink(
            Icons.Rounded.Tune,
            AssistPage.HOME.title,
            if (!p.showHighlights) {
                "Hidden"
            } else if (p.compact) {
                "Compact"
            } else {
                "Cards"
            }
        ) { navigate(AssistPage.HOME) }
        AssistLink(
            Icons.Rounded.VolumeUp,
            AssistPage.VOICE.title,
            when {
                !p.voiceHighlights -> "Off"
                !p.showHighlights -> "Home highlights are off"
                !p.voicePopups || !p.showBubbles -> "On demand in Today’s brief"
                else -> "Tap to listen · Up to ${p.voiceDailyLimit} a day"
            }
        ) { navigate(AssistPage.VOICE) }
        AssistLink(Icons.Rounded.Schedule, AssistPage.TASKS.title, "${items.count { !it.task.completed && !it.task.paused }} scheduled") { navigate(AssistPage.TASKS) }
        AssistLink(Icons.Rounded.Notifications, AssistPage.DELIVERY.title, if (options.notifications) "Notifications on" else "Home only") { navigate(AssistPage.DELIVERY) }
        AssistLink(Icons.Rounded.Security, AssistPage.PRIVACY.title, if (p.learning) "Learn from eligible chats" else "Learning off") { navigate(AssistPage.PRIVACY) }
    }
    AssistNote("Private and temporary chats are always excluded.")
    if (feed.status.isNotBlank()) AssistNote(feed.status)
}

@Composable
private fun AssistBanner(title: String, detail: String, checked: Boolean? = null, change: (Boolean) -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val interaction = if (checked == null) Modifier else Modifier.toggleable(checked, role = Role.Switch, onValueChange = change)
    Surface(shape = RoundedCornerShape(26.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Row(
            Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(colors.primary.copy(alpha = .18f), Color.Transparent)))
                .then(interaction).padding(horizontal = 16.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension * .43f
                    drawCircle(Brush.radialGradient(listOf(Color.White, colors.tertiary, colors.primary), center - Offset(r * .1f, r * .6f), r * 1.6f), radius = r)
                    rotate(-35f) {
                        for (scale in listOf(1.35f, 1.6f)) {
                            drawOval(
                                colors.onPrimaryContainer.copy(alpha = .42f),
                                topLeft = center - Offset(r * scale, r * .39f * scale),
                                size = Size(2f * r * scale, .78f * r * scale),
                                style = Stroke(1.dp.toPx())
                            )
                        }
                    }
                }
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(26.dp), tint = colors.onPrimary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(detail, style = MaterialTheme.typography.bodyMedium)
            }
            if (checked != null) Switch(checked, null)
        }
    }
}

@Composable
internal fun AssistNote(message: String) {
    Text(message, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AssistGroup(label: String, content: @Composable () -> Unit) {
    Text(label, Modifier.padding(start = 4.dp, top = 6.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) { content() }
    }
}

@Composable
private fun AssistLink(icon: ImageVector, title: String, subtitle: String, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 66.dp).clickable(role = Role.Button, onClick = open).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val colors = MaterialTheme.colorScheme
        val tint = when (icon) {
            Icons.Rounded.WbSunny, Icons.Rounded.Schedule -> colors.tertiary
            Icons.Rounded.LocationOn, Icons.Rounded.Security -> colors.secondary
            else -> colors.primary
        }
        Box(Modifier.size(38.dp).background(tint.copy(alpha = .12f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(21.dp), tint)
        }
        AssistRowText(title, subtitle, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
    }
}

@Composable
internal fun AssistToggle(title: String, detail: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).toggleable(checked, enabled, Role.Switch, onValueChange = change).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AssistRowText(title, detail, Modifier.weight(1f))
        Switch(checked, null, enabled = enabled)
    }
}

@Composable
private fun AssistRowText(title: String, detail: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun <T> AssistChoices(choices: List<Pair<T, String>>, selected: T, select: (T) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { (value, label) -> FilterChip(selected == value, { select(value) }, label = { Text(label) }) }
    }
}
