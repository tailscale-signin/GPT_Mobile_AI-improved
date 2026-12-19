package dev.chungjungsoo.gptmobile.data.github

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteHandoff
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteSelection
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GatewayEngineeringStoreTest {
    private lateinit var db: ChatDatabaseV2
    private val settings = mockk<SettingRepository>()
    private var saved = AppFeatureSettings()
    private var failSettingsCommit = false

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        coEvery { settings.getFeatureSettings() } answers { saved }
        coEvery { settings.mutateFeatureSettings(any()) } answers {
            if (failSettingsCommit) throw IOException("process stopped before preferences commit")
            saved = firstArg<(AppFeatureSettings) -> AppFeatureSettings>()(saved)
            saved
        }
    }

    @After fun close() = db.close()

    private fun binding(number: Int) = GatewayEngineeringBinding(
        "gateway-profile",
        "http://192.168.1.9:8090",
        GatewayEngineeringRequest("owner/repo", "work", "main", "Saved task $number", "model", chatId = 7, requestId = "command-$number", profileId = "selected-profile"),
        principalId = "owner",
        updates = listOf(GatewayEngineeringUpdate(0, "PLAN", "Accepted $number", 1.0))
    )

    @Test fun interruptedDataStoreMigrationIsIdempotentAndKeepsMoreThanSixtyFourRequests() = runBlocking {
        val legacy = (1..80).map(::binding)
        saved = saved.copy(gatewayEngineeringJobs = legacy)
        failSettingsCommit = true
        val store = GatewayEngineeringStore(db, settings)
        assertTrue(runCatching { store.migrateLegacy() }.isFailure)
        assertEquals(80, db.gatewayJobDao().bindings(null).size)
        assertEquals(legacy, saved.gatewayEngineeringJobs)
        assertNotNull(db.gatewayJobDao().migration(GatewayEngineeringStore.MIGRATION_KEY))
        failSettingsCommit = false
        store.migrateLegacy()
        store.migrateLegacy()
        assertTrue(saved.gatewayEngineeringJobs.isEmpty())
        assertEquals(80, store.bindings().size)
        assertEquals(1, db.gatewayJobDao().events("command-1").size)
    }

    @Test fun restoredLegacyBlobCannotOverwriteAnAlreadyAdvancedNormalizedBinding() = runBlocking {
        val original = binding(1)
        saved = saved.copy(gatewayEngineeringJobs = listOf(original))
        val store = GatewayEngineeringStore(db, settings)
        store.migrateLegacy()
        val advanced = original.copy(syncedRevision = 2, seenRevision = 2, updates = original.updates + GatewayEngineeringUpdate(2, "READ", "Newer server checkpoint", 2.0))
        store.save(advanced)
        saved = saved.copy(gatewayEngineeringJobs = listOf(original, binding(2)))
        store.migrateLegacy()
        assertEquals(2, store.bindings().size)
        assertEquals(2, store.bindings().first { it.request.requestId == "command-1" }.syncedRevision)
        assertEquals(listOf(0, 2), db.gatewayJobDao().events("command-1").map { it.revision })
    }

    @Test fun pendingCommandFingerprintAndOriginalMessageIdentitiesAreImmutableBeforeDispatch() = runBlocking {
        val store = GatewayEngineeringStore(db, settings)
        val pending = binding(1).copy(localUserMessageId = 11, localAssistantMessageId = 12, localRunId = "run")
        store.add(pending)
        val row = requireNotNull(db.gatewayJobDao().submission("command-1"))
        assertEquals("PENDING", row.state)
        assertEquals(11, row.userMessageId)
        assertEquals(12, row.assistantMessageId)
        assertEquals("run", row.runId)
        store.add(pending)
        assertTrue(runCatching { store.add(pending.copy(request = pending.request.copy(objective = "A different task"))) }.isFailure)
        assertEquals(row, db.gatewayJobDao().submission("command-1"))
    }

    @Test fun activityWindowsRetainAllEventsAndUseStableRevisionCursors() = runBlocking {
        val store = GatewayEngineeringStore(db, settings)
        val original = binding(1).copy(
            updates = (1..501).map { GatewayEngineeringUpdate(it, "READ", "Observation $it", it.toDouble()) },
            syncedRevision = 501,
            seenRevision = 450
        )
        store.add(original)
        val cached = store.bindings(7).single()
        assertEquals((302..501).toList(), cached.updates.map { it.revision })
        assertEquals(501, cached.retainedUpdateCount)
        assertEquals(51, cached.unreadUpdateCount)
        assertEquals(501, db.gatewayJobDao().events(original.request.requestId).size)

        val older = store.activityPage(original.request.requestId, 302)
        assertEquals((102..301).toList(), older.updates.map { it.revision })
        assertEquals(102, older.nextBeforeRevision)
        val header = requireNotNull(store.bindingHeader(original.request.requestId))
        store.save(header.copy(updates = listOf(GatewayEngineeringUpdate(502, "READ", "New arrival", 502.0)), syncedRevision = 502))
        assertEquals(older, store.activityPage(original.request.requestId, 302))

        val earliest = store.activityPage(original.request.requestId, older.nextBeforeRevision)
        assertEquals((1..101).toList(), earliest.updates.map { it.revision })
        assertEquals(null, earliest.nextBeforeRevision)
        assertTrue(!earliest.hasMore)
        val reopened = GatewayEngineeringStore(db, settings)
        assertEquals(earliest, reopened.activityPage(original.request.requestId, 102))
        assertEquals(original.request, requireNotNull(reopened.bindingHeader(original.request.requestId)).request)
    }

    @Test fun savingMetadataDoesNotDropHistoryOrRewriteTheAcceptedRequest() = runBlocking {
        val store = GatewayEngineeringStore(db, settings)
        val original = binding(1).copy(
            updates = (1..501).map { GatewayEngineeringUpdate(it, "READ", "Observation $it", it.toDouble()) },
            syncedRevision = 501
        )
        store.add(original)
        val header = requireNotNull(store.bindingHeader(original.request.requestId))
        assertTrue(header.updates.isEmpty())
        assertTrue(store.bindings(7, includeUpdates = false).single().updates.isEmpty())
        store.save(header.copy(seenRevision = 501))
        val restored = store.bindings(7).single()
        assertEquals(original.request, restored.request)
        assertEquals(200, restored.updates.size)
        assertEquals(501, restored.retainedUpdateCount)
        assertEquals(0, restored.unreadUpdateCount)
        assertEquals(501, db.gatewayJobDao().events(original.request.requestId).size)
    }

    @Test fun readHandoffAndCursorShareTheOriginalRoomTransactionAndSurviveStoreRecreation() = runBlocking {
        val executionId = "bind_" + "b".repeat(32)
        val execution = buildJsonObject { put("binding_id", executionId) }
        val original = binding(1).let {
            it.copy(
                request = it.request.copy(executionBindingId = executionId),
                principalId = "paired:phone",
                gatewayId = "pc",
                syncedRevision = 3,
                executionAdmission = GatewayExecutionAdmission(execution, JsonObject(emptyMap())),
                job = GatewayEngineeringJob(
                    "eng_" + "a".repeat(32), it.request.repository, it.request.branch, state = "IMPLEMENT", revision = 5, createdAt = 1.0, deadline = 300.0,
                    message = "Working", principalId = "paired:phone", gatewayId = "pc", chatId = it.request.chatId, executionBindingId = executionId,
                    executionBinding = execution, conversationId = "conversation"
                )
            )
        }
        val store = GatewayEngineeringStore(db, settings)
        store.add(original)
        val prepared = original.copy(
            readRouteHandoffs = listOf(
                GatewayReadRouteHandoff(
                    GatewayReadRouteSelection(
                        "a".repeat(32), "b".repeat(32), "c".repeat(32),
                        "https://alternate.example:9443", "https://original.example:9443", "d".repeat(64), original.readRouteScope(), 100, 5, 3
                    )
                )
            )
        )
        store.save(prepared)
        val reopened = GatewayEngineeringStore(db, settings)
        assertEquals(prepared.readRouteHandoffs, requireNotNull(reopened.bindingHeader(original.request.requestId)).readRouteHandoffs)
        val observed = prepared.copy(syncedRevision = 5).withObservedReadRoute(200)
        reopened.save(observed)
        assertTrue(
            runCatching {
                reopened.save(
                    observed.copy(
                        readRouteHandoffs = emptyList(),
                        syncedRevision = 6,
                        updates = listOf(GatewayEngineeringUpdate(6, "READ", "Invalid dropped receipt", 6.0))
                    )
                )
            }.isFailure
        )
        val retained = requireNotNull(reopened.bindingHeader(original.request.requestId))
        assertEquals(5, retained.syncedRevision)
        assertEquals("OBSERVED", retained.readRouteHandoffs.single().state)
        assertEquals(listOf(0), db.gatewayJobDao().events(original.request.requestId).map { it.revision })
    }
}
