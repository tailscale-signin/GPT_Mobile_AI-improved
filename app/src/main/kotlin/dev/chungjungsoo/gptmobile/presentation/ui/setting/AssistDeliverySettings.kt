package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.workspace.AssistOptions
import dev.chungjungsoo.gptmobile.data.workspace.AssistProfileResolver
import dev.chungjungsoo.gptmobile.data.workspace.AssistPublicChecks
import dev.chungjungsoo.gptmobile.data.workspace.AssistTask
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AssistDelivery(vm: VirtualAssistViewModel, options: AssistOptions) {
    val context = LocalContext.current
    var blocked by rememberSaveable { mutableStateOf(false) }
    fun notifications(allow: Boolean) {
        val available = allow && NotificationManagerCompat.from(context).areNotificationsEnabled()
        blocked = allow && !available
        if (vm.options.value.enabled) vm.configure(vm.options.value.copy(notifications = available))
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) {
            notifications(true)
        } else {
            blocked = true
            vm.configure(vm.options.value.copy(notifications = false))
        }
    }
    AssistGroup("Delivery") {
        AssistToggle("Android notifications", "One daily update alert plus reminders. Topic details stay private.", options.notifications) { checked ->
            if (checked && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else notifications(checked)
        }
        AssistToggle("Quiet hours", "Silence alerts from 9 pm to 8 am", options.quiet) { vm.configure(options.copy(quiet = it)) }
        AssistToggle("Unmetered networks only", "Wait before checking public sources", options.unmetered) { vm.configure(options.copy(unmetered = it)) }
    }
    if (blocked || options.notifications && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
        AssistNote("Android notifications are blocked. You can still see highlights on Home.")
    }
    AssistNote("AI profile & model is on the main Virtual Assistant page. Existing tasks keep their own profile.")
    AssistNote("Android may delay checks to conserve battery. Privacy Mode pauses tasks.")
}

internal enum class AssistTaskType(val label: String) {
    REMINDER("Reminder"),
    ONCE("Follow-up"),
    REPEAT("Follow topic")
}

