package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import androidx.lifecycle.viewModelScope
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchArtifactPage
import dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
import dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPageState
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceArtifactRecordRow
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDao
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskArtifactWorkspaceViewModelTest {
    private val dao = mockk<WorkspaceDao>()
    private val database = mockk<ChatDatabaseV2>(relaxed = true)
    private val repository = mockk<WorkspaceRepository>()
    private val settings = mockk<SettingRepository>(relaxed = true)
    private val research = mockk<ResearchSessionStore>()
    private val allowed = MutableStateFlow(true)
    private val observer = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var model: WorkspaceViewModel

    private fun record(id: String, chat: Int = 3) = WorkspaceArtifactRecordRow(id, "evidence", id, chat, null, null, 1000, 1, null, 4)

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { repository.dao } returns dao
        every { repository.database } returns database
        every { repository.records } returns flowOf(emptyList())
        every { database.agentRunDao().observeRecent(any()) } returns flowOf(emptyList())
        every { database.toolApprovalDao().attention() } returns flowOf(emptyList())
        every { database.invocationDao().statistics() } returns flowOf(emptyList())
        every { database.pendingPromptDao().observePending() } returns flowOf(emptyList())
        every { settings.observeFeatureSettings() } returns flowOf(AppFeatureSettings())
        coEvery { settings.fetchPlatformV2s() } returns emptyList()
        coEvery { database.chatRoomDao().getChatRoomsWithFavorites() } returns listOf(ChatRoomV2(id = 3, title = "Original"), ChatRoomV2(id = 4, title = "Other"))
        coEvery { database.chatRoomDao().getChatRoomsByIds(any()) } answers { firstArg<List<Int>>().map { ChatRoomV2(id = it, title = "Original") } }
        every { dao.observeArtifactAccess(any()) } returns allowed
        coEvery { dao.artifactMessagePage(any(), any(), any(), any()) } returns emptyList()
        coEvery { dao.artifactRecordPage(any(), any(), any(), any()) } returns listOf(record("original"))
        coEvery { research.artifactPage(any(), any(), any()) } returns ResearchArtifactPage()
    }

    // Finish recording MockK answers before the view model starts concurrent reads.
    private fun startModel() {
        model = WorkspaceViewModel(repository, mockk(relaxed = true), mockk(relaxed = true), settings, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), research)
        observer.launch { model.artifactPage.collect() }
    }

    @After fun cleanup() {
        try {
            runBlocking {
                val jobs = listOfNotNull(
                    observer.coroutineContext[Job],
                    if (::model.isInitialized) model.viewModelScope.coroutineContext[Job] else null
                )
                jobs.forEach { it.cancel() }
                // Cancellation of a real IO child may finish on another dispatcher.
                // Do not reset Main while its completion handlers can still resume.
                withTimeout(10_000) { jobs.joinAll() }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private suspend fun page(predicate: (TaskArtifactPageState) -> Boolean): TaskArtifactPageState =
        withTimeout(5000) { model.artifactPage.first { !it.loading && predicate(it) } }

    @Test fun nextUsesConsumedCursorAndDuplicateClicksCannotSkipAPage() = runBlocking {
        coEvery { dao.artifactRecordPage(3, any(), any(), any()) } answers {
            if (arg<String?>(2) == null) (0..64).map { record("r-$it") } else listOf(record("r-64"))
        }
        startModel()
        model.loadArtifacts()
        page { it.chatId == 3 && it.catalog.references.size == 64 && it.next != null }
        model.nextArtifactPage()
        model.nextArtifactPage()
        val older = page { it.chatId == 3 && it.pageNumber == 2 }
        assertEquals(listOf("r-64"), older.catalog.references.map { it.locator })
        coVerify(exactly = 1) { dao.artifactRecordPage(3, 1000, "r-63", 65) }
        model.previousArtifactPage()
        assertEquals(64, page { it.pageNumber == 1 && it.catalog.references.isNotEmpty() }.catalog.references.size)
    }

    @Test fun revokedAccessClearsThePageAndRegrantReadsFreshOwners() = runBlocking {
        val locator = AtomicReference("original")
        coEvery { dao.artifactRecordPage(3, any(), any(), any()) } answers { listOf(record(locator.get())) }
        startModel()
        model.loadArtifacts()
        page { it.catalog.references.any { row -> row.locator == "original" } }
        allowed.value = false
        page { it.chatId == 3 && it.catalog.references.isEmpty() }
        locator.set("after-regrant")
        allowed.value = true
        val fresh = page { it.catalog.references.any { row -> row.locator == "after-regrant" } }
        assertTrue(fresh.catalog.references.none { it.locator == "original" })
        coVerify(atLeast = 2) { dao.artifactRecordPage(3, any(), any(), any()) }
    }

    @Test fun canonicalOwnerChangeDuringReadClearsMetadataBeforeTheAccessNotificationArrives() = runBlocking {
        // A finished page can still have reads running, so the fakes are set up once and only their values change.
        val owner = AtomicReference<ChatRoomV2?>()
        val whileReading = AtomicReference<() -> Unit> {}
        coEvery { database.chatRoomDao().getChatRoomsByIds(any()) } answers {
            firstArg<List<Int>>().mapNotNull { id -> owner.get()?.takeIf { it.id == id } }
        }
        coEvery { research.artifactPage(3, any(), any()) } coAnswers {
            whileReading.get()()
            ResearchArtifactPage()
        }
        startModel()
        for (mode in listOf("temporary", "private", "deleted")) {
            whileReading.set {}
            owner.set(ChatRoomV2(id = 3, title = "Original"))
            val previousGeneration = model.artifactPage.value.generation
            model.loadArtifacts()
            val baseline = page { it.generation > previousGeneration && it.catalog.references.any { row -> row.locator == "original" } }

            whileReading.set {
                owner.updateAndGet { current ->
                    when (mode) {
                        "temporary" -> current?.copy(isTemporary = true)
                        "private" -> current?.copy(privacyModeLocked = true)
                        else -> null
                    }
                }
            }
            model.loadArtifacts()
            val revoked = page { it.chatId == 3 && it.generation > baseline.generation }
            assertTrue("mode=$mode must discard the metadata read before revocation", revoked.catalog.references.isEmpty())
            // Room's access-flow invalidation is deliberately still queued.
            assertTrue(allowed.value)
        }
    }

    @Test fun lateOldConversationReadCannotReplaceTheNewSelection() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { dao.artifactRecordPage(3, any(), any(), any()) } coAnswers {
            started.complete(Unit)
            withContext(NonCancellable) { release.await() }
            listOf(record("old-selection"))
        }
        coEvery { dao.artifactRecordPage(4, any(), any(), any()) } returns listOf(record("new-selection", 4))
        startModel()
        try {
            model.loadArtifacts()
            withTimeout(5000) { started.await() }
            model.chatId.value = 4
            model.loadArtifacts()
            release.complete(Unit)
            val selected = page { it.chatId == 4 && it.catalog.references.isNotEmpty() }
            assertEquals(listOf("new-selection"), selected.catalog.references.map { it.locator })
            delay(20)
            assertEquals(4, model.artifactPage.value.chatId)
            assertTrue(model.artifactPage.value.catalog.references.all { it.chatId == 4 })
        } finally {
            release.complete(Unit)
        }
    }
}
