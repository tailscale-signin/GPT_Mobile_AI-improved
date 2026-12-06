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

    @Test fun futureRecordsWithoutAnIndexRemainUnassignedVisibleAndUndispatched() = runBlocking {
        for (retainLegacy in listOf(false, true)) {
            val fixture = Files.createTempDirectory("orphan-research-fixture").toFile()
            val directory = Files.createTempDirectory("orphan-research-restart").toFile()
            try {
                val original = ResearchTaskStore(fixture)
                val accepted = original.accept(task(1), true)
                val snapshot = ResearchSnapshot(accepted.taskText, sources = listOf(ResearchSource("S1", "https://example.org/study", "Study", "Read", "Evidence retained before the format upgrade.")))
                original.checkpoint(accepted, "original-run", "public", 0, snapshot, true)
                val active = requireNotNull(original.execution(accepted.rootWorkId, true)).attempt
                original.transition(accepted.rootWorkId, active.attemptId, active.generation, ResearchAttemptState.SEARCHING, true, runId = "original-run", dispatched = true)
                fixture.copyRecursively(directory, overwrite = true)
                assertTrue(File(directory, "task-index").deleteRecursively())
                val legacy = File(directory, researchHash("task:${accepted.rootWorkId}") + ".task")
                if (!retainLegacy) assertTrue(legacy.delete())
                listOfNotNull(execution(directory, accepted), legacy.takeIf { retainLegacy }).forEach { path ->
                    path.writeText(path.readText().replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2"))
                }
                val retained = directory.listFiles().orEmpty().filter { it.isFile }.associate { it.name to researchHash(it.readText()) }
                val reopened = ResearchTaskStore(directory)

                assertTrue(reopened.reconcile().isEmpty())
                assertTrue(reopened.executions.value.isEmpty())
                val problems = reopened.recoveryProblems.value.values
                assertEquals(if (retainLegacy) 2 else 1, problems.size)
                assertTrue(problems.all { it.chatId == null && it.taskId == null })
                assertTrue(problems.all { it.code == "RESEARCH_SCHEMA_UPGRADE_REQUIRED" && it.observedSchemaVersion == 2 && it.supportedSchemaVersion == 1 })
                assertTrue(reopened.reconcile(setOf(2)).isEmpty())
                assertTrue(reopened.recoveryProblems.value.values.all { it.chatId == null })
                assertTrue(runCatching { reopened.resumeAttempt(accepted.rootWorkId, "retry", true) }.exceptionOrNull() is ResearchSchemaIncompatible)
                assertTrue(reopened.executions.value.isEmpty())
                assertEquals(retained, directory.listFiles().orEmpty().filter { it.isFile }.associate { it.name to researchHash(it.readText()) })
                assertEquals(retainLegacy, legacy.exists())
            } finally {
                fixture.deleteRecursively()
                directory.deleteRecursively()
            }
        }
    }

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

    @Test fun missingNavigationOrChatDirectoryRestoresTheOriginalDispatchedAttempt() = runBlocking {
        for (removeDirectory in listOf(false, true)) {
            val directory = Files.createTempDirectory("missing-research-index").toFile()
            try {
                val store = ResearchTaskStore(directory)
                store.accept(task(1), true)
                store.accept(task(2), true)
                val accepted = requireNotNull(store.execution(task(1).rootWorkId, true))
                store.transition(task(1).rootWorkId, accepted.attempt.attemptId, accepted.attempt.generation, ResearchAttemptState.SEARCHING, true, runId = "original-dispatch", dispatched = true)
                val original = store.reconcile(setOf(1)).single()
                val authorityBytes = execution(directory, task(1)).readBytes()
                val folder = File(directory, "task-index/1")
                if (removeDirectory) assertTrue(folder.deleteRecursively()) else assertTrue(folder.listFiles()!!.single { it.extension == "json" }.delete())
                val reopened = ResearchTaskStore(directory)
                assertEquals(original, reopened.reconcile(setOf(1)).single())
                assertEquals(listOf(task(1)), reopened.exportTasks(setOf(1)))
                assertTrue(authorityBytes.contentEquals(execution(directory, task(1)).readBytes()))
                assertTrue(reopened.recoveryProblems.value.isEmpty())
                val warm = ResearchTaskStore(directory)
                assertEquals(listOf(task(2)), warm.exportTasks(setOf(2)))
                assertEquals(1L, warm.storageWork()["decoded_task_records"])
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun anotherTaskCannotHideAnEarlierMissingNavigationEntry() = runBlocking {
        val directory = Files.createTempDirectory("missing-before-research-create").toFile()
        try {
            val store = ResearchTaskStore(directory)
            store.accept(task(1), true)
            store.accept(task(2), true)
            store.reconcile()
            assertTrue(File(directory, "task-index/1").listFiles()!!.single { it.extension == "json" }.delete())
            store.accept(task(3), true)
            assertEquals(listOf(task(1)), ResearchTaskStore(directory).exportTasks(setOf(1)))
            assertEquals(listOf(task(3)), ResearchTaskStore(directory).exportTasks(setOf(3)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun normalCreationAndDeletionRetainPerChatAuthorityDecoding() = runBlocking {
        val directory = Files.createTempDirectory("incremental-research-index").toFile()
        try {
            val store = ResearchTaskStore(directory)
            (1..12).forEach { store.accept(task(it), true) }
            store.reconcile()
            store.accept(task(13), true)
            store.clearChat(1)
            val reopened = ResearchTaskStore(directory)
            assertEquals(listOf(task(13)), reopened.exportTasks(setOf(13)))
            assertEquals(1L, reopened.storageWork()["decoded_task_records"])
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
