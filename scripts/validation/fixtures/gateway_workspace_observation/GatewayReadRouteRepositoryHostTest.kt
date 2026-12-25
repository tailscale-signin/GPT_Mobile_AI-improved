package dev.chungjungsoo.gptmobile.data.github

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Executes production handoff/polling and save transaction bodies; HTTP and Room are declared ports. */
class GatewayReadRouteRepositoryHostTest {
    private class Fixture {
        private val executionId = "bind_" + "b".repeat(32)
        private val execution = buildJsonObject {
            put("binding_id", executionId)
            put("profile_id", "original-profile")
            put("model", "original-model")
        }
        val original = WorkspaceObservationFixture.binding().let { original ->
            original.copy(
                request = original.request.copy(executionBindingId = executionId),
                executionAdmission = GatewayExecutionAdmission(execution),
                syncedRevision = 3,
                job = original.job!!.copy(
                    id = "eng_" + "a".repeat(32), chatId = original.request.chatId, executionBindingId = executionId,
                    executionBinding = execution, taskScope = original.request.taskScope, conversationId = "original-conversation",
                    acceptedAt = 1.0, serverNow = 2.0, deadline = 300.0, detachSafe = true
                )
            )
        }
        val store = GatewayEngineeringStore(original)
        val client = WorkspaceHostClient(WorkspaceObservationFixture.board().copy(jobId = original.job!!.id))
        val history = WorkspaceHostHistory(WorkspaceHostIdentity(original.gatewayId!!, original.principalId!!))
        fun repository() = GatewayEngineeringRepository(store, null, client, history)
        suspend fun handoff(repository: GatewayEngineeringRepository = repository()) = repository.handoffReadOnly(original.request.requestId, original.job!!, client.routes.single().id)
    }

    @Test fun handoffIsRetainedBeforeFirstGetAndObservedWithTheOriginalCursorAndIdentity() = runBlocking {
        val fixture = Fixture()
        fixture.client.onGet = {
            val saved = fixture.store.retained!!
            assertEquals("PREPARED", saved.readRouteHandoffs.single().state)
            assertEquals(fixture.original.syncedRevision, saved.syncedRevision)
            assertEquals(fixture.original.request, saved.request)
        }
        val result = fixture.handoff()
        val receipt = result.readRouteHandoffs.single()
        assertEquals("OBSERVED", receipt.state)
        assertEquals(fixture.original.readRouteScope(), receipt.selection.scope)
        assertEquals(3, receipt.selection.startingCursor)
        assertEquals(5, receipt.observedCursor)
        assertEquals(fixture.original.job!!.executionBinding, result.job!!.executionBinding)
        assertEquals(receipt.selection, fixture.client.observedReadConfigs.single().gatewayReadRoute)
        assertTrue(fixture.history.observedCommands.isEmpty())
        assertEquals(2, fixture.store.saves)
    }

    @Test fun interruptedReadRestoresTheSamePreparedReceiptAndResumesWithoutRecreatingWork() = runBlocking {
        val fixture = Fixture()
        val repository = fixture.repository()
        fixture.client.jobFailure = IOException("read interrupted")
        assertTrue(runCatching { fixture.handoff(repository) }.isFailure)
        val interrupted = fixture.store.retained!!
        assertEquals("PREPARED", interrupted.readRouteHandoffs.single().state)
        assertEquals(3, interrupted.syncedRevision)
        val restored = Json.decodeFromString<GatewayEngineeringBinding>(Json.encodeToString(interrupted))
        fixture.store.retained = restored
        fixture.client.jobFailure = null
        val observed = fixture.repository().observe(restored.request.requestId)
        assertEquals(interrupted.readRouteHandoffs.single().selection, observed.readRouteHandoffs.single().selection)
        assertEquals("OBSERVED", observed.readRouteHandoffs.single().state)
        assertEquals(fixture.original.job!!.id, observed.job!!.id)
        assertEquals(2, fixture.client.jobReads)
        assertTrue(fixture.history.observedCommands.isEmpty())
    }

    @Test fun checkpointFailurePreventsEveryTaskReadAndLeavesNoHandoff() = runBlocking {
        val fixture = Fixture()
        fixture.store.beforeSave = { throw IOException("durable store unavailable") }
        assertTrue(runCatching { fixture.handoff() }.isFailure)
        assertEquals(0, fixture.client.jobReads)
        assertTrue(fixture.store.retained!!.readRouteHandoffs.isEmpty())
        assertEquals(0, fixture.store.saves)
    }

    @Test fun staleTapPrivacyOrChangedConnectionCannotCreateAHandoff() = runBlocking {
        val fixture = Fixture()
        val repository = fixture.repository()
        assertTrue(runCatching { repository.handoffReadOnly(fixture.original.request.requestId, fixture.original.job!!.copy(revision = 4), fixture.client.routes.single().id) }.isFailure)
        repository.conversations.permitted = false
        assertTrue(runCatching { fixture.handoff(repository) }.isFailure)
        repository.conversations.permitted = true
        fixture.client.onPrepareRoute = { repository.configurationRevision = "f".repeat(64) }
        assertTrue(runCatching { fixture.handoff(repository) }.isFailure)
        assertEquals(0, fixture.store.saves)
        assertEquals(0, fixture.client.jobReads)
    }

