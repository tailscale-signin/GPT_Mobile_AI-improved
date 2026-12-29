package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.openrouter.BatchHistory
import dev.chungjungsoo.gptmobile.data.openrouter.BatchPart
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunCollector
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36])
class BatchResearchReportTest {
    private val source = """{"url":"https://example.org/report?lang=en&v=2","title":"Survey","excerpt":"Raw excerpt"}"""
    private val forged = "See [proof](https://invented.example) or ![pixel](https://pixel.example)."
    private val first = "[Research Q1] Compare costs | Objective: Study | Deliverable: Report | Sources: [$source,$source]"
    private val second = "[Research other_2] Compare outcomes | Objective: Study | Deliverable: Report | Sources: []"

    private fun batch(last: String = second): BatchRunExport {
        val collector = BatchRunCollector()
        val part = BatchPart(
            "r", "j", "Study", 1, 1,
            mapOf("row-1" to "row-2", "row-2" to "row-8"),
            mapOf("row-2" to "Research Q1", "row-8" to "Research other_2"),
            "0", 1, 2, 2
        )
        collector.add(
            """{"results":[{"custom_id":"row-2","response":"Results differ."},{"custom_id":"row-1","response":"Costs fell. $forged"}]}""",
            BatchHistory(mapOf("row-1" to first, "row-2" to last)),
            part,
            false
        )
        return collector.finish(false)
    }

    @Test
    fun completedResearchPreservesAnswersAndSavesOneReportAcrossReopens() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val export = batch()
            suspend fun open() = checkNotNull(db.openBatchConversation("key", "account", "Study", null, 2, export) { true })
            val chat = open()
            assertEquals(chat, open())
            val messages = db.messageDao().observeMessages(chat.roomId).first()
            assertEquals(6, messages.size)
            assertEquals(chat.firstPromptId, messages.first().id)
            assertEquals("[Research Q1] Compare costs", messages[0].content)
            assertEquals("Costs fell. $forged", messages[1].content)
            assertEquals("[Research other_2] Compare outcomes", messages[2].content)
            assertEquals("Results differ.", messages[3].content)
            assertEquals(messages[4].id, messages[5].linkedMessageId)
            assertTrue(messages.all { it.currentRunId == null })
            val report = messages.last().content
            assertTrue(report.contains("unverified"))
            assertTrue(report.contains("Costs fell."))
            assertTrue(report.contains("Results differ."))
            assertTrue(report.contains("No usable sources"))
            assertTrue(report.contains("[R1 · example.org](https://example.org/report?lang=en&v=2)"))
            assertEquals(1, "https://".toRegex().findAll(report).count())
            assertFalse(report.contains("invented.example"))
            assertFalse(report.contains("pixel.example"))
            assertFalse(report.contains("Raw excerpt"))
        } finally {
            db.close()
        }
    }

    @Test
    fun promptAloneCannotTurnAnOrdinaryBatchIntoResearch() {
        val export = batch()
        val plain = checkNotNull(export.copy(sources = emptyMap()).chatTurns(2))
        assertEquals(2, plain.size)
        assertEquals(first, plain.first().prompt)
        val swapped = export.copy(sources = mapOf("row-2" to "Research other_2", "row-8" to "Research Q1"))
        assertEquals(plain, swapped.chatTurns(2))
        assertNull(export.copy(partial = true).chatTurns(2))
        assertNull(export.chatTurns(3))
    }

    @Test
    fun malformedEvidenceAndNonPublicTargetsCannotBecomeReferences() {
        for (bad in listOf("[bad", "[]", """[{"url":"content://app/private"},{"url":"https://user@example.org/"},{"url":"https://127.0.0.1/"}]""")) {
            val export = batch(second.removeSuffix("[]") + bad)
            val report = checkNotNull(export.chatTurns(2)).last().answer
            assertTrue(report.contains("No usable sources"))
            assertTrue(report.contains("Distinct sources · 1"))
            assertFalse(report.contains("127.0.0.1"))
            assertFalse(report.contains("user@"))
            assertFalse(report.contains("content://"))
        }
    }

    @Test
    fun oneSourceUsedForSeveralQuestionsGetsOneLinkAndTwoTaskReferences() {
        val report = checkNotNull(batch(second.removeSuffix("[]") + "[$source]").chatTurns(2)).last().answer
        assertEquals(2, Regex("Sources · R1").findAll(report).count())
        assertEquals(1, Regex("https://").findAll(report).count())
        assertFalse(report.contains("No usable sources"))
    }
}
