package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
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
}
