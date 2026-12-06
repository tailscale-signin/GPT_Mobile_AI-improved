package dev.chungjungsoo.gptmobile.data.research

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchSchemaCompatibilityTest {
    private fun task() = AcceptedResearchTask(taskId = researchHash("task:1:10"), rootWorkId = "1:10", chatId = 1, originatingUserMessageId = 10, taskText = "Original objective", intent = "REQUIRED", participantUids = listOf("worker"), primaryUid = "worker", settingsRevision = "settings", sourceAuthorityRevision = "scope", acceptedAt = 1)

    @Test fun newerExecutionIsRecognizedBeforeUnknownFieldsOrStatesAreDecoded() {
        val raw = """{"schemaVersion":2,"new_required_field":{},"attempt":{"state":"FUTURE_STATE"}}"""
        val failure = runCatching { ResearchSchemaCompatibility.requireSupportedEnvelope(raw, "execution") }.exceptionOrNull()
        assertTrue(failure is ResearchSchemaIncompatible)
        assertEquals(2, (failure as ResearchSchemaIncompatible).observedVersion)
        assertEquals("execution", failure.recordKind)
    }

    @Test fun newerNestedAndLegacyAcceptedTasksAreNotTreatedAsCurrentSchema() {
        val raw = """{"schemaVersion":1,"accepted":{"schemaVersion":3,"new_field":"retained"}}"""
        assertTrue(runCatching { ResearchSchemaCompatibility.requireSupportedEnvelope(raw, "execution") }.exceptionOrNull() is ResearchSchemaIncompatible)
        assertTrue(runCatching { ResearchSchemaCompatibility.requireSupportedEnvelope("""{"schemaVersion":3}""", "accepted-task") }.exceptionOrNull() is ResearchSchemaIncompatible)
        assertTrue(runCatching { ResearchExecutionRecord.accept(task().copy(schemaVersion = 2)) }.exceptionOrNull() is ResearchSchemaIncompatible)
        assertTrue(runCatching { ResearchExecutionRecord.accept(task()).copy(accepted = task().copy(schemaVersion = 2)).validated() }.exceptionOrNull() is ResearchSchemaIncompatible)
    }

    @Test fun absentLegacyVersionIsSupportedAndMalformedVersionIsNotAnUpgrade() {
        ResearchSchemaCompatibility.requireSupportedEnvelope("""{"taskText":"legacy"}""", "accepted-task")
        listOf("0", "-1", "\"2\"", "false", "null").forEach { version ->
            val result = runCatching { ResearchSchemaCompatibility.requireSupportedEnvelope("{\"schemaVersion\":$version}", "accepted-task") }
            assertTrue(result.isFailure)
            assertFalse(result.exceptionOrNull() is ResearchSchemaIncompatible)
        }
    }

    @Test fun acceptingNewerTaskCannotCreateAReplacementAttemptOrWriteFiles() = runBlocking {
        val directory = Files.createTempDirectory("future-research-task").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val failure = runCatching { store.accept(task().copy(schemaVersion = 2), false) }.exceptionOrNull()
            assertTrue(failure is ResearchSchemaIncompatible)
            assertTrue(store.executions.value.isEmpty())
            assertTrue(directory.listFiles().orEmpty().isEmpty())
            assertEquals(task(), store.accept(task(), false))
        } finally {
            directory.deleteRecursively()
        }
    }
}
