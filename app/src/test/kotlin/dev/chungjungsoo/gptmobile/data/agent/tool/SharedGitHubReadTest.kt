package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness
import dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.github.GitHubReviewComparison
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.permissions.ProvenanceGuardedTool
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedGitHubReadTest {
    private val broker = SharedToolCallBroker()
    private val name = "github_pr_inspect__selected"
    private val task = "Analyze all issues in this current GitHub interaction compared to the latest PR branch."
    private val tools = listOf(name, "github_context__selected").map {
        AgentToolDefinition(it, "Read", json("""{"type":"object"}"""), githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
    }
    private val list = requireNotNull(GitHubReviewComparison.plan(task, tools, emptyMap())?.nextCall)

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    private fun observation(id: String, invocation: String = "physical") = AgentToolResult(
        id,
        ToolResultContent.Text("""{"items":[{"number":2651,"state":"open"}],"has_more":false}"""),
        false,
        executionReceipt = json(
            """{"schema":"github.dispatch.v1","invocation_id":"$invocation","phase":"OBSERVED","read_source":"LIVE",
                "parent_result_successful":true,"live_read_performed":true,"read_requests":1,"read_response_observations":1,
                "read_http_failures":0,"unobserved_read_requests":0,"observation_mismatches":0,
                "requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0}"""
        )
    )

    private fun tool(
        profile: String,
        account: String = "account",
        connection: String = "connection",
        scope: String = "turn",
        canRead: suspend () -> Boolean = { true },
        current: suspend () -> Boolean = { true },
        admission: (suspend (JsonObject) -> Boolean)? = null,
        sharing: SharedTurnReads = SharedTurnReads(broker, scope, current),
        name: String = this.name,
        execute: suspend (String) -> AgentToolResult
    ): AgentTool {
        val operationName = requireNotNull(GitHubOperationTool.operationName(name))
        val operation = object : AgentTool {
            override val definition = tools.single { it.name == name }
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val read = currentCoroutineContext()[SharedGitHubRead] ?: return execute(callId)
                return read.read(name, callId, arguments, requireNotNull(GitHubOperationTool.nativeArguments(name, arguments))) { execute(callId) }
            }
        }
        val child = ProvenanceGuardedTool(operation, PlatformV2(uid = profile, name = profile), operationName, true, false) { null }
        val selected = GitHubPlanningContext(connection, "__selected", GitHubRepositoryContext("owner", "repo", "main"), webOrigin = "https://github.com")
        val resolved = ResolvedAgentTool(
            child, connection, "GitHub", operationName, name, nativeGitHub = true,
            authorizationIdentity = account, canReuseResult = canRead, gitHubPlanningContext = selected, canExecuteArguments = admission
        )
        return sharing.bind(resolved, operationName)
    }

    private suspend fun AgentTool.issue(call: ProviderEvent.ToolCall = list) =
        withContext(SharedGitHubDiscovery.from(call)) { execute(call.callId, call.arguments) }

    @Test fun fiveProfilesShareDiscoveryAndMetadataButNeverProofOrProvenance() = runTest {
        var physical = 0
        suspend fun wave(call: ProviderEvent.ToolCall): AgentToolResult {
            val results = List(5) { i ->
                async {
                    tool("p$i") {
                        val invocation = "request-${++physical}"
                        delay(10)
                        observation(it, invocation)
                    }.issue(call)
                }
            }.awaitAll()
            val source = results.single { it.dispatched }
            assertFalse(source.sharedResult)
            assertEquals(4, results.count(SharedGitHubRead::follower))
            assertEquals(1, results.sumOf { it.executionReceipt!!.getValue("read_requests").jsonPrimitive.int })
            assertEquals(5, results.map { it.executionReceipt!!["invocation_id"] }.distinct().size)
            results.forEachIndexed { i, result ->
                val receipt = requireNotNull(result.executionReceipt)
                assertEquals("p$i", result.personalData.single().sourceProfileUid)
                assertEquals(source.content, result.content)
                assertEquals(source.executionReceipt!!["invocation_id"], receipt["source_observation_invocation_id"])
                assertEquals(JsonPrimitive(call.callId), receipt["source_observation_call_id"])
                assertEquals(JsonPrimitive(!result.sharedResult), receipt["live_read_performed"])
            }
            assertEquals(0, broker.retention().entries)
            return results.first { it.sharedResult }
        }
        val shared = wave(list)
        val receipt = json(
            """{"schema":"github.evidence.v1","tool":"$name","arguments":${list.arguments},"binding":"accepted","repository":"owner/repo",
                "shared_result":true,"dispatched":false,"trusted":true,"verification_eligible":true,"success":true,
                "result":${(shared.content as ToolResultContent.Text).text},"execution":${shared.executionReceipt}}"""
        )
        val metadata = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("first" to receipt))?.nextCall)
        assertEquals(JsonPrimitive("context"), metadata.arguments["action"])
        assertEquals(JsonPrimitive(2651), metadata.arguments["pull_number"])
        wave(metadata)
        assertEquals(2, physical)
        assertFalse(tool("p0") { observation(it, "retry-${++physical}") }.issue(list).sharedResult)
        assertEquals(3, physical)
    }

    /** Seven of eight profiles repeated one access check for a single request. */
    @Test fun profilesThatStartAQuestionTogetherShareOneAccessCheck() = runTest {
        val context = "github_context__selected"
        val definition = GitHubOperationTool.definition("github_context", context).copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        fun probe(request: String) = requireNotNull(GitHubCapabilityReadiness.statusProbe(listOf(definition), request))
        var physical = 0
        suspend fun wave(call: ProviderEvent.ToolCall) = List(7) { i ->
            async {
                tool("p$i", name = context) {
                    val invocation = "request-${++physical}"
                    delay(10)
                    observation(it, invocation)
                }.issue(call)
            }
        }.awaitAll()
        val results = wave(probe("Review our repository"))
        assertEquals(1, physical)
        assertEquals(6, results.count(SharedGitHubRead::follower))
        assertEquals(1, results.map { it.content }.distinct().size)
        for (request in listOf("Repository status", "Fix the failing test in our repository", "Recheck our repository", "")) {
            physical = 0
            assertTrue(request, wave(probe(request)).none(SharedGitHubRead::follower))
            assertEquals(request, 7, physical)
        }
        // A refused check has to name its reason to every profile.
        physical = 0
        val refused = List(3) { i ->
            async {
                tool("p$i", name = context) {
                    physical++
                    delay(10)
                    AgentToolResult(it, ToolResultContent.Text("Denied"), true, errorCode = "GITHUB_NOT_FOUND_OR_INACCESSIBLE")
                }.issue(probe("Review our repository"))
            }
        }.awaitAll()
        assertEquals(3, physical)
        assertEquals(List(3) { "GITHUB_NOT_FOUND_OR_INACCESSIBLE" }, refused.map { it.errorCode })
    }

    @Test fun permissionsAreRequiredOnBothJoinAndDeliveryAndLeaderCancellationLeavesPeersIntact() = runTest {
        var allowed = true
        var requests = 0
        val gate = CompletableDeferred<Unit>()
        val read: suspend (String) -> AgentToolResult = { id ->
            requests++
            gate.await()
            observation(id)
        }
        val leader = async { tool("leader", execute = read).issue() }
        runCurrent()
        val peer = async { tool("peer", execute = read).issue() }
        val revoked = async { runCatching { tool("revoked", canRead = { allowed }, execute = read).issue() }.exceptionOrNull() }
        val outdated = async { runCatching { tool("outdated", current = { allowed }, execute = read).issue() }.exceptionOrNull() }
        runCurrent()
        allowed = false
        leader.cancelAndJoin()
        assertTrue(runCatching { tool("blocked", canRead = { false }, execute = read).issue() }.exceptionOrNull() is SecurityException)
        assertTrue(runCatching { tool("denied", admission = { false }, execute = read).issue() }.exceptionOrNull() is SecurityException)
        gate.complete(Unit)
        assertTrue(revoked.await() is SecurityException)
        assertTrue(outdated.await() is SecurityException)
        assertTrue(SharedGitHubRead.follower(peer.await()))
        assertEquals(1, requests)
        assertEquals(0, broker.retention().activeEntries)
    }

    @Test fun liveSettingsDisableSharingAndReplacingAGrantBlocksOldDelivery() = runTest {
        var enabled = false
        var revision = "permission-1"
        val settings = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SettingRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getFeatureSettings" -> AppFeatureSettings(sharedReadOnlyToolCalls = enabled)
                "providerPermissionRevision" -> revision
                "providerActivationRequired" -> false
                else -> error(method.name)
            }
        } as SettingRepository
        val message = MessageV2(id = 2, chatId = 1, content = task, platformType = null)
        suspend fun capture(id: String, scope: String = "chat:1:turn:2") =
            SharedTurnReads.capture(broker, scope, settings, PlatformV2(uid = id, name = id), message, null)
        assertNull(capture("one"))
        enabled = true
        assertNull(capture("one", "chat:1:turn:3"))
        val first = requireNotNull(capture("one"))
        val second = requireNotNull(capture("two"))
        var physical = 0
        val results = listOf(first, second).mapIndexed { i, session ->
            async {
                runCatching {
                    tool("p$i", sharing = session) {
                        physical++
                        delay(10)
                        observation(it)
                    }.issue()
                }.exceptionOrNull()
            }
        }
        runCurrent()
        revision = "permission-2"
        assertTrue(results.awaitAll().all { it is SecurityException })
        assertEquals(1, physical)
        revision = "legacy"
        assertNull(capture("one"))
    }

    @Test fun accountsConnectionsTurnAndOutputPolicyCannotCross() = runTest {
        var requests = 0
        val read: suspend (String) -> AgentToolResult = {
            requests++
            delay(10)
            observation(it)
        }
        val results = listOf(
            async { tool("p1", execute = read).issue() },
            async { tool("p2", account = "different", execute = read).issue() },
            async { tool("p3", connection = "different", execute = read).issue() },
            async { tool("p4", scope = "different", execute = read).issue() },
            async(ToolOutputAllowance(1024)) { tool("p5", execute = read).issue() }
        ).awaitAll()
        assertEquals(5, requests)
        assertTrue(results.none { it.sharedResult })
    }

    @Test fun overridesWritesUserViewsAndIndependentRetriesAlwaysRunSeparately() = runTest {
        val resumed = requireNotNull(GitHubReviewComparison.plan(task, tools, emptyMap(), resumeTurn = "later")?.nextCall)
        val independent = requireNotNull(GitHubReviewComparison.plan("$task Recheck independently.", tools, emptyMap())?.nextCall)
        assertNull(resumed.localReadReason)
        assertNull(independent.localReadReason)
        val calls = listOf(
            list.copy(localReadReason = null),
            resumed,
            independent,
            list.copy(arguments = json("""{"action":"merge","pull_number":2651}""")),
            list.copy(arguments = json("""{"view_cursor":"only-mine"}""")),
            list.copy(arguments = JsonObject(list.arguments + ("repo" to JsonPrimitive("different"))))
        )
        var requests = 0
        calls.forEach { call ->
            val attempts = List(2) { i ->
                async {
                    tool("p$i") {
                        requests++
                        delay(10)
                        observation(it)
                    }.issue(call)
                }
            }.awaitAll()
            assertTrue(attempts.none { it.sharedResult })
        }
        assertEquals(calls.size * 2, requests)
    }

    @Test fun incompleteAndFailedReadsCannotLeakOrRestartBehindTheCallersBack() = runTest {
        val raw = observation(list.callId)
        val malformed = raw.copy(executionReceipt = JsonObject(raw.executionReceipt!! - "invocation_id"))
        val failures = listOf(raw.copy(isError = true), raw.copy(outputBudgetExhausted = true), raw.copy(content = ToolResultContent.Text("incomplete")), malformed)
        var requests = 0
        failures.forEach { failure ->
            val results = List(2) { i ->
                async {
                    tool("p$i") {
                        requests++
                        delay(10)
                        failure
                    }.issue()
                }
            }.awaitAll()
            val held = results.single { it.sharedResult }
            assertTrue(held.isError)
            assertEquals("GITHUB_SHARED_READ_UNAVAILABLE", held.errorCode)
            assertTrue(held.personalData.isEmpty())
            assertFalse(held.dispatched)
        }
        assertEquals(failures.size, requests)
        assertEquals(0, broker.retention().entries)
    }
}
