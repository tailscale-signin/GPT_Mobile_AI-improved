#!/usr/bin/env python3
"""Execute actual choice archive/disk storage, GitHub mode policy and approval owners.

The whole production decision store, filesystem store, mode admission, approval
manager, trust store, revocation persistence, repository wrappers, source-read scope,
MCP intent normalization and task-intent owners are compiled.
Room DAOs, Android Context/SharedPreferences interfaces, application settings and
unused transport/catalog adapters are declared host ports. Tests execute real
filesystem reloads and MockK DAO/preferences calls. Android keystore encryption,
Room SQL transactions, live GitHub credentials, Compose rendering and IME/device
behavior remain Android qualification, not claims made by this runner.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
out = args.out.resolve()
if out.exists() and any(out.iterdir()):
    parser.error('--out must be empty or new')
source = out / 'sources'
source.mkdir(parents=True)
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/'
receipt = {'schema': 'ux.composer-host.v1', 'scope': __doc__, 'whole_files': {}, 'slices': {}, 'ports': {}, 'commands': []}


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def whole(path):
    raw = (root / path).read_bytes()
    receipt['whole_files'][path] = digest(raw)
    (source / Path(path).name).write_bytes(raw)


def sliced(path, name, transform):
    original = (root / path).read_text()
    value = transform(original)
    (source / name).write_text(value)
    receipt['slices'][path + ':' + name] = {'source_sha256': digest(original.encode()), 'declaration_sha256': digest(value.encode())}


def port(name, value):
    (source / name).write_text(value)
    receipt['ports'][name] = digest(value.encode())


for name in [
    'data/agent/ReplayJsonBytes.kt', 'data/agent/ReplayUtf8.kt',
    'data/database/entity/ToolConnection.kt', 'data/github/GitHubChatDecisions.kt',
    'data/github/GitHubRepositoryStateStore.kt', 'data/github/GitHubComparisonPreflight.kt', 'data/github/GitHubRepositoryInput.kt',
    'data/github/RepositoryGraphOperationCatalog.kt', 'data/github/GitHubTaskIntent.kt',
    'data/github/GitHubTaskIntentScope.kt', 'data/github/GitHubIntentAdmission.kt',
    'data/github/GitHubMcpIntentAdmission.kt', 'data/github/GitHubRepositoryReadScope.kt',
    'data/github/GitHubBoundRepositoryTool.kt', 'data/github/GitHubMcpRepositoryTool.kt',
    'data/github/GitHubTargetPolicy.kt', 'data/github/GitHubActionIdentity.kt', 'data/github/GitHubOperationFamily.kt',
    'data/github/GitHubRequestMaterial.kt', 'data/github/GitHubReadValidation.kt',
    'data/permissions/GitHubAuthorizationBoundary.kt', 'data/permissions/GitHubModeToolPolicy.kt',
    'data/permissions/ScopedToolGrant.kt', 'data/permissions/ToolApprovalManager.kt',
    'data/permissions/ToolAuthorizationRejected.kt', 'data/permissions/ToolTrustStore.kt',
    'data/permissions/ToolGrantRevocations.kt', 'data/permissions/ToolGrantPersistence.kt'
]:
    whole(base + name)
classes = ['data.github.GitHubChatDecisionsTest', 'data.permissions.WorkspaceGitHubAuthorizationTest',
           'data.permissions.GitHubModeToolPolicyTest', 'data.permissions.GitHubAutomaticToolRevocationTest',
           'presentation.ui.chat.ComposerEditingStateTest']
for name in classes:
    whole(tests + name.replace('.', '/') + '.kt')

sliced(base + 'data/github/GitHubConversationContext.kt', 'GitHubConversationContext.kt',
       lambda s: s[:s.index('    internal fun requestsCurrentMap')] + next(row for row in s.splitlines() if '    fun sameWorkspace(' in row) + '\n}\n')
sliced(base + 'presentation/ui/chat/IntelligenceEffortChip.kt', 'ComposerEditingState.kt',
       lambda s: 'package dev.chungjungsoo.gptmobile.presentation.ui.chat\n' + s[s.index('internal data class ComposerEditingState'):s.index('internal val LocalComposerEditing')])
sliced(base + 'data/database/entity/AgentRun.kt', 'AgentRun.kt',
       lambda s: 'package dev.chungjungsoo.gptmobile.data.database.entity\n' + s[s.index('object AgentRunStatus {'):s.index('object AgentRunTerminalError')] + '''
data class AgentRun(val runId: String, val chatId: Int, val userMessageId: Int, val assistantMessageId: Int, val profileUid: String, val providerSnapshot: String, val modelSnapshot: String, val status: String = AgentRunStatus.QUEUED)
''')
sliced(base + 'data/github/GitHubWorkspaceClient.kt', 'GitHubWorkspaceActions.kt',
       lambda s: 'package dev.chungjungsoo.gptmobile.data.github\ninternal object GitHubWorkspaceClient {\n' + s[s.index('        val readActions ='):s.index('        fun segment(')] + '}\n')
sliced(base + 'data/github/GitHubWorkspaceClient.kt', 'GitHubRepositoryContext.kt',
       lambda s: 'package dev.chungjungsoo.gptmobile.data.github\n' + s[s.index('data class GitHubRepositoryContext'):s.index('/**\n * Direct GitHub')])
sliced(base + 'data/github/GitHubChatPolicy.kt', 'GitHubCopilotAgentMergePolicy.kt',
       lambda s: 'package dev.chungjungsoo.gptmobile.data.github\nimport kotlinx.serialization.json.*\ninternal object GitHubCopilotAgentMergePolicy {\n' + s[s.index('    fun requiresConsent'):s.index('    fun enabled(features:')] + '}\n')
sliced(base + 'data/agent/ToolArgumentNormalization.kt', 'ToolArgumentNormalization.kt',
       lambda s: s[:s.index('    /** Only canonical')] + s[s.index('    fun retain'):])
for filename, start, end in [
    ('GitHubCollaboration', '    val prActions', '    suspend fun execute'),
    ('GitHubIssueManagement', '    val nativeActions', '    val requiredFields'),
    ('GitHubRepositoryLifecycle', '        val writes', '        private val sha'),
    ('GitHubCopilotTasks', '        val reads', '        private val states')
]:
    sliced(base + 'data/github/' + filename + '.kt', filename + '.kt',
           lambda s, start=start, end=end, name=filename: 'package dev.chungjungsoo.gptmobile.data.github\ninternal object ' + name + ' {\n' + s[s.index(start):s.index(end)] + '}\n')
sliced(base + 'data/github/GitHubInspection.kt', 'GitHubInspection.kt',
       lambda s: 'package dev.chungjungsoo.gptmobile.data.github\ninternal object GitHubInspection {\n' + next(row for row in s.splitlines() if 'val actions = setOf(' in row) + '\n}\n')
port('AndroidStoragePorts.kt', '''package android.content
import java.io.File
abstract class Context {
    open val noBackupFilesDir: File get() = error("Android storage root is outside this host scope")
    abstract fun getSharedPreferences(name: String, mode: Int): SharedPreferences
    companion object { const val MODE_PRIVATE = 0 }
}
interface SharedPreferences {
    val all: Map<String, *>
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getString(key: String, default: String?): String?
    fun getLong(key: String, default: Long): Long
    fun edit(): Editor
    interface Editor {
        fun putBoolean(key: String, value: Boolean): Editor
        fun putString(key: String, value: String?): Editor
        fun putLong(key: String, value: Long): Editor
        fun remove(key: String): Editor
        fun commit(): Boolean
    }
}
''')
port('HiltPort.kt', 'package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n')
port('VaultPort.kt', '''package dev.chungjungsoo.gptmobile.data.security
class SecretVault {
    suspend fun read(key: String): ByteArray? = error("Android keystore is outside host qualification")
    suspend fun put(key: String, value: ByteArray) { error("Android keystore is outside host qualification") }
}
internal object DiagnosticRedactor { fun arguments(value: kotlinx.serialization.json.JsonObject): String = "[host redaction port]" }
''')
port('RoomPorts.kt', '''package androidx.room
annotation class Dao
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [])
annotation class Index(vararg val value: String, val unique: Boolean = false)
annotation class Insert(val onConflict: Int)
object OnConflictStrategy { const val IGNORE = 5 }
annotation class PrimaryKey
annotation class Query(val value: String)
annotation class ColumnInfo(val name: String = "", val defaultValue: String = "")
annotation class Ignore
''')
port('DatabasePort.kt', '''package dev.chungjungsoo.gptmobile.data.database
import dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalDao
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
abstract class ChatDatabaseV2 { abstract fun toolApprovalDao(): ToolApprovalDao; abstract fun agentRunDao(): AgentRunDao }
''')
port('RunDaoPort.kt', '''package dev.chungjungsoo.gptmobile.data.database.dao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
interface AgentRunDao { suspend fun getById(id: String): AgentRun? }
''')
port('RepositoryPorts.kt', '''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
interface ToolConnectionRepository { suspend fun getConnection(id: String): ToolConnection? }
interface SettingRepository { suspend fun getFeatureSettings(): AppFeatureSettings }
''')
port('SettingsPort.kt', '''package dev.chungjungsoo.gptmobile.data.model
import dev.chungjungsoo.gptmobile.data.github.*
data class AppFeatureSettings(val conversationGitHub: Map<Int, GitHubConversationContext> = emptyMap(), val conversationIdentities: Map<Int, String> = emptyMap(), val githubDecisionPreferences: Map<Int, GitHubDecisionPreference> = emptyMap(), val githubProfileOverrides: Map<String, GitHubChatProfileOverride> = emptyMap()) {
    fun isToolPluginEnabledForProfile(profile: String, id: String) = true
}
object ToolPluginId { const val GITHUB = "github"; fun connection(id: String) = "connection:$id" }
''')
port('GitHubPorts.kt', '''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
internal object GitHubReviewComparison { fun acceptsBaselineInput(value: String): Boolean = error("Unused baseline editor") }
internal fun GitHubChatDecision.notificationBinding(): String = error("Notification delivery outside host scope")
internal object GitHubBoundedCheckWait { const val MAX_SECONDS = 600 }
internal data class GitHubRoutineAuthority(val evidence: JsonObject, val current: suspend () -> Boolean)
data class GitHubChatProfileOverride(val githubTools: Boolean = true)
internal object GitHubWorkflowPreset { fun implementation(request: String): Boolean = error("Routine staging not exercised by this host suite") }
internal class GitHubReadReference { fun permits(operation: String?, arguments: JsonObject): Boolean = error("Number-bound read references are outside host scope") }
internal object GitHubEvidenceBook { fun digest(value: String): String = GitHubRepositoryStateStore.digest(value) }
internal object GitHubCopilotProgress { fun mcpActivity(operation: String, arguments: JsonObject): String? = null }
''')
port('AgentPorts.kt', '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.*
data class AgentToolDefinition(val name: String, val description: String, val inputSchema: JsonObject, val modelVisible: Boolean = true)
data class AgentToolResult(val callId: String, val content: ToolResultContent, val isError: Boolean, val errorCode: String? = null, val dispatched: Boolean = true, val sharedResult: Boolean = false, val executionReceipt: JsonObject? = null)
sealed interface ToolResultContent { data class Text(val text: String): ToolResultContent; data class Json(val value: JsonElement): ToolResultContent }
interface AgentTool { val definition: AgentToolDefinition; val searchValidationOwner: String? get() = null; val managesExecutionBudget: Boolean get() = false; val coordinatesChildWork: Boolean get() = false; fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool = this; suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult }
interface PreparableAgentTool: AgentTool { suspend fun prepareExecution(callId: String, arguments: JsonObject): suspend () -> AgentToolResult }
interface OwnedAgentTool: AgentTool { val executionOwner: AgentToolExecutionOwner }
enum class AgentToolExecutionOwner { CLIENT, GATEWAY }
class GitHubTaskSourceRejected(val errorCode: String, message: String): IllegalArgumentException(message)
object GitHubSearchValidationEvidence { fun rebindRepositoryArguments(result: AgentToolResult, name: String, bounded: JsonObject, original: JsonObject) = result }
object ProviderEvent { data class ToolCall(val callId: String, val name: String, val arguments: JsonObject) }
class ToolReceiptObserver(val observe: suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit): kotlin.coroutines.AbstractCoroutineContextElement(Key) { companion object Key: kotlin.coroutines.CoroutineContext.Key<ToolReceiptObserver> }
''')
port('FreeConsentPort.kt', '''package dev.chungjungsoo.gptmobile.data.permissions
internal class FreeModelToolConsentStore {
    fun denyConnection(uid: String): ToolGrantRevocations.Ticket = error("Personal-data consent is outside this host scope")
    fun denyGrant(key: String): ToolGrantRevocations.Ticket = error("Personal-data consent is outside this host scope")
    fun denyTool(profile: String, tool: String): ToolGrantRevocations.Ticket = error("Personal-data consent is outside this host scope")
    fun revokeConnection(uid: String, ticket: ToolGrantRevocations.Ticket, release: Boolean) { error("Personal-data consent is outside this host scope") }
    fun revokeGrant(key: String, ticket: ToolGrantRevocations.Ticket, release: Boolean) { error("Personal-data consent is outside this host scope") }
    fun revoke(profile: String, tool: String, ticket: ToolGrantRevocations.Ticket, release: Boolean) { error("Personal-data consent is outside this host scope") }
    fun finishRevocation(ticket: ToolGrantRevocations.Ticket) { error("Personal-data consent is outside this host scope") }
}
''')
port('NativeToolPort.kt', '''package dev.chungjungsoo.gptmobile.data.agent.tool
import kotlinx.serialization.json.JsonObject
internal object GitHubOperationTool {
    fun operationName(name: String): String? = null
    fun nativeArguments(name: String, args: JsonObject): JsonObject? = if (operationName(name) == null) null else error("Operation aliases are outside this direct-native host suite")
}
''')
port('CatalogPort.kt', '''package dev.chungjungsoo.gptmobile.data.catalog
data class Entry(val provider: String)
object GitHubMarketplaceCatalog { fun find(id: String): Entry? = null }
''')
port('MarketplacePort.kt', '''package dev.chungjungsoo.gptmobile.data.marketplace
import dev.chungjungsoo.gptmobile.data.catalog.Entry
import kotlinx.serialization.json.JsonObject
class NativeMarketplaceRegistry { suspend fun configuration(entry: Entry): Unit = error("Unrelated marketplace is outside this host scope") }
object NativeMarketplaceCatalog {
    fun supports(entry: Entry) = false
    val operations = emptyMap<String, Set<String>>()
    fun validate(provider: String, tool: String, args: JsonObject) { error("Unrelated marketplace is outside this host scope") }
}
''')
names = ['kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-reflect-2.4.10',
         'kotlin-script-runtime-2.4.20', 'kotlinx-coroutines-core-jvm-1.11.0', 'kotlinx-coroutines-test-jvm-1.11.0',
         'kotlinx-serialization-core-jvm-1.11.0', 'kotlinx-serialization-json-jvm-1.11.0',
         'annotations-23.0.0', 'javax.inject-1', 'junit-4.13.2', 'hamcrest-core-1.3',
         'mockk-jvm-1.14.11', 'mockk-core-jvm-1.14.11', 'mockk-dsl-jvm-1.14.11',
         'mockk-agent-jvm-1.14.11', 'mockk-agent-api-jvm-1.14.11', 'byte-buddy-1.18.2', 'byte-buddy-agent-1.18.2', 'objenesis-3.4']
jars = [args.dependencies / (name + '.jar') for name in names]
plugin = args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'
pins = json.loads((args.dependencies / 'pinned-sha256.json').read_text())
receipt['dependencies'] = {}
verification = root / 'gradle/verification-metadata.xml'
verified_hashes = {el.attrib['value'] for el in ET.parse(verification).iter() if el.tag.endswith('}sha256')}
receipt['verification_metadata_sha256'] = digest(verification.read_bytes())
for jar in [*jars, plugin]:
    actual = digest(jar.read_bytes())
    if actual != pins[jar.name] or actual not in verified_hashes:
        raise SystemExit('Dependency hash mismatch: ' + jar.name)
    receipt['dependencies'][jar.name] = actual
classpath = os.pathsep.join(map(str, jars))


def run(label, command):
    result = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=180)
    (out / (label + '.log')).write_text(result.stdout)
    receipt['commands'].append({'label': label, 'exit_code': result.returncode, 'log_sha256': digest(result.stdout.encode())})
    return result.returncode == 0


compiled = run('compile', ['java', '-Xmx768m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                          '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                          '-Xplugin=' + str(plugin), '-d', str(out / 'classes'), *map(str, sorted(source.glob('*.kt')))])
passed = compiled and run('junit', ['java', '-Xmx512m', '-javaagent:' + str(args.dependencies / 'byte-buddy-agent-1.18.2.jar'), '-cp', str(out / 'classes') + os.pathsep + classpath,
                                  'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.' + name for name in classes]])
receipt['inputs_unchanged'] = all(digest((root / path).read_bytes()) == expected for path, expected in receipt['whole_files'].items()) and all(digest((root / path.split(':', 1)[0]).read_bytes()) == details['source_sha256'] for path, details in receipt['slices'].items())
receipt['runner_sha256'] = digest(Path(__file__).read_bytes())
receipt['base_commit'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
receipt['status'] = 'PASSED' if passed and receipt['inputs_unchanged'] else 'FAILED'
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(json.dumps({'status': receipt['status'], 'commands': receipt['commands']}))
raise SystemExit(0 if receipt['status'] == 'PASSED' else 1)
