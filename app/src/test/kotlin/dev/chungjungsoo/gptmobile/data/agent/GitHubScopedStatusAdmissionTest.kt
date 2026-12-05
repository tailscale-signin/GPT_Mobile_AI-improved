package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.context.ContextBudgetService
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubScopedStatusAdmissionTest {
    @Test fun measuredStatusPhasesWorkAtEveryCapacityAndRetainRecoveryAndExplicitOutput() {
        val task = "repository status"
        val operations = listOf("github_context_inspect", "github_pr_inspect").map { GitHubOperationTool.definition(it) }
        val recovery = AgentToolDefinition("read_recovery_context", "Read saved context", JsonObject(emptyMap()))
        val definitions = operations + recovery
        val turns = listOf(ConversationTurn(MessageV2(content = task, platformType = null), null, true))
        for (capacity in listOf(4096, 5632, 8192)) {
            val catalog = ProgressiveToolCatalog(definitions, task, githubMode = true)
            val tools = definitions.map { definition ->
                object : AgentTool {
                    override val definition = definition
                    override suspend fun execute(callId: String, arguments: JsonObject) = error("Planning cannot dispatch")
                }
            }
            val resolved = (tools + catalog).map { tool -> ResolvedAgentTool(tool, null, "GitHub", tool.definition.name, tool.definition.name, progressiveCatalog = catalog.takeIf { it === tool }) }
            val firstPhase = (listOf(operations.first(), recovery, catalog.definition)).map(GitHubActionSchema::compactRead)
            val firstCost = firstPhase.sumOf { providerSchemaTokens(it, true) }
            val emptyPrompt = ContextBudgetService.breakdown(turns, "", emptyList()).total
            // Leave room for exactly the first phase, result minimum and a small
            // estimator margin. The second real schema cannot fit this wire round.
            val promptTokens = RequestAdmission.maximumEstimatedPrompt(capacity.toLong() - 617) - 512 - firstCost - emptyPrompt - 64
            val prompt = "r".repeat(promptTokens.toInt() * 3)
            val plan = planAuthorizedToolContext(turns, prompt, resolved, TokenBudgetSettings(contextTokens = capacity, outputTokens = 617), true, githubMode = true, requestedTask = task)
            assertEquals("capacity=$capacity", 617, plan.outputTokens)
            assertEquals(operations.map { it.name }, plan.stagedGitHubOperations)
            assertTrue(plan.tools.any { it.name == operations.first().name })
            assertFalse(plan.tools.any { it.name == operations.last().name })
            assertTrue(plan.tools.any { it.name == recovery.name })
            assertTrue(plan.tools.any { it.name == ProgressiveToolCatalog.NAME })
            assertTrue(operations.all { operation -> plan.authorizedTools.any { it.name == operation.name } })
            val estimatedInput = plan.promptTokens.toLong() + plan.toolResultBytes / 3
            assertTrue(estimatedInput + RequestAdmission.estimateSafety(estimatedInput) + 617 <= capacity)
        }
    }
}
