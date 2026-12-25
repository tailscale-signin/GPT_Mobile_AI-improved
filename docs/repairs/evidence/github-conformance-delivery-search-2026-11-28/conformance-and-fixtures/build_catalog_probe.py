from pathlib import Path
import sys, re, hashlib, json, subprocess

builder = Path('/workspace/scratch/5372616b90f6/validation/conformance/build.py')
sys.argv = [str(builder), '--out', 'ci-catalog-probe', '--repo', '/workspace/scratch/5372616b90f6/implementation']
context = {'__file__': str(builder), '__name__': '__main__'}
script = builder.read_text()
exec(compile(script[:script.index('compiler = [deps')], str(builder), 'exec'), context)
for name in ['src', 'repo', 'base', 'testbase', 'root', 'block', 'between', 'line', 'header', 'add', 'part', 'port', 'read']:
    globals()[name] = context[name]
head_before = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
if 'fun requiresUserInput(' not in (repo/base/'github/GitHubPendingApproval.kt').read_text():
    raise SystemExit('Integrated native PendingApproval.requiresUserInput is required; no substitute is provided.')

# Replace the parent harness's guarded content-fixture and digest-only store surfaces
# with the actual integrated fixture, ledger and persistence implementations.
(src/'UnexercisedFixtures.kt').unlink()
context['ports'].pop('UnexercisedFixtures.kt', None)
def whole_source(relative):
    context['slices'][:] = [entry for entry in context['slices'] if entry['parent'] != relative]
    context['ports'].pop(Path(relative).name, None)
    add(relative)

for name in ['GitHubContentFixture', 'GitHubCiFixture', 'GitHubOwnedFixtures', 'GitHubRepositoryStateStore',
             'GitHubCommitReconciliation', 'GitHubWorkflowDispatch', 'GitHubWorkflowEvidence',
             'GitHubReadValidation', 'GitHubFixtureCleanupScope', 'GitHubWorkflowJobEvidence']:
    whole_source(base+'github/'+name+'.kt')

# The actual file-store constructor is used by the ledger tests. Android-only constructors
# and unrelated HTTP rejection provenance are not invoked and are disclosed as ports.
port('AndroidContext.kt', 'package android.content\nopen class Context { val noBackupFilesDir: java.io.File get() = error("Android constructor outside host test") }\n', 'Throwing unused Android Context boundary; the real store File constructor and real disk IO are exercised.')
port('Injection.kt', 'package javax.inject\nannotation class Inject\nannotation class Singleton\n', 'Injection annotations only.')
port('ApplicationContext.kt', 'package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n', 'Injection annotation only.')
port('SecretVault.kt', 'package dev.chungjungsoo.gptmobile.data.security\nclass SecretVault { suspend fun read(key: String): ByteArray? = error("Android vault outside host test"); suspend fun put(key: String, value: ByteArray): Unit = error("Android vault outside host test") }\n', 'Throwing unused Android secret vault; File-constructor store tests use no vault.')
part(base+'github/GitHubRequestCircuit.kt', 'GitHubRequestCircuit.kt', lambda s: header('github')+'internal class GitHubRequestCircuit {\n'+line(s, 'class Open(')+'\n}\n', 'Exact circuit-rejection exception DTO. Scheduler and HTTP execution are outside this fixture-ledger suite.')
part(base+'github/GitHubRequestScheduler.kt', 'GitHubRequestScheduler.kt', lambda s: header('github')+'internal class GitHubRequestScheduler {\n'+between(s, '    class Capacity(', '    internal class AdmissionRejected')+'\n}\n', 'Exact scheduler-capacity exception DTO.')
port('GitHubRequestRejected.kt', header('github')+'internal class GitHubRequestRejected(val status: Int, message: String, val evidence: JsonObject? = null): IllegalStateException(message)\n', 'Observed-rejection exception DTO port matching the public constructor. Fixture ledger tests inspect only type/status. Native HTTP provenance and response factories are not replaced or exercised.')

fixture_classes = ['GitHubWorkflowEvidenceTest', 'GitHubCiFixtureTest', 'GitHubCollaborationFixtureTest', 'GitHubOwnedFixturesTest']
for name in fixture_classes:
    whole_source(testbase+'github/'+name+'.kt')
