package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunAction
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunIdentity
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunRevision
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class IntelligenceRunRevisionPersistenceTest {
    private lateinit var database: ChatDatabaseV2
    private val secrets = mutableMapOf<String, ByteArray>()
    private val vault = object : SecretVault {
        override suspend fun put(secretRef: String, secret: ByteArray) {
            secrets[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = secrets[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            secrets.remove(secretRef)
        }
    }

    @Before fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
    }

    @After fun close() {
        database.close()
    }

    private suspend fun owner(status: String = "RUNNING", room: ChatRoomV2 = ChatRoomV2(title = "Control")): IntelligenceRunIdentity {
        val chat = database.chatRoomDao().addChatRoom(room).toInt()
        val dao = database.agentPersistenceDao()
        val user = dao.insertMessage(MessageV2(chatId = chat, content = "Original task", platformType = null)).toInt()
        val runId = "control-$chat"
        val answer = dao.insertMessage(MessageV2(chatId = chat, content = "", platformType = "p", currentRunId = runId, ownershipFence = 4)).toInt()
        database.agentRunDao().upsert(AgentRun(runId, chat, user, answer, "p", "provider", "model", status = status, createdAt = 1, ownershipFence = 4))
        return IntelligenceRunIdentity(runId, chat, user, answer, "p", 4)
    }

    private fun revision(owner: IntelligenceRunIdentity, revision: Int = 1) = IntelligenceRunRevision(owner, revision, if (revision == 1) IntelligenceRunAction.THINK_DEEPER else IntelligenceRunAction.FINISH_NOW, IntelligenceEffort.FAST, 1234)

    @Test fun exactOwnerAndRevisionAreComparedAndPriorAcceptanceIsRetained() = runBlocking {
        val owner = owner()
        val store = WorkspaceRepository(database, vault)
        assertTrue(store.saveIntelligenceRunRevision(revision(owner), 0))
        assertFalse(store.saveIntelligenceRunRevision(revision(owner), 0))
        assertFalse(store.saveIntelligenceRunRevision(revision(owner, 2), 0))
        assertTrue(store.saveIntelligenceRunRevision(revision(owner, 2), 1))
        val retained = requireNotNull(store.protectedSynthesisCheckpoint("intelligence-control:${owner.runId}"))
        assertEquals(JsonPrimitive(2), retained["revision"])
        assertEquals(JsonPrimitive("THINK_DEEPER"), (retained["previous"] as JsonObject)["action"])
        assertEquals(JsonPrimitive("ACCEPTED_INTENT"), retained["state"])
    }

    @Test fun staleMessageTaskProfileAndFenceCannotPersistAnAcceptedRevision() = runBlocking {
        val owner = owner()
        val store = WorkspaceRepository(database, vault)
        for (stale in listOf(owner.copy(assistantMessageId = owner.assistantMessageId + 1), owner.copy(userMessageId = owner.userMessageId + 1), owner.copy(profileUid = "other"), owner.copy(ownershipFence = 3))) {
            assertFalse(store.saveIntelligenceRunRevision(revision(stale), 0))
        }
        assertTrue(store.saveIntelligenceRunRevision(revision(owner), 0))
    }

    @Test fun terminalQueuedTemporaryAndPrivacyLockedOwnersCannotAcceptControls() = runBlocking {
        val store = WorkspaceRepository(database, vault)
        for (status in listOf("COMPLETED", "PARTIAL", "CANCELED", "QUEUED", "WAITING_REMOTE_JOB")) {
            assertFalse(store.saveIntelligenceRunRevision(revision(owner(status)), 0))
        }
        assertFalse(store.saveIntelligenceRunRevision(revision(owner(room = ChatRoomV2(title = "Temporary", isTemporary = true))), 0))
        assertFalse(store.saveIntelligenceRunRevision(revision(owner(room = ChatRoomV2(title = "Private", privacyModeLocked = true))), 0))
    }

    @Test fun aDeclinedReviewCannotBeOverwrittenAsSuccessfulOrResolveAnotherOwner() = runBlocking {
        val owner = owner()
        val store = WorkspaceRepository(database, vault)
        val declined = dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunOutcome.REVIEW_DECLINED
        assertTrue(store.saveIntelligenceRunRevision(revision(owner), 0))
        assertFalse(store.resolveIntelligenceRunRevision(owner.copy(ownershipFence = 5), 1, declined))
        assertFalse(store.resolveIntelligenceRunRevision(owner, 2, declined))
        assertTrue(store.resolveIntelligenceRunRevision(owner, 1, declined))
        assertFalse(store.resolveIntelligenceRunRevision(owner, 1, dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunOutcome.REVIEW_COMPLETED))
        val retained = requireNotNull(store.protectedSynthesisCheckpoint("intelligence-control:${owner.runId}"))
        assertEquals(JsonPrimitive("ACCEPTED_INTENT"), retained["state"])
        assertEquals(JsonPrimitive("REVIEW_DECLINED"), retained["outcome"])
    }
}