    @Test fun responseRevocationDoesNotAdvanceCursorOrMarkPreparedReceiptObserved() = runBlocking {
        val fixture = Fixture()
        fixture.client.onGet = { fixture.client.readRouteAvailable = false }
        assertTrue(runCatching { fixture.handoff() }.isFailure)
        val retained = fixture.store.retained!!
        assertEquals("PREPARED", retained.readRouteHandoffs.single().state)
        assertEquals(3, retained.syncedRevision)
        assertEquals(1, fixture.store.saves)
        assertFalse(retained.job!!.controls.isCurrent)
    }

    @Test fun foreignExecutionTaskOrConversationResponseCannotCloseAReadHandoff() = runBlocking {
        for (kind in listOf("execution", "principal", "conversation", "repository")) {
            val fixture = Fixture()
            val repository = fixture.repository()
            val original = fixture.original.job!!
            fixture.client.job = when (kind) {
                "execution" -> original.copy(executionBinding = buildJsonObject { put("binding_id", "foreign") })
                "principal" -> original.copy(principalId = "foreign")
                "conversation" -> original.copy(conversationId = "foreign")
                else -> original.copy(repository = "other/repo")
            }
            assertTrue(kind, runCatching { fixture.handoff(repository) }.isFailure)
            assertEquals("PREPARED", fixture.store.retained!!.readRouteHandoffs.single().state)
            assertEquals(fixture.original.job, fixture.store.retained!!.job)
        }
    }

    @Test fun terminalTaskStillRequiresReadbackBeforeHandoffIsObserved() = runBlocking {
        val fixture = Fixture()
        val terminal = fixture.original.copy(job = fixture.original.job!!.copy(state = "COMPLETED"), syncedRevision = 5)
        fixture.store.retained = terminal
        val repository = fixture.repository()
        val result = repository.handoffReadOnly(terminal.request.requestId, terminal.job!!, fixture.client.routes.single().id)
        assertEquals(1, fixture.client.jobReads)
        assertEquals("OBSERVED", result.readRouteHandoffs.single().state)
    }

    @Test fun concurrentProgressCannotBeRewoundByTheFirstHandoff() = runBlocking {
        val fixture = Fixture()
        val latest = fixture.original.copy(
            job = fixture.original.job!!.copy(revision = fixture.original.job!!.revision + 1),
            syncedRevision = fixture.original.syncedRevision + 1
        )
        fixture.client.onPrepareRoute = { fixture.store.retained = latest }
        assertTrue(runCatching { fixture.handoff() }.isFailure)
        assertEquals(latest, fixture.store.retained)
        assertEquals(0, fixture.client.jobReads)
        assertEquals(0, fixture.store.saves)
    }

    @Test fun anObservedReceiptCannotBeInsertedWithoutItsPreparedCheckpoint() = runBlocking {
        val observed = Fixture().handoff()
        val other = Fixture()
        assertTrue(runCatching { other.store.save(observed) }.isFailure)
        assertEquals(other.original, other.store.retained)
        assertEquals(0, other.store.saves)
    }

    @Test fun firstReadSelectionCannotReplaceThePreviouslyStoredExecutionOrJob() = runBlocking {
        val fixture = Fixture()
        val replacement = fixture.original.copy(job = fixture.original.job!!.copy(id = "eng_" + "c".repeat(32)))
        fixture.client.onPrepareRoute = { fixture.store.retained = replacement }
        assertTrue(runCatching { fixture.handoff() }.isFailure)
        assertEquals(replacement, fixture.store.retained)
        assertEquals(0, fixture.client.jobReads)
    }

    @Test fun originalStoreTransactionRejectsReceiptDroppingAndIdentityRewrite() = runBlocking {
        val fixture = Fixture()
        val observed = fixture.handoff()
        for (replacement in listOf(
            observed.copy(readRouteHandoffs = emptyList()),
            observed.copy(request = observed.request.copy(objective = "different objective")),
            observed.copy(readRouteHandoffs = observed.readRouteHandoffs.map { it.copy(selection = it.selection.copy(scope = it.selection.scope.copy(principalId = "foreign"))) })
        )) {
            assertTrue(runCatching { fixture.store.save(replacement) }.isFailure)
            assertEquals(observed, fixture.store.retained)
        }
    }

    @Test fun legacyJobWithoutOriginalExecutionAdmissionCannotBorrowARoute() = runBlocking {
        val fixture = Fixture()
        fixture.store.retained = fixture.original.copy(executionAdmission = null)
        assertTrue(runCatching { fixture.handoff() }.isFailure)
        assertEquals(0, fixture.client.jobReads)
        assertEquals(0, fixture.store.saves)
    }

    @Test fun failedSecondCheckpointKeepsPreparedReceiptAndPriorCursor() = runBlocking {
        val fixture = Fixture()
        fixture.store.beforeSave = { if (fixture.store.saves > 0) throw IOException("observation commit failed") }
        assertTrue(runCatching { fixture.handoff() }.isFailure)
        assertEquals(1, fixture.client.jobReads)
        assertEquals(1, fixture.store.saves)
        assertEquals(3, fixture.store.retained!!.syncedRevision)
        assertEquals("PREPARED", fixture.store.retained!!.readRouteHandoffs.single().state)
    }
}
