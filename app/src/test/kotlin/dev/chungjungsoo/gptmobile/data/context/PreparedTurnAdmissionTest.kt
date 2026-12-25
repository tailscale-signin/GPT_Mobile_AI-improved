package dev.chungjungsoo.gptmobile.data.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedTurnAdmissionTest {
    private val runtime = RuntimeFingerprint("connection", "route", "credential-v1", "model", "model", "runtime", "template", "allocation")
    private val plan = PreparedTurnPlan("a".repeat(64), "b".repeat(64), 2, 3)

    private fun prepare(payload: String = "complete wire", permission: String = "permission-v1", runtime: RuntimeFingerprint = this.runtime, output: Long = 1000, context: Long = 4096, plan: PreparedTurnPlan? = this.plan): PreparedModelRequest =
        RequestAdmission.prepare(payload, "primary", CapacitySnapshot(runtime, context), RequestMeasurement(3000, 96, TokenMeasurementKind.SERVING_TOKENIZER), output, permission, preparedTurnPlan = plan)

    @Test fun admittedIdentityBindsCompleteWireRuntimePermissionsBudgetAndSelectedPlan() {
        val original = prepare()
        val receipt = requireNotNull(original.receipt.preparedTurn)
        assertEquals(plan, receipt.plan)
        assertEquals(receipt, prepare().receipt.preparedTurn)
        assertEquals("complete wire", original.dispatchPayload(runtime, "permission-v1"))
        val changed = listOf(
            prepare(payload = "different instructions and history"),
            prepare(permission = "permission-v2"),
            prepare(runtime = runtime.copy(templateRevision = "new-template")),
            prepare(output = 999),
            prepare(context = 4097),
            prepare(plan = plan.copy(replaySha256 = "c".repeat(64)))
        )
        changed.forEach { assertNotEquals(receipt.admissionSha256, it.receipt.preparedTurn?.admissionSha256) }
        assertNotEquals(receipt.wireSha256, changed.first().receipt.preparedTurn?.wireSha256)
        assertEquals(receipt.wireSha256, changed.last().receipt.preparedTurn?.wireSha256)
        assertThrows(IllegalStateException::class.java) { original.dispatchPayload(runtime, "permission-v2") }
        assertThrows(IllegalStateException::class.java) { original.dispatchPayload(runtime.copy(allocationRevision = "changed"), "permission-v1") }
    }

    @Test fun planProvenanceNeverSuppliesCapacityOrOutputHeadroom() {
        assertThrows(IllegalStateException::class.java) { prepare(output = 1001) }
        assertThrows(IllegalStateException::class.java) {
            RequestAdmission.prepare("wire", "primary", CapacitySnapshot(runtime, null), RequestMeasurement(10, 1, TokenMeasurementKind.SERVING_TOKENIZER), 100, "v1", requireKnownCapacity = true, preparedTurnPlan = plan)
        }
        val admitted = prepare(plan = null)
        assertTrue(admitted.receipt.capacityChecked)
        assertNull(admitted.receipt.preparedTurn?.plan)
        assertTrue(requireNotNull(admitted.receipt.preparedTurn).wireSha256.matches(Regex("[a-f0-9]{64}")))
    }

    @Test fun advisoryRequestsDoNotInheritThePrimaryTurnPlan() {
        val scope = PreparedTurnScope(plan)
        assertEquals(plan, scope.forRequest("primary"))
        assertEquals(plan, scope.forRequest("github-output-continuation"))
        listOf("assist", "reviewer", "delegate", "github-review", "title").forEach { assertNull(scope.forRequest(it)) }
    }

    @Test fun reported4096TokenAdmissionRetainsEvidenceAndExplainsOnly36TokensOfHeadroom() {
        val capacity = CapacitySnapshot(runtime, 4096, provenance = CapacityProvenance.CONSERVATIVE_POLICY)
        val budget = PromptBudgetReceipt(
            originalRequestLineage = "incident-3478",
            tokenizerIdentity = "utf8-estimate",
            templateIdentity = "template",
            toolSchemaHash = "schema",
            measurement = TokenMeasurementKind.UTF8_ESTIMATE,
            components = listOf(PromptBudgetComponent("instructions", 2839, 8517)),
            promptTokens = 2839,
            safetyTokens = 709,
            toolResultReserveTokens = 512,
            attachmentReserveTokens = 0,
            outputAllowanceTokens = 253,
            contextTokens = 4096
        )
        val failure = assertThrows(RequestCapacityException::class.java) {
            RequestAdmission.prepare("wire", "primary", capacity, RequestMeasurement(2839, 709, TokenMeasurementKind.UTF8_ESTIMATE), 253, "v1", promptBudget = budget)
        }
        assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.code)
        assertEquals(1221L, failure.safetyTokens)
        assertEquals(4096L, failure.capacityTokens)
        assertTrue(requireNotNull(failure.message).contains("remaining output headroom: 36 tokens"))
        assertTrue(requireNotNull(failure.message).contains("Remove optional history or tools while retaining required instructions and evidence"))
    }

    @Test fun admittedBudgetAndItsIdentityDoNotRetainCallerOwnedCollections() {
        val components = mutableListOf(PromptBudgetComponent("instructions", 3000, 9000))
        val compactions = mutableListOf("tool_schema_annotations_v1")
        val budget = PromptBudgetReceipt(
            originalRequestLineage = "source-lineage",
            tokenizerIdentity = "serving-tokenizer",
            templateIdentity = "template",
            toolSchemaHash = "schema",
            measurement = TokenMeasurementKind.SERVING_TOKENIZER,
            components = components,
            promptTokens = 3000,
            safetyTokens = 96,
            toolResultReserveTokens = 0,
            attachmentReserveTokens = 0,
            outputAllowanceTokens = 1000,
            contextTokens = 4096,
            deliberateCompactions = compactions
        )
        val admitted = RequestAdmission.prepare("wire", "primary", CapacitySnapshot(runtime, 4096), RequestMeasurement(3000, 96, TokenMeasurementKind.SERVING_TOKENIZER), 1000, "v1", promptBudget = budget, preparedTurnPlan = plan)
        val identity = admitted.receipt.preparedTurn
        components.clear()
        compactions.clear()
        assertEquals(listOf(PromptBudgetComponent("instructions", 3000, 9000)), admitted.receipt.promptBudget?.components)
        assertEquals(listOf("tool_schema_annotations_v1"), admitted.receipt.promptBudget?.deliberateCompactions)
        assertEquals(identity, admitted.receipt.preparedTurn)
        assertEquals("wire", admitted.dispatchPayload(runtime, "v1"))
    }
}
