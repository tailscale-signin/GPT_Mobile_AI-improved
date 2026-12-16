package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DelegationStepContractTest {
    private val evidenceContent = "The canonical source excerpt remains untrusted evidence."
    private val evidenceScope = researchHash("task:42|connection:primary|revision:abc")
    private val evidenceReference = SharedEvidenceReference.create(
        domain = "research",
        sourceId = "S12",
        sourceVersion = "capture-v3",
        locator = "passage:120-176",
        content = evidenceContent,
        scopeSha256 = evidenceScope,
        observedAtMillis = 100
    )

    private val claims = DelegationStepContract(
        scope = listOf("Evaluate the supplied fixture only"),
        evidenceInputs = listOf("S1", "S2"),
        outputSchema = DelegationOutputSchema.EVIDENCE_CLAIMS,
        stoppingCondition = DelegationStoppingCondition.CITED_DELIVERABLE_OR_LIMIT,
        maximumDurationSeconds = 20
    )

    @Test fun conflictingEvidenceSurvivesAsAdvisoryDisagreement() {
        val output = claims.accept(
            """{"findings":"The sources disagree.","claims":[{"id":"effect","claim":"The effect is established.","supportingEvidenceIds":["S1"],"opposingEvidenceIds":["S2"]}],"limitations":["The opposing source remains unresolved."]}""",
            setOf("S1", "S2")
        )
        assertTrue(output.contains("CONTESTED"))
        assertTrue(output.contains("S1") && output.contains("S2"))
        assertTrue(output.contains("\"unresolved_disagreement\":true"))
        assertTrue(output.contains("\"completion_authority\":false"))
        assertTrue(output.contains("ADVISORY_REFERENCES_ONLY"))
    }

    @Test fun nonexistentOrUncitedEvidenceCannotSatisfyCitedDeliverable() {
        for (support in listOf("[\"invented\"]", "[]")) {
            val output = """{"findings":"Answer","claims":[{"id":"fact","claim":"A claim","supportingEvidenceIds":$support}]}"""
            assertTrue(runCatching { claims.accept(output, setOf("S1", "S2")) }.isFailure)
        }
        assertTrue(runCatching { claims.accept("{}", setOf("S1")) }.isFailure)
    }

    @Test fun supportDoesNotGrantVerificationOrFinalAcceptanceAuthority() {
        val output = claims.accept("""{"findings":"A supported proposal","claims":[{"id":"fact","claim":"Claim","supportingEvidenceIds":["S1"]}]}""", setOf("S1", "S2"))
        assertTrue(output.contains("SUPPORT_REPORTED"))
        assertFalse(output.contains("VERIFIED"))
        assertTrue(output.contains("\"completion_authority\":false"))
    }

    @Test fun malformedOversizedAndDuplicateClaimsAreRejected() {
        val claim = """{"id":"duplicate","claim":"Claim","supportingEvidenceIds":["S1"]}"""
        for (output in listOf("plain prose", """{"findings":"Answer","claims":[$claim,$claim]}""", "x".repeat(32769))) {
            assertTrue(runCatching { claims.accept(output, setOf("S1", "S2")) }.isFailure)
        }
    }

    @Test fun missingScopeEvidenceAndBudgetsFailBeforeDispatch() {
        for (contract in listOf(
            claims.copy(maximumDurationSeconds = 0),
            claims.copy(maximumDurationSeconds = 301),
            claims.copy(scope = listOf("")),
            claims.copy(evidenceInputs = listOf("S1", "S1")),
            claims.copy(outputSchema = DelegationOutputSchema.BOUNDED_TEXT)
        )) {
            assertTrue(runCatching { DelegationTaskPlan(steps = listOf(DelegationPlanStep("a", contract = contract))).validate() }.isFailure)
        }
    }

    @Test fun explicitSchemaScopeAndStoppingPolicyChangeCheckpointIdentity() {
        val original = DelegationTaskPlan(steps = listOf(DelegationPlanStep("step")))
        val scoped = original.copy(steps = listOf(original.steps[0].copy(contract = claims)))
        assertNotEquals(original.fingerprint("policy"), scoped.fingerprint("policy"))
        assertEquals(scoped, Json.decodeFromString(DelegationTaskPlan.serializer(), Json.encodeToString(scoped)))
        assertTrue(claims.prompt().contains("opposingEvidenceIds"))
        assertTrue(claims.prompt().contains("primary composer"))
    }

    @Test fun legacyPlansGetAnExplicitBoundedTextContract() {
        val plan = Json.decodeFromString(DelegationTaskPlan.serializer(), """{"steps":[{"id":"one"}]}""")
        plan.validate()
        assertEquals(60, plan.steps[0].contract.maximumDurationSeconds)
        assertEquals("Retained findings", plan.steps[0].contract.accept("Retained findings", emptySet()))
    }

    @Test fun evidenceReferenceRoundTripsAndRevalidates() {
        val restored = Json.decodeFromString<SharedEvidenceReference>(Json.encodeToString(evidenceReference))
        assertEquals(
            evidenceContent,
            SharedEvidenceCatalog.resolve(restored, evidenceScope, 120, 50, true, SharedEvidenceCatalog.CanonicalValue("capture-v3", evidenceContent))
        )
        val plan = DelegationTaskPlan(steps = listOf(DelegationPlanStep("review")))
        val checkpoint = DelegationPlanCheckpoint(
            fingerprint = plan.fingerprint("same task and policy"),
            steps = listOf(DelegationStepCheckpoint("review", evidenceReferences = listOf(restored)))
        )
        val reopened = Json.decodeFromString<DelegationPlanCheckpoint>(Json.encodeToString(checkpoint))
        reopened.validate(plan)
        assertEquals(listOf(restored), reopened.steps.single().evidenceReferences)
    }

    @Test fun staleEvidenceReferenceIsRejected() {
        fun resolve(scope: String = evidenceScope, version: String = "capture-v3", content: String = evidenceContent, now: Long = 120, authorized: Boolean = true) =
            SharedEvidenceCatalog.resolve(
                evidenceReference,
                currentScopeSha256 = scope,
                nowMillis = now,
                maxAgeMillis = 50,
                authorizedNow = authorized,
                canonicalValue = SharedEvidenceCatalog.CanonicalValue(version, content)
            )
        assertEquals(null, resolve(scope = researchHash("other task")))
        assertEquals(null, resolve(version = "capture-v4"))
        assertEquals(null, resolve(content = "changed content"))
        assertEquals(null, resolve(now = 151))
        assertEquals(null, resolve(authorized = false))
        val otherDomain = SharedEvidenceReference.create("github", "S12", "capture-v3", "passage:120-176", evidenceContent, evidenceScope, 100)
        assertNotEquals(evidenceReference.id, otherDomain.id)
    }
}
