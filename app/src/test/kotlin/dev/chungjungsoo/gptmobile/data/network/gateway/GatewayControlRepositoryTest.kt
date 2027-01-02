package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayControlRepositoryTest {
    @Test
    fun accountProofMatchesGatewayWireFormatAndBindsDeviceAndCertificate() {
        val account = requireNotNull(GatewayAddressAccountKey.from(("ghp_" + "A".repeat(40)).toByteArray()))
        account.use {
            val link = GatewayPairingLink("https://192.168.1.8:8091", "test-gateway", "c".repeat(64), "host_2000000000_be59e023dba8470cc168d8a5afc9066f103d9d7b6821e747cc3174095517b915", 2000000000, 8090)
            assertTrue(it.matches(link))
            assertFalse(it.matches(link.copy(fingerprint = "d".repeat(64))))
            assertFalse(it.matches(link.copy(gatewayPort = 8080)))
            assertEquals("device_2000000000_9e1d3c329b0818d9c0e1edc4e563603357466932bcfbb838e0c06243ed8ab12c", it.deviceProof(link, "test-key"))
            assertFalse(it.deviceProof(link, "other-key") == it.deviceProof(link, "test-key"))
        }
        assertEquals(null, GatewayAddressAccountKey.from("not-a-personal-token".toByteArray()))
    }

    @Test
    fun ipEntryUsesGatewayPortAndPreservesExplicitOrigins() {
        assertEquals("http://192.168.1.8:8090/v1", gatewayAddressEndpoint("192.168.1.8").toString())
        assertEquals("http://100.70.2.4:8123/v1", gatewayAddressEndpoint("100.70.2.4:8123").toString())
        assertEquals("http://[fd7a::1]:8090/v1", gatewayAddressEndpoint("fd7a::1").toString())
        assertEquals("http://[fd7a::1]:8123/v1", gatewayAddressEndpoint("[fd7a::1]:8123").toString())
        assertEquals("https://gateway.example/v1", gatewayAddressEndpoint("https://gateway.example/v1/").toString())
        for (bad in listOf("http://u:p@host", "host:65536", "host?secret=x", "host/path", "ftp://host", "host:")) {
            assertTrue(bad, runCatching { gatewayAddressEndpoint(bad) }.isFailure)
        }
    }

    private val json = Json { encodeDefaults = true }
    private val principal = "paired:" + "d".repeat(32)
    private val profile = PlatformV2(uid = "gateway", name = "Studio PC", compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.9:8090/v1")
    private val key = "gateway_scope_control_${gatewayControlDigest(profile.uid)}"
    private val initial = GatewayControlBinding(profile.uid, profile.apiUrl, "https://192.168.1.9:29444", "a".repeat(64), "pc", principal, "d".repeat(32), "owner", "token", "keystore-alias", engineeringBindingConfirmed = true, snapshot = controlSnapshot(principal, 1))
    private val vault = Vault()
    private val keys = mockk<GatewayControlDeviceKeys>()
    private val transport = mockk<GatewayControlTransport> {
        coEvery { retire(any()) } returns Unit
    }
    private fun repository() = GatewayControlRepository(vault, keys, transport)
    private suspend fun seed(binding: GatewayControlBinding = initial) = vault.put(key, json.encodeToString(binding).toByteArray())
    private suspend fun saved(): GatewayControlBinding = json.decodeFromString(requireNotNull(vault.read(key)).toString(Charsets.UTF_8))

    @Test fun automaticReconnectOnlyReadsAConfirmedOwnerOnTheExactProfile() = runTest {
        val controls = repository()
        assertNull(controls.refreshExistingOwner(profile))
        seed(initial.copy(engineeringBindingConfirmed = false))
        assertNull(controls.refreshExistingOwner(profile))
        seed(initial.copy(revocationPending = true))
        assertNull(controls.refreshExistingOwner(profile))
        seed()
        assertNull(controls.refreshExistingOwner(profile.copy(apiUrl = "http://192.168.1.10:8090/v1")))
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertEquals("GET", arg<String>(5))
            assertEquals("/gateway/settings", arg<String>(6))
            GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 2)))
        }
        val state = requireNotNull(controls.refreshExistingOwner(profile))
        assertTrue(state.writable)
        assertEquals(GatewayControlPhase.LIVE, state.phase)
        assertEquals(2L, state.snapshot?.revision?.toLong())
        coVerify(exactly = 1) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun automaticReconnectDoesNotPromoteCachedOrRevokedSettings() = runTest {
        seed()
        val controls = repository()
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } throws IOException("offline")
        assertEquals(GatewayControlPhase.STALE, controls.refreshExistingOwner(profile)?.phase)
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } returns GatewayControlResponse(401, "")
        assertEquals(GatewayControlPhase.REVOKED, controls.refreshExistingOwner(profile)?.phase)
        assertTrue(saved().revoked)
    }

    @Test fun marketplaceRequiresOwnerCapabilityAndExactBindingBeforePosting() = runTest {
        val controls = repository()
        seed()
        assertTrue(runCatching { controls.marketplace(profile, "core") }.isFailure)
        val snapshot = controlSnapshot(principal, 1).copy(writableFields = listOf("update_mode"), capabilities = JsonObject(mapOf("marketplace.v1" to JsonPrimitive(true))))
        seed(initial.copy(snapshot = snapshot))
        assertTrue(runCatching { controls.marketplace(profile, "custom") }.isFailure)
        assertTrue(runCatching { controls.marketplace(profile.copy(apiUrl = "https://example.org"), "core") }.isFailure)
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
        val calls = mutableListOf<String>()
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertEquals("/gateway/marketplace", arg<String>(6))
            calls.add(arg<String>(5) + arg<String>(7))
            GatewayControlResponse(200, """{"version":1,"busy":true,"packages":{"core":"installing"}}""")
        }
        assertEquals(JsonPrimitive(true), controls.marketplace(profile, "core")["busy"])
        controls.marketplace(profile)
        assertEquals(listOf("""POST{"profile":"core","confirmed":true}""", "GET"), calls)
    }

    @Test fun marketplaceTestChecksCapabilityAndBindsToTheVisiblePc() = runTest {
        val controls = repository()
        val snapshot = controlSnapshot(principal, 1).copy(writableFields = listOf("update_mode"), capabilities = JsonObject(mapOf("marketplace.v1" to JsonPrimitive(true))))
        seed(initial.copy(snapshot = snapshot))
        assertTrue(runCatching { controls.marketplace(profile, "core", snapshot, testOnly = true) }.isFailure)
        val upgraded = snapshot.copy(capabilities = JsonObject(snapshot.capabilities + ("marketplace.verify.v1" to JsonPrimitive(true))))
        seed(initial.copy(snapshot = upgraded))
        assertTrue(runCatching { controls.marketplace(profile, "core", upgraded.copy(installationId = "other")) }.isFailure)
        assertTrue(runCatching { controls.marketplace(profile, "core", upgraded.copy(principalId = "other")) }.isFailure)
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertEquals("POST", arg<String>(5))
            assertEquals("""{"profile":"core","confirmed":true,"action":"test"}""", arg<String>(7))
            GatewayControlResponse(200, """{"version":1,"busy":true,"packages":{"core":"testing"}}""")
        }
        assertEquals(JsonPrimitive(true), controls.marketplace(profile, "core", upgraded, testOnly = true)["busy"])
    }

    @Test fun marketplaceOnlyReadsExistingOwnerAndNeverPromotesAStaleSnapshot() = runTest {
        val controls = repository()
        assertNull(controls.marketplaceOwner(profile))
        seed(initial.copy(revocationPending = true))
        assertTrue(runCatching { controls.marketplaceOwner(profile) }.isFailure)
        seed()
        assertNull(controls.marketplaceOwner(profile.copy(apiUrl = "http://192.168.1.10:8090/v1")))
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
        val snapshot = controlSnapshot(principal, 2)
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "GET", "/gateway/settings", any()) } returns
            GatewayControlResponse(200, json.encodeToString(snapshot))
        assertEquals(snapshot, controls.marketplaceOwner(profile))
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "GET", "/gateway/settings", any()) } throws IOException("offline")
        assertTrue(runCatching { controls.marketplaceOwner(profile) }.isFailure)
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), "POST", any(), any()) }
    }

    @Test fun pluginsRequireMatchingOwnerAndRouteAndNeverReplayMutations() = runTest {
        val controls = repository()
        val owner = controlSnapshot(principal, 1).copy(
            writableFields = listOf("update_mode"),
            capabilities = JsonObject(mapOf("marketplace.plugins.v1" to JsonPrimitive(true)))
        )
        val run = GatewayPluginRequest("run", "word-count", "Hello")
        seed()
        assertTrue(runCatching { controls.plugins(profile, owner, run) }.isFailure)
        seed(initial.copy(snapshot = owner))
        val install = GatewayPluginRequest("install_enable", "paired.meteostat")
        val capable = owner.copy(capabilities = JsonObject(owner.capabilities + ("marketplace.install_enable.v1" to JsonPrimitive(true))))
        assertTrue(runCatching { controls.plugins(profile, owner, install) }.isFailure)
        assertTrue(runCatching { controls.plugins(profile, capable, install) }.isFailure)
        seed(initial.copy(snapshot = capable))
        assertTrue(runCatching { controls.plugins(profile, owner, install) }.isFailure)
        seed(initial.copy(snapshot = owner))
        for (other in listOf(owner.copy(role = "viewer"), owner.copy(writableFields = emptyList()), owner.copy(principalId = "paired:other"), owner.copy(installationId = "other"))) {
            assertTrue(runCatching { controls.plugins(profile, other, run) }.isFailure)
        }
        assertTrue(runCatching { controls.plugins(profile.copy(apiUrl = "http://192.168.1.10:8090/v1"), owner, run) }.isFailure)
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
        coEvery { transport.exchange(initial.endpoint, initial.fingerprint, "pc", initial.token, initial.keyAlias, "POST", PLUGIN_PATH, run.encode()) } returns
            GatewayControlResponse(200, """{"version":1,"id":"word-count","output":"Words 1"}""")
        assertEquals("Words 1", (controls.plugins(profile, owner, run) as GatewayPluginOutput).output)
        val remove = GatewayPluginRequest("remove", "word-count")
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "POST", PLUGIN_PATH, remove.encode()) } throws IOException("lost")
        assertTrue(runCatching { controls.plugins(profile, owner, remove) }.isFailure)
        coVerify(exactly = 1) { transport.exchange(any(), any(), any(), any(), any(), "POST", PLUGIN_PATH, remove.encode()) }
        assertNull(saved().pending)
    }

    @Test fun installRequiresTheVersionShownByThePairedPc() = runTest {
        seed()
        val snapshot = controlSnapshot(principal, 1).copy(writableFields = listOf("update_mode"), updates = GatewayUpdateStatus("18.0.0", "available", "18.0.2"))
        val posted = mutableListOf<String>()
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (arg<String>(5) == "GET") {
                GatewayControlResponse(200, json.encodeToString(snapshot))
            } else {
                assertEquals("/gateway/updates", arg<String>(6))
                posted.add(arg(7))
                GatewayControlResponse(200, """{"accepted":true}""")
            }
        }
        val repository = repository()
        assertTrue(runCatching { repository.updateGateway(profile, "18.0.1") }.isFailure)
        assertTrue(posted.isEmpty())
        repository.updateGateway(profile, "18.0.2")
        assertEquals(listOf("""{"action":"install","target":"18.0.2"}"""), posted)
    }

    @Test fun offlineRestartRetainsTheLastConfirmedValuesAndTimeWithoutRestoringWriteAuthority() = runTest {
        seed()
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } returns GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 2)))
        val live = repository()
        live.refresh(profile)
        val confirmed = requireNotNull(live.states.value[profile.uid])
        assertNotNull(confirmed.receivedAtMillis)
        assertTrue(confirmed.writable)

        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } throws IOException("offline")
        val restarted = repository()
        restarted.refresh(profile)

        val stale = requireNotNull(restarted.states.value[profile.uid])
        assertEquals(GatewayControlPhase.STALE, stale.phase)
        assertFalse(stale.awaitingFirstSettings)
        assertEquals(confirmed.snapshot, stale.snapshot)
        assertEquals(confirmed.receivedAtMillis, stale.receivedAtMillis)
        assertEquals(saved().lastConfirmedAtMillis, stale.receivedAtMillis)
        assertFalse(stale.writable)
        assertNull(saved().pending)
    }

    @Test fun acceptedPcReviewNoteResolvesTransportUncertaintyAndAllowsOtherSettingsChanges() = runTest {
        seed()
        var current = controlSnapshot(principal, 1).copy(writableFields = listOf("host_request", "workers"))
        val commands = mutableListOf<GatewayControlCommand>()
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (arg<String>(5) == "GET") {
                GatewayControlResponse(200, json.encodeToString(current))
            } else {
                assertEquals("PATCH", arg<String>(5))
                val command = json.decodeFromString<GatewayControlCommand>(arg<String>(7))
                assertEquals(current.revision, command.expectedRevision)
                commands += command
                val note = (command.changes["host_request"] as? JsonPrimitive)?.content
                current = if (note != null) {
                    current.copy(revision = current.revision + 1, hostRequests = listOf(GatewayControlHostRequest(command.commandId, principal, note, "waiting_pc", 1000.0)))
                } else {
                    current.copy(revision = current.revision + 1, desired = JsonObject(current.desired + command.changes), effective = JsonObject(current.effective + command.changes))
                }
                GatewayControlResponse(200, json.encodeToString(GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, "pc", principal, current.revision, if (note != null) "waiting_pc" else "applied", current)))
            }
        }
        val repository = repository()
        repository.apply(profile, 1, JsonObject(mapOf("host_request" to JsonPrimitive("Review pending restart"))))
        val accepted = requireNotNull(repository.states.value[profile.uid])
        assertTrue(accepted.writable)
        assertNull(accepted.pendingCommand)
        assertTrue(accepted.message.orEmpty().contains("not been performed"))
        assertEquals("waiting_pc", accepted.snapshot?.hostRequests?.single()?.status)

        repository.apply(profile, 2, JsonObject(mapOf("workers" to JsonPrimitive(4))))

        assertEquals(2, commands.size)
        assertFalse(commands.first().commandId == commands.last().commandId)
        assertEquals(JsonPrimitive(4), repository.states.value[profile.uid]?.snapshot?.effective?.get("workers"))
        assertEquals(commands.first().commandId, repository.states.value[profile.uid]?.snapshot?.hostRequests?.single()?.commandId)
        assertNull(saved().pending)
    }

    @Test fun lostPatchResponseIsReconciledAfterRestartWithoutRepeatingTheWrite() = runTest {
        seed()
        val methods = mutableListOf<String>()
        var original: GatewayControlCommand? = null
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val method = arg<String>(5)
            val path = arg<String>(6)
            methods += method
            when {
                method == "PATCH" -> {
                    original = json.decodeFromString<GatewayControlCommand>(arg<String>(7))
                    assertEquals(original, saved().pending)
                    throw IOException("lost response containing private diagnostic details")
                }
                path.contains("/commands/") -> {
                    val command = requireNotNull(original)
                    assertTrue(path.endsWith(command.commandId))
                    GatewayControlResponse(200, json.encodeToString(GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, "pc", principal, 2, "waiting_for_jobs", controlSnapshot(principal, 2).copy(pending = listOf(GatewayControlPending("workers", "running jobs", listOf("eng_123")))))))
                }
                else -> GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 1)))
            }
        }
        val first = repository()
        first.apply(profile, 1, JsonObject(mapOf("workers" to JsonPrimitive(4))))
        assertEquals(GatewayControlPhase.RECONCILING, first.states.value[profile.uid]?.phase)
        assertNotNull(saved().pending)
        val restarted = repository()
        restarted.refresh(profile)
        assertEquals(GatewayControlPhase.LIVE, restarted.states.value[profile.uid]?.phase)
        assertNull(saved().pending)
        assertEquals(1, methods.count { it == "PATCH" })
        assertEquals(listOf("GET", "PATCH", "GET"), methods)
        assertTrue(restarted.states.value[profile.uid]?.snapshot?.pending?.single()?.blockingJobs == listOf("eng_123"))
    }

    @Test fun anotherDeviceRevisionChangeRefusesTheDraftBeforeAnyPatch() = runTest {
        seed()
        var calls = 0
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            calls++
            assertEquals("GET", arg<String>(5))
            GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 2)))
        }
        val repository = repository()
        repository.apply(profile, 1, JsonObject(mapOf("workers" to JsonPrimitive(4))))
        assertEquals(1, calls)
        assertNull(saved().pending)
        assertEquals(GatewayControlPhase.CONFLICT, repository.states.value[profile.uid]?.phase)
        assertEquals(2L, repository.states.value[profile.uid]?.snapshot?.revision)
    }

    @Test fun aLostRejectedReceiptClearsOnlyItsMatchingCommandAndDoesNotRevokeThePhone() = runTest {
        val command = GatewayControlCommand("pc", 1, "original-command", JsonObject(mapOf("workers" to JsonPrimitive(4))))
        seed(initial.copy(pending = command))
        val receipt = GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, "pc", principal, 3, "rejected", controlSnapshot(principal, 3), "not_dispatched", 403)
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertEquals("GET", arg<String>(5))
            GatewayControlResponse(200, json.encodeToString(receipt))
        }
        val repository = repository()
        repository.refresh(profile)
        assertNull(saved().pending)
        assertFalse(saved().revoked)
        assertTrue(repository.states.value[profile.uid]?.message.orEmpty().contains("refused"))
    }

    @Test fun initialOwnerBindingRequiresExplicitTargetConfirmationEvenWhenHostGateIsAlreadyOn() = runTest {
        seed(initial.copy(engineeringBindingConfirmed = false, snapshot = controlSnapshot(principal, 1, true)))
        var patches = 0
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (arg<String>(5) == "PATCH") {
                patches++
                val command = json.decodeFromString<GatewayControlCommand>(arg<String>(7))
                GatewayControlResponse(200, json.encodeToString(GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, "pc", principal, 2, "applied", controlSnapshot(principal, 2, true))))
            } else {
                GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 1, true)))
            }
        }
        val repository = repository()
        val enabled = JsonObject(mapOf("engineering_enabled" to JsonPrimitive(true)))
        assertTrue(runCatching { repository.apply(profile, 1, enabled) }.isFailure)
        assertEquals(0, patches)
        repository.apply(profile, 1, enabled, confirmEngineeringBinding = true)
        assertTrue(saved().engineeringBindingConfirmed)
        assertEquals(1, patches)
    }

    @Test fun connectionLinkEnablesTheVerifiedOwnerInOneActionAndReusesItAfterRestart() = runTest {
        val expires = System.currentTimeMillis() / 1000 + 120
        val link = "gptmobile://gateway-control?endpoint=https%3A%2F%2F192.168.1.9%3A29444&installation_id=pc&fingerprint=${"a".repeat(64)}&code=${"b".repeat(43)}&expires=$expires&gateway_port=8090"
        val calls = mutableListOf<String>()
        coEvery { keys.publicKey(any()) } returns "key"
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val path = arg<String>(6)
            calls += path
            val body = when (path) {
                "/gateway/pairing/claim" -> """{"pairing_id":"first","state":"approved","expires_at":$expires}"""
                "/gateway/pairing/finish" -> """{"endpoint":"https://192.168.1.9:29444","installation_id":"pc","principal_id":"$principal","device_id":"${"d".repeat(32)}","role":"owner","token":"scoped-token","fingerprint":"${"a".repeat(64)}","engineering_connection":true,"gateway_port":8090}"""
                "/gateway/settings" -> json.encodeToString(controlSnapshot(principal, 1))
                else -> error("Unexpected request $path")
            }
            GatewayControlResponse(200, body)
        }
        val first = repository()
        first.pair(profile, link)
        assertTrue(saved().engineeringBindingConfirmed)
        repository().refresh(profile)
        assertEquals(listOf("/gateway/pairing/claim", "/gateway/pairing/finish", "/gateway/settings", "/gateway/settings"), calls)
    }

    private fun codeOffer(expires: Long) = GatewayPairingLink(
        initial.endpoint,
        initial.installationId,
        initial.fingerprint,
        "ask_${expires}_${"a".repeat(24)}_${"b".repeat(64)}",
        expires,
        8090
    )

    @Test fun popupUsesSelectedPcAndPhoneKeyAndResumesWithoutCreatingAnotherRequest() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val publicKey = "phone-public-key"
        val paths = mutableListOf<String>()
        var approved = false
        coEvery { keys.publicKey(any()) } returns publicKey
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val path = arg<String>(6)
            paths += path
            assertEquals(offer.endpoint, arg<String>(0))
            assertEquals(offer.fingerprint, arg<String>(1))
            assertEquals(offer.installationId, arg<String>(2))
            if (path == "/gateway/settings") {
                assertEquals("owner-token", arg<String>(3))
                return@coAnswers GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 2)))
            }
            assertEquals(offer.code, arg<String>(3))
            assertEquals("POST", arg<String>(5))
            val payload = json.decodeFromString<JsonObject>(arg<String>(7))
            assertEquals(JsonPrimitive(publicKey), payload["public_key"])
            assertFalse("pairing_code" in payload)
            when (path) {
                "/gateway/pairing/claim" -> {
                    assertEquals(JsonPrimitive("ROG Phone 9"), payload["device_name"])
                    assertEquals(JsonPrimitive(true), payload["request_approval"])
                    GatewayControlResponse(200, """{"pairing_id":"ask_popup","state":"awaiting_confirmation","expires_at":${offer.expiresAt}}""")
                }
                "/gateway/pairing/finish" -> {
                    assertEquals(setOf("pairing_id", "public_key"), payload.keys)
                    assertEquals(JsonPrimitive("ask_popup"), payload["pairing_id"])
                    if (!approved) return@coAnswers GatewayControlResponse(202, """{"state":"awaiting_confirmation","pairing_id":"ask_popup"}""")
                    GatewayControlResponse(200, """{"endpoint":"${offer.endpoint}","installation_id":"pc","principal_id":"$principal","device_id":"${initial.deviceId}","role":"owner","token":"owner-token","fingerprint":"${offer.fingerprint}","gateway_port":8090,"engineering_connection":true}""")
                }
                else -> error("Unexpected request")
            }
        }
        val controls = repository()
        controls.requestPairing(profile, offer, "  ROG Phone 9\n\u202e ")
        val state = requireNotNull(controls.states.value[profile.uid])
        assertEquals(GatewayControlPhase.PAIRING, state.phase)
        assertEquals(gatewayApprovalText("pc", offer.fingerprint, offer.code, publicKey), state.deviceFingerprint)
        assertEquals(offer.expiresAt, state.pairingExpiresAt)
        assertFalse(state.writable)
        assertFalse(state.toString().contains(offer.code))
        assertFalse(requireNotNull(vault.read(vault.references().single())).decodeToString().contains("ROG"))
        val duplicate = runCatching { controls.requestPairing(profile, offer, "Phone") }.exceptionOrNull()
        assertEquals(GatewayPairingRequestRejected.Reason.ALREADY_PENDING, (duplicate as? GatewayPairingRequestRejected)?.reason)
        val restarted = repository()
        assertNull(restarted.refreshExistingOwner(profile))
        restarted.refresh(profile)
        assertEquals(state.pairingExpiresAt, restarted.states.value[profile.uid]?.pairingExpiresAt)
        assertNull(vault.read(key))
        approved = true
        restarted.refresh(profile)
        val live = requireNotNull(restarted.states.value[profile.uid])
        assertTrue(live.writable && live.engineeringBindingConfirmed)
        assertNull(live.pairingExpiresAt)
        assertNull(live.deviceFingerprint)
        assertEquals(listOf("/gateway/pairing/claim", "/gateway/pairing/finish", "/gateway/pairing/finish", "/gateway/settings"), paths)
    }

    @Test fun lostPopupResponseRecoversOnlyTheOriginalClaimAndDeclineClearsTheTicket() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val flags = mutableListOf<JsonPrimitive?>()
        coEvery { keys.publicKey(any()) } returns "phone"
        coEvery { transport.exchange(offer.endpoint, offer.fingerprint, "pc", offer.code, any(), "POST", "/gateway/pairing/claim", any()) } coAnswers {
            val payload = json.decodeFromString<JsonObject>(arg<String>(7))
            flags += payload["request_approval"] as? JsonPrimitive
            assertFalse("pairing_code" in payload)
            if (flags.size == 1) throw IOException("reply lost")
            GatewayControlResponse(200, """{"pairing_id":"ask_popup","state":"awaiting_confirmation","expires_at":${offer.expiresAt}}""")
        }
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "POST", "/gateway/pairing/finish", any()) } returns
            GatewayControlResponse(403, """{"error":{"code":"pairing_denied"}}""")
        repository().requestPairing(profile, offer, "")
        val restarted = repository()
        restarted.refresh(profile)
        val refused = requireNotNull(restarted.states.value[profile.uid])
        assertEquals(GatewayControlPhase.UNPAIRED, refused.phase)
        assertTrue(refused.message.orEmpty().contains("declined"))
        assertTrue(vault.references().isEmpty())
        restarted.refresh(profile)
        assertEquals(listOf(JsonPrimitive(true), null), flags)
        coVerify(exactly = 1) { transport.exchange(any(), any(), any(), any(), any(), "POST", "/gateway/pairing/finish", any()) }
    }

    @Test fun lostShortCodeResponseRecoversWithoutResendingTheCodeOrCreatingAPopup() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val codes = mutableListOf<JsonPrimitive?>()
        coEvery { keys.publicKey(any()) } returns "phone"
        coEvery { transport.exchange(offer.endpoint, offer.fingerprint, "pc", offer.code, any(), "POST", "/gateway/pairing/claim", any()) } coAnswers {
            val payload = json.decodeFromString<JsonObject>(arg<String>(7))
            assertFalse("request_approval" in payload)
            codes += payload["pairing_code"] as? JsonPrimitive
            if (codes.size == 1) awaitCancellation()
            GatewayControlResponse(200, """{"pairing_id":"ask_recovered","state":"awaiting_confirmation","expires_at":${offer.expiresAt}}""")
        }
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "POST", "/gateway/pairing/finish", any()) } returns
            GatewayControlResponse(202, "{}")
        val first = repository()
        first.pairWithCode(profile, offer, "Z5G8")
        val waiting = requireNotNull(first.states.value[profile.uid])
        assertEquals(GatewayControlPhase.PAIRING, waiting.phase)
        assertFalse(waiting.awaitingFirstSettings)
        assertFalse(requireNotNull(vault.read(vault.references().single())).decodeToString().contains("Z5G8"))
        val restarted = repository()
        restarted.refresh(profile)
        restarted.refresh(profile)
        assertEquals(waiting.deviceFingerprint, restarted.states.value[profile.uid]?.deviceFingerprint)
        assertEquals(listOf(JsonPrimitive("Z5G8"), null), codes)
        coVerify(exactly = 2) { transport.exchange(any(), any(), any(), any(), any(), "POST", "/gateway/pairing/finish", any()) }
    }

    @Test fun interruptedCodeClaimThatNeverReachedThePcClearsWithoutReplayingOrFinishing() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val bodies = mutableListOf<JsonObject>()
        coEvery { keys.publicKey(any()) } returns "phone"
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "POST", "/gateway/pairing/claim", any()) } coAnswers {
            bodies += json.decodeFromString<JsonObject>(arg<String>(7))
            if (bodies.size == 1) GatewayControlResponse(503, "{}") else GatewayControlResponse(401, """{"error":{"code":"pairing_code_required"}}""")
        }
        repository().pairWithCode(profile, offer, "Z5G8")
        val restarted = repository()
        restarted.refresh(profile)
        restarted.refresh(profile)
        assertEquals(GatewayControlPhase.UNPAIRED, restarted.states.value[profile.uid]?.phase)
        assertTrue(vault.references().isEmpty())
        assertEquals(2, bodies.size)
        assertEquals(setOf("installation_id", "device_name", "public_key"), bodies.last().keys)
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), "POST", "/gateway/pairing/finish", any()) }
    }

    @Test fun approvedPhoneRestartsAfterInterruptedFirstSettingsReadAndOnlyRetriesSettings() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val paths = mutableListOf<String>()
        var reads = 0
        coEvery { keys.publicKey(any()) } returns "phone"
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val path = arg<String>(6)
            paths += path
            when (path) {
                "/gateway/pairing/claim" -> GatewayControlResponse(200, """{"pairing_id":"ask_phone","state":"awaiting_confirmation","expires_at":${offer.expiresAt}}""")
                "/gateway/pairing/finish" -> GatewayControlResponse(200, """{"endpoint":"${offer.endpoint}","installation_id":"pc","principal_id":"$principal","device_id":"${initial.deviceId}","role":"owner","token":"owner-token","fingerprint":"${offer.fingerprint}","gateway_port":8090,"engineering_connection":true}""")
                "/gateway/settings" -> {
                    assertEquals("GET", arg<String>(5))
                    assertEquals("owner-token", arg<String>(3))
                    when (++reads) {
                        1 -> throw CancellationException("screen closed")
                        2 -> throw IOException("offline")
                        3 -> awaitCancellation()
                        else -> GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 2)))
                    }
                }
                else -> error("Unexpected request")
            }
        }
        val first = repository()
        first.requestPairing(profile, offer, "Phone")
        assertTrue(runCatching { first.refresh(profile) }.exceptionOrNull() is CancellationException)
        assertEquals(setOf(key), vault.references())
        assertTrue(saved().engineeringBindingConfirmed)
        val restarted = repository()
        repeat(3) { attempt ->
            val controls = if (attempt == 0) first else restarted.also { it.refresh(profile) }
            val stale = requireNotNull(controls.states.value[profile.uid])
            assertEquals(GatewayControlPhase.STALE, stale.phase)
            assertTrue(stale.awaitingFirstSettings)
            assertFalse(stale.writable)
            assertNull(stale.pairingExpiresAt)
            assertNull(stale.deviceFingerprint)
            assertNull(stale.snapshot)
            assertNull(stale.receivedAtMillis)
        }
        restarted.refresh(profile)
        val live = requireNotNull(restarted.states.value[profile.uid])
        assertTrue(live.writable)
        assertFalse(live.awaitingFirstSettings)
        assertEquals(listOf("/gateway/pairing/claim", "/gateway/pairing/finish") + List(4) { "/gateway/settings" }, paths)
    }

    @Test fun accessDeniedOnFirstSettingsReadRevokesTheGrantInsteadOfOfferingReconnect() = runTest {
        seed(initial.copy(snapshot = null))
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "GET", "/gateway/settings", any()) } returns
            GatewayControlResponse(403, "{}")
        val controls = repository()
        controls.refresh(profile)
        val revoked = requireNotNull(controls.states.value[profile.uid])
        assertEquals(GatewayControlPhase.REVOKED, revoked.phase)
        assertFalse(revoked.awaitingFirstSettings)
        assertTrue(saved().token.isEmpty())
    }

    @Test fun cancelUsesTheReviewedTicketAndNeverResumesEvenIfThePcIsOffline() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val controls = repository()
        coEvery { keys.publicKey(any()) } returns "phone"
        coEvery { transport.exchange(any(), any(), any(), any(), any(), "POST", "/gateway/pairing/claim", any()) } returns
            GatewayControlResponse(200, """{"pairing_id":"ask_popup","state":"awaiting_confirmation","expires_at":${offer.expiresAt}}""")
        coEvery { transport.exchange(offer.endpoint, offer.fingerprint, "pc", offer.code, any(), "POST", "/gateway/pairing/cancel", any()) } coAnswers {
            assertEquals("""{"pairing_id":"ask_popup","public_key":"phone"}""", arg<String>(7))
            assertTrue(vault.references().isEmpty())
            throw IOException("offline")
        }
        controls.requestPairing(profile, offer, "Phone")
        val expected = requireNotNull(controls.states.value[profile.uid]?.deviceFingerprint)
        assertTrue(runCatching { controls.cancelPairing(profile, "different") }.isFailure)
        assertTrue(runCatching { controls.cancelPairing(profile.copy(apiUrl = "http://192.168.1.10:8090/v1"), expected) }.isFailure)
        controls.cancelPairing(profile, expected)
        controls.cancelPairing(profile, expected)
        assertTrue(vault.references().isEmpty())
        assertEquals(GatewayControlPhase.UNPAIRED, controls.states.value[profile.uid]?.phase)
        repository().refresh(profile)
        coVerify(exactly = 1) { transport.exchange(any(), any(), any(), any(), any(), any(), "/gateway/pairing/cancel", any()) }
        coVerify(exactly = 0) { transport.exchange(any(), any(), any(), any(), any(), any(), "/gateway/pairing/finish", any()) }
    }

    @Test fun popupRejectsChangedExpiredRevokedAndBusyHostsWithoutLeavingPendingState() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val controls = repository()
        coEvery { keys.publicKey(any()) } returns "phone"
        for (bad in listOf(offer.copy(expiresAt = 0), offer.copy(gatewayPort = 8133), offer.copy(code = "ask_bogus"))) {
            assertTrue(runCatching { controls.requestPairing(profile, bad, "Phone") }.isFailure)
        }
        coVerify(exactly = 0) { keys.publicKey(any()) }
        for ((status, error, expected) in listOf(
            Triple(429, "too_many_approval_requests", GatewayPairingRequestRejected.Reason.BUSY),
            Triple(409, "pairing_popup_unavailable", GatewayPairingRequestRejected.Reason.UNAVAILABLE),
            Triple(403, "approval_unverified", GatewayPairingRequestRejected.Reason.CHANGED)
        )) {
            coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                GatewayControlResponse(status, """{"error":{"code":"$error"}}""")
            val failure = runCatching { controls.requestPairing(profile, offer, "Phone") }.exceptionOrNull()
            assertEquals(expected, (failure as? GatewayPairingRequestRejected)?.reason)
            assertTrue(vault.references().isEmpty())
        }
        seed(initial.copy(revoked = true, token = ""))
        assertTrue(runCatching { controls.requestPairing(profile, offer.copy(fingerprint = "b".repeat(64)), "Phone") }.isFailure)
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            GatewayControlResponse(401, """{"error":{"code":"access_revoked"}}""")
        val revoked = runCatching { controls.requestPairing(profile, offer, "Phone") }.exceptionOrNull()
        assertEquals(GatewayPairingCodeRejected.Reason.REVOKED, (revoked as? GatewayPairingCodeRejected)?.reason)
        assertEquals(setOf(key), vault.references())
        assertTrue(saved().revoked)
        coVerify(exactly = 4) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun shortCodeOnlyAccompaniesFirstClaimAndWaitingForWindowsResumesWithoutReplayingIt() = runTest {
        val expires = System.currentTimeMillis() / 1000 + 120
        val offer = codeOffer(expires)
        val paths = mutableListOf<String>()
        var approved = false
        coEvery { keys.publicKey(any()) } returns "phone-public-key"
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertEquals(offer.endpoint, arg<String>(0))
            assertEquals(offer.fingerprint, arg<String>(1))
            assertEquals(offer.installationId, arg<String>(2))
            val path = arg<String>(6)
            val body = arg<String>(7)
            paths += path
            if (path != "/gateway/pairing/claim") assertFalse(body.contains("Z5G8"))
            when (path) {
                "/gateway/pairing/claim" -> {
                    assertEquals(offer.code, arg<String>(3))
                    assertEquals(JsonPrimitive("Z5G8"), json.decodeFromString<JsonObject>(body)["pairing_code"])
                    GatewayControlResponse(200, """{"pairing_id":"ask_request","state":"awaiting_confirmation","expires_at":$expires.0}""")
                }
                "/gateway/pairing/finish" -> {
                    assertEquals(offer.code, arg<String>(3))
                    if (approved) {
                        GatewayControlResponse(200, """{"endpoint":"${initial.endpoint}","installation_id":"pc","principal_id":"$principal","device_id":"${initial.deviceId}","role":"owner","token":"token","fingerprint":"${initial.fingerprint}","gateway_port":8090,"engineering_connection":true}""")
                    } else {
                        GatewayControlResponse(202, "{}")
                    }
                }
                "/gateway/settings" -> {
                    assertEquals("token", arg<String>(3))
                    GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 2)))
                }
                else -> error("Unexpected request")
            }
        }
        val controls = repository()
        controls.pairWithCode(profile, offer, "z5g8")
        val state = requireNotNull(controls.states.value[profile.uid])
        assertFalse(state.writable)
        assertEquals(gatewayApprovalText("pc", offer.fingerprint, offer.code, "phone-public-key"), state.deviceFingerprint)
        assertTrue(vault.references().all { !requireNotNull(vault.read(it)).decodeToString().contains("Z5G8", ignoreCase = true) })
        val restarted = repository()
        assertNull(restarted.refreshExistingOwner(profile))
        restarted.refresh(profile)
        assertEquals(GatewayControlPhase.PAIRING, restarted.states.value[profile.uid]?.phase)
        approved = true
        restarted.refresh(profile)
        assertTrue(saved().engineeringBindingConfirmed)
        assertTrue(repository().refreshExistingOwner(profile)?.writable == true)
        assertEquals(listOf("/gateway/pairing/claim", "/gateway/pairing/finish", "/gateway/pairing/finish", "/gateway/settings", "/gateway/settings"), paths)
    }

    @Test fun rejectedCodesAreNotStoredOrReplayedAndCannotReplaceAnotherBinding() = runTest {
        val offer = codeOffer(System.currentTimeMillis() / 1000 + 120)
        val controls = repository()
        assertTrue(runCatching { controls.pairWithCode(profile, offer.copy(gatewayPort = 8123), "Z5G8") }.isFailure)
        assertTrue(runCatching { controls.pairWithCode(profile, offer.copy(expiresAt = 0), "Z5G8") }.isFailure)
        assertTrue(runCatching { controls.pairWithCode(profile, offer, "Z5") }.isFailure)
        coEvery { keys.publicKey(any()) } returns "phone-public-key"
        for ((status, code, reason) in listOf(
            Triple(401, "pairing_code_invalid", GatewayPairingCodeRejected.Reason.INVALID),
            Triple(429, "pairing_code_locked", GatewayPairingCodeRejected.Reason.LOCKED),
            Triple(401, "access_revoked", GatewayPairingCodeRejected.Reason.REVOKED)
        )) {
            coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                GatewayControlResponse(status, """{"error":{"code":"$code"}}""")
            val failure = runCatching { controls.pairWithCode(profile, offer, "Z5G8") }.exceptionOrNull()
            assertEquals(reason, (failure as? GatewayPairingCodeRejected)?.reason)
            controls.refresh(profile)
            assertTrue(vault.references().isEmpty())
        }
        seed()
        assertTrue(runCatching { controls.pairWithCode(profile, offer, "Z5G8") }.isFailure)
        seed(initial.copy(revoked = true, token = ""))
        assertTrue(runCatching { controls.pairWithCode(profile, offer.copy(fingerprint = "b".repeat(64)), "Z5G8") }.isFailure)
        coVerify(exactly = 3) { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun signedOwnerPairingBindsOnlyTheReportedInferenceAddress() = runTest {
        val expires = System.currentTimeMillis() / 1000 + 120
        val link = "gptmobile://gateway-control?endpoint=https%3A%2F%2F192.168.1.9%3A29444&installation_id=pc&fingerprint=${"a".repeat(64)}&code=${"b".repeat(43)}&expires=$expires"
        coEvery { keys.publicKey(any()) } returns "key"
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val body = when (arg<String>(6)) {
                "/gateway/pairing/claim" -> """{"pairing_id":"approved","state":"approved","expires_at":$expires}"""
                "/gateway/pairing/finish" -> """{"endpoint":"https://192.168.1.9:29444","installation_id":"pc","principal_id":"$principal","device_id":"${"d".repeat(32)}","role":"owner","token":"token","fingerprint":"${"a".repeat(64)}","gateway_port":8090}"""
                "/gateway/settings" -> json.encodeToString(controlSnapshot(principal, 1))
                else -> error("Unexpected pairing path")
            }
            GatewayControlResponse(200, body)
        }
        repository().pair(profile, link)
        assertTrue(saved().engineeringBindingConfirmed)
        for (other in listOf("http://192.168.1.8:8090/v1", "http://192.168.1.9:8080/v1")) {
            repository().pair(profile.copy(apiUrl = other), link)
            assertFalse(saved().engineeringBindingConfirmed)
        }
    }

    @Test fun aLostPairingClaimUsesTheRetainedCodeAndKeyAndShowsComparablePhoneFingerprint() = runTest {
        val publicKey = "phone-public-key-base64"
        val expires = System.currentTimeMillis() / 1000 + 300
        val code = "b".repeat(43)
        val link = "gptmobile://gateway-control?endpoint=https%3A%2F%2F192.168.1.9%3A29444&installation_id=pc&fingerprint=${"a".repeat(64)}&code=$code&expires=$expires"
        var claims = 0
        var claimBody: String? = null
        coEvery { keys.publicKey(any()) } returns publicKey
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            when (arg<String>(6)) {
                "/gateway/pairing/claim" -> {
                    assertEquals(code, arg<String>(3))
                    val body = arg<String>(7)
                    if (claims++ == 0) {
                        claimBody = body
                        throw IOException("lost")
                    }
                    assertEquals(claimBody, body)
                    GatewayControlResponse(200, """{"pairing_id":"pairing-id","state":"awaiting_confirmation","expires_at":$expires}""")
                }
                "/gateway/pairing/finish" -> GatewayControlResponse(202, "{}")
                else -> error("Unexpected request")
            }
        }
        val first = repository()
        assertTrue(runCatching { first.pair(profile, link) }.isFailure)
        assertEquals(gatewayControlDigest(publicKey), first.states.value[profile.uid]?.deviceFingerprint)
        val restarted = repository()
        restarted.refresh(profile)
        restarted.finishPairing(profile)
        assertEquals(2, claims)
        assertEquals(GatewayControlPhase.PAIRING, restarted.states.value[profile.uid]?.phase)
        assertEquals(gatewayControlDigest(publicKey), restarted.states.value[profile.uid]?.deviceFingerprint)
        assertTrue(vault.references().all { it.startsWith("gateway_scope_") })
    }

    @Test fun explicitRetryAfterLostBeforeDispatchKeepsTheExactBodyAndRefreshNeverResends() = runTest {
        seed()
        val bodies = mutableListOf<String>()
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val method = arg<String>(5)
            val path = arg<String>(6)
            when {
                path.contains("/commands/") -> GatewayControlResponse(404, "{}")
                method == "PATCH" -> {
                    bodies += arg<String>(7)
                    if (bodies.size == 1) throw IOException("request never reached host")
                    val command = json.decodeFromString<GatewayControlCommand>(bodies.last())
                    GatewayControlResponse(200, json.encodeToString(GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, "pc", principal, 2, "applied", controlSnapshot(principal, 2))))
                }
                else -> GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 1)))
            }
        }
        repository().apply(profile, 1, JsonObject(mapOf("workers" to JsonPrimitive(4))))
        val pending = requireNotNull(saved().pending)
        val restarted = repository()
        restarted.refresh(profile)
        assertEquals(1, bodies.size)
        assertEquals(pending, restarted.states.value[profile.uid]?.pendingCommand)
        restarted.retryPending(profile, pending, principal, initial.endpoint)
        assertEquals(2, bodies.size)
        assertEquals(bodies.first(), bodies.last())
        assertNull(saved().pending)
        assertEquals(GatewayControlPhase.LIVE, restarted.states.value[profile.uid]?.phase)
    }

    @Test fun explicitRetryAfterLostCommittedReplyReconcilesWithoutAnyPatch() = runTest {
        val command = GatewayControlCommand("pc", 1, "committed-command", JsonObject(mapOf("workers" to JsonPrimitive(4))))
        seed(initial.copy(pending = command))
        var reads = 0
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertEquals("GET", arg<String>(5))
            assertEquals("/gateway/settings/commands/${command.commandId}", arg<String>(6))
            reads++
            GatewayControlResponse(200, json.encodeToString(GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, "pc", principal, 2, "applied", controlSnapshot(principal, 2))))
        }
        repository().retryPending(profile, command, principal, initial.endpoint)
        assertEquals(1, reads)
        assertNull(saved().pending)
    }

    @Test fun unavailableOrInvalidReceiptDoesNotAuthorizeAnExplicitResend() = runTest {
        val command = GatewayControlCommand("pc", 1, "unconfirmed-command", JsonObject(mapOf("workers" to JsonPrimitive(4))))
        for (status in listOf(503, 200)) {
            seed(initial.copy(pending = command))
            var reads = 0
            coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                assertEquals("GET", arg<String>(5))
                reads++
                GatewayControlResponse(status, "{}")
            }
            repository().retryPending(profile, command, principal, initial.endpoint)
            assertEquals(1, reads)
            assertEquals(command, saved().pending)
        }
    }

    @Test fun explicitRetryRefusesAChangedProfileTargetPrincipalOrCommandBeforeNetwork() = runTest {
        val command = GatewayControlCommand("pc", 1, "bound-command", JsonObject(mapOf("workers" to JsonPrimitive(4))))
        seed(initial.copy(pending = command))
        var calls = 0
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            calls++
            error("Changed target must not receive any request")
        }
        val repository = repository()
        assertTrue(runCatching { repository.retryPending(profile.copy(apiUrl = "http://192.168.1.10:8090/v1"), command, principal, initial.endpoint) }.isFailure)
        assertTrue(runCatching { repository.retryPending(profile, command, "paired:" + "e".repeat(32), initial.endpoint) }.isFailure)
        assertTrue(runCatching { repository.retryPending(profile, command, principal, "https://192.168.1.10:29444") }.isFailure)
        assertTrue(runCatching { repository.retryPending(profile, command.copy(changes = JsonObject(mapOf("workers" to JsonPrimitive(8)))), principal, initial.endpoint) }.isFailure)
        seed(initial.copy(pending = command, endpoint = "https://192.168.1.10:29444"))
        assertTrue(runCatching { repository.retryPending(profile, command, principal, initial.endpoint) }.isFailure)
        assertEquals(0, calls)
        assertEquals(command, saved().pending)
    }

    @Test fun aHostEditDuringMissingReceiptRecoveryRejectsTheOriginalRevisionWithoutRewritingIt() = runTest {
        val command = GatewayControlCommand("pc", 1, "stale-command", JsonObject(mapOf("workers" to JsonPrimitive(4))))
        seed(initial.copy(pending = command))
        var patches = 0
        coEvery { transport.exchange(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            when {
                arg<String>(6).contains("/commands/") -> GatewayControlResponse(404, "{}")
                arg<String>(5) == "PATCH" -> {
                    patches++
                    assertEquals(command, json.decodeFromString<GatewayControlCommand>(arg<String>(7)))
                    GatewayControlResponse(409, json.encodeToString(GatewayControlReceipt("gptmobile.gateway.command.v1", command.commandId, "pc", principal, 3, "rejected", controlSnapshot(principal, 3), "not_dispatched", 409)))
                }
                else -> GatewayControlResponse(200, json.encodeToString(controlSnapshot(principal, 3)))
            }
        }
        val repository = repository()
        repository.retryPending(profile, command, principal, initial.endpoint)
        assertEquals(1, patches)
        assertNull(saved().pending)
        assertEquals(GatewayControlPhase.CONFLICT, repository.states.value[profile.uid]?.phase)
    }

    private class Vault : SecretVault {
        private val values = mutableMapOf<String, ByteArray>()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            values[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String): ByteArray? = values[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)
        }
        override suspend fun references(): Set<String> = values.keys.toSet()
    }
}
