package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayReadRouteHandoffTest {
    private val scope = GatewayReadRouteScope(
        "profile", "http://gateway/v1", "pc", "paired:phone", "request", "eng_" + "a".repeat(32),
        "bind_" + "b".repeat(32), "c".repeat(64), "d".repeat(64), "owner/repo", "branch", "implement", conversationId = "conversation"
    )
    private val selected = GatewayReadRouteSelection("a".repeat(32), "b".repeat(32), "c".repeat(32), "https://other.example:9443", "https://original.example:9443", "d".repeat(64), scope, 100, 9, 7)

    @Test fun retainedReceiptRoundTripsWithoutLosingTaskOrCursor() {
        val prepared = GatewayReadRouteHandoff(selected)
        val saved = Json.encodeToString(prepared)
        assertEquals(prepared, Json.decodeFromString<GatewayReadRouteHandoff>(saved))
        val observed = prepared.observed(11, 10, 200)
        GatewayReadRouteHandoff.requireHistory(listOf(prepared), listOf(observed))
        assertEquals(scope, observed.selection.scope)
        assertEquals(7, observed.selection.startingCursor)
        assertEquals(observed, observed.observed(15, 14, 300))
    }

    @Test fun onlyExactTaskAndRequiredIdentityReadsAreAdmitted() {
        selected.validate()
        for (path in listOf("/gateway/engineering/jobs/${scope.jobId}?after_revision=7", "/gateway/engineering/jobs/${scope.jobId}/workspace", "/gateway/conversations/conversation/events", "/gateway/identity", "/gateway/engineering/capabilities", "/gateway/engineering/bindings/${scope.executionBindingId}/capabilities")) {
            assertTrue(path, selected.permits(path))
        }
        for (path in listOf("https://other.example/gateway/identity", "//other.example/gateway/identity", "/gateway/engineering/jobs/${scope.jobId}?after_revision=6", "/gateway/engineering/jobs/${scope.jobId}?after_revision=7&after_revision=0", "/gateway/engineering/jobs/${scope.jobId}/../foreign", "/gateway/engineering/jobs/${scope.jobId}%2fworkspace", "/gateway/conversations/another/events", "/gateway/settings", "/gateway/engineering/jobs", "/gateway/identity?scope=another")) {
            assertFalse(path, selected.permits(path))
        }
    }

    @Test fun observationCannotPrecedeSavedRevisionCursorOrPreparation() {
        val prepared = GatewayReadRouteHandoff(selected)
        for ((revision, cursor, at) in listOf(Triple(8, 7, 200L), Triple(9, 6, 200L), Triple(9, 10, 200L), Triple(9, 7, 99L))) {
            assertThrows(IllegalArgumentException::class.java) { prepared.observed(revision, cursor, at) }
        }
        assertThrows(IllegalArgumentException::class.java) { prepared.copy(observedRevision = 9).validate() }
    }

    @Test fun existingHistoryCannotBeDeletedRewrittenOrMarkedPreparedAgain() {
        val observed = GatewayReadRouteHandoff(selected).observed(9, 9, 200)
        for (changed in listOf(emptyList(), listOf(observed.copy(selection = selected.copy(endpoint = "https://foreign.example"))), listOf(GatewayReadRouteHandoff(selected)), listOf(observed.copy(observedRevision = 10)))) {
            assertThrows(IllegalArgumentException::class.java) { GatewayReadRouteHandoff.requireHistory(listOf(observed), changed) }
        }
    }

    @Test fun routeHistoryIsBoundedAndRejectsDuplicateHandoffIds() {
        val prepared = GatewayReadRouteHandoff(selected)
        assertThrows(IllegalArgumentException::class.java) { GatewayReadRouteHandoff.requireHistory(emptyList(), listOf(prepared, prepared)) }
        val maximum = (0 until GatewayReadRouteHandoff.MAX_RETAINED).map { prepared.copy(selection = selected.copy(handoffId = it.toString(16).padStart(32, '0'), fromEndpoint = if (it == 0) selected.fromEndpoint else selected.endpoint)) }
        GatewayReadRouteHandoff.requireHistory(emptyList(), maximum)
        assertThrows(IllegalArgumentException::class.java) { GatewayReadRouteHandoff.requireHistory(maximum, maximum + prepared.copy(selection = selected.copy(handoffId = "f".repeat(32)))) }
    }

    @Test fun insecureCredentialBearingAndPathScopedAddressesAreRejected() {
        for (endpoint in listOf("http://other.example", "https://user:password@other.example", "https://other.example/path", "https://other.example?token=secret", "https://other.example#fragment")) {
            assertThrows(IllegalArgumentException::class.java) { selected.copy(endpoint = endpoint).validate() }
        }
        assertThrows(IllegalArgumentException::class.java) { selected.copy(scope = scope.copy(executionBindingId = "unbound")).validate() }
    }
}
