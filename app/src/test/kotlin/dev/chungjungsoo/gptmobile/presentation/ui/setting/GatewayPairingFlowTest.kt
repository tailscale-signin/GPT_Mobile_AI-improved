package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModelStore
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringClient
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlState
import dev.chungjungsoo.gptmobile.data.repository.ProfileModelCatalog
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class GatewayPairingFlowTest {
    @Test fun explicitTapSendsOneRequestAndDoesNotSaveADeclinedPc() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
                val address = "127.0.0.1:${listener.localPort}"
                val expires = System.currentTimeMillis() / 1000 + 180
                val ticket = "ask_${expires}_${"1".repeat(24)}_${"2".repeat(64)}"
                val link = "gptmobile://gateway-control?installation_id=fixture&endpoint=https://127.0.0.1:8091" +
                    "&fingerprint=${"a".repeat(64)}&code=$ticket&expires=$expires&gateway_port=${listener.localPort}"
                val identity = GatewayEngineeringClient.ConnectionIdentity(
                    "fixture",
                    "network:shared",
                    null,
                    null,
                    approveConnection = link,
                    requiresPairingCode = true,
                    supportsPairingRequest = true
                )
                val settings = mockk<SettingRepository>()
                every { settings.observePlatformV2s() } returns flowOf(emptyList())
                every { settings.observeFeatureSettings() } returns flowOf()
                coEvery { settings.fetchPlatformV2s() } returns emptyList()
                val engineering = mockk<GatewayEngineeringClient>()
                coEvery { engineering.connectionIdentity(any()) } returns identity
                val controls = mockk<GatewayControlRepository>()
                val states = MutableStateFlow(emptyMap<String, GatewayControlState>())
                every { controls.states } returns states
                coEvery { controls.refresh(any()) } coAnswers {
                    val pc = firstArg<PlatformV2>()
                    val declined = states.value[pc.uid]?.phase == GatewayControlPhase.PAIRING
                    states.value = mapOf(pc.uid to GatewayControlState(message = if (declined) "Declined" else null))
                }
                coEvery { controls.requestPairing(any(), any(), any()) } coAnswers {
                    val pc = firstArg<PlatformV2>()
                    states.value = mapOf(pc.uid to GatewayControlState(GatewayControlPhase.PAIRING, deviceFingerprint = "AAAA BBBB CCCC"))
                }
                val model = GatewayControlViewModel(settings, controls, engineering, mockk(), mockk(), mockk())
                store.put("pairing", model)
                model.connectAddress(address)
                val pending = requireNotNull(model.pendingPc.first { it != null })
                assertNull(model.codePrompt.value)
                coVerify(exactly = 0) { settings.addPlatformV2(any()) }
                model.refresh(pending)
                model.pendingPc.first { it == null }
                assertEquals("Declined", model.error.value)
                coVerify(exactly = 1) { controls.requestPairing(pending, any(), any()) }
                coVerify(exactly = 0) { settings.addPlatformV2(any()) }
                coEvery { engineering.connectionIdentity(any()) } returns identity.copy(supportsPairingRequest = false)
                model.connectAddress(address)
                assertEquals(pending.uid, model.codePrompt.first { it != null }?.profile?.uid)
                coVerify(exactly = 1) { controls.requestPairing(any(), any(), any()) }
            }
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun firstSettingsFailureRetriesTheApprovedPcAndSavesOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        mockkConstructor(ProfileModelCatalog::class)
        try {
            coEvery { anyConstructed<ProfileModelCatalog>().load(any()) } returns emptyList()
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
                val saved = mutableListOf<PlatformV2>()
                val settings = mockk<SettingRepository>()
                every { settings.observePlatformV2s() } returns flowOf(emptyList())
                every { settings.observeFeatureSettings() } returns flowOf()
                coEvery { settings.fetchPlatformV2s() } coAnswers { saved.toList() }
                coEvery { settings.addPlatformV2(any()) } coAnswers { saved.add(firstArg<PlatformV2>()) }
                val controls = mockk<GatewayControlRepository>()
                val states = MutableStateFlow(emptyMap<String, GatewayControlState>())
                every { controls.states } returns states
                coEvery { controls.refresh(any()) } coAnswers {
                    val pc = firstArg<PlatformV2>()
                    val value = when (states.value[pc.uid]?.phase) {
                        null -> GatewayControlState(GatewayControlPhase.PAIRING, deviceFingerprint = "1111 2222 3333")
                        GatewayControlPhase.PAIRING -> GatewayControlState(GatewayControlPhase.STALE, awaitingFirstSettings = true)
                        else -> GatewayControlState(GatewayControlPhase.LIVE)
                    }
                    states.value = mapOf(pc.uid to value)
                }
                val model = GatewayControlViewModel(settings, controls, mockk(), mockk(), mockk(), mockk())
                store.put("reconnect", model)
                model.connectAddress("127.0.0.1:${listener.localPort}")
                val pending = requireNotNull(model.pendingPc.first { it != null })
                model.refresh(pending)
                runCurrent()
                assertEquals(pending, model.pendingPc.value)
                assertEquals(true, states.value[pending.uid]?.awaitingFirstSettings)
                assertEquals(0, saved.size)
                model.refresh(pending, forceNetwork = true)
                runCurrent()
                assertEquals(listOf(pending), saved)
                assertNull(model.pendingPc.value)
                assertEquals(pending.uid, model.connectedUid.value)
                coVerify(exactly = 0) { controls.requestPairing(any(), any(), any()) }
                coVerify(exactly = 1) { settings.addPlatformV2(pending) }
            }
        } finally {
            store.clear()
            unmockkConstructor(ProfileModelCatalog::class)
            Dispatchers.resetMain()
        }
    }

    @Test fun switchingPcsCancelsAnUnresponsiveRefreshAndChecksTheSelectedPcNow() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val a = PlatformV2(name = "A", apiUrl = "http://192.168.1.7:8090/v1", model = "test")
            val b = a.copy(uid = "b", name = "B", apiUrl = "http://192.168.1.8:8090/v1")
            val settings = mockk<SettingRepository>()
            every { settings.observePlatformV2s() } returns flowOf(listOf(a, b))
            every { settings.observeFeatureSettings() } returns flowOf()
            coEvery { settings.fetchPlatformV2s() } returns listOf(a, b)
            val controls = mockk<GatewayControlRepository>()
            every { controls.states } returns MutableStateFlow(mapOf(b.uid to GatewayControlState(GatewayControlPhase.LIVE)))
            val cancelled = CompletableDeferred<Unit>()
            coEvery { controls.refresh(a) } coAnswers {
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            coEvery { controls.refresh(b) } returns Unit
            val model = GatewayControlViewModel(settings, controls, mockk(), mockk(), mockk(), mockk())
            store.put("switch", model)
            model.refresh(a)
            runCurrent()
            model.refresh(a)
            model.refresh(b)
            runCurrent()
            assertEquals(true, cancelled.isCompleted)
            coVerify(exactly = 1) { controls.refresh(a) }
            coVerify(exactly = 1) { controls.refresh(b) }
            assertNull(model.error.value)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }
}
