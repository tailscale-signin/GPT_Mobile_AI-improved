package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GitHubWorkflowEvidenceQueryTest {
    @Test fun currentTargetAndProofSurviveHundredsOfNewerOperationReceipts() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "GitHub task")).toInt()
            val otherChat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Other task")).toInt()
            val dao = database.workspaceDao()
            suspend fun save(suffix: String, time: Long, chatId: Int = chat, runId: String = "run") {
                dao.save(WorkspaceRecord("github-evidence:$chatId:$runId:$suffix", "github_evidence", "Evidence", "{}", chatId, runId, time))
            }
            save("task_contract", 1)
            save("verification_current_run", 3)
            repeat(200) { save("ev_$it", 100L + it) }
            repeat(20) { save("verification_$it", 400L + it) }
            save("task_contract", 1_000, runId = "other-run")
            save("task_contract", 1_001, chatId = otherChat)
            val selected = dao.observeGitHubWorkflowEvidence(chat, "run").first()
            assertEquals(12, selected.size)
            assertTrue(selected.all { it.chatId == chat && it.runId == "run" && ":ev_" !in it.id })
            assertEquals(listOf("task_contract", "verification_current_run"), selected.take(2).map { it.id.substringAfterLast(':') })
            // The immutable contract keeps its original run owner when a resumed run replaces
            // the current verification slot. It is still selected through that exact task prefix.
            val original = selected.first()
            dao.save(WorkspaceRecord(original.id.removeSuffix("task_contract") + "verification_current_resumed", "github_evidence", "Resumed proof", "{}", chat, "resumed", 2_000))
            val resumed = dao.observeGitHubWorkflowEvidence(chat, "resumed").first()
            assertEquals(2, resumed.size)
            assertEquals(original, resumed.first())
            assertEquals("resumed", resumed.last().runId)
        } finally {
            database.close()
        }
    }
}
