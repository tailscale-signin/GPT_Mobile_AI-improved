package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.knowledge.AttachmentLibraryRepository
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryDocumentRepository
import dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSettings
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@HiltViewModel
class FactVaultViewModel @Inject constructor(
    private val repository: FactVaultRepository,
    private val settings: dev.chungjungsoo.gptmobile.data.repository.SettingRepository,
    private val documentsRepository: MemoryDocumentRepository,
    private val library: AttachmentLibraryRepository,
    private val toolConnections: ToolConnectionRepository,
    semanticMemory: LocalSemanticMemory,
    private val workspaces: dev.chungjungsoo.gptmobile.data.knowledge.ProjectWorkspaceRepository
) : ViewModel() {
    private val _connections = MutableStateFlow<List<ToolConnection>>(emptyList())
    val connections = _connections.asStateFlow()
    val vault = repository.state
    val semanticStatus = semanticMemory.status
    val documents = documentsRepository.documents
    private val attachmentQuery = MutableStateFlow("")
    private val attachmentCursors = MutableStateFlow<List<dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor?>>(listOf(null))

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val attachmentPage = combine(attachmentQuery, attachmentCursors) { query, cursors -> query to cursors.last() }
        .flatMapLatest { (query, cursor) -> library.page(query, cursor) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), dev.chungjungsoo.gptmobile.data.knowledge.AttachmentLibraryPage())
    val attachments = attachmentPage.map { it.attachments }
    val attachmentPageNumber = attachmentCursors.map { it.size }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1)
    fun searchAttachments(query: String) {
        if (attachmentQuery.value == query) return
        attachmentCursors.value = listOf(null)
        attachmentQuery.value = query
    }
    fun nextAttachments() {
        if (attachmentPage.value.cursor != attachmentCursors.value.last() || attachmentPage.value.query != attachmentQuery.value) return
        attachmentPage.value.next?.takeIf { it != attachmentCursors.value.last() }?.let { attachmentCursors.value = attachmentCursors.value + it }
    }
    fun previousAttachments() {
        if (attachmentCursors.value.size > 1) attachmentCursors.value = attachmentCursors.value.dropLast(1)
    }
    val projects = workspaces.projects
    val projectLinks = workspaces.links
    val projectProfiles = workspaces.profiles
    private val _projectChats = MutableStateFlow<List<dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2>>(emptyList())
    val projectChats = _projectChats.asStateFlow()
    fun deleteProject(id: String) = perform {
        repository.forgetScope("project:$id")
        documentsRepository.dao.projectDocuments(id).forEach { documentsRepository.delete(it.id) }
        workspaces.delete(id)
    }
    fun saveProject(project: dev.chungjungsoo.gptmobile.data.knowledge.KnowledgeProject) = perform { workspaces.save(project) }
    fun attachProject(chatId: Int, projectId: String?) = perform { workspaces.attach(chatId, projectId) }
    fun createProjectChat(project: dev.chungjungsoo.gptmobile.data.knowledge.KnowledgeProject, open: (Int) -> Unit) = perform {
        val id = workspaces.createChat(project)
        _projectChats.value = workspaces.chats()
        open(id)
    }
    fun shareDocument(id: String, projectId: String) = perform { documentsRepository.shareWithProject(id, projectId) }
    private val operationMutex = Mutex()
    private var pendingOperations = 0
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    val status = _status.asStateFlow()

    init {
        refresh()
    }
    fun refresh() = perform {
        repository.load()
        _projectChats.value = workspaces.chats()
        _connections.value = toolConnections.listConnections().filter { it.type == ToolConnectionType.MCP }
    }
    fun updateSettings(settings: FactVaultSettings) = perform { repository.updateSettings(settings) }
    fun setCloudRecall(enabled: Boolean) = perform {
        val current = repository.state.value.settings
        repository.updateSettings(current.copy(allowCloudRecall = enabled))
    }
    fun setEnabled(enabled: Boolean) = perform {
        val id = dev.chungjungsoo.gptmobile.data.model.ToolPluginId.LOCAL_MEMORY
        // A partial save can only leave recall off. Profile-level denials are preserved.
        if (!enabled) repository.setEnabled(false)
        settings.mutateFeatureSettings { it.withToolPluginEnabled(id, enabled) }
        if (enabled) repository.setEnabled(true)
    }
    fun applyRecommendedControls() = perform {
        val current = repository.state.value.settings
        repository.updateSettings(
            current.copy(
                learningEnabled = true,
                recallEnabled = true,
                sameChatOnly = false,
                learnPreferences = true,
                learnRelationships = true,
                localModelLearning = true,
                rotateAutomaticFacts = true,
                captureSensitivity = 65,
                maxCapturePerMessage = 12,
                maxRecall = 12,
                maxFacts = 4096,
                semanticRecall = true,
                learnRecurringTopics = true,
                allowCloudRecall = current.allowCloudRecall,
                recallTokens = 1536,
                alwaysRecallPinned = true
            )
        )
    }
    fun setFactEnabled(id: String, enabled: Boolean) = perform { repository.setFactEnabled(id, enabled) }
    val indexWarning = repository.indexWarning
    fun keepBoth(id: String) = perform { repository.keepBoth(id) }
    fun pin(id: String, pinned: Boolean) = perform { repository.pin(id, pinned) }
    fun restructure(ids: Set<String>, replacements: List<String>) = perform { repository.restructure(ids, replacements) }
    fun reviewFacts(ids: Set<String>, enabled: Boolean) = perform { repository.reviewFacts(ids, enabled) }
    fun delete(id: String) = perform { repository.deleteFact(id) }
    fun forget(id: String, revision: Int, eraseHistory: Boolean) = perform {
        repository.deleteFact(id, eraseHistory, revision)
        _status.value = if (eraseHistory) "Forgotten. Saved versions and search copies cleared." else "Forgotten. Future replies will skip this memory."
    }

    fun move(id: String, revision: Int, destination: String, onSaved: () -> Unit) = perform {
        checkProject(destination)
        repository.moveFact(id, revision, destination)
        _status.value = "Memory moved."
        onSaved()
    }

    private suspend fun checkProject(destination: String?) {
        if (destination != null && destination.startsWith("project:")) {
            require(documentsRepository.dao.project(destination.removePrefix("project:")) != null) { "This project no longer exists." }
        }
    }

    fun scheduleChange(id: String, revision: Int, startsAt: Long, onSaved: () -> Unit) = perform {
        repository.scheduleChange(id, revision, startsAt)
        _status.value = "Change scheduled."
        onSaved()
    }

    fun saveFact(text: String, id: String? = null, expectedRevision: Int? = null, localOnly: Boolean? = null, memoryType: String? = null, scope: String? = null, expires: Long? = null, onSaved: () -> Unit = {}) = perform {
        if (id == null) checkProject(scope)
        repository.saveManual(text, id, scope = scope.takeIf { id == null }, expectedRevision = expectedRevision, localOnly = localOnly, memoryType = memoryType, validUntilMillis = expires, clearExpiry = expires == null)
        _status.value = "Saved. Search updates in the background."
        onSaved()
    }
    fun clear() = perform { repository.clear() }
    fun rebuildSemanticIndex() = perform { repository.rebuildSemanticIndex() }
    fun removeDocument(id: String) = perform { documentsRepository.delete(id) }
    fun indexDocuments() = perform {
        require(repository.state.value.enabled) { "Enable memory before indexing documents." }
        val result = library.indexAll()
        _status.value = "${result.indexed} documents indexed locally · ${result.skipped} missing, unsupported or empty documents skipped."
    }

    private fun perform(action: suspend () -> Unit) {
        pendingOperations++
        _busy.value = true
        viewModelScope.launch {
            try {
                operationMutex.withLock {
                    try {
                        _status.value = null
                        action()
                        _error.value = null
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Exception) {
                        _error.value = if (error is IllegalArgumentException) error.message else "Memory could not be updated. Try again; saved content has been kept."
                    }
                }
            } finally {
                pendingOperations--
                _busy.value = pendingOperations > 0
            }
        }
    }
}
