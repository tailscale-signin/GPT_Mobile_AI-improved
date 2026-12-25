"""Exact production declarations for pure GitHub benchmark manifest generation.

Only package/import lines and enclosing class/object shells are supplied here.
All fixture cases, tool schemas, action registries, constants, and immutable
contract model declarations are copied verbatim from the checked-out source by
the harness's hash-recording `cut` function. No network or executor path is used.
"""


def agent_contract_models(cut):
    return cut(
        'agent/AgentContracts.kt',
        start='data class AgentToolWorkflowLink(',
        end='data class AgentToolResult('
    ) + cut(
        'agent/AgentContractValidation.kt',
        start='data class AgentContractVersion(',
        end='/** Shared by direct'
    )


def sources(cut, write):
    json_import = 'import kotlinx.serialization.json.*\n'
    github_header = 'package dev.chungjungsoo.gptmobile.data.github\n' + json_import
    tool_header = (
        'package dev.chungjungsoo.gptmobile.data.agent.tool\n'
        'import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\n'
        'import dev.chungjungsoo.gptmobile.data.agent.AgentToolWorkflowLink\n'
        'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\n'
    ) + json_import
    benchmark_header = (
        'package dev.chungjungsoo.gptmobile.data.benchmark\n'
        'import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\n'
        'import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\n'
        'import dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration\n'
    ) + json_import

    return [
        write('GitHubAuditManifest.kt', benchmark_header + cut(
            'benchmark/GitHubProfileAuditSuite.kt',
            start='internal data class GitHubProfileAuditFixture(',
            end='/**\n * Second, explicitly OFFLINE engineering lane.'
        )),
        write('GitHubOperationDefinitions.kt', tool_header +
              'internal class GitHubOperationTool {\n    companion object {\n' +
              cut('agent/tool/GitHubOperationTool.kt', start='        val names =', end='        private fun searchAction') +
              cut('agent/tool/GitHubOperationTool.kt', start='        fun definition(', end='\n    }\n}') +
              '\n    }\n}\n'),
        write('GitHubOperationSchemaAlternatives.kt', tool_header + cut(
            'agent/tool/GitHubOperationArguments.kt',
            start='internal object GitHubOperationArguments {',
            end='    enum class ReadRule'
        ) + '\n fun errors(operation:String,arguments:JsonObject):List<String> = error("Excluded host action validator; not a fixture decision")\n}\n'),
        write('GitHubCollaborationActions.kt', github_header + cut(
            'github/GitHubCollaboration.kt',
            start='internal object GitHubCollaboration {',
            end='    suspend fun execute('
        ) + '}\n'),
        write('GitHubActionDefaults.kt', github_header + cut(
            'github/GitHubActionIdentity.kt',
            start='internal object GitHubActionIdentity {',
            end='    /** Match the native facade'
        ) + '}\n'),
        write('GitHubOwnedFixturePlan.kt', github_header +
              'internal class GitHubOwnedFixtures {\n    companion object {\n' + cut(
                  'github/GitHubOwnedFixtures.kt',
                  start='        const val PLAN =',
                  end='        private val branchPattern'
              ) + '    }\n}\n'),
        write('GitHubCiFixturePlanSchema.kt', github_header +
              'internal object GitHubCiFixture {\n' + cut(
                  'github/GitHubCiFixture.kt',
                  start='    const val RESOURCE =',
                  end='    private const val DISCOVERY_PAGES'
              ) + cut(
                  'github/GitHubCiFixture.kt',
                  start='    fun planSchema()',
                  end='    fun dispatch('
              ) + '}\n')
    ]
