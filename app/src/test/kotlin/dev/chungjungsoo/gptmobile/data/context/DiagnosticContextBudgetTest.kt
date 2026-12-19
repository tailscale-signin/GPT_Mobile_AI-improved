package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticContextBudgetTest {
    private val reader = AgentToolDefinition("read", "Read", buildJsonObject {})
    private val settings = TokenBudgetSettings(contextTokens = 4096, outputTokens = 768)

    @Test fun capturedLlamaPromptFitsWithUsefulResultsAndAdaptiveOutput() {
        // The capture's aggregate mandatory prompt estimate was 2587 tokens.
        // This fixture isolates allocation; conversation coverage is tested separately.
        val mandatory = "s".repeat(2587 * 3)
        val plan = ContextBudgetService.plan(
            emptyList(),
            mandatory,
            listOf(reader),
            settings,
            reserveEstimatedSafety = true,
            allowOutputReduction = true,
            requiredSchemaNames = setOf(reader.name),
            planningProvenance = CapacityProvenance.CONSERVATIVE_POLICY
        )
        assertEquals(mandatory, plan.system)
        assertEquals(listOf(reader), plan.tools)
        assertTrue(plan.toolResultBytes / 3 >= 256)
        assertTrue(requireNotNull(plan.outputTokens) in 512..768)
        assertEquals(4096, plan.capacity?.tokens)
        assertEquals(CapacityProvenance.CONSERVATIVE_POLICY, plan.capacity?.provenance)
        val input = plan.promptTokens.toLong() + plan.toolResultBytes / 3
        assertTrue(input + RequestAdmission.estimateSafety(input) + requireNotNull(plan.outputTokens) <= 4096)
    }

    @Test fun explicitOutputCannotBeReducedToMakeTheCapturedPromptFit() {
        assertThrows(RequestCapacityException::class.java) {
            ContextBudgetService.plan(
                emptyList(),
                "s".repeat(2587 * 3),
                listOf(reader),
                settings,
                reserveEstimatedSafety = true,
                requiredSchemaNames = setOf(reader.name)
            )
        }
    }

    @Test fun capturedGroqAggregateCannotPassByDroppingMandatoryInputOrSafety() {
        // The second report has 1,885 system + 966 current-request tokens.
        // If all of those bytes are mandatory, even adaptive output cannot make
        // this envelope fit. The caller must use its owned prompt floor or a
        // confirmed larger context; this allocator must not silently clip it.
        val mandatory = "s".repeat((1885 + 966) * 3)
        assertThrows(RequestCapacityException::class.java) {
            ContextBudgetService.plan(
                emptyList(),
                mandatory,
                listOf(reader),
                settings,
                reserveEstimatedSafety = true,
                allowOutputReduction = true,
                requiredSchemaNames = setOf(reader.name),
                planningProvenance = CapacityProvenance.CONSERVATIVE_POLICY
            )
        }
    }

    @Test fun mandatoryFloorPreservesAllCallerOwnedInstructionsAndFitsWithoutOptionalBoilerplate() {
        val profile = "Keep every numbered requirement. " + "custom ".repeat(80)
        val project = "Never modify the release branch. Preserve the original account."
        val request = "Use Portuguese; compare all five options; retain the complete result."
        val dataset = "Return the requested table with every source reference."
        val floor = GitHubPromptFloor.build(profile, project, true, "RESUME", request, dataset)
        for (required in listOf(profile, project, request, dataset)) assertTrue(floor.contains(required))
        assertTrue(floor.contains("reconcile unknown outcomes"))
        assertTrue(floor.contains("current authorization"))
        assertTrue(floor.contains("verification receipts"))
        val plan = ContextBudgetService.plan(
            emptyList(),
            floor,
            listOf(reader),
            settings,
            reserveEstimatedSafety = true,
            allowOutputReduction = true,
            requiredSchemaNames = setOf(reader.name)
        )
        assertEquals(floor, plan.system)
        assertEquals(listOf(reader), plan.tools)
        assertThrows(RequestCapacityException::class.java) {
            ContextBudgetService.plan(
                emptyList(),
                floor + "Optional application advice. ".repeat(600),
                listOf(reader),
                settings,
                reserveEstimatedSafety = true,
                allowOutputReduction = true,
                requiredSchemaNames = setOf(reader.name)
            )
        }
    }

    @Test fun mandatoryProfileTextThatCannotFitStillRejectsWithoutClipping() {
        val profile = "Required customer instruction. ".repeat(700)
        val floor = GitHubPromptFloor.build(profile, "Pinned project rules", true, null, "Current request", "")
        assertTrue(floor.contains(profile))
        assertThrows(RequestCapacityException::class.java) {
            ContextBudgetService.plan(
                emptyList(),
                floor,
                listOf(reader),
                settings,
                reserveEstimatedSafety = true,
                allowOutputReduction = true,
                requiredSchemaNames = setOf(reader.name)
            )
        }
    }
}
