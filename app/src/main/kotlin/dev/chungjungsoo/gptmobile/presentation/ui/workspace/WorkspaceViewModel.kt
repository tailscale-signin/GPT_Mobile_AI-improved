package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.McpClientManager
import dev.chungjungsoo.gptmobile.data.agent.tool.McpInteractions
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.workspace.RecipeScheduler
import dev.chungjungsoo.gptmobile.data.workspace.RemoteTaskHandle
import dev.chungjungsoo.gptmobile.data.workspace.ResearchPin
import dev.chungjungsoo.gptmobile.data.workspace.TaskRecipe
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    val workspace: WorkspaceRepository,
    val queue: DurablePromptQueue,
    val coordinator: AgentRunCoordinator,
    val settings: SettingRepository,
    val benchmarks: BenchmarkStore,
    val interactions: McpInteractions,
    private val resolver: AgentToolResolver,
    private val mcp: McpClientManager,
    private val connections: ToolConnectionRepository,
    private val scheduler: RecipeScheduler,
    private val semanticMemory: dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory,
    private val researchSessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
) : ViewModel() {
    val inspectedRun = MutableStateFlow("")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val requestReceipts = inspectedRun.flatMapLatest { workspace.dao.observeRun(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val records = workspace.records.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val runs = workspace.database.agentRunDao().observeRecent(150).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val approvals = workspace.database.toolApprovalDao().attention().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    internal val spending = workspace.database.invocationDao().statistics()
        .map { rows -> rows to dev.chungjungsoo.gptmobile.data.accounting.reportedSpendSummary(rows) }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation>() to dev.chungjungsoo.gptmobile.data.accounting.ReportedSpendSummary(0, 0, null))
    val pending = workspace.database.pendingPromptDao().observePending().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val features = settings.observeFeatureSettings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings())
    val notice = MutableStateFlow<String?>(null)
    val profiles = MutableStateFlow<List<PlatformV2>>(emptyList())
    val chats = MutableStateFlow<List<dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2>>(emptyList())
    val comparison = MutableStateFlow<Pair<List<dev.chungjungsoo.gptmobile.data.database.entity.MessageV2>, List<dev.chungjungsoo.gptmobile.data.database.entity.MessageV2>>?>(null)
    fun compare(other: Int) = action {
        val selected = requireNotNull(chatId.value)
        comparison.value = workspace.database.messageDao().comparisonHistory(selected).asReversed() to workspace.database.messageDao().comparisonHistory(other).asReversed()
    }
    val chatId = MutableStateFlow<Int?>(null)

    private data class ArtifactRequest(
        val chatId: Int? = null,
        val cursor: dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageCursor = dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageCursor(),
        val history: List<dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageCursor> = emptyList(),
        val pageNumber: Int = 1,
        val generation: Long = 0
    )
    private val artifactRequest = MutableStateFlow(ArtifactRequest())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val artifactPage = combine(chatId, artifactRequest) { id, request ->
        if (id == request.chatId) request else ArtifactRequest(chatId = id, generation = request.generation)
    }.flatMapLatest { request ->
        val id = request.chatId
        if (id == null) {
            flowOf(dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState())
        } else {
            workspace.dao.observeArtifactAccess(id).flatMapLatest { allowed ->
                if (!allowed) {
                    flowOf(dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState(chatId = id, generation = request.generation))
                } else {
                    kotlinx.coroutines.flow.flow {
                        emit(dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState(chatId = id, generation = request.generation, pageNumber = request.pageNumber, loading = true))
                        try {
                            val room = workspace.database.chatRoomDao().getChatRoomsByIds(listOf(id)).singleOrNull()
                            require(room != null && !room.isTemporary && !room.privacyModeLocked) { "Artifact access changed" }
                            val cursor = request.cursor
                            val paging = dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPaging
                            val records = if (cursor.recordsFinished) emptyList() else workspace.dao.artifactRecordPage(id, cursor.records?.updatedAt, cursor.records?.id, paging.RECORD_PAGE + 1)
                            val messages = if (cursor.messagesFinished) emptyList() else workspace.dao.artifactMessagePage(id, cursor.messages?.createdAt, cursor.messages?.messageId, paging.MESSAGE_PAGE + 1)
                            val research = if (cursor.researchFinished) dev.chungjungsoo.gptmobile.data.research.ResearchArtifactPage() else researchSessions.artifactPage(id, cursor.research, paging.RESEARCH_PAGE)
                            val taskIds = research.entries.mapNotNull { it.taskMessageId }.distinct()
                            val knownTasks = if (taskIds.isEmpty()) emptySet() else workspace.dao.artifactTaskIds(id, taskIds).toSet()
                            val catalog = dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactWorkspace.project(
                                id,
                                records.take(paging.RECORD_PAGE),
                                messages.take(paging.MESSAGE_PAGE),
                                research.entries.map { dev.chungjungsoo.gptmobile.data.workspace.researchArtifactReference(it) },
                                knownTasks
                            )
                            val stillOwned = workspace.database.chatRoomDao().getChatRoomsByIds(listOf(id)).singleOrNull()
                            if (chatId.value != id || artifactRequest.value.generation != request.generation) return@flow
                            if (stillOwned == null || stillOwned.isTemporary || stillOwned.privacyModeLocked) {
                                emit(dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState(chatId = id, generation = request.generation))
                                return@flow
                            }
                            emit(
                                dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState(
                                    id,
                                    catalog,
                                    request.generation,
                                    request.pageNumber,
                                    request.history.isNotEmpty(),
                                    paging.next(cursor, records, messages, research.next)
                                )
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emit(dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState(chatId = id, generation = request.generation, pageNumber = request.pageNumber, hasPrevious = request.history.isNotEmpty(), error = "Saved references could not be loaded. Refresh to try again."))
                        }
                    }
                }
            }.flowOn(kotlinx.coroutines.Dispatchers.IO)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState())

    fun loadArtifacts() {
        artifactRequest.update { ArtifactRequest(chatId = chatId.value, generation = it.generation + 1) }
    }

    fun nextArtifactPage() {
        val page = artifactPage.value
        val next = page.next ?: return
        artifactRequest.update { request ->
            if (page.loading || page.chatId != chatId.value || request.chatId != page.chatId || request.generation != page.generation) {
                request
            } else {
                request.copy(
                    cursor = next,
                    history = (request.history + request.cursor).takeLast(dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPaging.HISTORY_LIMIT),
                    pageNumber = request.pageNumber + 1,
                    generation = request.generation + 1
                )
            }
        }
    }

    fun previousArtifactPage() {
        artifactRequest.update { request ->
            val previous = request.history.lastOrNull()
            if (previous == null || request.chatId != chatId.value) request else request.copy(cursor = previous, history = request.history.dropLast(1), pageNumber = (request.pageNumber - 1).coerceAtLeast(1), generation = request.generation + 1)
        }
    }

    /** Re-resolve the original owner before navigating; listing cannot grant execution or export. */
    fun openArtifact(reference: dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactReference, onChat: (Int) -> Unit) = action {
        val id = requireNotNull(chatId.value)
        require(id == reference.chatId) { "Choose the original conversation before opening this artifact." }
        val room = workspace.database.chatRoomDao().getChatRoomsByIds(listOf(id)).singleOrNull()
        require(room != null && !room.isTemporary && !room.privacyModeLocked) { "The original artifact owner is unavailable." }
        val current = when (reference.owner) {
            dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactOwner.WORKSPACE_RECORD -> workspace.dao.artifactRecord(id, reference.locator)?.let {
                dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactWorkspace.record(id, it)
            }
            dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactOwner.MESSAGE -> reference.locator.toIntOrNull()?.let { workspace.dao.artifactMessage(id, it) }?.let {
                dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactWorkspace.message(id, it).firstOrNull { row -> row.id == reference.id }
            }
            dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactOwner.RESEARCH -> {
                val task = reference.taskMessageId?.let { workspace.dao.artifactMessage(id, it) }
                val known = if (task?.messageId == reference.taskMessageId && task?.taskMessageId == reference.taskMessageId) setOfNotNull(reference.taskMessageId) else emptySet()
                reference.runId?.let { researchSessions.artifactMetadata(id, it) }
                    ?.let { dev.chungjungsoo.gptmobile.data.workspace.researchArtifactReference(it) }
                    ?.takeIf { it.locator == reference.locator }
                    ?.let { dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactWorkspace.research(id, it, known) }
            }
        }
        require(dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactWorkspace.unchanged(reference, current, chatId.value ?: -1)) { "This artifact revision changed. Refresh its original task before opening it." }
        val stillOwned = workspace.database.chatRoomDao().getChatRoomsByIds(listOf(id)).singleOrNull()
        require(stillOwned != null && !stillOwned.isTemporary && !stillOwned.privacyModeLocked && chatId.value == id) { "The original artifact owner changed." }
        onChat(id)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val events = chatId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else workspace.database.agentPersistenceDao().observeToolEventsForChat(id) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    init {
        action {
            profiles.value = settings.fetchPlatformV2s()
            chats.value = workspace.database.chatRoomDao().getChatRoomsWithFavorites()
            chatId.value = chats.value.firstOrNull()?.id
            benchmarks.load()
        }
    }
    fun action(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice.value = error.message ?: "This action could not finish."
            }
        }
    }
    internal suspend fun readDiagnosticContinuation(chat: Int, reference: kotlinx.serialization.json.JsonObject, offset: Int): kotlinx.serialization.json.JsonObject? {
        // Match staged diagnostic export and refresh credential policy for every page.
        val credentials = settings.fetchPlatformV2s().mapNotNull { it.token }
        return workspace.diagnosticContinuation(chat, reference, credentials, offset)
    }
    fun remote(entry: WorkspaceRecord, cancel: Boolean = false, answer: Boolean = false) = action {
        val handle = workspace.json.decodeFromString<RemoteTaskHandle>(entry.payload)
        val connection = requireNotNull(connections.getConnection(handle.connectionUid)) { "The original connection is unavailable." }
        mcp.refreshTask(resolver.mcpConfig(connection), entry, cancel, answer)
        notice.value = if (cancel) "Cancellation requested. The server may already have completed the task." else "Task status refreshed."
    }
    fun skipMemoryOnce(entry: WorkspaceRecord, fact: String, onSaved: () -> Unit) = action {
        workspace.skipMemoryOnce(requireNotNull(entry.chatId), fact)
        onSaved()
        notice.value = "Skipped for your next message in this conversation."
    }

    fun muteMemory(entry: WorkspaceRecord, fact: String, muted: Boolean, onSaved: () -> Unit) = action {
        workspace.muteMemory(requireNotNull(entry.chatId), fact, muted)
        onSaved()
        notice.value = if (muted) "Muted in this conversation." else "Unmuted in this conversation."
    }

    fun exclude(entry: WorkspaceRecord, attachment: String? = null, documents: Boolean = false) = action {
        workspace.excludeSources(requireNotNull(entry.chatId), attachment, documents)
        notice.value = "Excluded from future requests in this conversation. The recorded request is unchanged."
    }

    fun pin(event: ToolEvent, url: String, excerpt: String, claim: String) = action {
        val id = requireNotNull(chatId.value)
        workspace.pin(id, ResearchPin(url, excerpt.take(16000), claim.take(2000), event.eventId, event.completedAt ?: event.startedAt ?: 0, if (event.toolName.contains("search", true)) "Search snippet" else "Tool evidence"))
    }
    fun draft(text: String, onReady: (Int) -> Unit) = action {
        val id = requireNotNull(chatId.value) { "Choose a conversation first." }
        val room = workspace.database.chatRoomDao().getChatRoomsByIds(listOf(id)).single()
        workspace.database.chatRoomDao().saveComposerDraft(id, listOfNotNull(room.draftText?.takeIf(String::isNotBlank), text).joinToString("\n\n"), room.draftAttachments, System.currentTimeMillis() / 1000)
        onReady(id)
    }
    fun reviewRecipe(entry: WorkspaceRecord) = action {
        val recipe = workspace.json.decodeFromString<TaskRecipe>(entry.payload)
        val profile = settings.fetchPlatformV2s().firstOrNull { it.uid == recipe.profileUid && it.enabled } ?: error("The saved profile is unavailable.")
        require(!recipe.localOnly || profile.compatibleType == ClientType.LITERT_LM) { "This local-only recipe no longer has an on-device profile." }
        val id = requireNotNull(entry.chatId)
        require(workspace.database.chatRoomDao().getChatRoomsByIds(listOf(id)).single().isTemporary.not())
        val payload = dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload(profileUids = listOf(profile.uid), models = mapOf(profile.uid to profile.model), tools = dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig(allToolsDisabled = true, delegation = dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings(enabled = false)), localOnly = recipe.localOnly)
        workspace.database.pendingPromptDao().enqueue(dev.chungjungsoo.gptmobile.data.queue.PendingPrompt("recipe:${entry.id}:${UUID.randomUUID()}", id, "${recipe.prompt}\n\nOutput: ${recipe.outputFormat}", workspace.json.encodeToString(payload), 0, paused = true))
        queue.start()
        notice.value = "Paused task prepared with ${profile.name}. Review it in Tasks and press Resume to send. Tools and delegation are disabled."
    }
    fun saveRecipe(id: String?, title: String, recipe: TaskRecipe) = action {
        require(title.isNotBlank() && recipe.prompt.isNotBlank() && recipe.prompt.length <= 16000)
        val profile = profiles.value.firstOrNull { it.uid == recipe.profileUid && it.enabled } ?: error("Choose an enabled profile.")
        require(!recipe.localOnly || profile.compatibleType == ClientType.LITERT_LM) { "Choose an on-device profile or disable local-only." }
        val chat = requireNotNull(chatId.value) { "Choose the destination conversation." }
        require(chats.value.first { it.id == chat }.isTemporary.not()) { "Recipes cannot target temporary conversations." }
        val entry = WorkspaceRecord(id ?: UUID.randomUUID().toString(), "recipe", title.take(120), workspace.json.encodeToString(recipe), chat)
        workspace.dao.save(entry)
        scheduler.update(entry.id, recipe)
        notice.value = "Recipe saved. Scheduled runs are deferrable, with tools and delegation disabled."
    }
    val evaluating = MutableStateFlow(false)
    fun evaluateMemory() {
        if (evaluating.value) return
        evaluating.value = true
        action {
            try {
                notice.value = "Running local memory fixtures…"
                val result = dev.chungjungsoo.gptmobile.data.rag.MemoryQualitySuite.run(semanticMemory::scoreSynthetic)
                workspace.dao.save(WorkspaceRecord(UUID.randomUUID().toString(), "memory_benchmark", "Memory corpus v${result.corpusVersion}", workspace.json.encodeToString(result)))
                notice.value = "Memory evaluation completed. Results include semantic availability and synthetic meaning accuracy."
            } finally {
                evaluating.value = false
            }
        }
    }
    fun delete(entry: WorkspaceRecord) = action {
        if (entry.kind == "recipe") {
            scheduler.update(entry.id, workspace.json.decodeFromString<TaskRecipe>(entry.payload).copy(scheduled = false))
            workspace.database.pendingPromptDao().deleteRecipePrompts("recipe:${entry.id}:%")
        }
        workspace.dao.delete(entry.id)
    }
}
