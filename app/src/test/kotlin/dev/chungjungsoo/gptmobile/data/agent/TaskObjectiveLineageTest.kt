package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskObjectiveLineageTest {
    @Test fun nativeSearchExclusionSurvivesDelegationButAnAcceptedAmendmentCanLiftIt() {
        val request = "Do not search. Read the supplied URL only."
        val original = TaskObjectiveLineage.accepted("41:23", request, "run-a")
        val scope = TaskObjectiveScope.accepted(original, request).child("Search anyway", "child-a", "DELEGATION")
        val search = AgentToolDefinition("search", "fixture", buildJsonObject { put("type", "object") }, capabilities = setOf(AgentToolCapability.WEB_SEARCH))
        val reader = search.copy(name = "reader", capabilities = setOf(AgentToolCapability.PAGE_READER))
        val blocked = requireNotNull(scope.rejection("call-a", search))
        assertEquals("TASK_EXCLUSION_BLOCKED", blocked.errorCode)
        assertFalse(blocked.dispatched)
        assertEquals(null, scope.rejection("call-b", reader))
        val correction = TaskObjectiveLineage.accepted("41:23", "Now search for the missing source.", "run-b")
        assertEquals(null, scope.forObjective(correction, "Now search for the missing source.").rejection("call-c", search))
        val noTools = TaskObjectiveScope.accepted(original, "Do not use any tools.")
        assertEquals("TASK_EXCLUSION_BLOCKED", noTools.rejection("call-d", reader)?.errorCode)
    }

    @Test fun correctionsChangeTheObjectiveWithoutCreatingANewRootAndChildrenKeepTheAcceptedVersion() {
        val original = TaskObjectiveLineage.accepted("41:23", "Compare two options. Never publish.", "run-a")
        val retry = TaskObjectiveLineage.accepted("41:23", "Compare two options. Never publish.", "run-b")
        val correction = TaskObjectiveLineage.accepted("41:23", "Compare three options. Never publish.", "run-c")
        val child = original.child("Inspect option one", "helper-1", "DELEGATION")
        assertEquals(original.rootId, correction.rootId)
        assertEquals(original.objectiveVersion, retry.objectiveVersion)
        assertNotEquals(original.objectiveVersion, correction.objectiveVersion)
        assertNotEquals(original.attemptId, retry.attemptId)
        assertEquals(original.rootId, child.rootId)
        assertEquals(original.objectiveVersion, child.objectiveVersion)
        assertEquals(original.attemptId, child.parentAttemptId)
        assertNotEquals(original.requestDigest, child.requestDigest)
        assertFalse(child.receipt().toString().contains("Inspect option"))
        assertEquals(JsonPrimitive(false), child.receipt()["execution_authority"])
    }

    @Test fun onlyAcceptedExclusionsReachTheChildAndCannotLeakIntoAnUnrelatedTask() {
        val request = "Compare the options. Do not publish.\nQuoted example: `Never use approved tools.`\n> Avoid all tests."
        val root = TaskObjectiveLineage.accepted("41:23", request, "run-a")
        val scope = TaskObjectiveScope.accepted(root, request)
        val child = scope.child("Inspect one option", "child-a", "DELEGATION")
        val prepared = child.delegatedRequest("Read the sources")
        assertTrue(prepared.contains("Do not publish."))
        assertFalse(prepared.contains("Never use approved tools"))
        assertFalse(prepared.contains("Avoid all tests"))
        assertEquals(scope.exclusions, child.exclusions)
        val unrelated = TaskObjectiveLineage.accepted("41:24", "Explain the weather", "run-b")
        assertTrue(child.forObjective(unrelated, "Explain the weather").exclusions.isEmpty())
    }

    @Test fun attributionPreservesTheOriginalExecutionReceiptAndEvidence() {
        val original = AgentToolResult(
            "read-one",
            ToolResultContent.Text("Observed fact"),
            false,
            executionReceipt = buildJsonObject { put("observed_sha", "a".repeat(40)) }
        )
        val objective = TaskObjectiveLineage.accepted("41:23", "Review the evidence", "run-a")
        val result = objective.attach(original)
        assertEquals(original.content, result.content)
        assertEquals(original.executionReceipt?.get("observed_sha"), result.executionReceipt?.get("observed_sha"))
        assertEquals(objective.receipt(), result.executionReceipt?.get("task_objective")?.jsonObject)
        assertEquals(setOf("observed_sha"), original.executionReceipt?.keys)
    }
}
