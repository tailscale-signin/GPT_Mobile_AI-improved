package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.WorkerParameters
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareGovernor
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayNetworkRecoveryMonitor
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GatewayPassiveSyncRoutesTest {
    private val healthy = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)
    private val selected = GitHubConversationContext("github", "owner", "repo", "main", "a".repeat(40), "profile")
    private val android = Context()
    private val settings = SettingRepository()
    private val rooms = ChatRoomV2Dao()
    private val conditions = GatewayIndexSyncConditions(android)
    private val graphs = GatewayGraphRepository()
    private val service = GatewayIndexSyncService(settings, rooms, graphs, conditions)

    @Before fun reset() {
        DeviceHardwareGovernor.current = healthy
        DeviceHardwareGovernor.failure = null
        AppLogRecorder.events.clear()
        settings.features = settings.features.copy(conversationGitHub = mapOf(1 to selected))
    }

    @Test fun androidObservationPreservesLanRoutesAndRespectsMetering() {
        val network = requireNotNull(android.connectivity)
        for (transport in listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_VPN)) {
            network.capabilities = NetworkCapabilities(transports = setOf(transport))
            assertTrue(conditions.observe(false).allowed)
        }
        network.capabilities = NetworkCapabilities(capabilities = setOf(NetworkCapabilities.NET_CAPABILITY_VALIDATED), transports = emptySet())
        assertEquals(GatewayIndexSyncPolicy.Reason.METERED_NETWORK, conditions.observe(false).reason)
        assertTrue(conditions.observe(true).allowed)
    }

    @Test fun missingAndroidServicesCapabilitiesAndSensorsRemainUnknown() {
        android.connectivity = null
        assertEquals(GatewayIndexSyncPolicy.Reason.NETWORK_UNKNOWN, conditions.observe(false).reason)
        android.connectivity = ConnectivityManager().apply { activeNetwork = null }
        assertEquals(GatewayIndexSyncPolicy.Reason.NETWORK_UNAVAILABLE, conditions.observe(false).reason)
        android.connectivity = ConnectivityManager().apply { capabilities = null }
        assertEquals(GatewayIndexSyncPolicy.Reason.NETWORK_UNKNOWN, conditions.observe(false).reason)
        android.connectivity = ConnectivityManager().apply { failure = SecurityException("denied") }
        assertEquals(GatewayIndexSyncPolicy.Reason.NETWORK_UNKNOWN, conditions.observe(false).reason)
        android.connectivity = ConnectivityManager()
        DeviceHardwareGovernor.failure = IllegalStateException("sensor unavailable")
        assertEquals(GatewayIndexSyncPolicy.Reason.HARDWARE_UNKNOWN, conditions.observe(false).reason)
    }

    @Test fun sensorCancellationIsNotConvertedIntoUnknownHealthyOrDeferredSuccess() {
        DeviceHardwareGovernor.failure = CancellationException("stop")
        assertTrue(runCatching { conditions.observe(false) }.exceptionOrNull() is CancellationException)
    }

    @Test fun serviceDefersBeforeCapabilitiesAndRetainsNormalRetryBudget() = runBlocking {
        DeviceHardwareGovernor.current = healthy.copy(isPowerSaveMode = true)
        repeat(4) { assertEquals(300_000L, service.synchronizeKnownRepositories()) }
        assertEquals(0, graphs.client.reads.get())
        assertTrue(graphs.requests.isEmpty())
        assertTrue(AppLogRecorder.events.any { "RESOURCE_DEFERRAL" in it && "BATTERY_SAVER" in it })
        DeviceHardwareGovernor.current = healthy
        service.synchronizeKnownRepositories()
        assertEquals(1, graphs.client.reads.get())
        assertEquals(2, graphs.requests.size)
        assertEquals(JsonPrimitive(16), graphs.requests.last()["sync_page_size"])
    }

    @Test fun meteredOptInIsReadFromCurrentSettingsOnEverySlice() = runBlocking {
        requireNotNull(android.connectivity).capabilities = NetworkCapabilities(capabilities = emptySet())
        assertEquals(300_000L, service.synchronizeKnownRepositories())
        assertTrue(graphs.requests.isEmpty())
        settings.features = settings.features.copy(readiness = settings.features.readiness.copy(warmMeteredNetworks = true))
        assertEquals(90_000L, service.synchronizeKnownRepositories())
        assertTrue(graphs.requests.isNotEmpty())
    }

    @Test fun privateTemporaryAndLockedRoomsRemainIneligibleEvenWithHealthyConditions() = runBlocking {
        val room = rooms.rooms.single()
        for (blocked in listOf(room.copy(isTemporary = true), room.copy(privacyModeEnabled = true), room.copy(privacyModeLocked = true))) {
            rooms.rooms = listOf(blocked)
            service.synchronizeKnownRepositories()
        }
        assertEquals(0, graphs.client.reads.get())
        assertTrue(graphs.requests.isEmpty())
    }

    @Test fun foregroundWorkPreemptsAnAutomaticReadBeforeAnyCheckpointWrite() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        graphs.read = {
            entered.complete(Unit)
            never.await()
            error("unreachable")
        }
        val transfer = async { service.synchronizeKnownRepositories() }
        entered.await()
        ReadinessWorkloadSignals.enter().use {
            assertEquals(90_000L, withTimeout(2_000) { transfer.await() })
        }
        assertTrue(graphs.state.writes.isEmpty())
        assertEquals(1, graphs.requests.size)
    }

    @Test fun workerStillObservesEngineeringWhileOptionalIndexIsDeferred() = runBlocking {
        DeviceHardwareGovernor.current = healthy.copy(batteryPct = 10)
        val engineering = GatewayEngineeringRepository()
        val result = GatewayEngineeringSyncWorker(android, WorkerParameters(), engineering, service).doWork()
        assertEquals("SUCCESS", result.kind)
        assertEquals(1, engineering.observations.get())
        assertEquals(0, graphs.client.reads.get())
        assertTrue(AppLogRecorder.events.any { "RESOURCE_DEFERRAL" in it })
    }

    @Test fun monitorStillRecoversSavedJobsWhileOptionalIndexIsDeferred() = runBlocking {
        DeviceHardwareGovernor.current = healthy.copy(isPowerSaveMode = true)
        val coordinator = AgentRunCoordinator()
        val chat = ChatRepository().apply { recoverable = listOf(AgentRun()) }
        val engineering = GatewayEngineeringRepository()
        val monitor = GatewayNetworkRecoveryMonitor(android, coordinator, chat, settings, ResearchArchiveRepository(), service, engineering) { error("Passive recovery cannot request owner controls") }
        try {
            monitor.start()
            withTimeout(2_000) { while (coordinator.recoveries.get() == 0 || engineering.observations.get() == 0 || AppLogRecorder.events.none { "RESOURCE_DEFERRAL" in it }) delay(5) }
            assertEquals(0, graphs.client.reads.get())
            assertEquals(1, coordinator.recoveries.get())
            assertTrue(engineering.restorations.get() > 0)
            DeviceHardwareGovernor.current = healthy
            val network = requireNotNull(android.connectivity)
            network.activeNetwork = Network(2)
            network.callback!!.onCapabilitiesChanged(network.activeNetwork!!, network.capabilities!!)
            withTimeout(2_000) { while (graphs.requests.isEmpty()) delay(5) }
            assertTrue(graphs.client.reads.get() > 0)
        } finally {
            // Test cleanup only; production process ownership/lifecycle is not qualified here.
            val field = monitor.javaClass.getDeclaredField("scope").apply { isAccessible = true }
            (field.get(monitor) as CoroutineScope).cancel()
        }
    }

    @Test fun offlineStartupRestoresEngineeringObservationAndForegroundReturnWakesIt() = runBlocking {
        val network = requireNotNull(android.connectivity)
        network.activeNetwork = null
        val engineering = GatewayEngineeringRepository()
        val monitor = GatewayNetworkRecoveryMonitor(android, AgentRunCoordinator(), ChatRepository(), settings, ResearchArchiveRepository(), service, engineering) { error("Passive recovery cannot request owner controls") }
        try {
            monitor.start()
            withTimeout(2_000) { while (engineering.restorations.get() == 0) delay(5) }
            assertEquals(0, engineering.observations.get())
            network.activeNetwork = Network(1)
            // No callback: Android has returned on the same configured network.
            monitor.onForeground()
            withTimeout(2_000) { while (engineering.observations.get() == 0) delay(5) }
            assertTrue(engineering.restorations.get() >= 2)
            assertEquals(1, engineering.observations.get())
        } finally {
            val field = monitor.javaClass.getDeclaredField("scope").apply { isAccessible = true }
            (field.get(monitor) as CoroutineScope).cancel()
        }
    }

    @Test fun aNewAcceptedEngineeringObservationWakesAnUnchangedNetwork() = runBlocking {
        val engineering = GatewayEngineeringRepository().apply { observation = GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.IDLE, 60_000) }
        val monitor = GatewayNetworkRecoveryMonitor(android, AgentRunCoordinator(), ChatRepository(), settings, ResearchArchiveRepository(), service, engineering) { error("Passive recovery cannot request owner controls") }
        try {
            monitor.start()
            withTimeout(2_000) { while (engineering.observations.get() == 0) delay(5) }
            val initial = engineering.observations.get()
            engineering.observationRequests.value++
            withTimeout(2_000) { while (engineering.observations.get() == initial) delay(5) }
            assertTrue(engineering.restorations.get() >= 2)
        } finally {
            val field = monitor.javaClass.getDeclaredField("scope").apply { isAccessible = true }
            (field.get(monitor) as CoroutineScope).cancel()
        }
    }

    @Test fun unavailableForegroundNetworkObservationDefersWithoutLosingSavedRecovery() = runBlocking {
        val network = requireNotNull(android.connectivity)
        network.activeNetwork = null
        val engineering = GatewayEngineeringRepository()
        val monitor = GatewayNetworkRecoveryMonitor(android, AgentRunCoordinator(), ChatRepository(), settings, ResearchArchiveRepository(), service, engineering) { error("Passive recovery cannot request owner controls") }
        try {
            monitor.start()
            withTimeout(2_000) { while (engineering.restorations.get() == 0) delay(5) }
            network.activeNetwork = Network(1)
            network.failure = SecurityException("network observation unavailable")
            monitor.onForeground()
            assertFalse(monitor.routeAvailable.value)
            assertEquals(0, engineering.observations.get())
            assertTrue(AppLogRecorder.events.any { "FOREGROUND_ROUTE_UNAVAILABLE" in it })
            network.failure = null
            monitor.onForeground()
            withTimeout(2_000) { while (engineering.observations.get() == 0) delay(5) }
            assertTrue(monitor.routeAvailable.value)
        } finally {
            val field = monitor.javaClass.getDeclaredField("scope").apply { isAccessible = true }
            (field.get(monitor) as CoroutineScope).cancel()
        }
    }

    @Test fun resourceDeferredEngineeringWorkerRetainsItsCheckpointWithoutARetry() = runBlocking {
        val engineering = GatewayEngineeringRepository().apply { observation = GatewayObservationPolicy.deferred(GatewayObservationPolicy.Reason.DEVICE_PRESSURE) }
        val result = GatewayEngineeringSyncWorker(android, WorkerParameters(), engineering, service).doWork()
        assertEquals("SUCCESS", result.kind)
        assertEquals("PENDING", result.data.getString("observation"))
        assertEquals("GATEWAY", result.data.getString("executionOwner"))
        assertEquals(1, engineering.observations.get())
    }

    @Test fun acceptedEngineeringConditionsConserveStatusReadsOnMeteredOrBatterySaverRoutes() {
        val acceptedConditions = GatewayEngineeringObservationConditions(android)
        requireNotNull(android.connectivity).capabilities = NetworkCapabilities(capabilities = emptySet())
        val metered = acceptedConditions.observe()
        assertTrue(metered.allowed)
        assertEquals(4, metered.maxJobs)
        assertEquals(1, metered.maxPages)
        assertEquals(GatewayObservationPolicy.Reason.METERED_NETWORK, metered.reason)
        DeviceHardwareGovernor.current = healthy.copy(isPowerSaveMode = true)
        val saver = acceptedConditions.observe()
        assertTrue(saver.allowed)
        assertEquals(300_000L, saver.nextCheckMillis)
        assertEquals(GatewayObservationPolicy.Reason.BATTERY_SAVER, saver.reason)
        DeviceHardwareGovernor.current = healthy.copy(thermalState = DeviceThermalState.SEVERE)
        assertFalse(acceptedConditions.observe().allowed)
    }

    @Test fun resourceChangeAfterAReceivedPageCommitsItAndResumesItsExactCursor() = runBlocking {
        val all = listOf(row("a.kt"), row("b.kt"))
        var transferred = 0
        graphs.read = { request ->
            if (request["action"] == JsonPrimitive("status")) {
                buildJsonObject { put("observed_branch_head", selected.commitSha) }
            } else {
                val offset = (request["sync_offset"] as? JsonPrimitive)?.intOrNull ?: 0
                transferred++
                if (offset == 0) {
                    DeviceHardwareGovernor.current = healthy.copy(isPowerSaveMode = true)
                    page(all, all.take(1), 0, 1)
                } else {
                    page(all, all.drop(1), offset, null)
                }
            }
        }
        assertEquals(300_000L, service.synchronizeKnownRepositories())
        assertEquals(1, transferred)
        val retained = GatewayRepositoryIndexMirror(graphs.state, "owner/repo|main").request(selected.commitSha)
        assertEquals(JsonPrimitive(1), retained["sync_offset"])
        assertEquals(JsonPrimitive("d".repeat(32)), retained["transfer_id"])
        assertTrue(AppLogRecorder.events.any { "RESOURCE_DEFERRAL" in it && "transfer_offset=1" in it })
        DeviceHardwareGovernor.current = healthy
        val resumed = GatewayIndexSyncService(settings, rooms, graphs, conditions)
        assertEquals(90_000L, resumed.synchronizeKnownRepositories())
        assertEquals(2, transferred)
        val mirror = GatewayRepositoryIndexMirror(graphs.state, "owner/repo|main")
        assertEquals(JsonPrimitive(selected.commitSha), mirror.snapshot()?.get("commit_sha"))
        assertEquals(null, mirror.request(selected.commitSha)["sync_offset"])
    }

    @Test fun permissionRevokedAfterResponseStillPreventsPageCommit() = runBlocking {
        val all = listOf(row("a.kt"))
        graphs.read = { request ->
            if (request["action"] == JsonPrimitive("status")) {
                buildJsonObject { put("observed_branch_head", selected.commitSha) }
            } else {
                rooms.rooms = listOf(rooms.rooms.single().copy(privacyModeEnabled = true))
                page(all, all, 0, null)
            }
        }
        service.synchronizeKnownRepositories()
        assertTrue(graphs.state.writes.isEmpty())
        assertTrue(AppLogRecorder.events.any { "PERMISSION_REVOKED" in it })
    }

    @Test fun directGraphSynchronizationKeepsItsExistingAuthorityWithoutImplicitResourcePolicy() = runBlocking {
        DeviceHardwareGovernor.current = healthy.copy(isPowerSaveMode = true)
        assertFalse(graphs.synchronize(selected))
        assertEquals(1, graphs.client.reads.get())
        assertTrue(graphs.requests.isNotEmpty())
        graphs.sourceAllowed = false
        assertTrue(runCatching { graphs.synchronize(selected) }.exceptionOrNull() is GatewayGraphAdmissionException)
    }

    @Test fun resourceDeferralHasNoFalseNetworkOrPermissionRepairInstruction() {
        val decision = GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.BATTERY_SAVER)
        val observation = GatewayIndexSyncObservation.deferred(failure = GatewayIndexSyncDeferred(decision))
        assertEquals("RESOURCE_DEFERRAL", observation["failure_kind"])
        assertEquals("BATTERY_SAVER", observation["reason"])
        assertEquals("WAIT_FOR_AUTOMATIC_SYNC_CONDITIONS", observation["repair_action"])
        assertEquals(false, observation["sync_complete"])
        assertEquals("NOT_ESTABLISHED", observation["coverage"])
        assertNotNull(GatewayIndexSyncPolicy.deferralMessage(decision.status()))
    }

    private fun row(path: String): JsonObject {
        val payload = buildJsonObject {
            put("path", path)
            put("blob_sha", selected.commitSha)
            put("source_level_only", true)
            put("runtime_verified", false)
        }.toString()
        val bytes = ByteArrayOutputStream()
        DeflaterOutputStream(bytes).use { it.write(payload.encodeToByteArray()) }
        return buildJsonObject {
            put("path", path)
            put("blob_sha", selected.commitSha)
            put("digest", GitHubRepositoryStateStore.digest(payload))
            put("encoding", "zlib-base64")
            put("payload", Base64.getEncoder().encodeToString(bytes.toByteArray()))
        }
    }

    private fun page(all: List<JsonObject>, rows: List<JsonObject>, offset: Int, next: Int?): JsonObject = buildJsonObject {
        val generation = GitHubRepositoryStateStore.digest(all.sortedBy { it.getValue("path").jsonPrimitive.content }.joinToString("") { "${it.getValue("path").jsonPrimitive.content}\u0000${it.getValue("blob_sha").jsonPrimitive.content}\u0000${it.getValue("digest").jsonPrimitive.content}\n" })
        put("status", if (next == null) "SYNCHRONIZED" else "UPDATING")
        put(
            "graph",
            buildJsonObject {
                put("repository", "owner/repo")
                put("branch", "main")
                put("commit_sha", selected.commitSha)
                put("coverage_complete", true)
            }
        )
        put("generation", generation)
        put("access_scope", "c".repeat(32))
        put("transfer_id", "d".repeat(32))
        put("delta", false)
        put("offset", offset)
        put("next_offset", next?.let(::JsonPrimitive) ?: JsonNull)
        put("records", JsonArray(rows))
        put("record_count", all.size)
        put("change_count", all.size)
        put("observed_branch_head", selected.commitSha)
    }
}
