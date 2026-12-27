package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModelStore
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringClient
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlState
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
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
}