internal fun assistSchedule(type: AssistTaskType, profile: String, minutes: String, cadence: Long, now: Long): AssistTask? {
    if (profile.isBlank()) return null
    if (type == AssistTaskType.REPEAT) {
        if (cadence !in setOf(6L, 24L, 168L)) return null
        return AssistTask(profile, now, cadence, search = true)
    }
    val delay = minutes.toLongOrNull()?.takeIf { it in 0L..525600L } ?: return null
    return AssistTask(profile, now + delay * 60_000L, search = type == AssistTaskType.ONCE)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AssistTasks(vm: VirtualAssistViewModel, preferredProfile: String) {
    val saved by vm.items.collectAsStateWithLifecycle()
    val items = saved.filter { it.task.routineDay == 0 }
    val feed by vm.feed.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle(emptyList())
    val suggestions by vm.topics.collectAsStateWithLifecycle(emptyList())
    var profile by rememberSaveable(preferredProfile) { mutableStateOf(preferredProfile) }
    val current = if (profile.isBlank()) profiles.firstOrNull() else profiles.firstOrNull { it.uid == profile }
    var kind by rememberSaveable { mutableStateOf(AssistTaskType.REMINDER) }
    var draft by remember(kind) { mutableStateOf("") }
    var minutes by rememberSaveable(kind) { mutableStateOf("60") }
    var cadence by rememberSaveable { mutableStateOf(24L) }
    var friday by rememberSaveable(kind) { mutableStateOf(false) }
    val fridayAt = remember(kind, friday) {
        dev.chungjungsoo.gptmobile.data.workspace.AssistSchedule.next(5, 9 * 60, System.currentTimeMillis())
    }
    val search = kind != AssistTaskType.REMINDER
    AssistGroup("Add a task") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChoices(AssistTaskType.entries.map { it to it.label }, kind) { kind = it }
            if (search && suggestions.isNotEmpty()) {
                AssistNote("Suggested from Memory · Review before adding")
                AssistChoices(suggestions.map { it to it }, draft) { draft = it.take(240) }
            }
            OutlinedTextField(
                draft,
                { draft = it.take(240) },
                Modifier.fillMaxWidth(),
                label = { Text(if (search) "Public search topic" else "Remind me to…") }
            )
            if (kind == AssistTaskType.REPEAT) {
                AssistNote("Check now, then repeat")
                AssistChoices(listOf(6L to "6 hours", 24L to "Daily", 168L to "Weekly"), cadence) { cadence = it }
            } else {
                OutlinedTextField(
                    if (friday) "" else minutes,
                    {
                        friday = false
                        minutes = it.filter(Char::isDigit).take(6)
                    },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(if (friday) "Change delay in minutes" else "In how many minutes?") }
                )
                AssistChoices(listOf("15" to "15 min", "60" to "1 hour", "1440" to "Tomorrow", "friday" to "Friday 9 AM"), if (friday) "friday" else minutes) {
                    friday = it == "friday"
                    minutes = if (friday) "0" else it
                }
                val due = if (friday) fridayAt else assistSchedule(kind, "preview", minutes, cadence, System.currentTimeMillis())?.due
                if (due != null) AssistNote("Local delivery · ${AssistPublicChecks.date(due)}")
            }
            if (search) {
                if (draft.isNotBlank()) {
                    if (friday) {
                        AssistNote("Web Search · “${AssistPublicChecks.taskQuery(draft)}” · Once")
                    } else {
                        AssistNote(AssistPublicChecks.taskPreview(draft, if (kind == AssistTaskType.REPEAT) cadence else 0L, minutes))
                    }
                }
                AssistNote(if (feed.preferences.publicChecks) "Scheduled briefings arrive in chat. Repeated results continue in the same eligible conversation." else "Enable public checks in Virtual Assistant before scheduling a search.")
            }
            AssistNote("Android may delay delivery to save battery. Privacy Mode pauses tasks.")
            if (profiles.isEmpty()) {
                Text("Enable an AI profile first.")
            } else {
                AssistNote("Continue the chat with")
                AssistChoices(profiles.map { it.uid to "${it.name} · ${it.model}" }, current?.uid.orEmpty()) { profile = it }
                if (current == null) AssistNote("Your saved profile is unavailable. Choose another profile.")
                val uid = current?.uid.orEmpty()
                Button(
                    onClick = {
                        val task = assistSchedule(kind, uid, minutes, cadence, System.currentTimeMillis()) ?: return@Button
                        val submitted = draft
                        val revision = CapturedProviderAuthority.routeRevision(current ?: return@Button)
                        vm.add(submitted, task.copy(profileRevision = revision, due = if (friday) fridayAt else task.due)) { if (draft == submitted) draft = "" }
                    },
                    enabled = !vm.adding && draft.isNotBlank() && (!friday || fridayAt > System.currentTimeMillis()) && (!search || feed.preferences.publicChecks) && assistSchedule(kind, uid, minutes, cadence, 0L) != null,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (search) "Allow search and schedule" else "Set reminder") }
            }
        }
    }
    if (items.isNotEmpty()) {
        AssistGroup("Your tasks") {
            items.forEachIndexed { index, item ->
                key(item.id) {
                    val task = item.task
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.text, style = MaterialTheme.typography.titleMedium)
                        val status = if (task.paused || task.completed) {
                            task.status
                        } else {
                            task.status + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.due))
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall)
                        val assigned = AssistProfileResolver.taskProfile(profiles, task.profile, task.profileRevision)
                        val needsProfile = !task.homeOnly && !task.completed && assigned == null
                        if (task.homeOnly) {
                            AssistNote("Home only · No notification or chat")
                        } else if (needsProfile) {
                            AssistNote("Profile or model unavailable. Choose a replacement above. You can resume after reviewing the change.")
                            if (current != null) {
                                TextButton(onClick = { vm.reassign(item, current) }) { Text("Use ${current.name} · ${current.model}") }
                            }
                        } else if (assigned != null) {
                            AssistNote("${assigned.name} · ${assigned.model}")
                        }
                        if (task.search && !task.completed) AssistNote("Web Search · “${AssistPublicChecks.taskQuery(item.text)}”")
                        FlowRow {
                            if (!task.completed && !needsProfile) TextButton(onClick = { vm.pause(item) }) { Text(if (task.paused) "Resume" else "Pause") }
                            if (!needsProfile && task.search && feed.preferences.publicChecks && !task.paused && !task.completed) TextButton(onClick = { vm.check(item) }) { Text("Check now") }
                            if (!needsProfile && !task.search) TextButton(onClick = { vm.snooze(item) }) { Text("Snooze 1h") }
                            TextButton(onClick = { vm.remove(item) }) { Text("Remove") }
                        }
                    }
                }
            }
        }
    }
}
