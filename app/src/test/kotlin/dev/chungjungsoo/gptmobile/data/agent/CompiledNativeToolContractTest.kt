package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

class CompiledNativeToolContractTest {
    @Test fun everyNativeGitHubExecutionSchemaFitsTheSharedBoundedDialect() {
        val definitions = GitHubOperationTool.names.map { GitHubOperationTool.definition(it) } + GitHubTool(persistentState = false).definition
        definitions.forEach { definition ->
            val result = runCatching { CompiledToolContracts.compile(definition.contractSchema) }
            assertTrue(definition.name + ": " + result.exceptionOrNull()?.message, result.isSuccess)
        }
    }

    @Test fun organizationLoginConstraintDoesNotDisableOrdinaryContextReads() {
        val schema = GitHubOperationTool.definition("github_context").inputSchema
        val branch = buildJsonObject {
            put("action", "branch")
            put("owner", "test-owner")
            put("repo", "synthetic-repo")
            put("branch", "main")
            put("verify_live", true)
        }
        assertTrue(ToolArgumentValidator.errors(branch, schema).isEmpty())
        for (login in listOf("a", "A-9", "a".repeat(39))) {
            val arguments = buildJsonObject {
                put("action", "organization_repositories")
                put("organization", login)
            }
            assertTrue(ToolArgumentValidator.errors(arguments, schema).isEmpty())
        }
        for (login in listOf("", "-a", "a-", "a b", "a".repeat(40))) {
            val arguments = buildJsonObject {
                put("action", "organization_repositories")
                put("organization", login)
            }
            assertTrue(ToolArgumentValidator.errors(arguments, schema).isNotEmpty())
        }
    }
}
