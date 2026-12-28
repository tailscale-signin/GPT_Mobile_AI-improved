package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.research.feature.CitationBindingResolver
import dev.chungjungsoo.gptmobile.data.research.feature.MessageEvidenceBinding
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class ResearchCitationViewModel @Inject constructor(private val resolver: CitationBindingResolver, private val settings: dev.chungjungsoo.gptmobile.data.repository.SettingRepository, private val examinations: dev.chungjungsoo.gptmobile.data.research.feature.ArticleExaminationCoordinator, private val archive: dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository, private val sessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore) : ViewModel() {
    private val mutable = MutableStateFlow<List<MessageEvidenceBinding>>(emptyList())
    val bindings = mutable.asStateFlow()
    val reviews = archive.dao.observeStudyReviews().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val memberships = archive.dao.observeMemberships().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val works = archive.dao.observeWorks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val jobs = examinations.jobs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val features = settings.observeFeatureSettings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings())
    private val mutableReceipts = MutableStateFlow<List<dev.chungjungsoo.gptmobile.data.research.feature.ResearchSaveReceipt>>(emptyList())
    val saveReceipts = mutableReceipts.asStateFlow()
    private var receiptWorker: Job? = null
    private var receiptChatId: Int? = null
    private var worker: Job? = null
    private var identity = ""
    fun bind(message: MessageV2, includeCitations: Boolean) {
        if (receiptChatId != message.chatId) {
            receiptChatId = message.chatId
            receiptWorker?.cancel()
            mutableReceipts.value = emptyList()
            receiptWorker = viewModelScope.launch { archive.dao.observeSaveReceipts(message.chatId).collect { mutableReceipts.value = it } }
        }
        val key = "${message.id}:${message.currentRunId}:${message.activeRevisionIndex}:$includeCitations:${if (includeCitations) message.effectiveContent().hashCode() else 0}"
        if (identity == key) return
        identity = key
        worker?.cancel()
        mutable.value = emptyList()
        worker = viewModelScope.launch {
            try {
                sessions.sessions.map { records ->
                    records.values.filter { it.chatId == message.chatId && (it.runId == message.effectiveRunId() || it.turnId in setOf("${message.chatId}:${message.linkedMessageId}", message.linkedMessageId.toString())) }.map { Triple(it.runId, it.authority, it.snapshot.sources) }
                }.distinctUntilChanged().collectLatest {
                    mutable.value = withContext(Dispatchers.Default) { resolver.bind(message, includeCitations) }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // The answer remains available when historic evidence is missing or ambiguous.
            }
        }
    }
}

@Composable
fun ResearchCitationCards(message: MessageV2, profileUid: String, compact: Boolean, currentTools: () -> ChatMcpToolConfig, isStreaming: Boolean = false) {
    if (message.id <= 0 || message.chatId <= 0) return
    val viewModel: ResearchCitationViewModel = hiltViewModel(key = "research-citations:${message.id}")
    val bindings by viewModel.bindings.collectAsStateWithLifecycle()
    val reviews by viewModel.reviews.collectAsStateWithLifecycle()
    val memberships by viewModel.memberships.collectAsStateWithLifecycle()
    val receipts by viewModel.saveReceipts.collectAsStateWithLifecycle()
    val works by viewModel.works.collectAsStateWithLifecycle()
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val features by viewModel.features.collectAsStateWithLifecycle()
    var selected by remember(message.id, message.activeRevisionIndex) { mutableStateOf<MessageEvidenceBinding?>(null) }
    LaunchedEffect(message.id, message.currentRunId, message.activeRevisionIndex, isStreaming, if (isStreaming) "" else message.effectiveContent()) { viewModel.bind(message, !isStreaming) }
    fun selectedReview(binding: MessageEvidenceBinding) = memberships.firstOrNull { it.workId == binding.workId }?.acceptedReviewId?.let { id -> reviews.firstOrNull { it.reviewId == id && it.versionId == binding.versionId } }
        ?: reviews.firstOrNull { it.workId == binding.workId && it.versionId == binding.versionId }

    /** Studies save on their own. Only a problem needs the reader's attention. */
    fun saveProblem(binding: MessageEvidenceBinding): String? {
        val membership = memberships.firstOrNull { it.workId == binding.workId }
        if (membership != null) return "Check which study this is".takeIf { membership.protectionReason == "IDENTITY_REVIEW_REQUIRED" }
        return when (receipts.firstOrNull { it.workId == binding.workId || it.sourceId == binding.citationKey }?.disposition) {
            "IDENTITY_REVIEW_REQUIRED" -> "Check which study this is"
            "SAVE_FAILED" -> "Not saved yet"
            else -> null
        }
    }
    val rows by produceState(emptyList<ResearchSourceRow>(), bindings, reviews, memberships, receipts, works, jobs) {
        value = withContext(Dispatchers.Default) {
            researchSourceRows(
                bindings,
                works,
                reviewFor = ::selectedReview,
                jobFor = { binding -> jobs.filter { it.workId == binding.workId && it.authority == binding.authority && it.chatId == message.chatId }.maxByOrNull { it.updatedAt } },
                saveProblem = ::saveProblem
            )
        }
    }
    val failedSaves = remember(receipts) { receipts.distinctBy { it.runId to it.sourceId }.count { it.disposition == "SAVE_FAILED" } }
    ResearchSourcesPanel(rows, failedSaves, compact) { selected = it.binding }
    selected?.let { binding ->
        val crawler = dev.chungjungsoo.gptmobile.data.research.feature.ResearchProfileResolver.examinerUid(features, message.chatId, currentTools()).ifBlank { profileUid }
        val liveVersion = reviews.firstOrNull { it.workId == binding.workId }?.versionId ?: binding.versionId
        ResearchArticleDialog(binding.workId, liveVersion, binding.authority, message.chatId, crawler, currentTools, { selected = null }, originalVersionId = binding.versionId)
    }
}
