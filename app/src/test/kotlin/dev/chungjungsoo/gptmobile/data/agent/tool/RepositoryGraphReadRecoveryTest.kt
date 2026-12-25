package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphAdmissionException
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphHttpFailure
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphOperationException
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphPrerequisite
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphReadRecovery
import dev.chungjungsoo.gptmobile.data.github.GatewayGraphUnavailableException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphReadRecoveryTest {
    @Test fun gatewayCapacityWaitKeepsOriginalCallAndExplicitSourceWithoutAnotherDispatch() = runTest {
        var calls = 0
        val rejection = GatewayGraphHttpFailure.fromResponse(
            429,
            12_000,
            buildJsonObject {
                put("code", "GRAPH_CAPACITY_RESERVED")
                put("rate_limit_origin", "LOCAL_ADMISSION")
                put("upstream_request_dispatched", false)
            }
        )
        val tool = RepositoryGraphTool("repository_graph__selected", defaultSource = { "gateway" }, nowMillis = { 100_000 }) {
            calls++
            throw rejection
        }
        val original = buildJsonObject {
            put("action", "query")
            put("query", "AgentRunner")
            put("options", buildJsonObject { put("result_cursor", "observed-page-2") })
        }
        val result = tool.execute("original-call", original)
        val body = (result.content as ToolResultContent.Json).value.jsonObject
        val execution = requireNotNull(result.executionReceipt)
        assertEquals(1, calls)
        assertTrue(result.isError)
        assertEquals(JsonPrimitive(true), body["automatic_retry"])
        assertEquals(JsonPrimitive("WAITING"), body["state"])
        assertEquals(JsonPrimitive(112_000), execution["retry_not_before_ms"])
        assertEquals(execution["retry_not_before_ms"], execution["retry_at_ms"])
        assertEquals(JsonPrimitive("REPORTED_RETRY_AFTER"), execution["retry_delay_source"])
        assertEquals(JsonPrimitive(true), execution["retryable"])
        assertEquals(JsonPrimitive(true), execution["replay_safe"])
        assertEquals(JsonPrimitive(true), execution["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), execution["requires_reconciliation"])
        assertEquals(JsonPrimitive(false), execution["index_outcome_unknown"])
        assertEquals(JsonPrimitive(false), execution["current_index_outcome_unknown"])
        assertEquals(JsonPrimitive("NOT_APPLICABLE_READ_ONLY"), execution["mutation_state"])
        assertEquals(JsonPrimitive("WAIT_AND_RETRY"), execution["recovery_action"])
        val recovery = execution.getValue("recovery_call").jsonObject
        assertEquals(JsonPrimitive("original-call"), recovery["source_call_id"])
        assertEquals(JsonObject(original + ("map_source" to JsonPrimitive("gateway"))), recovery["arguments"])
        assertEquals(recovery, body["recovery_call"])
        assertEquals(JsonPrimitive(false), execution.getValue("graph_rate_limit").jsonObject["upstream_request_dispatched"])
    }

    @Test fun wrappedTransportReadGetsBoundedWaitWhileTlsAndConfigurationRemainBlocked() = runTest {
        val failures = listOf(
            GatewayGraphUnavailableException("Transport unavailable", listOf(GatewayGraphPrerequisite.TRANSPORT_UNAVAILABLE)).apply { initCause(SocketTimeoutException()) } to true,
            SSLHandshakeException("Certificate rejected") to false,
            GatewayGraphUnavailableException("Enable journal", listOf(GatewayGraphPrerequisite.JOURNAL_DISABLED)) to false,
            GatewayGraphAdmissionException("GRAPH_SOURCE_SHARING_REQUIRED", "Review sharing") to false,
            GatewayGraphHttpFailure(401) to false,
            GatewayGraphHttpFailure(403) to false
        )
        for ((failure, retryable) in failures) {
            val tool = RepositoryGraphTool("repository_graph", nowMillis = { 1000 }) { throw failure }
            val result = tool.execute(
                "transport",
                buildJsonObject {
                    put("action", "status")
                    put("map_source", "gateway")
                }
            )
            val execution = requireNotNull(result.executionReceipt)
            assertEquals(failure.javaClass.simpleName, JsonPrimitive(retryable), execution["retryable"])
            if (retryable) {
                assertEquals(JsonPrimitive(6000), execution["retry_not_before_ms"])
                assertEquals(JsonPrimitive("LOCAL_BOUNDED_BACKOFF"), execution["retry_delay_source"])
                assertEquals(JsonPrimitive("TIMEOUT"), execution["graph_transport_kind"])
            } else {
                assertFalse(execution.containsKey("recovery_call"))
            }
        }
    }

    @Test fun indexNoteAndUnknownSavedIndexNeverBecomeReplayableAfter429() = runTest {
        for (action in listOf("index", "note", "status", "provider", "federated")) {
            val unknown = action in setOf("index", "status")
            val tool = RepositoryGraphTool("repository_graph", nowMillis = { 1000 }) {
                throw GatewayGraphOperationException(
                    GatewayGraphHttpFailure(429, 5000),
                    "gateway",
                    "Selected gateway",
                    "CHECK_SAVED_INDEX",
                    indexOutcomeUnknown = unknown,
                    currentIndexOutcomeUnknown = action == "index",
                    indexAttemptHash = if (unknown) "a".repeat(64) else null
                )
            }
            val result = tool.execute(
                "unconfirmed",
                buildJsonObject {
                    put("action", action)
                    put("map_source", "gateway")
                }
            )
            val body = (result.content as ToolResultContent.Json).value.jsonObject
            val execution = requireNotNull(result.executionReceipt)
            assertEquals(JsonPrimitive(false), execution["retryable"])
            assertEquals(JsonPrimitive(false), execution["request_replay_allowed"])
            assertEquals(JsonPrimitive(false), body["automatic_retry"])
            if (unknown) {
                assertEquals(JsonPrimitive("RECONCILE_OUTCOME"), execution["recovery_action"])
                assertEquals(JsonPrimitive("status"), body.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject["action"])
            }
        }
    }

    @Test fun excessiveServerWaitAndWrappedTlsNeverFallBackToAnEarlierRetry() {
        assertNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(429, 86_400_001), 1000))
        assertNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(503, -1), 1000))
        assertNull(GatewayGraphReadRecovery.from(GatewayGraphHttpFailure(429, 1), Long.MAX_VALUE))
        assertNull(
            GatewayGraphReadRecovery.from(
                GatewayGraphUnavailableException("Transport wrapper", listOf(GatewayGraphPrerequisite.TRANSPORT_UNAVAILABLE)).apply { initCause(SSLHandshakeException("Certificate rejected")) },
                1000
            )
        )
    }
}
