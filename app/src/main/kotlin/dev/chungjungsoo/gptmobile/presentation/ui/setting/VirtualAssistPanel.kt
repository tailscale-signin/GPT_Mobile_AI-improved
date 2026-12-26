package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.workspace.AssistItem
import dev.chungjungsoo.gptmobile.data.workspace.AssistOptions
import dev.chungjungsoo.gptmobile.data.workspace.AssistStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistTask
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class VirtualAssistViewModel @Inject constructor(
    private val store: AssistStore,
    private val privacy: PrivacyModeStore,
    settings: SettingRepository,
    memory: FactVaultRepository
) : ViewModel() {
    val options = store.options
    val items = store.items.combine(privacy.state) { tasks, policy -> if (policy.enabled) emptyList() else tasks }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val profiles = settings.observePlatformV2s().map { list -> list.filter { it.enabled }.map { it.uid to it.name } }
    val topics = memory.state.combine(privacy.state) { snapshot, policy ->
        if (!snapshot.enabled || !snapshot.settings.learnRecurringTopics || snapshot.settings.sameChatOnly || policy.enabled) {
            emptyList()
        } else {
            snapshot.topics.filter { it.scope == "personal" && it.messageKeys.size >= snapshot.settings.topicRepetitions }.sortedByDescending { it.lastSeenMillis }.map { it.label }.distinct().take(4)
        }
    }
    var adding by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set

    private fun perform(action: suspend () -> Unit) {
        viewModelScope.launch {
            error = ""
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Could not save this change. Check storage and remove old tasks if you have 40."
            }
        }
    }

    init {
        if (options.value.enabled) perform { store.reconcile() }
    }

    fun configure(value: AssistOptions) = perform { store.configure(value) }
    fun add(text: String, task: AssistTask, saved: () -> Unit) {
        if (adding) return
        adding = true
        perform {
            try {
                if (privacy.snapshot().enabled) {
                    error = "Turn off Privacy Mode to schedule Virtual Assist."
                } else {
                    store.add(text, task)
                    saved()
                }
            } finally {
                adding = false
            }
        }
    }
    fun dismiss(item: AssistItem) = perform { store.change(item.id) { if (it.chat == item.task.chat) it.copy(unread = false) else it } }
    fun remove(item: AssistItem) = perform { store.change(item.id) { null } }
    fun pause(item: AssistItem) = perform { store.change(item.id) { it.copy(paused = !it.paused, status = if (it.paused) "Scheduled" else "Paused") } }
    fun check(item: AssistItem) = perform { store.checkNow(item.id) }
    fun snooze(item: AssistItem) = perform { store.change(item.id) { it.copy(completed = false, paused = false, unread = false, due = System.currentTimeMillis() + 3600000L, status = "Snoozed") } }
}

@Composable
private fun AssistSwitch(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Switch(value, onChange, Modifier.semantics { contentDescription = title })
    }
}

@Composable
private fun <T> AssistChoices(options: List<Pair<T, String>>, selected: T, select: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) -> FilterChip(selected == value, { select(value) }, label = { Text(label) }) }
    }
}

