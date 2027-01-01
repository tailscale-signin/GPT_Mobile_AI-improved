package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityTarget
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.workspace.AssistDestination
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistItem
import dev.chungjungsoo.gptmobile.data.workspace.AssistOptions
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistProfileResolver
import dev.chungjungsoo.gptmobile.data.workspace.AssistSports
import dev.chungjungsoo.gptmobile.data.workspace.AssistStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistTask
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightEvent
import dev.chungjungsoo.gptmobile.data.workspace.addTeam
import dev.chungjungsoo.gptmobile.data.workspace.assistProviders
import dev.chungjungsoo.gptmobile.data.workspace.permitsAssist
import dev.chungjungsoo.gptmobile.data.workspace.suggestedTopics
import dev.chungjungsoo.gptmobile.data.workspace.visible
import dev.chungjungsoo.gptmobile.data.workspace.withPreferences
import dev.chungjungsoo.gptmobile.data.workspace.withoutForgottenSources
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class VirtualAssistViewModel @Inject constructor(
    private val store: AssistStore,
    private val privacy: PrivacyModeStore,
    private val settings: SettingRepository,
    private val memory: FactVaultRepository,
    private val updates: AssistFeedStore,
    availability: GatewayAvailabilityRepository? = null,
    private val projectSource: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.workspace.AssistProjects>? = null,
    private val resolver: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver>? = null
) : ViewModel() {
    val options = store.options
    val checking = updates.checking
    val feedReady = updates.loaded
    val privateMode = privacy.state.map { it.enabled }.stateIn(viewModelScope, SharingStarted.Eagerly, privacy.snapshot().enabled)
    val memoryReady = memory.state.map { it.permitsAssist() }.stateIn(viewModelScope, SharingStarted.Eagerly, memory.state.value.permitsAssist())
    val locationAllowed = settings.observeFeatureSettings().map {
        it.deviceLocationTool && it.isToolPluginEnabled(ToolPluginId.DEVICE_LOCATION)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val feed = combine(updates.state, privacy.state, options, memory.state) { snapshot, protection, config, facts ->
        if (protection.enabled || !config.enabled) {
            AssistFeedState(configured = snapshot.configured)
        } else {
            snapshot.visible(System.currentTimeMillis(), facts)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AssistFeedState())

    val items = store.items.combine(privacy.state) { tasks, policy -> if (policy.enabled) emptyList() else tasks }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    internal val vault = memory.state
    internal val savedProfiles = settings.observePlatformV2s().shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000, 0), replay = 1)
    internal val features = settings.observeFeatureSettings().shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000, 0), replay = 1)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val connections = combine(savedProfiles, features) { profiles, current ->
        profiles.mapNotNull { profile ->
            val observation = AssistProfileResolver.gatewayProbeKey(profile, profiles, current) ?: return@mapNotNull null
            GatewayAvailabilityTarget(observation, profile.uid, profile.name, profile.model, profile.engineeringConfig(), engineeringBinding = false)
        }
    }.distinctUntilChanged().flatMapLatest { targets -> availability?.observe(targets) ?: flowOf(emptyMap()) }

    val profiles = savedProfiles.map { list ->
        list.filter { AssistProfileResolver.issue(it, list) == null }
    }

    internal val projects by lazy { projectSource?.get() }
    internal var watchStatus by mutableStateOf("")
        private set

    internal fun watch(repo: dev.chungjungsoo.gptmobile.data.workspace.AssistRepo, number: Long) = perform {
        if (!options.value.enabled || privacy.snapshot().enabled || !feed.value.preferences.githubUpdates || watchStatus == "Starting…") return@perform
        watchStatus = "Starting…"
        try {
            requireNotNull(projects).watch(repo, number)
            watchStatus = "GitHub watch started · Manage it in the original chat"
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            watchStatus = "Review the PR number and GitHub access in the original chat."
        }
    }

    internal val blocker = combine(savedProfiles, features, feed) { profiles, config, state ->
        AssistProfileResolver.checkBlocker(profiles, state.preferences, config)
    }.distinctUntilChanged()

    internal var providers by mutableStateOf<List<Pair<String, String>>?>(null)
        private set

    internal fun availableSearch(p: AssistPreferences) = perform {
        providers = null
        val config = settings.getFeatureSettings()
        val profile = AssistProfileResolver.resolve(settings.fetchPlatformV2s(), p, config, search = true)
        if (profile == null || p.profile.isEmpty() || privacy.snapshot().enabled || config.spendBudget.enforced) {
            error = "Select a reply profile with Web Search. Connected search is unavailable with spending limits."
            return@perform
        }
        val choices = resolver?.get()?.assistProviders(profile.uid).orEmpty()
        if (updates.state.value.preferences == p && !privacy.snapshot().enabled) {
            providers = choices.map { it.authorizationIdentity.orEmpty() to (it.connectionName ?: "Web Search") }
        }
    }

    internal fun chooseSearch(p: AssistPreferences, pin: String) {
        preferences { if (it == p) it.copy(searchConnection = pin) else it }
        providers = null
    }

    internal fun selectProfile(profile: PlatformV2) = preferences { AssistProfileResolver.select(it, profile) }

    internal fun stopBriefing() = preferences { it.copy(aiBriefingProfile = "", aiBriefingModel = "", aiBriefingRoute = "") }

    internal fun setSharing(profile: PlatformV2, shown: AssistPreferences, destination: AssistDestination, enable: Boolean) {
        if (!enable) {
            // Revoking an existing grant must also work while the profile or a plugin is unavailable.
            preferences { it.copy(cloudMemory = false, gatewayMemory = false) }
        } else {
            approve(profile, shown, destination, briefing = false)
        }
    }

    internal fun approveBriefing(profile: PlatformV2, shown: AssistPreferences, destination: AssistDestination) =
        approve(profile, shown, destination, briefing = true)

    private fun approve(profile: PlatformV2, shown: AssistPreferences, destination: AssistDestination, briefing: Boolean) = perform {
        val policy = privacy.snapshot()
        if (policy.enabled || !options.value.enabled) return@perform
        val profiles = settings.fetchPlatformV2s()
        val features = settings.getFeatureSettings()
        val vault = if (briefing) null else memory.recallConsent()
        updates.edit(refresh = briefing) { state ->
            val current = state.preferences
            val reviewed = AssistProfileResolver.reviewStillCurrent(profile, shown, current, profiles, features, destination, briefing)
            val selected = AssistProfileResolver.select(current, profile)
            val updated = if (briefing) {
                selected.copy(aiBriefingProfile = profile.uid, aiBriefingModel = profile.model, aiBriefingRoute = selected.profileRevision)
            } else {
                selected.copy(gatewayMemory = destination == AssistDestination.GATEWAY, cloudMemory = destination == AssistDestination.REMOTE)
            }
            val permitted = if (briefing) {
                !features.spendBudget.enforced && dev.chungjungsoo.gptmobile.data.workspace.AssistPublicBriefing.enabled(profile, updated)
            } else {
                vault != null &&
                    vault.enabled &&
                    vault.settings.useInAssistant &&
                    vault.settings.recallEnabled &&
                    vault.settings.allowCloudRecall &&
                    destination != AssistDestination.PHONE &&
                    AssistProfileResolver.permitsMemory(profile, updated, features)
            }
            if (!reviewed || !permitted || policy != privacy.snapshot() || !options.value.enabled) {
                error = "Access or model changed. Review the selected AI profile and try again."
                state
            } else {
                state.withPreferences(updated)
            }
        }
    }

    val topics = combine(memory.state, privacy.state, feed) { snapshot, policy, current ->
        if (!current.preferences.learning || !snapshot.permitsAssist() || policy.enabled) {
            emptyList()
        } else {
            current.suggestedTopics(snapshot, System.currentTimeMillis())
        }
    }
    var adding by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    private var opening = false

    private fun perform(action: suspend () -> Unit) {
        viewModelScope.launch {
            error = ""
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Could not save this change. Check storage or remove an older task or follow."
            }
        }
    }

    init {
        if (options.value.enabled) {
            perform {
                updates.restore()
                store.reconcile()
                if (!privacy.snapshot().enabled) memory.load()
            }
        }
    }

    internal suspend fun recordVoiceEvent(item: AssistHighlight, event: VoiceHighlightEvent): Boolean {
        if (privacy.snapshot().enabled || !options.value.enabled) return false
        return try {
            updates.voiceEvent(item, event, memory.state)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Could not update voice highlights. Check storage and try again."
            false
        }
    }

    internal fun voiceEvent(item: AssistHighlight, event: VoiceHighlightEvent) = perform {
        recordVoiceEvent(item, event)
    }

    fun visit(item: AssistHighlight? = null) = perform {
        if (options.value.enabled && !privacy.snapshot().enabled) updates.visit(memory.state, item)
    }

    fun prepareSetup() = perform {
        if (!options.value.enabled && !privacy.snapshot().enabled) {
            updates.restore()
            memory.load()
        }
    }

    fun configure(value: AssistOptions) = perform {
        val starting = !options.value.enabled && value.enabled
        updates.configure(value)
        if (starting && !privacy.snapshot().enabled) memory.load()
    }

    fun enable(preferences: AssistPreferences, topic: String = "", hours: Int = 24, unmetered: Boolean = true) = perform {
        if (privacy.snapshot().enabled) return@perform
        updates.edit {
            val configured = it.withPreferences(preferences)
            if (topic.isBlank() || !preferences.publicChecks) configured else configured.addTopic(topic.trim(), hours)
        }
        updates.configure(options.value.copy(enabled = true, unmetered = unmetered))
        if (!privacy.snapshot().enabled) memory.load()
    }

    fun preferences(update: (AssistPreferences) -> AssistPreferences) = perform {
        val previous = updates.state.value.preferences
        updates.edit { it.withPreferences(update(it.preferences)) }
        val current = updates.state.value.preferences
        if ((!previous.voiceHighlights && current.voiceHighlights && current.publicChecks) ||
            previous.nearby != current.nearby ||
            previous.area != current.area ||
            previous.deals != current.deals ||
            previous.stores != current.stores ||
            previous.profile != current.profile ||
            previous.profileModel != current.profileModel ||
            previous.profileRevision != current.profileRevision ||
            previous.publicChecks != current.publicChecks ||
            previous.searchConnection != current.searchConnection ||
            previous.aiBriefingRoute != current.aiBriefingRoute ||
            previous.autoTeams != current.autoTeams ||
            previous.autoTopics != current.autoTopics ||
            previous.expandedTopics != current.expandedTopics
        ) {
            updates.edit(refresh = true) { it }
        }
    }

    fun startTeam(query: String) = perform {
        if (privacy.snapshot().enabled) {
            error = "Turn off Privacy Mode to follow a team."
            return@perform
        }
        val team = AssistSports.byName(query.trim()) ?: AssistSports.detect(query.trim())
        if (team == null) {
            error = "Use the full team name. If the team is unavailable, follow its news as a public topic."
        } else {
            updates.edit(refresh = true) { it.withoutForgottenSources(memory.state.value).addTeam(team, System.currentTimeMillis()) }
        }
    }

    private fun AssistFeedState.addTopic(label: String, hours: Int): AssistFeedState {
        require(label.length in 1..100 && hours in setOf(6, 24, 168))
        if (follows.any { it.name.equals(label, true) }) {
            error = "Already following this topic. Review the schedule in Following."
            return this
        }
        val follow = AssistFollow(UUID.randomUUID().toString(), label, System.currentTimeMillis(), pinned = true, team = false, intervalHours = hours)
        return copy(follows = follows + follow, muted = muted - label)
    }

    fun followTopic(name: String, hours: Int = 168) = perform {
        if (privacy.snapshot().enabled) return@perform
        updates.edit(refresh = true) { it.withoutForgottenSources(memory.state.value).addTopic(name.trim(), hours) }
    }

    fun frequency(id: String, hours: Int) = change(id) {
        if (it.team || it.learned || hours !in setOf(6, 24, 168)) it else it.copy(intervalHours = hours, scheduledAt = 0)
    }

    private fun change(id: String, update: (AssistFollow) -> AssistFollow) = perform {
        updates.edit(refresh = true) { state ->
            val current = state.withoutForgottenSources(memory.state.value)
            current.copy(follows = current.follows.map { if (it.id == id) update(it) else it })
        }
    }

    fun snoozeFollow(id: String, until: Long) = change(id) { it.copy(snoozedUntil = until.coerceAtLeast(0L)) }
    fun pauseFollow(id: String) = change(id) { it.copy(paused = !it.paused) }
    fun keepFollowing(id: String) = change(id) { it.copy(pinned = true, paused = false, sourceChat = 0, sourceMessage = 0) }
    fun removeFollow(id: String) = forget(id, false)
    fun muteFollow(id: String) = forget(id, true)

    private fun forget(id: String, mute: Boolean) = perform {
        updates.edit { state ->
            val name = state.follows.find { it.id == id }?.name
            state.copy(
                follows = state.follows.filterNot { it.id == id },
                highlights = state.highlights.filterNot { it.followId == id },
                muted = if (mute && name != null) (state.muted + name).distinct() else state.muted
            )
        }
    }

    fun muteTopic(name: String) = perform { updates.edit { it.copy(muted = (it.muted + name).distinct()) } }
    fun unmute(name: String) = perform { updates.edit { it.copy(muted = it.muted - name) } }

    fun clearLearned() = perform {
        updates.edit { state ->
            val remove = state.follows.filter { it.learned }.map { it.id }.toSet()
            state.copy(
                follows = state.follows.filterNot { it.learned }.map { it.copy(interest = emptyList()) },
                highlights = state.highlights.filterNot { it.followId in remove },
                clearedAt = System.currentTimeMillis()
            )
        }
    }

    fun dismissHighlight(id: String) = perform { updates.edit { it.copy(dismissed = it.dismissed + id) } }
    fun restoreHighlights() = perform { updates.edit { it.copy(dismissed = emptyList()) } }
    fun refreshFeed() = perform { updates.requestRefresh() }
    fun checkSource(id: String) = perform { updates.requestRefresh(id) }
    fun cancelRefresh() = perform { updates.cancelCheck() }
    fun reconcile() = perform {
        if (!privacy.snapshot().enabled && options.value.enabled) updates.restore()
    }

    fun bookmark(item: AssistHighlight) = perform {
        if (!options.value.enabled || privacy.snapshot().enabled) return@perform
        updates.edit { state ->
            val key = item.deliveryKey
            if (item !in state.visible(System.currentTimeMillis(), memory.state.value).highlights || privacy.snapshot().enabled) {
                state
            } else {
                state.copy(bookmarks = if (key in state.bookmarks) state.bookmarks - key else state.bookmarks + key)
            }
        }
    }

    /** Use only an opaque delivery ID from the intent. A dismissed, expired or
     * revoked highlight cannot authorize a chat, even after a process restart. */
    suspend fun openNotification(delivery: String): Int? {
        if (!options.value.enabled || !options.value.notifications || privacy.snapshot().enabled) return null
        return try {
            val state = updates.read().second
            val item = state.highlights.singleOrNull { it.deliveryId.isNotBlank() && it.deliveryId == delivery } ?: return null
            resolve(item)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun resolve(item: AssistHighlight): Int? {
        val policy = privacy.snapshot()
        if (policy.enabled || !options.value.enabled) return null
        val state = updates.read().second
        val follow = state.follows.singleOrNull { it.id == item.followId }
        if (follow?.learned == true) {
            memory.load()
            if (!updates.validSource(follow, memory)) return null
        }
        val selection = AssistProfileResolver.replySelection(item, state.preferences)
        val profile = AssistProfileResolver.resolve(settings.fetchPlatformV2s(), selection, settings.getFeatureSettings()) ?: return null
        if (policy != privacy.snapshot()) return null
        return updates.ask(item, profile, memory.state)
    }

    fun ask(item: AssistHighlight, open: (Int) -> Unit) {
        if (opening) return
        opening = true
        perform {
            try {
                val chat = resolve(item)
                if (chat == null) {
                    error = "Check the original reply profile and update permissions in Virtual Assist."
                } else {
                    open(chat)
                }
            } finally {
                opening = false
            }
        }
    }

    internal fun reassign(item: AssistItem, profile: PlatformV2) = perform {
        val revision = CapturedProviderAuthority.routeRevision(profile)
        if (privacy.snapshot().enabled || AssistProfileResolver.taskProfile(settings.fetchPlatformV2s(), profile.uid, revision) == null) {
            error = "Review the AI profile and model before updating this task."
            return@perform
        }
        store.change(item.id) { current ->
            if (current != item.task || current.completed || current.homeOnly || current.routineDay != 0) {
                current
            } else {
                current.copy(profile = profile.uid, profileRevision = revision, paused = true, status = "Profile updated · Resume to continue")
            }
        }
    }

    fun add(text: String, task: AssistTask, saved: () -> Unit) {
        if (adding) return
        adding = true
        perform {
            try {
                if (privacy.snapshot().enabled) {
                    error = "Turn off Privacy Mode to schedule Virtual Assist."
                } else if (task.profileRevision.isEmpty() || AssistProfileResolver.taskProfile(settings.fetchPlatformV2s(), task.profile, task.profileRevision) == null) {
                    error = "The selected AI profile or model changed. Review the task and try again."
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