part(testbase+'github/GitHubContentFixtureTest.kt', 'GitHubContentFixtureTest.kt',
     lambda s: re.sub(r'import dev\.chungjungsoo\.gptmobile\.data\.agent\.(?:AgentTool|AgentToolResult|ToolResultContent)\n', '', s[:s.index('    @Test fun actualBoundToolReceipts')])+'\n}\n',
     'First six complete fixture JUnit methods and exact shared helpers, including actual 24-call planner lifecycle and production workflowExecutions assertions. Later bound-tool/approval tests are excluded.')
fixture_classes.append('GitHubContentFixtureTest')

# Compose the exact existing lifecycle method with extra actual catalog assertions.
# This supplemental method is explicitly identified as a probe, not a verbatim source test.
test = read(testbase+'github/GitHubContentFixtureTest.kt')
body = re.sub(r'import dev\.chungjungsoo\.gptmobile\.data\.agent\.(?:AgentTool|AgentToolResult|ToolResultContent)\n', '', test[:test.index('    @Test fun ')])
body = body.replace('class GitHubContentFixtureTest {', 'class GitHubFixtureCatalogProbeTest {')
method = block(test, '@Test fun fullFixtureReadsAndFreezesDedicatedWorkflowBeforeCreatingAnyResources(')
anchor = 'assertEquals(27, GitHubSelfTestFixtures.minimumCalls(selected))'
assert method.count(anchor) == 1
method = method.replace(anchor, anchor+'''
        fun cancellationRow(records: Map<String, JsonObject>, mode: GitHubIntegrationTestMode? = GitHubIntegrationTestMode.FIXTURE): JsonObject {
            val scopedTask = "Test all GitHub tools" + (mode?.let { "\\n" + it.marker } ?: "")
            return GitHubTestChecklist.rows(records, selected, scopedTask).filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("github_ci:cancel") }
        }
        val cancellation = cancellationRow(records)
        assertEquals(JsonPrimitive("NOT_REQUESTED"), cancellation["status"])
        assertEquals(JsonPrimitive(false), cancellation["required"])
        assertEquals(JsonPrimitive("EXCLUDED_FIXTURE_CLEANUP_NOT_NEEDED"), cancellation["exclusion_reason"])
        assertFalse(calls.any { it.arguments["action"] == JsonPrimitive("cancel") })
        for (mode in listOf(null, GitHubIntegrationTestMode.MUTATION, GitHubIntegrationTestMode.PROTECTED_RESOURCE)) {
            val general = cancellationRow(records, mode)
            assertEquals(JsonPrimitive(true), general["required"])
            assertFalse(general["exclusion_reason"] == JsonPrimitive("EXCLUDED_FIXTURE_CLEANUP_NOT_NEEDED"))
        }
        val pendingCleanup = records.filterValues { row -> row.getValue("arguments").jsonObject["action"] != JsonPrimitive("delete_fixture_branch") }
        assertEquals(JsonPrimitive(true), cancellationRow(pendingCleanup)["required"])
        val pendingJobs = records.filterValues { row -> row["tool"] != JsonPrimitive("github_ci") || row.getValue("arguments").jsonObject["action"] != JsonPrimitive("jobs") }
        assertEquals(JsonPrimitive(true), cancellationRow(pendingJobs)["required"])
        val cancelArguments = GitHubCiFixture.cancellation(creation.arguments.getValue("fixture_workflow").jsonObject, branch, second, 8_000_000_123L)
        val unknownCancel = JsonObject(receipt(ProviderEvent.ToolCall("unknown-cancel", "github_ci", cancelArguments), buildJsonObject { put("status", "RECONCILE_REQUIRED") }, success = false) + ("error_code" to JsonPrimitive("RECONCILIATION_REQUIRED")))
        assertEquals(JsonPrimitive(true), cancellationRow(records + ("unknown-cancel" to unknownCancel))["required"])
        val scopedTask = "Test all GitHub tools\\n" + GitHubIntegrationTestMode.FIXTURE.marker
        val dispatch = GitHubTestChecklist.rows(records, selected, scopedTask).filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("github_ci:dispatch") }
        assertEquals(JsonPrimitive("PASSED"), dispatch["status"])
        println("CI_CATALOG_PROBE=" + buildJsonObject {
            put("cancel", JsonObject(cancellation.filterKeys { it in setOf("id", "status", "required", "exclusion_reason", "blocker_code") }))
            put("dispatch", JsonObject(dispatch.filterKeys { it in setOf("id", "status", "required", "blocker_code") }))
            put("workflow_execution", GitHubTestChecklist.workflowExecutions(records))
            put("fixtures_complete", GitHubSelfTestFixtures.complete(records))
        })''')
