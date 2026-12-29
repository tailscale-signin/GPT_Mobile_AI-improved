package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.knowledge.ProjectWorkspaceRepository
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedback
import dev.chungjungsoo.gptmobile.data.workspace.AssistHabit
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistItem
import dev.chungjungsoo.gptmobile.data.workspace.AssistPatternEvent
import dev.chungjungsoo.gptmobile.data.workspace.AssistPersonalizationPolicy
import dev.chungjungsoo.gptmobile.data.workspace.AssistStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistStyle
import dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionStore
import dev.chungjungsoo.gptmobile.data.workspace.allowsReplyPatterns
import dev.chungjungsoo.gptmobile.data.workspace.assistConnected
import dev.chungjungsoo.gptmobile.data.workspace.assistRoutineActive
import dev.chungjungsoo.gptmobile.data.workspace.tuneStory
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class AssistPersonalizationViewModel @Inject constructor(
    private val memory: FactVaultRepository,
    private val updates: AssistFeedStore,
    private val store: AssistStore,
    private val privacy: PrivacyModeStore,
    private val workspaces: ProjectWorkspaceRepository,
    internal val predictions: ReplyPredictionStore
) : ViewModel() {
    private val visible = SharingStarted.WhileSubscribed(0, 0)
    val projects = workspaces.projects.stateIn(viewModelScope, visible, emptyList())

    // This-chat-only permission can expose these switches, never another conversation's facts.
    internal val replyPermissions = combine(memory.state, store.options, privacy.state) { facts, options, policy ->
        if (policy.enabled || !options.enabled || !facts.allowsReplyPatterns()) {
            FactVaultSnapshot()
        } else {
            FactVaultSnapshot(enabled = true, settings = facts.settings)
        }
    }.stateIn(viewModelScope, visible, FactVaultSnapshot())

    val snapshot = combine(memory.state, store.options, privacy.state) { facts, options, policy ->
        if (policy.enabled || !options.enabled || !facts.assistConnected()) FactVaultSnapshot() else facts
    }.stateIn(viewModelScope, visible, FactVaultSnapshot())

    @OptIn(ExperimentalCoroutinesApi::class)
    val events = combine(snapshot, updates.state) { facts, feed ->
        facts.enabled && feed.preferences.learning && feed.patterns.isNotEmpty()
    }.mapLatest { available ->
        if (available) {
            try {
                updates.verifiedPatterns(memory)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
    }.stateIn(viewModelScope, visible, emptyList())

    var activeProject by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            snapshot.collect { if (!it.enabled) activeProject = null }
        }
    }

    private fun change(connected: Boolean = true, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        viewModelScope.launch {
            try {
                check(store.options.value.enabled && !privacy.snapshot().enabled)
                if (connected) check(memory.state.value.assistConnected())
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notice = "Couldn’t apply this change. Check Memory permissions and review the latest details."
            } finally {
                busy = false
            }
        }
    }

    internal fun setPrediction(value: Boolean) = change(false) { predictions.setEnabled(value) }
    internal fun setWordingLearning(value: Boolean) = change(false) { predictions.setLearning(value) }
    internal fun clearWording() = change(false) { predictions.clear() }
    internal fun forgetWording(id: Int) = change(false) { predictions.forget(id) }
    internal fun rememberWording(id: Int) = change { check(predictions.remember(id)) }

    internal fun dismiss(key: String) = change {
        updates.edit { it.copy(declinedPatterns = it.declinedPatterns + key) }
    }

    internal fun selectInterest(value: String) = change {
        updates.edit { it.copy(preferredInterest = value.take(100)) }
    }

    internal fun feedback(item: AssistHighlight, action: AssistFeedback, onClose: () -> Unit) = change(false) {
        updates.edit { it.tuneStory(item, action) }
        onClose()
    }

    internal fun resetFeedback() = change(false) {
        updates.edit { feed ->
            feed.copy(
                follows = feed.follows.map { it.copy(boosted = false, snoozedUntil = 0L) },
                preferredInterest = ""
            )
        }
    }

    internal fun selectProject(id: String?) {
        activeProject = id?.takeIf { snapshot.value.enabled && projects.value.any { p -> p.id == id } }
    }

    internal fun resume(projectId: String, open: (Int) -> Unit) = change {
        check(projectId == activeProject && updates.state.value.preferences.projectContinuity)
        val project = projects.value.single { it.id == projectId }
        val chat = workspaces.chats().filterNot { it.privacyModeEnabled || it.privacyModeLocked || it.isArchived || it.parentChatId != null }
            .sortedByDescending { it.updatedAt }.firstOrNull { memory.scopeForChat(it.id).key == "project:$projectId" }
        if (chat == null && project.defaultProfileUid.isNullOrBlank()) {
            notice = "Set a default profile in this project before creating its first conversation."
            return@change
        }
        val target = chat?.id ?: workspaces.createChat(project)
        check(activeProject == projectId && !privacy.snapshot().enabled && memory.scopeForChat(target).key == "project:$projectId")
        activeProject = null
        open(target)
    }

    internal fun saveStyle(choice: AssistStyle, scope: String, phoneOnly: Boolean, sources: List<AssistPatternEvent> = emptyList()) = change {
        require(scope == "personal" || projects.value.any { "project:${it.id}" == scope })
        if (sources.isNotEmpty()) {
            val current = AssistPersonalizationPolicy.proposals(updates.verifiedPatterns(memory), updates.state.value.declinedPatterns)
            check(current.any { it.style == choice && it.sources == sources })
        }
        val matches = memory.state.value.facts.filter { fact ->
            val prior = AssistPersonalizationPolicy.style(fact)
            fact.scope == scope &&
                fact.supersededBy == null &&
                prior != null &&
                prior.question == choice.question &&
                prior.format.dimension == choice.format.dimension
        }
        require(matches.size <= 1)
        val previous = matches.singleOrNull()
        memory.saveManual(choice.text, previous?.id, scope, previous?.revision, phoneOnly, AssistPersonalizationPolicy.STYLE)
        if (previous?.enabled == false) memory.setFactEnabled(previous.id, true)
        notice = "Preference saved. A direct request still takes priority."
    }

    internal fun removeStyle(fact: VaultFact) = change {
        check(fact.memoryType == AssistPersonalizationPolicy.STYLE)
        memory.deleteFact(fact.id, expectedRevision = fact.revision)
    }

    internal fun schedule(habit: AssistHabit, minute: Int) = change {
        require(minute in 0..1439)
        val latest = updates.state.value
        val eligible = AssistPersonalizationPolicy.habits(updates.verifiedPatterns(memory), latest.declinedPatterns, System.currentTimeMillis(), ZoneId.systemDefault())
        check(latest.preferences.suggestRoutines && eligible.any { it.key == habit.key && it.sources == habit.sources })
        fun find() = memory.state.value.facts.singleOrNull {
            it.scope == "personal" && it.memoryType == AssistPersonalizationPolicy.ROUTINE && it.fact.target.name == habit.text
        }
        val old = find()
        if (old == null) memory.saveManual(habit.text, scope = "personal", memoryType = AssistPersonalizationPolicy.ROUTINE, localOnly = true)
        val record = checkNotNull(find())
        check(memory.state.value.assistRoutineActive(record.id) && !privacy.snapshot().enabled)
        store.addRoutine("Weekly routine", latest.preferences.profile, habit.weekday, minute, record.id)
        updates.edit { it.copy(declinedPatterns = it.declinedPatterns + habit.key) }
        notice = "Weekly routine scheduled on Home."
    }

    internal fun reschedule(item: AssistItem, minute: Int) = change {
        require(memory.state.value.assistRoutineActive(item.task.routineMemoryId))
        store.rescheduleRoutine(item.id, item.task.routineDay, minute)
        notice = "Weekly time updated."
    }

    internal fun done(item: AssistItem) = change { store.completeRoutine(item.id) }
    internal fun snooze(item: AssistItem) = change { store.snoozeRoutine(item.id) }
    internal fun stop(item: AssistItem) = change(false) {
        store.change(item.id) { null }
        val record = memory.state.value.facts.singleOrNull { it.id == item.task.routineMemoryId && it.memoryType == AssistPersonalizationPolicy.ROUTINE }
        if (record != null && record.enabled) memory.setFactEnabled(record.id, false)
        notice = "Routine stopped."
    }
}
