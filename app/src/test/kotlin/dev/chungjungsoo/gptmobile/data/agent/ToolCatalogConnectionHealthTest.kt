package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCatalogConnectionHealthTest {
    @Test fun failuresBeyondTheDetailWindowRemainVisibleToRecovery() {
        val ready = (1..20).map { ToolCatalogConnectionDiscovery("a-$it", ToolCatalogDiscoveryState.READY, "ready-$it", knownSchemaCount = 2) }
        val failed = listOf(
            ToolCatalogConnectionDiscovery("z-search", ToolCatalogDiscoveryState.RECOVERY_BACKOFF, "timeout", knownSchemaCount = 6, errorCode = "CONNECT_TIMEOUT", retryAtMillis = 5000),
            ToolCatalogConnectionDiscovery("z-memory", ToolCatalogDiscoveryState.FAILED, "failed", knownSchemaCount = 2, errorCode = "CONNECT_TIMEOUT")
        )
        val acquisition = ToolCatalogAcquisition(ready + failed)
        val receipt = acquisition.receipt()
        assertEquals(JsonPrimitive(22), receipt["connection_count"])
        assertEquals(JsonPrimitive(20), receipt["ready_connections"])
        assertEquals(JsonPrimitive(2), receipt["not_ready_connections"])
        assertEquals(JsonPrimitive(true), receipt["details_truncated"])
        val details = receipt.getValue("connections").jsonArray
        assertEquals(16, details.size)
        assertEquals(setOf("z-memory", "z-search"), details.map { it.jsonObject.getValue("connection_id").toString().trim('"') }.take(2).toSet())
        assertEquals(JsonPrimitive("CONNECT_TIMEOUT"), details.first().jsonObject["error_code"])
        assertEquals(JsonPrimitive(5000), details[1].jsonObject["retry_at_epoch_ms"])
        assertTrue(details.drop(2).all { it.jsonObject["state"] == JsonPrimitive("READY") })
        val counts = receipt.getValue("connection_state_counts").jsonObject
        assertEquals(JsonPrimitive(1), counts["FAILED"])
        assertEquals(JsonPrimitive(1), counts["RECOVERY_BACKOFF"])
        assertEquals("ACQUISITION_FAILED", acquisition.readinessCode)
        assertEquals(JsonPrimitive(true), receipt["ready_tools_remain_usable"])
    }

    @Test fun pendingConnectionsDoNotHideAnExistingFailure() {
        val pending = ToolCatalogConnectionDiscovery("pending", ToolCatalogDiscoveryState.PENDING, "pending")
        val failed = ToolCatalogConnectionDiscovery("failed", ToolCatalogDiscoveryState.AUTHENTICATION_REQUIRED, "failed")
        assertEquals("ACQUISITION_PENDING", ToolCatalogAcquisition(listOf(pending)).readinessCode)
        assertEquals("ACQUISITION_FAILED", ToolCatalogAcquisition(listOf(pending, failed)).readinessCode)
        assertEquals("ACQUISITION_FAILED", ToolCatalogAcquisition(listOf(failed, pending)).readinessCode)
    }

    @Test fun cachedSchemaKnowledgeAndLiveDiscoveryRemainSeparateFromExecutionProof() {
        for (state in ToolCatalogDiscoveryState.entries) {
            val known = ToolCatalogAcquisition(listOf(ToolCatalogConnectionDiscovery("connection", state, "revision", knownSchemaCount = 0))).receipt()
            val row = known.getValue("connections").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(if (state == ToolCatalogDiscoveryState.READY) "CURRENT_DISCOVERY" else "LAST_OBSERVED"), row["schema_knowledge"])
            assertEquals(JsonPrimitive("NOT_ESTABLISHED_BY_DISCOVERY"), row["execution_evidence"])
            assertEquals(JsonPrimitive(0), row["last_observed_schema_count"])
            assertFalse(known.toString().contains("execution_verified"))
        }
        val unknown = ToolCatalogAcquisition(listOf(ToolCatalogConnectionDiscovery("connection", ToolCatalogDiscoveryState.NOT_DISCOVERED, "revision"))).receipt()
        val row = unknown.getValue("connections").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("UNKNOWN"), row["schema_knowledge"])
        assertFalse(row.containsKey("last_observed_schema_count"))
    }

    @Test fun recoveredDependencyChangesItsInventoryRevisionAndClearsItsCurrentFailureState() {
        val failed = ToolCatalogConnectionDiscovery("search", ToolCatalogDiscoveryState.RECOVERY_BACKOFF, "failed", errorCode = "CONNECT_TIMEOUT", retryAtMillis = 5000)
        val before = ToolCatalogAcquisition(listOf(failed))
        val after = ToolCatalogAcquisition(listOf(failed.copy(state = ToolCatalogDiscoveryState.READY, revision = "recovered", knownSchemaCount = 6, errorCode = null, retryAtMillis = null)))
        assertFalse(before.revision == after.revision)
        assertEquals("ACQUISITION_FAILED", before.readinessCode)
        assertEquals(null, after.readinessCode)
        assertEquals(JsonPrimitive(0), after.receipt()["not_ready_connections"])
        val recovered = after.receipt().getValue("connections").jsonArray.single().jsonObject
        assertFalse(recovered.containsKey("error_code"))
        assertFalse(recovered.containsKey("retry_at_epoch_ms"))
    }
}