# The production method already has a variable named dispatch for its tool call.
method = method.replace('val dispatch = GitHubTestChecklist.rows(', 'val dispatchRow = GitHubTestChecklist.rows(').replace('dispatch["status"]', 'dispatchRow["status"]').replace('JsonObject(dispatch.filterKeys', 'JsonObject(dispatchRow.filterKeys')
probe_source = body+method+'\n}\n'
(src/'GitHubFixtureCatalogProbeTest.kt').write_text(probe_source)
probe_scope = 'Exact integrated 24-call fixture helper/method composition plus supplemental actual catalog checks: unused cancellation exclusion only after successful verified cleanup; no exclusion in general mutation/protected/unmarked modes, incomplete cleanup/jobs or observed unknown cancellation. Dispatch and execution proof must pass; synthetic application-test coverage remains absent.'
context['slices'].append({'parent': testbase+'github/GitHubContentFixtureTest.kt', 'compiled_file': 'GitHubFixtureCatalogProbeTest.kt', 'compiled_sha256': hashlib.sha256(probe_source.encode()).hexdigest(), 'scope': probe_scope, 'supplemental_composition': True})

# Compile the complete integrated acceptance test class. Its one EvidenceBook
# classification case exercises the exact preflight/classification methods and fields;
# unrelated journal/provider/payload behavior is not reimplemented or claimed here.
def evidence_preflight(source):
    parameters = [line(source, needle).strip() for needle in [
        'private val binding:', 'private val repository:', 'private val branch:', 'private val trustedTools:',
        'private val load:', 'private val save:', 'private val runtimeIdentity:',
        'authorizationRevision: String?', 'internal val fixtureDecisionMode:'
    ]]
    fields = [line(source, needle) for needle in [
        'private val mutex =', 'private val authorizationDigest =', 'private val fixturePreflightId =',
        'private val fixtureKnownPreflightId =', 'private val fixtureClassificationId =', 'private var exactFixtureConsent:'
    ]]
    return header('github')+'import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\nimport java.security.MessageDigest\nimport kotlinx.coroutines.sync.Mutex\nimport kotlinx.coroutines.sync.withLock\ninternal class GitHubEvidenceBook(\n'+'\n'.join(parameters)+'\n) {\n'+'\n'.join(fields)+'\n'+block(source,'suspend fun fixtureApprovalPreflight(')+'\n'+between(source,'    private fun fixtureScopeMatches(', '    private fun attemptKey(')+'\ncompanion object {\n'+line(source,'fun currentSnapshot(')+'\n'+line(source,'fun digest(value: String)')+'\n}\n}\n'
context['slices'][:] = [entry for entry in context['slices'] if entry['parent'] != base+'github/GitHubEvidenceBook.kt']
part(base+'github/GitHubEvidenceBook.kt', 'GitHubEvidenceBook.kt', evidence_preflight,
     'Exact complete fixtureApprovalPreflight, scope matching, locked preflight restoration and classifyBeforeAcquisition methods with exact used field initializers and companion digests. Constructor restricted to its actual declarations reached by this acceptance test. Unrelated receipt persistence, provider, task journal and execution methods are excluded; closure-backed classification persistence is exercised.')
whole_source(base+'github/GitHubWorkspaceObservation.kt')
whole_source(base+'database/entity/PlatformV2.kt')
whole_source(base+'model/ClientType.kt')
part(base+'model/GeminiSafetySettings.kt', 'GeminiSafetySettings.kt', lambda source: 'package dev.chungjungsoo.gptmobile.data.model\nobject GeminiSafetySettings {\n'+line(source,'const val BLOCK_NONE')+'\n}\n', 'Exact default DTO constant only; settings UI/resources are outside these observation tests.')
port('Parcelable.kt', 'package android.os\ninterface Parcelable\n', 'Unused Parcelable marker for the whole PlatformV2 DTO; no parcel operation is exercised.')
port('Parcelize.kt', 'package kotlinx.parcelize\nannotation class Parcelize\n', 'Unused platform parcel-generation annotation; no generated parcel methods are invoked.')
port('RoomAnnotations.kt', 'package androidx.room\nannotation class ColumnInfo(val name:String="",val defaultValue:String="")\nannotation class Entity(val tableName:String="")\nannotation class PrimaryKey(val autoGenerate:Boolean=false)\n', 'Database schema annotations only; no Room database or Android runtime is simulated.')
whole_source(testbase+'github/GitHubIntegrationAcceptanceTest.kt')
conformance_classes = ['RootSavedPageContextSliceTest', 'RootIncidentContextSliceTest', 'GitHubBoundedConformanceTest',
    'GitHubIntegrationPreflightTest', 'GitHubFixtureTestModeTest', 'GitHubReadOnlyAcceptanceTest',
    'GitHubReadDependencyEvidenceTest', 'GitHubChecklistProgressEvidenceTest', 'GitHubFixtureCleanupScopeTest',
    'GitHubProofAllocationTest', 'GitHubChecklistBudgetReliabilitySliceTest', 'GitHubChecklistScopeTest',
    'GitHubChecklistPaginationTest', 'GitHubIntegrationAcceptanceTest']
