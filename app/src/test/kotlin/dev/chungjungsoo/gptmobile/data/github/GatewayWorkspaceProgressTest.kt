package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayWorkspaceProgressTest {
    private val head = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value.replace("\"SOURCE\"", "\"$head\"")) as JsonObject
    private fun acceptance() = json("""{"schema":"gateway.workspace-acceptance.v1","source_sha":"SOURCE","publication_authority":false,"observation":"RETAINED_EXACT_SOURCE","total":1,"shown":1,"omitted":0,"verified":1,"shown_verified":1,"counts":{"BEHAVIOR_VERIFIED":1},"requirements":[{"id":"repair","source_sha":"SOURCE","status":"BEHAVIOR_VERIFIED","verified":true,"checks":["tests"],"receipt_ids":["ev_proof"],"receipt_count":1}]}""")
    private fun plan() = json("""{"state":"CURRENT","head_sha":"SOURCE","total":3,"omitted_items":0,"items":[{"id":"read","state":"EVIDENCE_OBSERVED","ready":false,"requirement_ids":["a"],"depends_on":[]},{"id":"edit","state":"PENDING","ready":true,"requirement_ids":["b"],"depends_on":["read"]},{"id":"test","state":"PENDING","ready":false,"requirement_ids":["c"],"depends_on":["edit"]}]}""")

    @Test fun verifiedCountsRequireCurrentSourceAndMatchingBoundedEvidenceRows() {
        val progress = requireNotNull(GatewayWorkspaceProgress.acceptance(acceptance(), head))
        assertEquals(1, progress.verified)
        assertEquals(listOf("ev_proof"), progress.rows.single().receipts)
        assertNull(GatewayWorkspaceProgress.acceptance(acceptance(), "b".repeat(40)))
        assertNull(GatewayWorkspaceProgress.acceptance(JsonObject(acceptance() + ("verified" to JsonPrimitive(2))), head))
        assertNull(GatewayWorkspaceProgress.acceptance(JsonObject(acceptance() + ("publication_authority" to JsonPrimitive(true))), head))
    }

    @Test fun omittedRowsKeepValidatedAggregateCountsSeparateFromTheVisibleProofs() {
        val raw = json("""{"schema":"gateway.workspace-acceptance.v1","source_sha":"SOURCE","publication_authority":false,"observation":"RETAINED_EXACT_SOURCE","total":256,"shown":0,"omitted":256,"verified":2,"shown_verified":0,"counts":{"BEHAVIOR_VERIFIED":2,"UNAVAILABLE":254},"requirements":[]}""")
        val progress = requireNotNull(GatewayWorkspaceProgress.acceptance(raw, head))
        assertEquals(2, progress.verified)
        assertEquals(256, progress.omitted)
        assertEquals(0, progress.rows.size)
        assertNull(GatewayWorkspaceProgress.acceptance(json(raw.toString().replace("\"UNAVAILABLE\":254", "\"UNAVAILABLE\":253")), head))
        assertNull(GatewayWorkspaceProgress.acceptance(json(raw.toString().replace("\"verified\":2", "\"verified\":3")), head))
    }

    @Test fun staleUnknownMalformedOrUnlinkedPositiveValuesCannotBecomeVerified() {
        val raw = acceptance().toString()
        listOf(raw.replace("RETAINED_EXACT_SOURCE", "STALE"), raw.replace("BEHAVIOR_VERIFIED", "MODEL_SAYS_DONE"), raw.replace("[\"ev_proof\"]", "[]"), raw.replace("\"total\":1", "\"total\":\"1\"")).forEach {
            assertNull(GatewayWorkspaceProgress.acceptance(Json.parseToJsonElement(it) as JsonObject, head))
        }
    }

    @Test fun dependencySelectionRetainsParentsChildrenDepthAndReadyState() {
        val graph = requireNotNull(GatewayWorkspaceProgress.graph(plan(), head))
        assertTrue(graph.complete)
        assertTrue(graph.current)
        assertEquals(listOf(0, 1, 2), graph.nodes.map { it.depth })
        assertEquals(listOf("edit"), graph.nodes[0].children)
        assertEquals(listOf("read"), graph.nodes[1].dependencies)
        assertTrue(graph.nodes[1].ready)
        assertFalse(graph.nodes[2].ready)
    }

    @Test fun cyclesDuplicateNodesAndMissingDependenciesNeverInventReadiness() {
        assertNull(GatewayWorkspaceProgress.graph(json(plan().toString().replace("\"depends_on\":[]", "\"depends_on\":[\"test\"]")), head))
        assertNull(GatewayWorkspaceProgress.graph(json(plan().toString().replace("\"id\":\"test\"", "\"id\":\"edit\"")), head))
        val incomplete = requireNotNull(GatewayWorkspaceProgress.graph(json(plan().toString().replace("\"depends_on\":[\"read\"]", "\"depends_on\":[\"absent\"]")), head))
        assertFalse(incomplete.complete)
        assertFalse(incomplete.nodes[1].ready)
        val stale = requireNotNull(GatewayWorkspaceProgress.graph(plan(), "b".repeat(40)))
        assertFalse(stale.current)
        assertTrue(stale.nodes.all { !it.ready && it.status == "STALE" })
    }

    @Test fun passingCiNeedsCompleteInventoryAndObservedRequiredPolicy() {
        val raw = json("""{"schema":"gateway.workspace-ci.v1","source_sha":"SOURCE","publication_authority":false,"observation":"RETAINED_EXACT_SOURCE","verdict":"PASSED","required_policy":"SATISFIED","checks":[{"name":"build","status":"SUCCESS"}],"failures":[],"observed_count":1,"omitted_checks":0,"inventory":{"head_sha":"SOURCE","status":"COMPLETE","expected_count":1,"observed_count":1}}""")
        assertEquals("PASSED", GatewayWorkspaceProgress.ci(raw, head)?.verdict)
        assertEquals("UNKNOWN", GatewayWorkspaceProgress.ci(JsonObject(raw - "inventory"), head)?.verdict)
        assertEquals("UNKNOWN", GatewayWorkspaceProgress.ci(JsonObject(raw + ("required_policy" to JsonPrimitive("UNOBSERVED"))), head)?.verdict)
        listOf("IN_PROGRESS", "SKIPPED", "NEUTRAL", "FAILURE").forEach { state ->
            assertEquals("UNKNOWN", GatewayWorkspaceProgress.ci(json(raw.toString().replace("SUCCESS", state)), head)?.verdict)
        }
        assertNull(GatewayWorkspaceProgress.ci(raw, "b".repeat(40)))
    }

    @Test fun pendingSkippedAndNeutralChecksRemainSeparateAndDoNotInferGreen() {
        val raw = json("""{"schema":"gateway.workspace-ci.v1","source_sha":"SOURCE","publication_authority":false,"observation":"RETAINED_EXACT_SOURCE","verdict":"PENDING","checks":[{"name":"one","status":"SKIPPED"},{"name":"two","status":"NEUTRAL"},{"name":"three","status":"IN_PROGRESS"}],"failures":[],"observed_count":9,"omitted_checks":6}""")
        val progress = requireNotNull(GatewayWorkspaceProgress.ci(raw, head))
        assertEquals("PENDING", progress.verdict)
        assertEquals(6, progress.omitted)
        assertEquals(3, progress.checks.size)
        assertNotNull(progress)
    }
}
