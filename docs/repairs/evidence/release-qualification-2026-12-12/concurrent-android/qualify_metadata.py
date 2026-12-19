#!/usr/bin/env python3
"""Compile the exact extracted metadata stages; no full Android or DEX claim."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

repo, jars, output = map(Path, sys.argv[1:])
output.mkdir(parents=True, exist_ok=True)
source = repo / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt'
raw = source.read_text()
start = raw.index('    // Keep these non-inline stages under the existing prepareGitHubTaskEvidence DEX guard.')
end = raw.index('    /** Separate the resumed execution policy from the large evidence-preparation coroutine. */', start)
methods = raw[start:end]
resolved_path = repo / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt'
resolved_raw = resolved_path.read_text()
resolved = resolved_raw[resolved_raw.index('data class ResolvedAgentTool('):resolved_raw.index('\nclass AgentToolResolver')]
planning_path = repo / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPlanningContext.kt'
planning_raw = planning_path.read_text()
planning = planning_raw[planning_raw.index('data class GitHubPlanningContext('):planning_raw.index(') {') + 1]
old = subprocess.check_output(['git', '-C', str(repo), 'show', '5e75b3f74368722941472de0f176931098d7a0b9:' + str(source.relative_to(repo))], text=True)
keys = ('trustedTools', 'currentToolContracts', 'toolWebOrigins')
legacy = []
for key in keys:
    expression = re.search(r'^                ' + key + r' = (.*),$', old, re.M).group(1)
    legacy.append(expression.replace('catalog?.definition?.name', 'catalogName'))
for index, name in enumerate(('TrustedTools', 'ToolContracts', 'ToolOrigins')):
    assert legacy[index] in methods, name

ports = {
    'ToolPorts.kt': '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.JsonObject
data class AgentToolDefinition(val name: String, val inputSchema: JsonObject)
interface AgentTool { val definition: AgentToolDefinition }
class ProgressiveToolCatalog
''',
    'ResolvedAgentTool.kt': '''package dev.chungjungsoo.gptmobile.data.agent.tool
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import kotlinx.serialization.json.JsonObject
''' + resolved + '\n',
    'PlanningPorts.kt': '''package dev.chungjungsoo.gptmobile.data.github
data class GitHubRepositoryContext(val owner: String, val repo: String, val ref: String)
''' + planning + '\n',
}
wrapper = '''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
class ChatRepositoryImpl {
''' + methods + '''
    fun trusted(tools: List<ResolvedAgentTool>, directory: String? = null) = prepareGitHubTaskEvidenceTrustedTools(tools, directory)
    fun contracts(tools: List<ResolvedAgentTool>) = prepareGitHubTaskEvidenceToolContracts(tools)
    fun origins(tools: List<ResolvedAgentTool>) = prepareGitHubTaskEvidenceToolOrigins(tools)
    fun pointer(transition: String? = null) = prepareGitHubTaskEvidencePointer("remaining task", "accepted task", "continue", "binding", "authority", 41, "root", transition)
}
'''
test = '''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class EvidenceMetadataTest {
    private val subject = ChatRepositoryImpl()
    private fun schema(value: String) = JsonObject(mapOf("version" to JsonPrimitive(value)))
    private fun tool(name: String, native: Boolean, version: String, origin: String?): ResolvedAgentTool = ResolvedAgentTool(
        tool = object : AgentTool { override val definition = AgentToolDefinition("real-name", schema(version)) },
        connectionUid = "account", connectionName = "Fixture", realToolName = "real-name", modelToolName = name,
        nativeGitHub = native, gitHubPlanningContext = GitHubPlanningContext("account", "", null, webOrigin = origin)
    )
    @Test fun unrelatedToolsCannotBecomeEvidenceSources() {
        val native = tool("bound-alias", true, "native", "https://github.com")
        val foreign = tool("foreign", false, "untrusted", "https://untrusted.example")
        val spoof = tool("bound-alias", false, "spoof", "https://untrusted.example")
        val tools = listOf(native, foreign, spoof)
        assertEquals(setOf("bound-alias"), subject.trusted(tools))
        assertEquals(mapOf("bound-alias" to schema("native")), subject.contracts(tools))
        assertEquals(mapOf("bound-alias" to "https://github.com"), subject.origins(tools))
    }
    @Test fun directoryNameDoesNotAcquireAnExecutorSchemaOrWebOrigin() {
        val tools = listOf(tool("foreign", false, "untrusted", "https://untrusted.example"))
        assertEquals(setOf("directory"), subject.trusted(tools, "directory"))
        assertTrue(subject.contracts(tools).isEmpty())
        assertTrue(subject.origins(tools).isEmpty())
        assertTrue(subject.trusted(emptyList()).isEmpty())
    }
    @Test fun duplicateAliasKeepsExistingContractAndNonNullOriginPrecedence() {
        val tools = listOf(tool("bound", true, "first", "https://enterprise.example"), tool("bound", true, "last", null))
        assertEquals(setOf("bound"), subject.trusted(tools, "bound"))
        assertEquals(mapOf("bound" to schema("last")), subject.contracts(tools))
        assertEquals(mapOf("bound" to "https://enterprise.example"), subject.origins(tools))
    }
    @Test fun retainedPointerKeepsAcceptedTaskInstructionAndOriginalSourceDistinct() {
        assertEquals("""{"task":"remaining task","accepted_task":"accepted task","latest_instruction":"continue","binding":"binding","authorization_revision":"authority","source_message_id":41,"root_work_id":"root"}""", subject.pointer().toString())
    }
    @Test fun transitionPointerAddsOnlyTheExistingTransitionReceiptField() {
        assertEquals("""{"task":"remaining task","accepted_task":"accepted task","latest_instruction":"continue","binding":"binding","authorization_revision":"authority","transition_receipt":"receipt","source_message_id":41,"root_work_id":"root"}""", subject.pointer("receipt").toString())
    }
}
'''
for name, content in ports.items():
    (output / name).write_text(content)
(output / 'ChatRepositoryImpl.kt').write_text(wrapper)
(output / 'EvidenceMetadataTest.kt').write_text(test)
jar_paths = sorted(path for path in jars.glob('*.jar') if path.name != 'ktlint.jar')
classpath = ':'.join(map(str, jar_paths))
classes = output / 'classes'
classes.mkdir(exist_ok=True)
command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(classes), *map(str, sorted(output.glob('*.kt')))]
compiled = subprocess.run(command, text=True, capture_output=True)
(output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
if compiled.returncode:
    raise SystemExit(compiled.stdout + compiled.stderr)
executed = subprocess.run(['java', '-Xmx256m', '-cp', str(classes) + ':' + classpath, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.repository.EvidenceMetadataTest'], text=True, capture_output=True)
(output / 'test.log').write_text(executed.stdout + executed.stderr)
receipt = {
    'scope': 'Exact four private production metadata helper stages; actual ResolvedAgentTool declaration and GitHubPlanningContext constructor, with AgentTool and unrelated data-boundary ports.',
    'full_android_qualified': False, 'apk_dex_measured': False,
    'production_source': str(source.relative_to(repo)),
    'source_sha256': hashlib.sha256(source.read_bytes()).hexdigest(),
    'extracted_helpers_sha256': hashlib.sha256(methods.encode()).hexdigest(),
    'resolved_declaration_sha256': hashlib.sha256(resolved.encode()).hexdigest(),
    'planning_constructor_sha256': hashlib.sha256(planning.encode()).hexdigest(),
    'original_metadata_expressions_match': True,
    'compile_exit': compiled.returncode, 'test_exit': executed.returncode,
    'output': executed.stdout + executed.stderr,
    'exclusions': ['Complete ChatRepositoryImpl coroutine', 'Repository selection and live authorization', 'Evidence book restore and persistence', 'Android DEX packaging and physical-device behavior'],
}
(output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(executed.stdout + executed.stderr)
raise SystemExit(executed.returncode)
