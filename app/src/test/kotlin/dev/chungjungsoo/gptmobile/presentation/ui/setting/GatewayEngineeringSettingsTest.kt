package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionSetting
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPending
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlState
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairingLink
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPlugin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginOutput
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginPack
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginRequest
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayUpdateStatus
import dev.chungjungsoo.gptmobile.data.network.gateway.NearbyGateway
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.net.InetAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h1000dp-mdpi")
class GatewayEngineeringSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val profile = PlatformV2(uid = "selected-pc", name = "Selected PC", apiUrl = "http://100.90.1.2:8090/v1", model = "selected-model")
    private val endpoint = "https://100.90.1.2:8091"
    private val enabled = JsonObject(mapOf("engineering_enabled" to JsonPrimitive(true)))
    private val snapshot = GatewayControlSnapshot(
        schema = "gptmobile.gateway.settings.v1",
        installationId = "installation-selected-pc",
        principalId = "paired:selected-owner",
        revision = 7,
        observedAt = 1.0,
        desired = enabled,
        effective = enabled,
        writableFields = listOf("engineering_enabled"),
        role = "owner"
    )
    private val states = MutableStateFlow(mapOf(profile.uid to GatewayControlState(GatewayControlPhase.LIVE, snapshot, engineeringBindingConfirmed = true, targetEndpoint = endpoint)))
    private val busy = MutableStateFlow(false)
    private val pending = MutableStateFlow<PlatformV2?>(null)
    private val connected = MutableStateFlow<String?>(null)
    private val profiles = MutableStateFlow(listOf(profile))
    private val direct = MutableStateFlow<Map<Pair<String, String>, GatewayAdmissionSetting>>(emptyMap())
    private val model = mockk<GatewayControlViewModel>(relaxed = true).also { model ->
        every { model.automatic } returns MutableStateFlow<Boolean?>(true)
        every { model.exclusiveConnections } returns MutableStateFlow(emptySet())
        every { model.sharedConnections } returns MutableStateFlow(emptySet())
        every { model.profiles } returns profiles
        every { model.states } returns states
        every { model.busy } returns busy
        every { model.error } returns MutableStateFlow(null)
        every { model.codePrompt } returns MutableStateFlow(null)
        every { model.pendingPc } returns pending
        every { model.connectedUid } returns connected
        every { model.direct } returns direct
        every { model.networkOverview } returns MutableStateFlow(emptyMap())
        every { model.modelChoices } returns MutableStateFlow(emptyMap())
        every { model.modelStatus } returns MutableStateFlow(emptyMap())
    }

    private fun showDialog() {
        compose.setContent {
            MaterialTheme { GatewayControlSettingsDialog({}, initialProfileUid = profile.uid, model = model) }
        }
    }

    @Test fun directConnectionRequiresOneExplicitTapAndNeverOffersLegacyPairing() {
        states.value = mapOf(profile.uid to GatewayControlState(GatewayControlPhase.UNPAIRED))
        showDialog()
        verify(exactly = 0) { model.connectAddress(any(), any(), any(), any(), any()) }
        compose.onNodeWithTag("gateway_request").performScrollTo().performClick()
        verify(exactly = 1) { model.connectAddress(profile.apiUrl, savedUid = profile.uid) }
        val fingerprint = "A1B2 C3D4 E5F6"
        compose.runOnIdle {
            pending.value = profile
            profiles.value = emptyList()
            states.value = mapOf(profile.uid to GatewayControlState(GatewayControlPhase.PAIRING, deviceFingerprint = fingerprint, pairingExpiresAt = System.currentTimeMillis() / 1000 + 120))
        }
        compose.onNodeWithTag("gateway_pc_status").assertTextContains("Connecting")
        compose.onNodeWithTag("gateway_phone_key_fingerprint").assertDoesNotExist()
        compose.onNodeWithTag("gateway_request").assertDoesNotExist()
        compose.onNodeWithTag("gateway_pairing_code").assertDoesNotExist()
        compose.onNodeWithTag("gateway_cancel_pairing").assertDoesNotExist()
        verify(exactly = 0) { model.cancelPairing(any(), any()) }
        verify(exactly = 1) { model.connectAddress(any(), any(), any(), any(), any()) }
    }

    @Test fun livePcReplacesConnectionProgressWithoutRequiringAnotherTap() {
        pending.value = profile
        profiles.value = emptyList()
        states.value = mapOf(profile.uid to GatewayControlState(GatewayControlPhase.PAIRING, deviceFingerprint = "1234 ABCD 1234"))
        showDialog()
        compose.onNodeWithTag("gateway_pc_status").assertTextContains("Connecting")
        compose.runOnIdle {
            states.value = mapOf(profile.uid to GatewayControlState(GatewayControlPhase.LIVE, snapshot, engineeringBindingConfirmed = true))
            pending.value = null
            profiles.value = listOf(profile)
            connected.value = profile.uid
        }
        compose.onNodeWithTag("gateway_pc_status").assertTextContains("Connected")
        compose.onNodeWithTag("gateway_cancel_pairing").assertDoesNotExist()
        compose.onNodeWithText("Ready for engineering jobs").assertIsDisplayed()
        verify(exactly = 1) { model.consumeConnection(profile.uid) }
        verify(exactly = 0) { model.connectAddress(any(), any(), any(), any(), any()) }
    }

    @Test fun manualEntryRejectsCredentialsAndConnectsWithoutCodes() {
        val actions = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            MaterialTheme { GatewayManualAddress(false) { input, code -> actions += input to code } }
        }
        compose.onNodeWithTag("gateway_manual").performClick()
        val input = compose.onNodeWithTag("gateway_address")
        input.performTextReplacement("http://name:password@192.168.1.42")
        compose.onNodeWithTag("gateway_request").assertIsNotEnabled()
        input.performTextReplacement("192.168.1.42")
        compose.onNodeWithTag("gateway_request").performClick()
        compose.onNodeWithTag("gateway_use_code").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("192.168.1.42" to false), actions) }
        assertEquals("192.168.1.42:8090", gatewayDisplayAddress("192.168.1.42#never-render-this"))
    }

    @Test fun offlinePcRetriesSettingsWithoutSendingANewConnectionRequest() {
        profiles.value = emptyList()
        pending.value = profile
        states.value = mapOf(profile.uid to GatewayControlState(GatewayControlPhase.STALE, awaitingFirstSettings = true))
        showDialog()
        compose.onNodeWithTag("gateway_pc_status").assertTextContains("Waiting for PC settings")
        compose.onNodeWithTag("gateway_phone_key_fingerprint").assertDoesNotExist()
        compose.onNodeWithTag("gateway_cancel_pairing").assertDoesNotExist()
        val reconnect = compose.onNodeWithText("Reconnect").performScrollTo()
        io.mockk.clearMocks(model, answers = false)
        reconnect.performClick()
        verify(exactly = 1) { model.refresh(profile) }
        verify(exactly = 0) { model.leaveApprovedPc(profile) }
        verify(exactly = 0) { model.connectAddress(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { model.cancelPairing(any(), any()) }
    }

    @Test fun savedPcsWithIdenticalNamesRequireSelectingTheIntendedAddress() {
        val second = profile.copy(uid = "second-pc", apiUrl = "http://192.168.0.7:8090/v1")
        profiles.value = listOf(profile, second)
        states.value = mapOf(second.uid to GatewayControlState(GatewayControlPhase.UNPAIRED))
        compose.setContent { MaterialTheme { GatewayControlSettingsDialog({}, model = model) } }
        compose.onNodeWithText("Saved connections").assertIsDisplayed()
        compose.onNodeWithText("192.168.0.7:8090").assertIsDisplayed()
        compose.onNodeWithTag("gateway_request").assertDoesNotExist()
        verify(exactly = 0) { model.refresh(any(), any()) }
        compose.onNodeWithTag("gateway_saved_second-pc").performClick()
        compose.onNodeWithTag("gateway_request").performScrollTo().performClick()
        verify(exactly = 1) { model.connectAddress(second.apiUrl, savedUid = second.uid) }
        verify(exactly = 0) { model.refresh(profile, any()) }
    }

    @Test fun nearbyConnectOnlyUsesTheSelectedPcAndDoesNotStartOnDiscovery() {
        val pc = requireNotNull(NearbyGateway.from("Workspace", "_gptmobile._tcp.", InetAddress.getByName("192.168.0.7"), 8090))
        val actions = mutableListOf<Pair<NearbyGateway, Boolean>>()
        compose.setContent {
            MaterialTheme { NearbyGatewayChoice(pc, false) { selected, useCode -> actions += selected to useCode } }
        }
        compose.onNodeWithText("Connect to Workspace").assertIsDisplayed()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        compose.onNodeWithTag("gateway_discovery_code").assertDoesNotExist()
        compose.onNodeWithTag("gateway_discovery_connect").performClick()
        compose.runOnIdle { assertEquals(listOf(pc to false), actions) }
    }

    @Test fun retryRetainsPlainAddressesAndClearsInvitationSecrets() {
        val manual = GatewayAddressInput()
        compose.setContent { MaterialTheme { GatewayManualAddress(false, manual) { _, _ -> } } }
        compose.onNodeWithTag("gateway_manual").performClick()
        val field = compose.onNodeWithTag("gateway_address")
        field.performTextReplacement("192.168.1.42")
        compose.onNodeWithTag("gateway_request").performClick()
        compose.runOnIdle { assertEquals("192.168.1.42", manual.address) }
        field.performTextReplacement("http://192.168.1.42:8090/v1#private")
        compose.onNodeWithTag("gateway_request").assertIsNotEnabled()
        compose.runOnIdle { assertEquals("", manual.address) }
    }

    @Test fun revertingCapacityClearsTheUnsavedDraft() {
        states.value = mapOf(
            profile.uid to GatewayControlState(
                GatewayControlPhase.LIVE,
                snapshot.copy(desired = JsonObject(enabled + ("workers" to JsonPrimitive(2))), writableFields = listOf("workers")),
                engineeringBindingConfirmed = true
            )
        )
        showDialog()
        compose.onNodeWithText("Models and capacity").performScrollTo().performClick()
        val worker = compose.onNodeWithText("Worker limit")
        worker.performScrollTo().performTextReplacement("3")
        compose.onNodeWithText("1 unsaved change").assertExists()
        worker.performTextReplacement("2")
        compose.onNodeWithText("Apply settings").assertDoesNotExist()
        verify(exactly = 0) { model.apply(any(), any(), any(), any()) }
    }

    @Test fun codePromptRequiresFourUnambiguousCharactersAndClearsAfterSubmitting() {
        val offer = GatewayPairingLink(endpoint, "pc", "a".repeat(64), "ask_ticket", System.currentTimeMillis() / 1000 + 120, 8090)
        val prompt = GatewayCodePrompt(profile, null, offer)
        val submissions = mutableListOf<String>()
        compose.setContent {
            MaterialTheme { GatewayPairingCodeDialog(prompt, false, null, {}) { submissions += it } }
        }
        val input = compose.onNodeWithTag("gateway_pairing_code")
        val button = compose.onNodeWithTag("gateway_pairing_submit")
        input.performTextReplacement("AB2")
        button.assertIsNotEnabled()
        input.performTextReplacement("ABC0")
        button.assertIsNotEnabled()
        input.performTextReplacement("t8k2")
        button.performClick()
        button.assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("T8K2"), submissions) }
    }

    @Test fun marketplaceInstallsPackSearchesRunsAndDisablesTool() {
        val owner = snapshot.copy(
            writableFields = listOf("update_mode"),
            capabilities = JsonObject(mapOf("marketplace.v1" to JsonPrimitive(true), "marketplace.plugins.v1" to JsonPrimitive(true)))
        )
        states.value = states.value.mapValues { (_, state) -> state.copy(snapshot = owner) }
        val words = GatewayPlugin("word-count", "Word counter", "Count words", "Writing", "Hello world", "available")
        val target = GatewayPlugin("unique-lines", "Unique lines", "Remove repeated lines", "Writing", "Sample", "enabled")
        val pack = GatewayPluginPack("starter", "Quick start", "Ready to try", listOf(words.id))
        val list = GatewayPluginCatalog(1, listOf(words, target), listOf(pack))
        val installed = words.copy(state = "enabled")
        val actions = mutableListOf<String>()
        coEvery { model.plugins(profile, owner, any<GatewayPluginRequest>()) } coAnswers {
            val command = arg<GatewayPluginRequest>(2)
            actions += command.action
            when (command.action) {
                "install_pack" -> list.copy(plugins = listOf(installed, target))
                "run" -> {
                    assertEquals(words.id, command.id)
                    GatewayPluginOutput(1, words.id, "Words 2")
                }
                "disable" -> {
                    assertEquals(target.id, command.id)
                    list.copy(plugins = listOf(installed, target.copy(state = "disabled")))
                }
                else -> error("Unexpected action")
            }
        }
        coEvery { model.plugins(profile, owner, null) } returns list
        showDialog()
        compose.onNodeWithTag("gateway_browse_plugins").performScrollTo().performClick()
        compose.onNodeWithText("Packs · 1").performClick()
        compose.onNodeWithText("Install 1").performClick()
        compose.onNodeWithTag("gateway_plugin_search").performTextReplacement("word")
        compose.onNodeWithText("Word counter").performClick()
        compose.onNodeWithText("Run on PC").performScrollTo().performClick()
        compose.onNodeWithText("Words 2").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Use in another tool").performScrollTo().performClick()
        compose.onNodeWithText(target.title).performClick()
        compose.onNodeWithTag("gateway_plugin_input").performScrollTo().assertTextContains("Words 2")
        compose.runOnIdle { assertEquals(listOf("install_pack", "run"), actions) }
        compose.onNodeWithText("Disable").performScrollTo().performClick()
        compose.onNodeWithText("Run on PC").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("install_pack", "run", "disable"), actions) }
    }

    @Test fun webDownloadStartsOnceAndTheTestActionOnlyVerifiesTheSelectedPackage() {
        val owner = snapshot.copy(
            writableFields = listOf("update_mode"),
            capabilities = JsonObject(mapOf("marketplace.v1" to JsonPrimitive(true), "marketplace.verify.v1" to JsonPrimitive(true)))
        )
        states.value = states.value.mapValues { (_, state) -> state.copy(snapshot = owner) }
        val commands = mutableListOf<String>()
        fun report(status: String) = JsonObject(
            mapOf(
                "version" to JsonPrimitive(1),
                "busy" to JsonPrimitive(status == "installing"),
                "packages" to JsonObject(mapOf("core" to JsonPrimitive(status)))
            )
        )
        coEvery { model.marketplace(profile, owner, null, false) } coAnswers {
            report(if (commands.isEmpty()) "not_prepared" else "ready")
        }
        coEvery { model.marketplace(profile, owner, "core", false) } coAnswers {
            commands += "install"
            report("installing")
        }
        coEvery { model.marketplace(profile, owner, "core", true) } coAnswers {
            commands += "test"
            report("ready")
        }
        showDialog()
        compose.onNodeWithText("Browse downloads").performScrollTo().performClick()
        compose.onNodeWithTag("gateway_package_core").performScrollTo().performClick()
        compose.onNodeWithText("Refresh status").performScrollTo().performClick()
        compose.onNodeWithText("Ready").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("gateway_package_core").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("install", "test"), commands) }
    }

    @Test fun busyPcDoesNotImplyThatAnotherToolWasQueuedAndRefreshNeverReplaysIt() {
        val owner = snapshot.copy(
            writableFields = listOf("update_mode"),
            capabilities = JsonObject(mapOf("marketplace.v1" to JsonPrimitive(true)))
        )
        states.value = states.value.mapValues { (_, state) -> state.copy(snapshot = owner) }
        var submissions = 0
        val idle = JsonObject(
            mapOf(
                "busy" to JsonPrimitive(false),
                "packages" to JsonObject(mapOf("documents" to JsonPrimitive("not_prepared")))
            )
        )
        val occupied = JsonObject(
            idle + mapOf(
                "busy" to JsonPrimitive(true),
                "active" to JsonPrimitive("core"),
                "outcome" to JsonPrimitive("busy")
            )
        )
        coEvery { model.marketplace(profile, owner, null, false) } returns idle
        coEvery { model.marketplace(profile, owner, "documents", false) } coAnswers {
            submissions++
            occupied
        }
        showDialog()
        compose.onNodeWithText("Browse downloads").performScrollTo().performClick()
        compose.onNodeWithTag("gateway_package_documents").performScrollTo().performClick()
        val notice = "PC busy. PDF and OCR installation did not start. Try again when the PC is free."
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("gateway_package_documents").assertIsNotEnabled()
        compose.onNodeWithText("Refresh status").performScrollTo().performClick()
        compose.onNodeWithText(notice).assertExists()
        compose.runOnIdle { assertEquals(1, submissions) }
        assertEquals(notice, gatewayDownloadNotice(JsonObject(occupied - "outcome"), "documents", false))
        val duplicate = JsonObject(occupied + ("outcome" to JsonPrimitive("already_running")))
        assertEquals("Page reader test was already running. No duplicate was started.", gatewayDownloadNotice(duplicate, "core", true))
    }

    @Test fun automaticIsOnAndCanBeDisabledWithoutChangingEngineering() {
        showDialog()
        compose.onNodeWithTag("gateway_automatic").assertIsOn().performClick()
        verify(exactly = 1) { model.setAutomatic(false) }
        verify(exactly = 0) { model.apply(any(), any(), any(), any()) }
    }

    /** Automatic routing and per-profile Gateway-only mode are switches; engineering readiness is not. */
    private fun assertOnlyRoutingSwitches() {
        compose.onAllNodes(isToggleable()).assertCountEquals(2)
        compose.onNodeWithTag("gateway_automatic").assertIsOn()
        compose.onNodeWithTag("gateway_exclusive_${profile.uid}").assertExists()
    }

    @Test fun pairedEngineeringIsReadyWithoutAnAdmissionSwitch() {
        showDialog()
        assertOnlyRoutingSwitches()
        compose.onNodeWithText("Ready for engineering jobs").assertIsDisplayed()
        compose.onNodeWithText("Confirm this phone").assertDoesNotExist()
        verify(exactly = 0) { model.apply(any(), any(), any(), any()) }
    }

    @Test fun unconfirmedOwnerStillRequiresReviewOfTheExactPc() {
        states.value = states.value.mapValues { (_, state) -> state.copy(engineeringBindingConfirmed = false) }
        showDialog()
        assertOnlyRoutingSwitches()
        compose.onNodeWithText("Ready for engineering jobs").assertDoesNotExist()
        compose.runOnIdle { busy.value = true }
        compose.onNodeWithText("Confirm this phone").assertIsNotEnabled()
        compose.runOnIdle { busy.value = false }
        compose.onNodeWithText("Confirm this phone").performClick()
        compose.onNode(hasText(endpoint, substring = true) and hasText(snapshot.installationId.takeLast(12), substring = true)).assertIsDisplayed()
        verify(exactly = 0) { model.apply(any(), any(), any(), any()) }
        compose.onNodeWithText("Confirm owner").performClick()
        verify(exactly = 1) { model.apply(profile, snapshot.revision, enabled, confirmEngineering = true) }
        compose.runOnIdle { states.value = states.value.mapValues { (_, state) -> state.copy(engineeringBindingConfirmed = true) } }
        compose.onNodeWithText("Ready for engineering jobs").assertIsDisplayed()
        compose.onNodeWithText("Confirm this phone").assertDoesNotExist()
    }

    @Test fun prerequisiteFailureKeepsRefreshAndUpdateActionsWithoutOffControl() {
        val blocked = snapshot.copy(
            effective = JsonObject(mapOf("engineering_enabled" to JsonPrimitive(false))),
            pending = listOf(GatewayControlPending("engineering_enabled", "Connect GitHub on this PC.")),
            writableFields = listOf("engineering_enabled", "update_mode"),
            updates = GatewayUpdateStatus("18.1.0", "available", "18.1.1")
        )
        states.value = states.value.mapValues { (_, state) -> state.copy(snapshot = blocked) }
        showDialog()
        assertOnlyRoutingSwitches()
        compose.onNodeWithText("Gateway setup needed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Ready for engineering jobs").assertDoesNotExist()
        compose.onNodeWithText("Connect GitHub on this PC.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Refresh confirmed state").performScrollTo().performClick()
        verify(atLeast = 1) { model.refresh(profile) }
        compose.onNodeWithText("Install 18.1.1 when idle").performScrollTo().performClick()
        verify(exactly = 1) { model.updateGateway(profile, "18.1.1") }
        verify(exactly = 0) { model.apply(any(), any(), any(), any()) }
    }

    @Test fun staleRevokedAndViewerSnapshotsCannotClaimReadyOwnerAccess() {
        states.value = states.value.mapValues { (_, state) -> state.copy(phase = GatewayControlPhase.STALE, engineeringBindingConfirmed = false) }
        showDialog()
        compose.onNodeWithText("Ready for engineering jobs").assertDoesNotExist()
        compose.onNodeWithText("Confirm this phone").assertDoesNotExist()
        compose.onNodeWithText("Reconnect").performClick()
        verify(atLeast = 1) { model.refresh(profile) }
        compose.runOnIdle { states.value = states.value.mapValues { (_, state) -> state.copy(phase = GatewayControlPhase.REVOKED) } }
        compose.onNodeWithText("Owner access required").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Ready for engineering jobs").assertDoesNotExist()
        compose.onNodeWithText("Confirm this phone").assertDoesNotExist()
        compose.runOnIdle { states.value = states.value.mapValues { (_, state) -> state.copy(phase = GatewayControlPhase.LIVE, snapshot = snapshot.copy(role = "viewer", writableFields = emptyList())) } }
        compose.onNodeWithText("Owner access required").assertIsDisplayed()
        compose.onNodeWithText("Ready for engineering jobs").assertDoesNotExist()
        compose.onNodeWithText("Confirm this phone").assertDoesNotExist()
        verify(exactly = 0) { model.apply(any(), any(), any(), any()) }
    }

    @Test fun revokedPcCanStillReleaseAnExistingExclusiveRoute() {
        val key = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
        val routes = MutableStateFlow(setOf(key))
        every { model.exclusiveConnections } returns routes
        states.value = mapOf(profile.uid to GatewayControlState(GatewayControlPhase.REVOKED))
        showDialog()
        val toggle = compose.onNodeWithTag("gateway_exclusive_${profile.uid}")
        toggle.performScrollTo().assertIsOn().performClick()
        verify(exactly = 1) { model.setExclusive(profile, false) }
        compose.runOnIdle { routes.value = emptySet() }
        toggle.assertDoesNotExist()
        verify(exactly = 0) { model.setExclusive(profile, true) }
        verify(exactly = 0) { model.connectAddress(any(), any(), any(), any(), any()) }
    }

    @Test fun legacyAccountShowsReadinessAndRefreshWithoutToggle() {
        states.value = mapOf(profile.uid to GatewayControlState(GatewayControlPhase.UNPAIRED))
        val admission = GatewayAdmissionSetting(false, 7, "selected-pc", "tailnet:selected-owner")
        direct.value = mapOf((profile.uid to profile.apiUrl) to admission)
        showDialog()
        assertOnlyRoutingSwitches()
        compose.onNodeWithText("Gateway setup needed").assertIsDisplayed()
        compose.onNodeWithText("Refresh readiness").performClick()
        verify(exactly = 1) { model.refresh(profile, forceNetwork = true) }
        compose.runOnIdle { direct.value = mapOf((profile.uid to profile.apiUrl) to admission.copy(enabled = true)) }
        compose.onNodeWithText("Ready for engineering jobs").assertIsDisplayed()
        assertOnlyRoutingSwitches()
        verify(exactly = 0) { model.apply(any(), any(), any(), any()) }
    }

    @Test fun profileAdmissionRefreshNeverSubmitsAnAdmissionMutation() {
        val requests = mutableListOf<GatewayAdmissionSetting?>()
        compose.setContent {
            MaterialTheme {
                Column {
                    GatewayAdmissionControl { previous ->
                        requests += previous
                        GatewayAdmissionSetting(requests.size == 1, 7, "selected-pc", "tailnet:selected-owner")
                    }
                }
            }
        }
        compose.onNodeWithText("Check engineering readiness").performClick()
        compose.onNodeWithText("Ready for engineering jobs").assertIsDisplayed()
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
        compose.onNodeWithText("Refresh readiness").performClick()
        compose.onNodeWithText("Gateway setup needed").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, requests.size)
            assertTrue(requests.all { it == null })
        }
    }
}
