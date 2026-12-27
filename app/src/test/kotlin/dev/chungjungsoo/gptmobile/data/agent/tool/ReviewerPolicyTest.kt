package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationAdmissionResolver
import dev.chungjungsoo.gptmobile.data.delegation.DelegationFallback
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanStep
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.delegation.DelegationTaskPlan
import dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewerPolicyTest {
    private val valid = """{"review_score":70,"verdict":"PASS","issues":[],"corrections":null}"""
    private val writer = PlatformV2(uid = "writer", name = "Writer", model = "gpt-4.1", compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com")
    private val preferred = PlatformV2(uid = "preferred", name = "Preferred", model = "qwen/qwen3-8b", compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1")
    private val pinned = preferred.copy(uid = "pinned", name = "Pinned", model = "anthropic/claude-sonnet-4")
    private val pool = listOf(writer, preferred, pinned)
    private val custom = ModelDelegationSettings(
        enabled = true,
        targetProfileUid = preferred.uid,
        fallbackPolicy = DelegationFallback.NONE,
        reviewMode = DelegationReviewMode.REQUIRED,
        taskPlan = DelegationTaskPlan(steps = listOf(DelegationPlanStep("extract", workerUid = pinned.uid, outputTokens = 256)))
    ).withRemoteWorkersAllowed(true).normalized()

    @Test fun requiredPlanBudgetMatchesBothPreviewsAndDoesNotBlockOptionalWork() {
        val first = custom.taskPlan.steps.single().copy(role = DelegationTemplate.Role.STRUCTURED_COMPARISON)
        val second = first.copy(id = "check", dependsOn = listOf(first.id))
        val short = custom.copy(taskPlan = DelegationTaskPlan(steps = listOf(first, second)), maxLocalModelCalls = 3)
        val denied = DelegationAdmissionResolver.resolvePreparation(short, pool, writer)
        assertTrue(denied.blocked)
        assertNull(denied.worker)
        assertTrue("at least 4 specialist calls" in denied.explanation)
        assertTrue(denied.explanation in DelegationPolicyResolver.preview(short, pool))
        assertTrue(denied.explanation in DelegationPolicyResolver.preview(short, pool, writer))
        assertFalse(DelegationAdmissionResolver.resolvePreparation(short.copy(maxLocalModelCalls = 4), pool, writer).blocked)
        assertFalse(DelegationAdmissionResolver.resolvePreparation(short.copy(reviewMode = DelegationReviewMode.BEST_EFFORT), pool, writer).blocked)
        assertNull(DelegationAdmissionResolver.requiredPlanIssue(short.copy(enabled = false)))
        assertNull(DelegationAdmissionResolver.requiredPlanIssue(short.copy(taskPlan = short.taskPlan.copy(ultra = true))))
    }

    @Test fun requiredResearchUsesDependencyOrderAndAllowsRetainedEvidence() {
        val research = custom.taskPlan.steps.single()
        val compare = research.copy(id = "compare", role = DelegationTemplate.Role.STRUCTURED_COMPARISON, dependsOn = listOf(research.id))
        val researchFirst = custom.copy(taskPlan = DelegationTaskPlan(steps = listOf(compare, research)), maxLocalModelCalls = 3)
        assertNull(DelegationAdmissionResolver.requiredPlanIssue(researchFirst))
        val researchLast = researchFirst.copy(
            taskPlan = DelegationTaskPlan(steps = listOf(research.copy(dependsOn = listOf(compare.id)), compare.copy(dependsOn = emptyList())))
        )
        assertTrue("at least 4 specialist calls" in DelegationAdmissionResolver.requiredPlanIssue(researchLast).orEmpty())
        val disabled = researchFirst.copy(researchEnabled = false)
        assertTrue("Specialist web research" in DelegationAdmissionResolver.resolvePreparation(disabled, pool, writer).explanation)
        val two = researchFirst.copy(taskPlan = DelegationTaskPlan(steps = listOf(research, research.copy(id = "more"))), maxCallsPerTurn = 1)
        assertTrue("2 research requests" in DelegationAdmissionResolver.resolvePreparation(two, pool, writer).explanation)
        assertNull(DelegationAdmissionResolver.requiredPlanIssue(two.copy(maxCallsPerTurn = 2)))
    }

    @Test fun customStepReservesItsOwnReviewerWithoutChangingSingleHelperAdmission() {
        val single = DelegationAdmissionResolver.resolve(custom, pool, writer)
        assertEquals(preferred, single.worker)
        assertEquals(pinned, single.reviewer)
        val plan = DelegationAdmissionResolver.resolvePreparation(custom, pool, writer)
        assertFalse(plan.blocked)
        assertEquals(pinned, plan.worker)
        assertEquals(preferred, plan.reviewer)
        val step = DelegationPolicyResolver.forPlanStep(custom, custom.taskPlan.steps.single(), pinned)
        assertEquals(256, step.maxOutputTokens)
        assertEquals(plan.reviewer, reservedReviewer(step, pool, writer))
        assertTrue(step.taskPlan.steps.isEmpty())
        assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(step))
        val preview = DelegationPolicyResolver.preview(custom, pool, writer)
        assertTrue(preview, "Step 1 · Helper Pinned · Review Preferred" in preview)
        assertFalse(preview, "Helper: Preferred" in preview)
        assertFalse("Helper: Preferred" in DelegationPolicyResolver.preview(custom, pool))
    }

    @Test fun pinnedPlanIgnoresUnusedMissingPreferenceButAutomaticStepsStillRespectNoSwitch() {
        val missing = custom.copy(targetProfileUid = "deleted")
        val fixed = DelegationAdmissionResolver.resolvePreparation(missing, pool, writer)
        assertEquals(pinned, fixed.worker)
        assertFalse(fixed.blocked)
        val mixed = missing.copy(taskPlan = DelegationTaskPlan(steps = missing.taskPlan.steps + DelegationPlanStep("auto")))
        val result = DelegationAdmissionResolver.resolvePreparation(mixed, pool, writer)
        assertTrue(result.blocked)
        assertTrue(result.explanation, "Step 2" in result.explanation && "MISSING_PROFILE" in result.explanation)
    }

    @Test fun allCustomStepsCheckOriginalApprovalAndScopedPermissionsBeforePinning() {
        val mixed = custom.copy(
            approvedWorkerUids = listOf(preferred.uid),
            taskPlan = DelegationTaskPlan(steps = listOf(DelegationPlanStep("auto")) + custom.taskPlan.steps)
        )
        val required = DelegationAdmissionResolver.resolvePreparation(mixed, pool, writer)
        assertTrue(required.blocked)
        assertTrue(required.explanation, "Step 2" in required.explanation && "NOT_APPROVED" in required.explanation)
        val optional = DelegationAdmissionResolver.resolvePreparation(mixed.copy(reviewMode = DelegationReviewMode.BEST_EFFORT), pool, writer)
        assertFalse(optional.blocked)
        assertTrue("Step 2" in optional.warning.orEmpty())
        val denied = DelegationAdmissionResolver.resolvePreparation(custom.withRemoteWorkersAllowed(false), pool, writer)
        assertTrue(denied.blocked)
        assertNull(denied.worker)
        assertTrue("CLOUD_DENIED" in denied.explanation)
        val conflict = DelegationAdmissionResolver.resolvePreparation(custom.copy(reviewerProfileUid = pinned.uid), pool, writer)
        assertTrue(conflict.blocked)
        assertTrue("REVIEWER_CONFLICT" in conflict.explanation)
    }

    @Test fun `only complete typed reviews are accepted`() {
        assertEquals(70, parseReviewerAssessment(valid)?.score)
        assertEquals(70, parseReviewerAssessment("```json\n$valid\n```")?.score)
        assertEquals(70, parseReviewerAssessment("```JSON\r\n$valid\r\n```")?.score)
        for (invalid in listOf(
            valid.replace("70", "101"), valid.replace("70", "-1"), valid.replace("70", "70.5"),
            valid.replace("70", "\"70\""), valid.replace("PASS", "APPROVED"),
            valid.replace("PASS", "CORRECTED"), valid.replace(",\"corrections\":null", ""),
            valid.replace("[]", "[1]"), "Here is my review: $valid", "$valid\n$valid",
            "REVIEW_SCORE: 100\nVERDICT: PASS", "{\"review_score\":80}"
        )) {
            assertNull(invalid, parseReviewerAssessment(invalid))
        }
    }

    @Test fun requiredReviewDoesNotTrustAnEmbeddedScoreOrExposeUnreviewedEvidence() {
        val required = ModelDelegationSettings(enabled = true, reviewMode = DelegationReviewMode.REQUIRED).normalized()
        val optional = required.copy(reviewMode = DelegationReviewMode.BEST_EFFORT)
        val accepted = "[Reviewer Score: 92/100 · PASS]\nReviewed delegate context:\nchecked"
        val rejected = "[REVIEW_REJECTED] Not supported"
        assertEquals(accepted, required.reviewHandoff(accepted))
        assertEquals(rejected, required.reviewHandoff(rejected))
        for (prefix in listOf("[REVIEW_TIMEOUT]", "[REVIEW_INPUT_TOO_LARGE]", "[REVIEW_UNAVAILABLE]", "[REVIEWER_IDENTITY_UNRESOLVED]", "")) {
            val result = "$prefix Unreviewed draft\n$accepted"
            val withheld = required.reviewHandoff(result)
            assertTrue(withheld.startsWith("[REVIEW_REJECTED]"))
            assertTrue("Unreviewed draft" !in withheld)
            assertTrue(accepted !in withheld)
            assertEquals(result, optional.reviewHandoff(result))
        }
    }

    @Test fun `automatic reviewer is reserved before selecting workers`() {
        val primary = PlatformV2(uid = "primary", name = "Primary", compatibleType = ClientType.OPENAI, model = "gpt-4.1", apiUrl = "https://api.openai.com")
        val worker = PlatformV2(uid = "worker", name = "Worker", model = "qwen/qwen3-8b", compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1")
        val reviewer = worker.copy(uid = "reviewer", model = "anthropic/claude-sonnet-4")
        val config = ModelDelegationSettings(enabled = true, reviewerEnabled = true, targetProfileUid = worker.uid, allowRemoteWorkers = true, localPlatformsOnly = false)
        val reserved = reservedReviewer(config, listOf(primary, worker, reviewer), primary)
        assertEquals(reviewer.uid, reserved?.uid)
        assertTrue(sameDelegationModel(reviewer.copy(uid = "alias"), reserved))
    }

    @Test fun `automatic review preserves the only approved engineering helper in any profile order`() {
        val primary = PlatformV2(uid = "writer", name = "Writer", model = "gpt-4.1", compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com")
        val worker = PlatformV2(uid = "engineer", name = "Engineer", model = "qwen/qwen3-8b", compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1")
        val reviewer = worker.copy(uid = "reviewer", model = "anthropic/claude-sonnet-4")
        val config = ModelDelegationSettings(enabled = true, reviewerEnabled = true, approvedWorkerUids = listOf(worker.uid), allowRemoteWorkers = true, localPlatformsOnly = false)
        for (profiles in listOf(listOf(reviewer, primary, worker), listOf(worker, primary, reviewer))) {
            val roles = DelegationAdmissionResolver.resolve(config, profiles, primary)
            assertEquals(worker.uid, roles.worker?.uid)
            assertEquals(reviewer.uid, roles.reviewer?.uid)
        }
    }

    @Test fun `reasoning models receive a visible answer allowance within profile limit`() {
        val model = PlatformV2(name = "Reasoning Model", model = "deepseek-r1", maxTokens = 8192)
        assertEquals(2048, delegationOutputBudget(model, 384))
        assertEquals(512, delegationOutputBudget(model.copy(maxTokens = 512), 384))
        assertEquals(384, delegationOutputBudget(model.copy(model = "plain-text"), 384))
    }

    @Test fun explicitOutputCeilingsBoundReasoningAndRespectSmallerProfileLimits() {
        val model = PlatformV2(name = "Reasoning model", model = "qwen/qwen3-8b")
        assertEquals(512, delegationOutputBudget(model, 128, ceiling = 512))
        assertEquals(257, delegationOutputBudget(model, 257, ceiling = 257))
        assertEquals(160, delegationOutputBudget(model.copy(maxTokens = 160), 257, ceiling = 257))
        assertEquals(2048, delegationOutputBudget(model, 384, ceiling = 4096))
        assertEquals(128, delegationOutputBudget(model.copy(model = "plain-text"), 128, ceiling = 512))
    }
}
