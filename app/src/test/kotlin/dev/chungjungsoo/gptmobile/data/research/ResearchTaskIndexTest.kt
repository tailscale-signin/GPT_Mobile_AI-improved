package dev.chungjungsoo.gptmobile.data.research

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResearchTaskIndexTest {
    private fun task(chat: Int) = AcceptedResearchTask(taskId = researchHash("task:$chat:10"), rootWorkId = "$chat:10", chatId = chat, originatingUserMessageId = 10, taskText = "Inspect the original evidence for task $chat", intent = "RESEARCH", participantUids = listOf("profile"), primaryUid = "profile", settingsRevision = "settings", sourceAuthorityRevision = "authority", acceptedAt = 100)
    private fun execution(directory: File, task: AcceptedResearchTask) = File(directory, researchHash("execution:${task.rootWorkId}") + ".execution")

    @Test fun selectedChatRecoveryDecodesOnlyItsAuthorityAfterOneIndexMigration() = runBlocking {
        val directory = Files.createTempDirectory("indexed-research").toFile()
        try {
            val store = ResearchTaskStore(directory)
            (1..48).forEach { store.accept(task(it), true) }
            // Simulate a directory from the previous version, without navigation.
            File(directory, "task-index").deleteRecursively()
            assertEquals(48, store.reconcile().size)
            val reopened = ResearchTaskStore(directory)
            assertEquals(listOf(task(37)), reopened.exportTasks(setOf(37)))
            assertEquals(1L, reopened.storageWork()["decoded_task_records"])
            assertEquals(listOf(task(37)), reopened.reconcile(setOf(37)).map { it.accepted })
            assertEquals(2L, reopened.storageWork()["decoded_task_records"])
            reopened.accept(task(49), true)
            assertEquals(listOf(task(49)), ResearchTaskStore(directory).exportTasks(setOf(49)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun damagedExecutionIsIsolatedAndItsLegacyProjectionNeverReopensDispatch() = runBlocking {
        val directory = Files.createTempDirectory("quarantined-research").toFile()
        try {
            val store = ResearchTaskStore(directory)
            store.accept(task(1), true)
            store.accept(task(2), true)
            val accepted = requireNotNull(store.execution(task(1).rootWorkId, true))
            store.transition(task(1).rootWorkId, accepted.attempt.attemptId, accepted.attempt.generation, ResearchAttemptState.SEARCHING, true, runId = "original-dispatch", dispatched = true)
            store.reconcile()
            val path = execution(directory, task(1))
            val original = path.readBytes()
            path.writeText("{truncated original dispatch")
            assertEquals(listOf(task(2)), store.reconcile().map { it.accepted })
            assertEquals(task(1).taskId, store.recoveryProblems.value.values.single().taskId)
            assertFalse(store.executions.value.containsKey(task(1).rootWorkId))
            assertTrue(path.isFile)
            assertTrue(runCatching { store.accept(task(1), true) }.isFailure)
            path.delete()
            assertTrue(runCatching { ResearchTaskStore(directory).accepted(task(1).rootWorkId, true) }.isFailure)
            assertEquals(listOf(task(2)), ResearchTaskStore(directory).reconcile().map { it.accepted })
            path.writeBytes(original)
            val restored = ResearchTaskStore(directory)
            assertEquals(ResearchAttemptState.SEARCHING, restored.reconcile(setOf(1)).single().attempt.state)
            assertTrue(restored.recoveryProblems.value.isEmpty())
            path.delete()
            assertTrue(path.mkdir())
            assertEquals(listOf(task(2)), restored.reconcile().map { it.accepted })
            assertTrue(runCatching { restored.accept(task(1), true) }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun damagedNavigationIsRebuiltFromAuthorityAndDeletionKeepsOtherTasks() = runBlocking {
        val directory = Files.createTempDirectory("repair-research-index").toFile()
        try {
            val store = ResearchTaskStore(directory)
            store.accept(task(1), true)
            store.accept(task(2), true)
            store.reconcile()
            val sidecar = File(directory, "task-index/1").listFiles()!!.single { it.extension == "json" }
            sidecar.writeText("{broken navigation")
            assertEquals(listOf(task(1)), store.exportTasks(setOf(1)))
            assertTrue(store.recoveryProblems.value.isEmpty())
            execution(directory, task(1)).writeText("{damaged authority")
            assertEquals(listOf(task(2)), store.reconcile().map { it.accepted })
            store.clearChat(1)
            assertFalse(execution(directory, task(1)).exists())
            assertTrue(ResearchTaskStore(directory).reconcile(setOf(1)).isEmpty())
            assertEquals(listOf(task(2)), ResearchTaskStore(directory).reconcile(setOf(2)).map { it.accepted })
            assertTrue(runCatching { store.accept(task(1), true) }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun oversizedAuthorityAndBrokenEvidenceCannotHideOtherTasksOrPruneBodies() = runBlocking {
        val directory = Files.createTempDirectory("bounded-research-record").toFile()
        try {
            val store = ResearchTaskStore(directory)
            store.accept(task(1), true)
            store.accept(task(2), true)
            store.reconcile()
            RandomAccessFile(execution(directory, task(1)), "rw").use { it.setLength(33L * 1024 * 1024) }
            assertEquals(listOf(task(2)), store.reconcile().map { it.accepted })
            assertEquals(33L * 1024 * 1024, store.recoveryProblems.value.values.single().bytes)
            File(directory, "broken.evidence").writeText("{invalid retained body references")
            assertTrue(runCatching { store.retainedBodyChunks() }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun temporaryTaskDeletionDoesNotCreatePersistentIndexes() = runBlocking {
        val directory = Files.createTempDirectory("temporary-research-index").toFile()
        try {
            val store = ResearchTaskStore(directory)
            store.accept(task(1), false)
            store.clearChat(1)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }
}
