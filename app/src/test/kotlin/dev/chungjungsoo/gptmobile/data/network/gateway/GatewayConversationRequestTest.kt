package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.privacy.MaskedProviderCall
import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayConversationRequestTest {
    private val payload = """{"model":"selected","messages":[{"role":"user","content":"Hello"}]}"""
    private val config = ProviderRequestConfig(
        "http://gateway:8090",
        null,
        queueScope = "chat:message:run",
        queuePersistent = true,
        gatewayConversationKey = "stable-conversation",
        gatewayConversationSync = true,
        profileUid = "selected"
    )

    @Test
    fun privateAndUnknownOwnersCannotPrepareReserveOrArmAnOrdinaryCommand() = runTest {
        var reservations = 0
        var dispatches = 0
        val selected = config.copy(onGatewayCommandPrepared = { reservations++ }, onGatewayCommandDispatching = { dispatches++ })
        val prepared = gatewayConversationRequest(payload, selected)
        kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext(28, true)) {
            for (request in listOf(selected, selected.copy(gatewayConversationSync = false, providerType = "LLAMA"), selected.copy(requestRole = "github-review"))) {
                val failure = runCatching { gatewayConversationRequest(payload, request) }.exceptionOrNull() as GatewayTurnRejected
                assertEquals("PRIVACY_SERVICE_UNVERIFIED", failure.reason.code)
                assertEquals(JsonPrimitive(false), failure.details()["request_replay_allowed"])
                assertTrue(runCatching { prepared.beforeDispatch(request) }.exceptionOrNull() is GatewayTurnRejected)
                assertTrue(runCatching { prepared.armDispatch(request) }.exceptionOrNull() is GatewayTurnRejected)
            }
        }
        kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.unknown(28)) {
            assertTrue(runCatching { prepared.armDispatch(selected) }.exceptionOrNull() is dev.chungjungsoo.gptmobile.data.privacy.PrivacyAuthorityUnavailable)
        }
        assertEquals(0, reservations)
        assertEquals(0, dispatches)
        prepared.beforeDispatch(selected)
        prepared.armDispatch(selected)
        assertEquals(1, reservations)
        assertEquals(1, dispatches)
    }

    private fun direct(provider: String = "LLAMA") = ProviderRequestConfig(
        "http://127.0.0.1:8080/v1",
        null,
        providerType = provider,
        selectedModel = "selected",
        lockedModel = "selected",
        lockedApiUrl = "http://127.0.0.1:8080/v1",
        allowToolRequests = false
    )

    @Test fun aMaskedDirectModelNeedsNoGatewayJobOrHistory() = runTest {
        withContext(ConversationPrivacyContext(28, true) + MaskedProviderCall) {
            for (provider in listOf("LLAMA", "OLLAMA")) {
                var reads = 0
                val clean = prepareMaskedDirectModel(direct(provider), { false }) {
                    assertEquals("http://127.0.0.1:8080", it.apiUrl)
                    reads++
                    false
                }
                val request = gatewayConversationRequest(payload, clean)
                assertEquals(payload, request.payload)
                assertEquals(null, request.commandId)
                request.beforeDispatch(clean)
                request.armDispatch(clean)
                assertEquals(1, reads)
                withContext(ConversationPrivacyContext(29, true)) {
                    assertTrue(runCatching { request.armDispatch(clean) }.exceptionOrNull() is GatewayTurnRejected)
                }
            }
        }
    }

    @Test fun aGatewayOrInconclusiveProbeCannotBecomeADirectModel() = runTest {
        withContext(ConversationPrivacyContext(28, true)) {
            assertTrue(runCatching { prepareMaskedDirectModel(direct(), { false }) { false } }.exceptionOrNull() is GatewayTurnRejected)
            withContext(MaskedProviderCall) {
                assertTrue(runCatching { prepareMaskedDirectModel(direct(), { true }) { error("must not probe") } }.exceptionOrNull() is GatewayTurnRejected)
                assertTrue(runCatching { prepareMaskedDirectModel(direct(), { false }) { true } }.exceptionOrNull() is GatewayTurnRejected)
                val timeout = IOException("metadata timed out")
                assertSame(timeout, runCatching { prepareMaskedDirectModel(direct(), { false }) { throw timeout } }.exceptionOrNull())
                var observed = false
                val changed = runCatching {
                    prepareMaskedDirectModel(direct(), { observed }) {
                        observed = true
                        false
                    }
                }
                assertTrue(changed.exceptionOrNull() is GatewayTurnRejected)
            }
        }
    }

    @Test fun aDirectModelGrantCannotBeUsedForCommandsToolsOrOtherDestinations() = runTest {
        val owner = ConversationPrivacyContext(28, true)
        val clean = withContext(owner + MaskedProviderCall) {
            val granted = prepareMaskedDirectModel(direct(), { false }) { false }
            val request = gatewayConversationRequest(payload, granted)
            for (changed in listOf(
                granted.copy(queueScope = "id"),
                granted.copy(queuePersistent = true),
                granted.copy(requireGatewayConversation = true),
                granted.copy(gatewayConversationId = "history"),
                granted.copy(gatewayConversationSync = true),
                granted.copy(gatewayQueuedModelLifecycle = true),
                granted.copy(onGatewayCommandPrepared = { error("must not reserve") }),
                granted.copy(allowToolRequests = true),
                granted.copy(extraHeaders = mapOf("X-Gateway-Job-ID" to "job")),
                granted.copy(apiUrl = "http://127.0.0.1:8090/v1", lockedApiUrl = "http://127.0.0.1:8090/v1"),
                granted.copy(token = "other")
            )) {
                assertTrue(runCatching { request.beforeDispatch(changed) }.exceptionOrNull() is GatewayTurnRejected)
                assertTrue(runCatching { request.armDispatch(changed) }.exceptionOrNull() is GatewayTurnRejected)
            }
            for (field in listOf("gateway", "tools", "plugins", "session_id", "previous_response_id", "store")) {
                val forged = JsonObject(Json.parseToJsonElement(payload).jsonObject + (field to JsonPrimitive(true)))
                assertTrue(runCatching { gatewayConversationRequest(forged.toString(), granted) }.exceptionOrNull() is GatewayTurnRejected)
            }
            assertTrue(runCatching { request.copy(commandId = "job").armDispatch(granted) }.exceptionOrNull() is GatewayTurnRejected)
            granted
        }
        withContext(owner) {
            assertTrue(runCatching { GatewayConversationRequest(payload).armDispatch(clean) }.exceptionOrNull() is GatewayTurnRejected)
        }
    }

    @Test fun gatewayAdmissionRejectionKeepsItsTypedPrecheckAndNoDispatch() = runTest {
        val blocked = dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionException(
            dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionReason.TRANSPORT_INTERRUPTED,
            null,
            null,
            dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionSurface.CONVERSATIONS
        )
        val unsent = mutableListOf<String>()
        val selected = config.copy(onGatewayCommandPrepared = { throw blocked }, onGatewayCommandNotDispatched = { unsent += it })
        val request = gatewayConversationRequest(payload, selected)
        assertSame(blocked, runCatching { request.beforeDispatch(selected) }.exceptionOrNull())
        assertEquals(listOf(request.commandId), unsent)
    }

    @Test fun storageFailuresRetainOperationWithoutPublishingPrivateMessages() = runTest {
        val cause = IOException("private database path")
        val failure = runCatching {
            gatewayStorageOperation("read_recovery_run") { throw cause }
        }.exceptionOrNull() as GatewayReservationFailure
        assertSame(cause, failure.cause)
        assertEquals("read_recovery_run", failure.operation)
        val selected = config.copy(onGatewayCommandPrepared = { throw failure })
        val wrapped = runCatching { gatewayConversationRequest(payload, selected).beforeDispatch(selected) }.exceptionOrNull()
        assertSame(failure, wrapped)
        assertFalse(failure.message.orEmpty().contains("private database path"))
    }

    @Test fun transientLockRetriesOnlyTheLocalTransactionAndTerminatesOnPersistentContention() = runTest {
        val lock = org.mockito.Mockito.mock(android.database.sqlite.SQLiteDatabaseLockedException::class.java)
        var attempts = 0
        val result = gatewayStorageOperation("reserve_command") {
            attempts++
            if (attempts < 3) throw lock
            "same-command"
        }
        assertEquals("same-command", result)
        assertEquals(3, attempts)
        attempts = 0
        val failure = runCatching {
            gatewayStorageOperation("read_recovery_run") {
                attempts++
                throw lock
            }
        }.exceptionOrNull()
        assertTrue(failure is GatewayReservationFailure)
        assertEquals(3, attempts)
        attempts = 0
        val diskFailure = runCatching {
            gatewayStorageOperation("reserve_command") {
                attempts++
                throw IOException("permanent")
            }
        }.exceptionOrNull()
        assertTrue(diskFailure is GatewayReservationFailure)
        assertEquals(1, attempts)
    }

    @Test fun storageBoundaryPreservesCancellationAndPolicyFailures() = runTest {
        val cancelled = kotlinx.coroutines.CancellationException("stopped")
        val rejected = IllegalStateException("policy changed")
        assertSame(cancelled, runCatching { gatewayStorageOperation("reserve_command") { throw cancelled } }.exceptionOrNull())
        assertSame(rejected, runCatching { gatewayStorageOperation("reserve_command") { throw rejected } }.exceptionOrNull())
    }

    @Test
    fun reservationReceivesTheFrozenWireIdentityAndOnlyForRetainedVisibleTurns() = runTest {
        val reserved = mutableListOf<String>()
        val selected = config.copy(onGatewayCommandPrepared = { reserved += it })
        val frozen = gatewayConversationRequest(payload, selected)
        frozen.beforeDispatch(selected)
        frozen.beforeDispatch(selected)
        assertEquals(listOf(frozen.commandId, frozen.commandId), reserved)
        assertEquals(JsonPrimitive(frozen.commandId), Json.parseToJsonElement(frozen.payload).jsonObject.getValue("gateway").jsonObject["command_id"])
        for (input in listOf(selected.copy(queuePersistent = false), selected.copy(requestRole = "github-review"), selected.copy(gatewayConversationKey = null), selected.copy(gatewayConversationSync = false))) {
            gatewayConversationRequest(payload, input).beforeDispatch(input)
        }
        assertEquals(2, reserved.size)
    }

    @Test
    fun retainedDispatchRequiresItsLocalReservationCallback() = runTest {
        val failure = runCatching { gatewayConversationRequest(payload, config).beforeDispatch(config) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("no model request was sent"))
    }

    @Test
    fun queuedGatewayRequestsRequireTheSavedConversationAndDispatchContracts() = runTest {
        val selected = config.copy(requireGatewayConversation = true, onGatewayCommandPrepared = {}, onGatewayCommandDispatching = {})
        gatewayConversationRequest(payload, selected).beforeDispatch(selected)
        for (invalid in listOf(
            selected.copy(gatewayConversationSync = false),
            selected.copy(queuePersistent = false),
            selected.copy(gatewayConversationKey = null),
            selected.copy(onGatewayCommandPrepared = null),
            selected.copy(onGatewayCommandDispatching = null)
        )) {
            val failure = runCatching { gatewayConversationRequest(payload, invalid) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(failure?.message.orEmpty().contains("GATEWAY_QUEUE_DURABILITY_REQUIRED"))
        }
    }

    @Test
    fun isolatedVisibleTurnsKeepTheirDurableCommandWithoutEnablingServerTools() = runTest {
        for ((role, callerRole) in listOf("primary" to "primary", "primary" to "github-primary", "synthesis" to "synthesis")) {
            val reserved = mutableListOf<String>()
            val dispatched = mutableListOf<String>()
            val selected = config.copy(
                requestRole = role,
                maximizeReasoning = callerRole == "github-primary",
                requireGatewayConversation = true,
                extraHeaders = mapOf(
                    "X-Gateway-Request-Role" to callerRole,
                    "X-Gateway-Delegated-Worker" to "true",
                    "X-Gateway-Allow-Local-Tools" to "false"
                ),
                onGatewayCommandPrepared = { reserved += it },
                onGatewayCommandDispatching = { dispatched += it }
            )
            val frozen = gatewayConversationRequest(payload, selected)
            frozen.beforeDispatch(selected)
            frozen.armDispatch(selected)
            assertEquals(JsonPrimitive(true), metadata(selected)["store_conversation"])
            assertEquals(listOf(frozen.commandId), reserved)
            assertEquals(reserved, dispatched)
            assertEquals("false", selected.extraHeaders["X-Gateway-Allow-Local-Tools"])
            assertEquals(frozen.commandId, gatewayConversationRequest(payload, selected).commandId)
            for (privateTurn in listOf(
                selected.copy(queuePersistent = false),
                selected.copy(requestRole = "reviewer"),
                selected.copy(extraHeaders = selected.extraHeaders - "X-Gateway-Request-Role"),
                selected.copy(extraHeaders = selected.extraHeaders + ("X-Gateway-Request-Role" to "reviewer")),
                selected.copy(extraHeaders = selected.extraHeaders + ("X-Gateway-Request-Role" to "github-review"))
            )) {
                assertTrue(runCatching { gatewayConversationRequest(payload, privateTurn) }.isFailure)
            }
            if (callerRole == "github-primary") {
                assertTrue(runCatching { gatewayConversationRequest(payload, selected.copy(maximizeReasoning = false)) }.isFailure)
                assertTrue(runCatching { gatewayConversationRequest(payload, selected.copy(requestRole = "synthesis")) }.isFailure)
            }
        }
    }

    @Test
    fun cancellationAfterReservationRecordsTheExactUnsentCommandBeforePropagatingCancellation() = runTest {
        val reservations = mutableListOf<String>()
        val unsent = mutableListOf<String>()
        var wireAttempts = 0
        var dispatchArmed = false
        val selected = config.copy(
            requireGatewayConversation = true,
            onGatewayCommandPrepared = {
                reservations += it
                currentCoroutineContext().cancel()
            },
            onGatewayCommandNotDispatched = {
                assertTrue(currentCoroutineContext().isActive)
                unsent += it
            },
            onGatewayCommandDispatching = { dispatchArmed = true }
        )
        val frozen = gatewayConversationRequest(payload, selected)
        val attempt = launch {
            frozen.beforeDispatch(selected)
            frozen.armDispatch(selected)
            wireAttempts++
        }
        attempt.join()
        assertTrue(attempt.isCancelled)
        assertEquals(listOf(frozen.commandId), reservations)
        assertEquals(listOf(frozen.commandId), unsent)
        assertFalse(dispatchArmed)
        assertEquals(0, wireAttempts)
    }

    @Test
    fun aReservationFailureRetainsItsOriginalErrorAfterBestEffortUnsentRecording() = runTest {
        val original = IOException("cannot open /private/example/journal")
        val unsent = mutableListOf<String>()
        val selected = config.copy(
            onGatewayCommandPrepared = { throw original },
            onGatewayCommandNotDispatched = {
                unsent += it
                throw IOException("journal temporarily unavailable")
            }
        )
        val frozen = gatewayConversationRequest(payload, selected)
        val failure = runCatching { frozen.beforeDispatch(selected) }.exceptionOrNull()
        assertTrue(failure is GatewayReservationFailure)
        assertSame(original, failure?.cause)
        assertTrue(failure?.message.orEmpty().contains("no model request was sent"))
        assertFalse(failure?.message.orEmpty().contains("/private/example/journal"))
        assertEquals(listOf(frozen.commandId), unsent)
    }

    @Test
    fun aDispatchBoundaryFailureCannotPublishUnsentProofForAnAlreadyArmedCommand() = runTest {
        val unsent = mutableListOf<String>()
        var armed: String? = null
        val selected = config.copy(
            onGatewayCommandPrepared = {},
            onGatewayCommandNotDispatched = { unsent += it },
            onGatewayCommandDispatching = {
                armed = it
                throw IOException("dispatch-state acknowledgement lost")
            }
        )
        val frozen = gatewayConversationRequest(payload, selected)
        frozen.beforeDispatch(selected)
        assertTrue(runCatching { frozen.armDispatch(selected) }.exceptionOrNull() is IOException)
        assertEquals(frozen.commandId, armed)
        assertTrue(unsent.isEmpty())
    }

    @Test
    fun unsupportedOrDirectProviderReceivesItsOriginalPayload() {
        assertEquals(payload, gatewayConversationPayload(payload, config.copy(gatewayConversationSync = false)))
    }

    @Test
    fun transportRetriesRetainCommandWhileDifferentTurnsRemainDistinct() {
        val first = metadata(config)
        assertEquals(first["command_id"], metadata(config)["command_id"])
        assertNotEquals(first["command_id"], metadata(config.copy(queueScope = "chat:next:run"))["command_id"])
        assertEquals(JsonPrimitive("stable-conversation"), first["client_conversation_id"])
        assertEquals(JsonPrimitive("selected"), first["profile_id"])
        assertEquals(JsonPrimitive(true), first["store_conversation"])
        assertEquals(Json.parseToJsonElement(payload).jsonObject["messages"], Json.parseToJsonElement(gatewayConversationPayload(payload, config)).jsonObject["messages"])
    }

    @Test
    fun temporaryChatsAndInternalCallsExplicitlyDisableTranscriptStorage() {
        for (input in listOf(config.copy(queuePersistent = false), config.copy(requestRole = "github-review"), config.copy(gatewayConversationKey = null))) {
            val gateway = metadata(input)
            assertEquals(JsonPrimitive(false), gateway["store_conversation"])
            assertFalse(gateway.containsKey("client_conversation_id"))
            assertFalse(gateway.containsKey("command_id"))
            assertFalse(gateway.containsKey("conversation_id"))
        }
    }

    @Test
    fun anImportedConversationUsesItsCanonicalServerIdOnAnotherLocalRoom() {
        val retained = config.copy(gatewayConversationId = "server-conversation", gatewayConversationKey = "new-device-local-room")
        assertEquals(JsonPrimitive("server-conversation"), metadata(retained)["conversation_id"])
        assertFalse(metadata(retained.copy(queuePersistent = false)).containsKey("conversation_id"))
    }

    @Test
    fun admittedConversationHeadersRetainIdentityAndDetachReceipt() {
        val headers = mapOf("X-Gateway-Job-ID" to "job", "X-Gateway-Id" to "gateway", "X-Gateway-Principal-ID" to "owner", "X-Gateway-Conversation-Id" to "conversation", "X-Gateway-Command-Id" to "command", "X-Gateway-Detach-Safe" to "true")
        val metadata = requireNotNull(gatewayResponseMetadata(headers::get))
        assertTrue(metadata.transportVerified)
        assertTrue(metadata.detachSafe)
        assertEquals("gateway", metadata.gatewayId)
        assertEquals("owner", metadata.principalId)
        assertEquals("conversation", metadata.conversationId)
        assertEquals("command", metadata.commandId)
    }

    private fun metadata(value: ProviderRequestConfig): JsonObject =
        Json.parseToJsonElement(gatewayConversationPayload(payload, value)).jsonObject.getValue("gateway").jsonObject

    @Test fun blankOrMalformedSavedGatewayModelsStopBeforeReservation() = runTest {
        var reservations = 0
        val selected = config.copy(onGatewayCommandPrepared = { reservations++ })
        for (wire in listOf(JsonPrimitive(""), JsonPrimitive("  "), kotlinx.serialization.json.JsonNull, JsonPrimitive(23), JsonObject(emptyMap()), JsonPrimitive(" model"), JsonPrimitive("m".repeat(513)))) {
            val request = """{"model":$wire,"messages":[]}"""
            val failure = runCatching { gatewayConversationRequest(request, selected).beforeDispatch(selected) }.exceptionOrNull()
            assertTrue(failure is GatewayTurnRejected)
            assertEquals(GatewayTurnRejected.Reason.MODEL, (failure as GatewayTurnRejected).reason)
            assertEquals(JsonPrimitive(false), failure.details()["dispatched"])
            assertEquals(JsonPrimitive("NO"), failure.details()["remote_acceptance"])
            assertEquals(request, gatewayConversationPayload(request, selected.copy(gatewayConversationSync = false)))
        }
        assertEquals(0, reservations)
    }

    @Test fun lostReservationOwnerDoesNotBecomeAStorageFailure() = runTest {
        var unsent = 0
        val selected = config.copy(
            onGatewayCommandPrepared = { throw IllegalArgumentException("private run data") },
            onGatewayCommandNotDispatched = { unsent++ }
        )
        val failure = runCatching { gatewayConversationRequest(payload, selected).beforeDispatch(selected) }.exceptionOrNull() as GatewayTurnRejected
        assertEquals(GatewayTurnRejected.Reason.OWNER, failure.reason)
        assertFalse(failure.message.orEmpty().contains("private"))
        assertEquals(JsonPrimitive(false), failure.details()["request_replay_allowed"])
        assertEquals(1, unsent)
    }
}