classes = ['dev.chungjungsoo.gptmobile.data.github.'+name for name in conformance_classes+fixture_classes+['GitHubFixtureCatalogProbeTest']]
deps = Path('/workspace/scratch/a172372ea80c/validation/deps')
compiler = [deps/(name+'.jar') for name in ['kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-script-runtime-2.4.20', 'kotlin-reflect-1.6.10', 'kotlinx-coroutines-core-jvm-1.11.0', 'annotations-13.0']]
cp = [deps/(name+'.jar') for name in ['kotlinx-coroutines-core-jvm-1.11.0', 'kotlin-stdlib-2.4.20', 'annotations-13.0', 'kotlinx-serialization-json-jvm-1.11.0', 'kotlinx-serialization-core-jvm-1.11.0', 'junit-4.13.2', 'hamcrest-core-1.3']]
java = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
cmd = [java, '-Xmx750m', '-cp', ':'.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', ':'.join(map(str, cp)), '-d', str(root/'probe.jar')]+[str(path) for path in sorted(src.glob('*.kt'))]
r = subprocess.run(cmd, capture_output=True, text=True)
(root/'compile.log').write_text((r.stdout+r.stderr).rstrip()+'\n')
manifest = {
    'candidate_source_root': str(repo), 'head_before': head_before,
    'scope': 'Integrated whole conformance/checklist/report/read planners plus whole fixture planners, ownership ledger and actual file-backed store. Consent constants and exact plan-preservation methods are extracted from integrated source; PendingApproval is whole. Native consent capture, Android platform, HTTP/provider/tool executor and full AgentRunner are not qualified by this suite. '+probe_scope,
    'source_sha256': context['hashes'], 'source_git_blobs': context['blobs'],
    'whole_sources_and_tests': sorted(set(context['whole'])),
    'declaration_slices': [{**entry, 'compiled_sha256': hashlib.sha256((src/entry['compiled_file']).read_bytes()).hexdigest()} for entry in context['slices'] if entry['parent'] not in context['whole']],
    'supplemental_test': {'source_parent': testbase+'github/GitHubContentFixtureTest.kt', 'compiled_file': 'GitHubFixtureCatalogProbeTest.kt', 'sha256': hashlib.sha256(probe_source.encode()).hexdigest(), 'scope': probe_scope},
    'ports': context['ports'],
    'compiled_source_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in sorted(src.glob('*.kt'))},
    'recipe_sha256': {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in [Path(__file__), builder, builder.parent/'helpers.py', builder.parent/'wide-support.py']},
    'toolchain_artifact_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in sorted(set(compiler+cp))},
    'compiler_command': cmd, 'compile_exit': r.returncode, 'test_classes': classes,
}
print('compile', r.returncode, flush=True)
if r.returncode:
    print((root/'compile.log').read_text(), flush=True)
else:
    test_command = [java, '-ea', '-Xmx400m', '-cp', ':'.join(map(str, [root/'probe.jar']+cp)), 'org.junit.runner.JUnitCore', *classes]
    r = subprocess.run(test_command, cwd=repo, capture_output=True, text=True)
    output = (r.stdout+r.stderr).rstrip()+'\n'
    (root/'junit.log').write_text(output)
    manifest['test_command'] = test_command
    manifest['junit_exit'] = r.returncode
    counts = re.search(r'OK \((\d+) tests?\)', output)
    manifest['passed_test_count'] = int(counts.group(1)) if counts else None
    print(output, flush=True)
manifest['head_after'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
manifest['source_changed_during_validation'] = [path for path, digest in context['hashes'].items() if hashlib.sha256((repo/path).read_bytes()).hexdigest() != digest]
(root/'probe-manifest.json').write_text(json.dumps(manifest, indent=2)+'\n')
raise SystemExit(r.returncode or bool(manifest['source_changed_during_validation']))