@Composable
internal fun VirtualAssistPanel(vm: VirtualAssistViewModel = hiltViewModel()) {
    val settings by vm.options.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.configure(vm.options.value.copy(notifications = it)) }
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AssistSwitch("Virtual Assist", settings.enabled) { vm.configure(settings.copy(enabled = it)) }
            Text("Get reminders and short updates in Home. Only topics you choose are sent to public search. Your profile takes over when you reply.", style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (vm.error.isNotBlank()) Text(vm.error, color = MaterialTheme.colorScheme.error)
    if (!settings.enabled) return
    val items by vm.items.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle(emptyList())
    val suggestions by vm.topics.collectAsStateWithLifecycle(emptyList())
    var profile by remember { mutableStateOf("") }
    val current = profiles.firstOrNull { it.first == profile } ?: profiles.firstOrNull()
    var kind by remember { mutableStateOf("Reminder") }
    val search = kind != "Reminder"
    var draft by remember(kind) { mutableStateOf("") }
    var minutes by remember(kind) { mutableStateOf(if (kind == "Follow topic") "0" else "60") }
    var cadence by remember { mutableStateOf(24L) }
    AssistSwitch("Android notifications", settings.notifications) { checked ->
        if (checked && Build.VERSION.SDK_INT >= 33) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.configure(settings.copy(notifications = checked))
        }
    }
    if (settings.notifications) AssistSwitch("Quiet from 10 PM to 8 AM", settings.quiet) { vm.configure(settings.copy(quiet = it)) }
    AssistSwitch("Search on unmetered networks only", settings.unmetered) { vm.configure(settings.copy(unmetered = it)) }
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Add a task", style = MaterialTheme.typography.titleLarge)
            AssistChoices(listOf("Reminder", "Follow-up", "Follow topic").map { it to it }, kind) { kind = it }
            if (search && suggestions.isNotEmpty()) {
                Text("Suggested from Memory · Review before adding", style = MaterialTheme.typography.labelMedium)
                AssistChoices(suggestions.map { it to it }, draft) { draft = it.take(240) }
            }
            OutlinedTextField(draft, { draft = it.take(240) }, Modifier.fillMaxWidth(), label = { Text(if (search) "Public search topic" else "Remind me to…") })
            if (kind == "Follow topic") {
                Text("Check now and repeat", style = MaterialTheme.typography.labelLarge)
                AssistChoices(listOf(6L to "6 hours", 24L to "Daily", 168L to "Weekly"), cadence) { cadence = it }
            } else {
                OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("In how many minutes?") })
                AssistChoices(listOf("15" to "15 min", "60" to "1 hour", "1440" to "Tomorrow"), minutes) { minutes = it }
            }
            Text("Android may delay delivery to save battery. Privacy Mode pauses tasks.", style = MaterialTheme.typography.bodySmall)
            if (current == null) {
                Text("Enable an AI profile first.")
            } else {
                Text("Continue the chat with", style = MaterialTheme.typography.labelMedium)
                AssistChoices(profiles, current.first) { profile = it }
                Button(onClick = {
                    val submitted = draft
                    vm.add(submitted, AssistTask(current.first, System.currentTimeMillis() + minutes.toLong() * 60000L, if (kind == "Follow topic") cadence else 0L, search)) {
                        if (draft == submitted) draft = ""
                    }
                }, enabled = !vm.adding && draft.isNotBlank() && (minutes.toLongOrNull() ?: -1) in 0L..525600L) {
                    Text(if (search) "Allow search and schedule" else "Set reminder")
                }
            }
        }
    }
    if (items.isNotEmpty()) Text("Your tasks", style = MaterialTheme.typography.titleLarge)
    items.forEach { item ->
        val task = item.task
        Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(item.text, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (task.paused) {
                        task.status
                    } else if (task.completed) {
                        task.status
                    } else {
                        task.status + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.due))
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (!task.completed) TextButton(onClick = { vm.pause(item) }) { Text(if (task.paused) "Resume" else "Pause") }
                    if (task.search && !task.paused && !task.completed) TextButton(onClick = { vm.check(item) }) { Text("Check now") }
                    if (!task.search) TextButton(onClick = { vm.snooze(item) }) { Text("Snooze 1h") }
                    TextButton(onClick = { vm.remove(item) }) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
internal fun AssistBubble(open: (Int) -> Unit, vm: VirtualAssistViewModel = hiltViewModel()) {
    val options by vm.options.collectAsStateWithLifecycle()
    if (!options.enabled) return
    val items by vm.items.collectAsStateWithLifecycle()
    val item = items.firstOrNull { it.task.unread && it.task.chat != null }
    AnimatedVisibility(visible = item != null, enter = slideInVertically { it } + fadeIn()) {
        if (item != null) {
            Surface(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer, shadowElevation = 6.dp) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f).clickable {
                            item.task.chat?.let(open)
                            vm.dismiss(item)
                        }.padding(8.dp)
                    ) {
                        Text("Virtual Assist", style = MaterialTheme.typography.labelLarge)
                        Text(if (item.task.search) "Your briefing is ready  ›" else "Open your reminder  ›", style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(onClick = { vm.dismiss(item) }) { Text("Dismiss") }
                }
            }
        }
    }
}
