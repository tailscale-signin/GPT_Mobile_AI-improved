package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubOutputContinuationSession
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolHandoffReceipt
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope
import dev.chungjungsoo.gptmobile.data.agent.tool.RepositoryGraphTool
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GatewayGraphRepositoryTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    private val context = GitHubConversationContext("github", "owner", "repo", "main", "a".repeat(40), "cloud-ai")
    private val ai = PlatformV2(uid = "cloud-ai", name = "Selected cloud AI", compatibleType = ClientType.OPENAI, apiUrl = "https://provider.example/v1", model = "selected-model")
    private val host = PlatformV2(uid = "host", name = "Selected PC", compatibleType = ClientType.LLAMA, apiUrl = "http://127.0.0.1:8090/${UUID.randomUUID()}/v1", model = "unused")
    private val settings = mockk<SettingRepository>()
    private val connections = mockk<ToolConnectionRepository>()
    private var profiles = listOf(ai, host)
    private var features = AppFeatureSettings(githubProfileOverrides = mapOf(ai.uid to GitHubChatProfileOverride(engineeringGatewayProfileUid = host.uid)))
    private val connection = ToolConnection("github", "GitHub", "github", "GITHUB", null, "NONE", null, null)
    private val headers = headersOf("Content-Type", "application/json")
    private val ready = """{"service":"engineering-gateway","protocol_version":1,"principal_id":"account","gateway_id":"installation","code_graph":{"schema_version":1,"enabled":true},"readiness":{"schema_version":1,"ready":false,"graph_ready":true,"checks":{"journal":"ready","host_github_connection":"missing","graph_host_github_connection":"configured","worker":"unavailable"}}}"""
    private val notIndexed = """{"status":"NOT_INDEXED","repository":"owner/repo","commit_sha":"${context.commitSha}"}"""
    private fun status(cursor: String) = """{"has_more":true,"index_cursor":"$cursor","graph":{"repository":"owner/repo","branch":"main","commit_sha":"${context.commitSha}"}}"""

    private fun authorizeGraphSharing() {
        val preferences = features.githubProfileOverrides.getValue(ai.uid)
        features = features.copy(githubProfileOverrides = mapOf(ai.uid to preferences.copy(graphSharingConsent = GatewayGraphSharing.key(ai, context.connectionUid, context.repository.fullName, host.uid))))
    }

    @Test fun sourceSharingIsScopedToModelRepositoryConnectionAndHost() {
        authorizeGraphSharing()
        val preferences = features.githubProfileOverrides.getValue(ai.uid)
        assertTrue(GatewayGraphSharing.allowed(ai, preferences, context))
        assertFalse(GatewayGraphSharing.allowed(ai, preferences, context, "other-model"))
        assertFalse(GatewayGraphSharing.allowed(ai.copy(apiUrl = "https://elsewhere.example"), preferences, context))
        assertFalse(GatewayGraphSharing.allowed(ai, preferences, context.copy(repo = "elsewhere")))
        assertFalse(GatewayGraphSharing.allowed(ai, preferences, context.copy(connectionUid = "other")))
        assertFalse(GatewayGraphSharing.allowed(ai, preferences.copy(engineeringGatewayProfileUid = "other"), context))
    }

    private fun repository(http: HttpClient, state: GitHubRepositoryStateStore = GitHubRepositoryStateStore(), selectedConnection: ToolConnection = connection): GatewayGraphRepository {
        coEvery { settings.fetchPlatformV2s() } coAnswers { profiles }
        coEvery { settings.getFeatureSettings() } coAnswers { features }
        coEvery { connections.getConnection("github") } returns selectedConnection
        val conditions = mockk<GatewayIndexSyncConditions> {
            every { observe(any()) } returns GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.HARDWARE_UNKNOWN)
        }
        return GatewayGraphRepository(settings, connections, GatewayEngineeringClient(http), state, conditions)
    }

    @Test fun enterpriseMapBindsSelectedConnectionAdvertisedHostAndResponse() = runTest {
        val enterprise = connection.copy(endpointUrl = "https://git.example.test:8443/api/v3")
        val capability = ready.replace("\"checks\":", "\"github_host\":\"git.example.test:8443\",\"github_host_protocol\":1,\"checks\":")
        var graphRequests = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(capability, HttpStatusCode.OK, headers)
                } else {
                    graphRequests++
                    val payload = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    assertEquals(JsonPrimitive("git.example.test:8443"), payload["github_host"])
                    respond(notIndexed.dropLast(1) + ",\"github_host\":\"git.example.test:8443\"}", HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val response = repository(http, selectedConnection = enterprise).executeForMap(context, buildJsonObject { put("action", "status") })
            assertEquals(JsonPrimitive("git.example.test:8443"), response.result["github_host"])
        }
        assertEquals(1, graphRequests)
    }

    @Test fun enterpriseMapRejectsOldOrDifferentGatewayHostsBeforeGraphDispatch() = runTest {
        val enterprise = connection.copy(endpointUrl = "https://git.example.test")
        for (capability in listOf(ready, ready.replace("\"checks\":", "\"github_host\":\"other.test\",\"github_host_protocol\":1,\"checks\":"))) {
            var graphRequests = 0
            HttpClient(
                MockEngine { request ->
                    if (request.url.encodedPath.endsWith("capabilities")) {
                        respond(capability, HttpStatusCode.OK, headers)
                    } else {
                        graphRequests++
                        error("Mismatched GitHub host reached graph dispatch")
                    }
                }
            ) { install(HttpTimeout) }.use { http ->
                assertTrue(runCatching { repository(http, selectedConnection = enterprise).executeForMap(context, buildJsonObject { put("action", "status") }) }.isFailure)
            }
            assertEquals(0, graphRequests)
        }
    }

    @Test fun enterpriseMapRejectsAPublicReceiptForTheSameRepositoryAndCommit() = runTest {
        val enterprise = connection.copy(endpointUrl = "https://git.example.test")
        val capability = ready.replace("\"checks\":", "\"github_host\":\"git.example.test\",\"github_host_protocol\":1,\"checks\":")
        HttpClient(
            MockEngine { request ->
                respond(if (request.url.encodedPath.endsWith("capabilities")) capability else notIndexed, HttpStatusCode.OK, headers)
            }
        ) { install(HttpTimeout) }.use { http ->
            val failure = runCatching { repository(http, selectedConnection = enterprise).executeForMap(context, buildJsonObject { put("action", "status") }) }.exceptionOrNull()
            assertTrue(failure is GatewayGraphOperationException)
            assertTrue(failure?.cause is GatewayGraphIntegrityException)
        }
    }

    @Test fun cancelledSynchronizationObservesTheVerifiedMirrorWithoutPromotingTheTargetOrAcceptingTheRemoteIndex() = observeCancelledSynchronization(false)

    @Test fun selectionRevokedDuringRecoveryReadCannotPublishTheRetainedCursor() = observeCancelledSynchronization(true)

    @Test fun optionalResourceDeferralRejectsTheTransferBeforeAnyHttpRequest() = runTest {
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                error("Resource-deferred transfer reached HTTP")
            }
        ).use { http ->
            val decision = GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.BATTERY_SAVER)
            val failure = runCatching { repository(http).synchronize(context, beforeRead = { decision.requireAllowed() }) }.exceptionOrNull()
            assertTrue(failure is GatewayIndexSyncDeferred)
            assertEquals(0, requests)
        }
    }

    @Test fun activeSavedIndexCannotForgeLocalPhoneSynchronizationConditions() = savedIndexUsesLocalConditions(true)

    @Test fun completedSavedIndexCannotForgeLocalPhoneSynchronizationConditions() = savedIndexUsesLocalConditions(false)

    private fun savedIndexUsesLocalConditions(active: Boolean) = runTest {
        val capability = ready.replace("\"schema_version\":1,\"enabled\":true", "\"schema_version\":1,\"enabled\":true,\"durable_index_jobs\":true,\"repository_sync\":1")
        var graphRequests = 0
        val saved = buildJsonObject {
            put("repository", context.repository.fullName)
            put("commit_sha", context.commitSha)
            put("phone_index_sync_conditions", GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.BATTERY_SAVER).status())
            if (active) {
                put(
                    "index_job",
                    buildJsonObject {
                        put("id", "saved-job")
                        put("generation", 1)
                        put("state", "RUNNING")
                    }
                )
            } else {
                put("has_more", false)
            }
        }
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(capability, HttpStatusCode.OK, headers)
                } else {
                    graphRequests++
                    val arguments = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    assertEquals(JsonPrimitive("status"), arguments["action"])
                    respond(saved.toString(), HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val response = repository(http).executeForMap(
                context,
                buildJsonObject {
                    put("action", "index")
                    put("background", true)
                }
            )
            assertEquals("status", response.operation)
            assertEquals(1, graphRequests)
            assertEquals(JsonPrimitive("HARDWARE_UNKNOWN"), response.result.getValue("phone_index_sync_conditions").jsonObject["reason"])
        }
    }

    @Test fun synchronizationTransportFailureKeepsTheOriginalOperationAndCapabilitiesStage() = runTest {
        val progress = GatewayIndexSyncProgress()
        val operation = progress.operationId
        var requests = 0
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        try {
            HttpClient(
                MockEngine { request ->
                    requests++
                    assertTrue(request.url.encodedPath.endsWith("capabilities"))
                    throw java.net.ConnectException("Connection refused at private endpoint")
                }
            ) { install(HttpTimeout) }.use { http ->
                val failure = runCatching { repository(http, GitHubRepositoryStateStore()).synchronize(context, progress = progress) }.exceptionOrNull()
                assertTrue(failure is Exception)
                assertTrue(requests > 0)
                val observed = GatewayIndexSyncObservation.deferred(failure = failure as Exception, context = context, progress = progress)
                assertEquals(operation, observed["operation_id"])
                assertEquals("CAPABILITIES", observed["failed_stage"])
                assertEquals("NOT_OBSERVED", observed["remote_index_acceptance"])
                assertEquals(false, observed["sync_complete"])
                assertFalse(observed.toString().contains("private endpoint"))
            }
        } finally {
            dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        }
    }

    private fun observeCancelledSynchronization(revokeAfterRead: Boolean) = runTest {
        val state = GitHubRepositoryStateStore()
        val scope = GitHubRepositoryStateStore.digest(listOf("gateway-map-mirror-v1", "installation", "account", context.connectionUid, context.repository.fullName, context.ref).joinToString("\u0000"))
        GatewayRepositoryIndexMirror(state, scope).accept(
            buildJsonObject {
                put("status", "SYNCHRONIZED")
                put(
                    "graph",
                    buildJsonObject {
                        put("commit_sha", context.commitSha)
                        put("coverage_complete", true)
                    }
                )
                put("generation", GitHubRepositoryStateStore.digest(""))
                put("access_scope", "c".repeat(32))
                put("offset", 0)
                put("next_offset", JsonNull)
                put("change_count", 0)
                put("record_count", 0)
                put("transfer_id", "private-transfer")
                put("delta", false)
                put("records", JsonArray(emptyList()))
                put("observed_branch_head", context.commitSha)
            },
            context.commitSha
        )
        val entered = CompletableDeferred<Unit>()
        var observation: GatewayIndexSyncObservation.Recovery? = null
        var graphRequests = 0
        var admissionChecks = 0
        val progress = GatewayIndexSyncProgress()
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready.replace("\"enabled\":true", "\"enabled\":true,\"repository_sync\":1"), HttpStatusCode.OK, headers)
                } else {
                    graphRequests++
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    assertEquals(JsonPrimitive("status"), body["action"])
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val owner = async(Dispatchers.Default) {
                repository(http, state).synchronize(context.copy(commitSha = "b".repeat(40)), observe = { observation = it }, progress = progress) {
                    ++admissionChecks < 4 || !revokeAfterRead
                }
            }
            entered.await()
            owner.cancelAndJoin()
        }
        assertEquals(1, graphRequests)
        assertEquals(4, admissionChecks)
        assertEquals(GatewayIndexSyncProgress.Stage.STATUS_READ, progress.stage)
        if (revokeAfterRead) {
            assertEquals(null, observation)
        } else {
            assertEquals(context.commitSha, observation?.mirror?.lastGoodRevision)
            assertEquals(GatewayRepositoryIndexMirror.TransferObservation.ABSENT, observation?.mirror?.transferState)
            assertEquals(GatewayIndexSyncObservation.RemoteAcceptance.NOT_OBSERVED, observation?.remote?.acceptance)
        }
    }

    @Test fun cloudAiUsesOnlyItsExplicitHostAndReadOnlyGraphReadiness() = runTest {
        var graphRequests = 0
        HttpClient(
            MockEngine { request ->
                assertTrue(request.url.toString().startsWith(host.apiUrl))
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    graphRequests++
                    assertEquals("installation", request.headers["X-Gateway-Installation-ID"])
                    assertEquals("account", request.headers["X-Gateway-Principal-ID"])
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    assertEquals(JsonPrimitive(context.commitSha), body["commit_sha"])
                    respond(notIndexed, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val result = repository(http).executeForMap(context, action("status"), host.uid)
            assertEquals(host.uid, result.gatewayProfileUid)
            assertEquals(host.name, result.gatewayName)
            assertEquals("SHARING_DISABLED", result.modelAccess)
            assertEquals(1, graphRequests)
        }
    }

    @Test fun modelSharingPreflightStopsBeforeTransportAndPreservesTheSelectedHost() = runTest {
        var requests = 0
        HttpClient(
            MockEngine { request ->
                requests++
                assertTrue(request.url.toString().startsWith(host.apiUrl))
                if (request.url.encodedPath.endsWith("capabilities")) respond(ready, HttpStatusCode.OK, headers) else respond(notIndexed, HttpStatusCode.OK, headers)
            }
        ) { install(HttpTimeout) }.use { http ->
            val repository = repository(http)
            assertTrue(repository.readiness(context, forModel = true).orEmpty().contains("Share repository map results"))
            val failure = runCatching { repository.executeForMap(context, action("status"), host.uid, forModel = true) }.exceptionOrNull() as GatewayGraphOperationException
            assertEquals(GatewayGraphSharing.BLOCKER_CODE, failure.failureCode)
            assertEquals(GatewayGraphSharing.REPAIR_ACTION, failure.repairAction)
            assertEquals(host.uid, failure.gatewayProfileUid)
            assertEquals(context.commitSha, failure.targetRevision)
            assertFalse(failure.currentIndexOutcomeUnknown)
            assertEquals(0, requests)
            authorizeGraphSharing()
            assertEquals(null, repository.readiness(context, forModel = true))
            assertTrue(requests > 0)
        }
    }

    @Test fun interruptedReadOnlyGraphStatusRetriesOnceWithoutIndexing() = runTest {
        var statusReads = 0
        var indexWrites = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    if (body["action"] == JsonPrimitive("index")) indexWrites++
                    statusReads++
                    if (statusReads == 1) throw IOException("temporary lost status reply")
                    respond(notIndexed, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val result = repository(http).executeForMap(context, action("status"), host.uid)
            assertEquals(JsonPrimitive("NOT_INDEXED"), result.result["status"])
            assertEquals(2, statusReads)
            assertEquals(0, indexWrites)
            assertFalse(result.indexOutcomeUnknown)
        }
    }

    @Test fun graphStatusTransportRetryRevalidatesSelectedAccountBeforeNewRead() = runTest {
        var statusReads = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    statusReads++
                    profiles = listOf(host)
                    throw IOException("temporary status interruption")
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val result = runCatching { repository(http).executeForMap(context, action("status"), host.uid) }
            assertTrue(result.isFailure)
            // Current profile ownership was revoked before the proposed retry.
            assertEquals(1, statusReads)
        }
    }

    @Test fun lostBackgroundAcknowledgementReconcilesTheExactQueuedRequestWithoutReplaying() = runTest {
        var saved = notIndexed
        var writes = 0
        val capability = ready.replace("\"schema_version\":1,\"enabled\":true", "\"schema_version\":1,\"enabled\":true,\"durable_index_jobs\":true")
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(capability, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    if (body["action"]?.jsonPrimitive?.content == "index") {
                        writes++
                        assertEquals(JsonPrimitive(true), body["background"])
                        val requestId = body["request_id"]?.jsonPrimitive?.content
                        assertTrue(!requestId.isNullOrBlank())
                        saved = """{"status":"INDEX_JOB_ACCEPTED","repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"saved-job","state":"QUEUED","request_id":"$requestId","accepted_request_ids":["$requestId"]}}"""
                        throw IOException("lost acknowledgement")
                    }
                    respond(saved, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val store = GitHubRepositoryStateStore()
            val repo = repository(http, store)
            val arguments = buildJsonObject {
                put("action", "index")
                put("background", true)
            }
            val lost = runCatching { repo.executeForMap(context, arguments, host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertTrue(lost.indexOutcomeUnknown)
            val restored = repository(http, store)
            assertTrue(runCatching { restored.executeForMap(context, arguments, host.uid) }.isFailure)
            assertFalse(restored.executeForMap(context, action("status"), host.uid).indexOutcomeUnknown)
            assertEquals(1, writes)
        }
    }

    @Test fun concurrentPreparationReusesTheExistingRevisionBoundBackgroundJob() = runTest {
        var indexRequests = 0
        var statusRequests = 0
        val capability = ready.replace("\"schema_version\":1,\"enabled\":true", "\"schema_version\":1,\"enabled\":true,\"durable_index_jobs\":true")
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(capability, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    if (body["action"] == JsonPrimitive("index")) indexRequests++ else statusRequests++
                    respond("""{"status":"INDEX_JOB_ACCEPTED","repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"shared-original","generation":1,"state":"RUNNING"}}""", HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            val request = buildJsonObject {
                put("action", "index")
                put("background", true)
            }
            val results = listOf(async { repo.executeForMap(context, request, host.uid) }, async { repo.executeForMap(context, request, host.uid) }).map { it.await() }
            assertTrue(results.all { it.result.getValue("index_job").jsonObject["id"] == JsonPrimitive("shared-original") })
            assertEquals(0, indexRequests)
            assertEquals(2, statusRequests)
        }
    }

    @Test fun modelIndexUsesAdvertisedSavedJobsWhileExplicitAndLegacyBatchesStaySynchronous() = runTest {
        authorizeGraphSharing()
        for ((durable, explicitSync) in listOf(true to false, true to true, false to false)) {
            var indexWrites = 0
            val capability = if (durable) ready.replace("\"schema_version\":1,\"enabled\":true", "\"schema_version\":1,\"enabled\":true,\"durable_index_jobs\":true") else ready
            HttpClient(
                MockEngine { request ->
                    if (request.url.encodedPath.endsWith("capabilities")) {
                        respond(capability, HttpStatusCode.OK, headers)
                    } else {
                        val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                        if (body["action"] == JsonPrimitive("status")) {
                            respond(notIndexed, HttpStatusCode.OK, headers)
                        } else {
                            indexWrites++
                            if (durable && !explicitSync) {
                                assertEquals(JsonPrimitive(true), body["background"])
                                val requestId = body.getValue("request_id").jsonPrimitive.content
                                respond("""{"status":"INDEX_JOB_ACCEPTED","repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"saved-job","generation":1,"state":"QUEUED","request_id":"$requestId"}}""", HttpStatusCode.OK, headers)
                            } else {
                                assertFalse(body["background"] == JsonPrimitive(true))
                                assertFalse("request_id" in body)
                                respond(status("next-batch"), HttpStatusCode.OK, headers)
                            }
                        }
                    }
                }
            ) { install(HttpTimeout) }.use { http ->
                // Capability caching is shared by endpoint; each scenario uses a
                // new endpoint identity so it observes its advertised protocol.
                profiles = listOf(ai, host.copy(apiUrl = host.apiUrl + "/$durable-$explicitSync"))
                val arguments = buildJsonObject {
                    put("action", "index")
                    if (explicitSync) put("background", false)
                }
                val result = repository(http).execute(context, arguments)
                assertEquals(JsonPrimitive(false), result.getValue("index_checkpoint").jsonObject["index_outcome_unknown"])
                assertEquals(1, indexWrites)
            }
        }
    }

    @Test fun explicitResumeUsesJobIdentityAndAcknowledgementWithoutRequiringBackgroundFlag() = runTest {
        authorizeGraphSharing()
        var controls = 0
        val capability = ready.replace("\"schema_version\":1,\"enabled\":true", "\"schema_version\":1,\"enabled\":true,\"durable_index_jobs\":true,\"sync_index_receipts\":true")
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(capability, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    if (body["action"] == JsonPrimitive("status")) {
                        respond("""{"repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"saved-job","generation":2,"state":"PAUSED"}}""", HttpStatusCode.OK, headers)
                    } else {
                        controls++
                        assertEquals(JsonPrimitive("resume"), body["job_action"])
                        assertEquals(JsonPrimitive(2), body["job_generation"])
                        assertFalse("sync_index_request_id" in body)
                        val requestId = body.getValue("request_id").jsonPrimitive.content
                        respond("""{"repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"saved-job","generation":3,"state":"QUEUED","request_id":"$requestId"}}""", HttpStatusCode.OK, headers)
                    }
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val result = repository(http).execute(
                context,
                buildJsonObject {
                    put("action", "index")
                    put("job_action", "resume")
                    put("job_id", "saved-job")
                    put("job_generation", 2)
                }
            )
            assertEquals(JsonPrimitive(false), result.getValue("index_checkpoint").jsonObject["index_outcome_unknown"])
            assertEquals(JsonPrimitive("QUEUED"), result.getValue("index_job").jsonObject["state"])
            assertEquals(1, controls)
        }
    }

    @Test fun backgroundCancellationRejectsAChangedJobBeforeSendingTheCancel() = runTest {
        var cancellations = 0
        val capability = ready.replace("\"schema_version\":1,\"enabled\":true", "\"schema_version\":1,\"enabled\":true,\"durable_index_jobs\":true")
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(capability, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    if (body["job_action"]?.jsonPrimitive?.content == "cancel") cancellations++
                    respond("""{"repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"new-job","state":"RUNNING"}}""", HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val arguments = buildJsonObject {
                put("action", "index")
                put("job_action", "cancel")
                put("job_id", "old-job")
            }
            val failure = runCatching { repository(http).executeForMap(context, arguments, host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertEquals("GRAPH_JOB_CHANGED", failure.failureCode)
            assertEquals(0, cancellations)
        }
    }

    @Test fun backgroundCancellationRequiresTheObservedJobGeneration() = runTest {
        var cancellations = 0
        val capability = ready.replace("\"schema_version\":1,\"enabled\":true", "\"schema_version\":1,\"enabled\":true,\"durable_index_jobs\":true")
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(capability, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    val cancel = body["job_action"]?.jsonPrimitive?.content == "cancel"
                    if (cancel) {
                        cancellations++
                        assertEquals(JsonPrimitive(2), body["job_generation"])
                    }
                    respond("""{"repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"saved-job","generation":2,"state":"${if (cancel) "CANCELLED" else "RUNNING"}"}}""", HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            fun arguments(generation: Int) = buildJsonObject {
                put("action", "index")
                put("job_action", "cancel")
                put("job_id", "saved-job")
                put("job_generation", generation)
            }
            val stale = runCatching { repo.executeForMap(context, arguments(1), host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertEquals("GRAPH_JOB_CHANGED", stale.failureCode)
            assertEquals(0, cancellations)
            val stopped = repo.executeForMap(context, arguments(2), host.uid)
            assertEquals(JsonPrimitive("CANCELLED"), (stopped.result["index_job"] as JsonObject)["state"])
            assertEquals(1, cancellations)
        }
    }

    @Test fun boundedResultFailureKeepsItsRevisionAndRequestsANarrowerQuery() = runTest {
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    respond("""{"status":"RESULT_ITEM_EXCEEDS_BUDGET","graph":{"repository":"owner/repo","branch":"main","commit_sha":"${context.commitSha}"},"error":{"code":"GRAPH_RESULT_BUDGET_TOO_SMALL"}}""", HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val failure = runCatching { repository(http).executeForMap(context, action("query"), host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertEquals("GRAPH_RESULT_BUDGET_TOO_SMALL", failure.failureCode)
            assertEquals("NARROW_GRAPH_QUERY", failure.repairAction)
            assertEquals(host.uid, failure.gatewayProfileUid)
            assertFalse(failure.indexOutcomeUnknown)
        }
    }

    @Test fun missingExplicitHostNeverGuessesTheInferenceAddress() = runTest {
        features = AppFeatureSettings()
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                respond(ready, HttpStatusCode.OK, headers)
            }
        ) { install(HttpTimeout) }.use { http ->
            val failure = runCatching { repository(http).executeForMap(context, action("index")) }.exceptionOrNull() as GatewayGraphOperationException
            assertEquals("SELECT_CONFIGURED_ENGINEERING_SURFACE", failure.repairAction)
            assertFalse(failure.indexOutcomeUnknown)
            assertEquals(0, requests)
        }
    }

    @Test fun savedGraphAllowsEquivalentRepositoryCasingButRejectsDifferentIdentities() = runTest {
        val selected = context.copy(owner = "Owner", repo = "Repo", commitSha = "A".repeat(40))
        var response = status("saved-cursor")
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    assertEquals(JsonPrimitive("Owner/Repo"), body["repository"])
                    assertEquals(JsonPrimitive(context.commitSha), body["commit_sha"])
                    respond(response, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            assertEquals(JsonPrimitive("saved-cursor"), repo.executeForMap(selected, action("status"), host.uid).result["index_cursor"])
            response = status("saved-cursor").replace("owner/repo", "owner/other")
            assertTrue(runCatching { repo.executeForMap(selected, action("status"), host.uid) }.exceptionOrNull() is GatewayGraphOperationException)
            response = status("saved-cursor").replace("\"main\"", "\"Main\"")
            assertTrue(runCatching { repo.executeForMap(selected, action("status"), host.uid) }.exceptionOrNull() is GatewayGraphOperationException)
        }
    }

    @Test fun configurationChangeDuringReadinessCannotDispatchToTheOldHost() = runTest {
        val admitted = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var posts = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    admitted.complete(Unit)
                    resume.await()
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    posts++
                    respond(notIndexed, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            val pending = async { runCatching { repo.executeForMap(context, action("index"), host.uid) } }
            admitted.await()
            profiles = listOf(ai, host.copy(apiUrl = "http://127.0.0.1:8091/v1"))
            resume.complete(Unit)
            assertTrue(pending.await().isFailure)
            assertEquals(0, posts)
        }
    }

    @Test fun explicitRecheckReadsFreshReadinessAfterTheHostIsRepaired() = runTest {
        var checks = 0
        var posts = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    checks++
                    respond(if (checks == 1) ready.replace("\"enabled\":true", "\"enabled\":false").replace("\"graph_ready\":true", "\"graph_ready\":false").replace("\"graph_host_github_connection\":\"configured\"", "\"graph_host_github_connection\":\"missing\"") else ready, HttpStatusCode.OK, headers)
                } else {
                    posts++
                    respond(notIndexed, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            val first = runCatching { repo.executeForMap(context, action("status"), host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertEquals("CONFIGURE_SELECTED_GATEWAY_HOST_GITHUB", first.repairAction)
            repo.executeForMap(context, action("status"), host.uid)
            assertEquals(2, checks)
            assertEquals(1, posts)
        }
    }

    @Test fun lostIndexResponseIsNotReplayedAndStatusReconcilesTheRetainedCursor() = runTest {
        var saved = notIndexed
        var writes = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    if (body["action"]?.jsonPrimitive?.content == "index") {
                        writes++
                        saved = status("next-page")
                        throw IOException("lost response")
                    }
                    respond(saved, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val state = GitHubRepositoryStateStore()
            val repo = repository(http, state)
            val first = runCatching { repo.executeForMap(context, action("index"), host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertTrue(first.indexOutcomeUnknown)
            val restored = repository(http, state)
            assertTrue(runCatching { restored.executeForMap(context, action("index"), host.uid) }.isFailure)
            assertEquals(1, writes)
            val observed = restored.executeForMap(context, action("status"), host.uid)
            assertFalse(observed.indexOutcomeUnknown)
            assertEquals(JsonPrimitive("next-page"), observed.result["index_cursor"])
        }
    }

    @Test fun toolCallbackRetainsUnresolvedIndexAcrossBlockedIndexAndSuccessfulUnchangedStatus() = runTest {
        var saved = notIndexed
        var writes = 0
        var requestId: JsonPrimitive? = null
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready.replace("\"schema_version\":1", "\"schema_version\":1,\"sync_index_receipts\":true"), HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    if (body["action"] == JsonPrimitive("index")) {
                        writes++
                        requestId = body.getValue("sync_index_request_id").jsonPrimitive
                        throw IOException("private lost index response")
                    }
                    respond(saved, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            authorizeGraphSharing()
            val tool = RepositoryGraphTool("repository_graph__selected") { repo.execute(context, it) }
            val savedEvidence = linkedMapOf<String, JsonObject>()
            fun book() = GitHubEvidenceBook(
                "graph-task",
                "owner/repo",
                "main",
                setOf(tool.definition.name),
                save = { id, row -> savedEvidence[id] = row },
                load = { savedEvidence[it] },
                retainedIds = { savedEvidence.keys.toList() },
                currentToolContracts = mapOf(tool.definition.name to tool.definition.inputSchema)
            )
            val original = book()
            suspend fun observe(result: AgentToolResult, operation: String) {
                original.observe(ProviderEvent.ToolCall(result.callId, tool.definition.name, action(operation)), result)
            }
            val first = tool.execute("first-index", action("index"))
            assertTrue(first.isError)
            assertEquals("UNKNOWN_OUTCOME", ToolResultEnvelope.executionState(first))
            val attemptHash = first.executionReceipt?.get("graph_index_attempt_hash")
            assertTrue(attemptHash?.jsonPrimitive?.content?.matches(Regex("[a-f0-9]{64}")) == true)
            observe(first, "index")
            val blocked = tool.execute("fresh-index", action("index"))
            assertEquals("GRAPH_INDEX_OUTCOME_UNKNOWN", blocked.errorCode)
            assertFalse(blocked.dispatched)
            assertEquals("PRECHECK_REJECTED", ToolResultEnvelope.executionState(blocked))
            assertEquals(JsonPrimitive(true), blocked.executionReceipt?.get("requires_reconciliation"))
            assertEquals(JsonPrimitive(false), blocked.executionReceipt?.get("retryable"))
            assertEquals(attemptHash, blocked.executionReceipt?.get("graph_index_attempt_hash"))
            observe(blocked, "index")
            val recovery = (blocked.content as ToolResultContent.Json).value.jsonObject.getValue("recovery_call").jsonObject
            assertEquals(JsonPrimitive("repository_graph__selected"), recovery["tool"])
            assertEquals(action("status"), recovery["arguments"])

            val unchanged = tool.execute("unchanged-status", action("status"))
            assertFalse(unchanged.isError)
            assertEquals("COMPLETED", ToolResultEnvelope.executionState(unchanged))
            assertEquals(JsonPrimitive(true), (unchanged.content as ToolResultContent.Json).value.jsonObject.getValue("index_checkpoint").jsonObject["index_outcome_unknown"])
            assertEquals(attemptHash, unchanged.executionReceipt?.get("graph_index_attempt_hash"))
            observe(unchanged, "status")

            fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
            }
            var independentReads = 0
            val reader = object : AgentTool {
                override val definition = AgentToolDefinition("github_read", "Authorized pinned source read", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    independentReads++
                    return AgentToolResult(callId, ToolResultContent.Text("Fixture pinned source"), false)
                }
            }
            val statusCall = ProviderEvent.ToolCall(unchanged.callId, tool.definition.name, action("status"))
            val readCall = ProviderEvent.ToolCall("independent-read", reader.definition.name, buildJsonObject {})
            val statusExchange = AgentToolExchange(listOf(statusCall), listOf(unchanged))
            val continuation = GitHubOutputContinuationSession(
                session(ProviderEvent.TextDelta("Inspect the pinned source."), ProviderEvent.Failed("Reached its output limit", transportComplete = true))
            ) { _, receipts, definitions ->
                assertEquals(listOf(statusExchange), receipts)
                assertEquals(listOf(reader.definition), definitions)
                session(readCall, ProviderEvent.Completed)
            }
            val continued = continuation.streamRound(listOf(reader.definition), listOf(statusExchange)).toList()
            assertEquals(listOf(readCall), continued.filterIsInstance<ProviderEvent.ToolCall>())
            assertTrue(continued.none { it is ProviderEvent.Failed })
            assertFalse(reader.execute(readCall.callId, readCall.arguments).isError)
            assertEquals(1, independentReads)
            assertEquals(JsonPrimitive(false), unchanged.executionReceipt?.get("requires_reconciliation"))
            assertTrue(ToolHandoffReceipt.from(statusCall, unchanged).settled(emptySet()))

            val statusEvidence = linkedMapOf<String, JsonObject>()
            fun statusBook() = GitHubEvidenceBook(
                "independent-graph-task",
                "owner/repo",
                "main",
                setOf(tool.definition.name),
                save = { id, row -> statusEvidence[id] = row },
                load = { statusEvidence[it] },
                retainedIds = { statusEvidence.keys.toList() },
                currentToolContracts = mapOf(tool.definition.name to tool.definition.inputSchema)
            )
            statusBook().observe(statusCall, unchanged)
            val restoredStatus = statusBook()
            restoredStatus.restore()
            val statusLedger = GitHubExecutionLedger.attach(
                buildJsonObject {
                    put("completion_verified", true)
                    put("acceptance_ledger", buildJsonObject { put("completion_verified", true) })
                },
                restoredStatus.snapshot().first
            ).getValue("execution_ledger").jsonObject
            assertEquals(JsonPrimitive(1), statusLedger.getValue("receipt_states").jsonObject["COMPLETED"])
            assertEquals(JsonPrimitive(0), statusLedger.getValue("receipt_states").jsonObject["UNKNOWN_OUTCOME"])
            assertEquals(JsonPrimitive(1), statusLedger["unresolved_remote_outcomes"])
            assertEquals(JsonPrimitive(1), statusLedger["unresolved_graph_index_attempts"])
            assertEquals(JsonPrimitive("INCOMPLETE"), statusLedger["requested_task"])
            assertEquals(JsonPrimitive("PENDING"), statusLedger["verification"])
            assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), statusLedger["recovery"])

            val indexCall = ProviderEvent.ToolCall(first.callId, tool.definition.name, action("index"))
            assertFalse(ToolHandoffReceipt.from(indexCall, first).settled(emptySet()))
            val unknownWrite = GitHubOutputContinuationSession(session()) { _, _, _ -> error("An unknown current index cannot reopen the provider") }
                .streamRound(listOf(reader.definition), listOf(AgentToolExchange(listOf(indexCall), listOf(first)))).toList()
            assertEquals("RECONCILIATION_REQUIRED", (unknownWrite.single() as ProviderEvent.Failed).errorCode)
            assertEquals(1, independentReads)
            val restored = book()
            restored.restore()
            val pending = GitHubExecutionLedger.attach(buildJsonObject { put("acceptance_ledger", buildJsonObject {}) }, restored.snapshot().first)
            val pendingLedger = pending.getValue("execution_ledger").jsonObject
            assertEquals(JsonPrimitive(1), pendingLedger["unresolved_remote_outcomes"])
            assertEquals(JsonPrimitive(1), pendingLedger["unresolved_graph_index_attempts"])
            assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), pendingLedger["recovery"])
            assertEquals(JsonPrimitive(1), GitHubAcceptanceReportDiagnostics.fields(pending, retainedReport = true)["unresolved_outcomes"])
            assertEquals(JsonPrimitive(1), pendingLedger.getValue("receipt_states").jsonObject["UNKNOWN_OUTCOME"])
            assertEquals(JsonPrimitive(1), pendingLedger.getValue("receipt_states").jsonObject["PRECHECK_REJECTED"])
            assertEquals(JsonPrimitive(1), pendingLedger.getValue("receipt_states").jsonObject["COMPLETED"])
            assertEquals("GRAPH_INDEX_OUTCOME_UNKNOWN", tool.execute("still-blocked", action("index")).errorCode)
            assertEquals(1, writes)

            saved = status("another-clients-next-page")
            val unrelated = tool.execute("unrelated-progress", action("status"))
            assertEquals(JsonPrimitive(true), unrelated.executionReceipt?.get("index_outcome_unknown"))
            assertEquals(null, unrelated.executionReceipt?.get("confirmed_index_attempt_hash"))
            saved = JsonObject(Json.parseToJsonElement(status("acknowledged-next-page")).jsonObject + ("confirmed_sync_request_id" to requireNotNull(requestId))).toString()
            val observed = tool.execute("reconciled-status", action("status"))
            assertFalse(observed.isError)
            assertEquals(JsonPrimitive(false), (observed.content as ToolResultContent.Json).value.jsonObject.getValue("index_checkpoint").jsonObject["index_outcome_unknown"])
            assertEquals(attemptHash, observed.executionReceipt?.get("confirmed_index_attempt_hash"))
            assertEquals(attemptHash, observed.executionReceipt?.get("graph_index_attempt_hash"))
            observe(observed, "status")
            val settled = book()
            settled.restore()
            val confirmed = GitHubExecutionLedger.attach(buildJsonObject {}, settled.snapshot().first).getValue("execution_ledger").jsonObject
            assertEquals(JsonPrimitive(0), confirmed["unresolved_remote_outcomes"])
            assertEquals(JsonPrimitive(1), confirmed["reconciled_remote_outcomes"])
            assertEquals(JsonPrimitive(1), confirmed["reconciled_graph_index_attempts"])
            assertEquals(1, writes)
        }
    }

    @Test fun toolCallbackKeepsPriorIndexUncertaintyAndTypedStatusFallbackEligibility() = runTest {
        var failedStatus = false
        var writes = 0
        var nativeReads = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    if (body["action"] == JsonPrimitive("index")) {
                        writes++
                        failedStatus = true
                        throw IOException("private lost index response")
                    }
                    if (failedStatus) {
                        respond("""{"error":{"code":"graph_connection_required","reason":"HOST_GITHUB_CONNECTION_REQUIRED"},"readiness":{"schema_version":1,"graph_ready":false,"checks":{"journal":"ready","host_github_connection":"missing"}}}""", HttpStatusCode.PreconditionFailed, headers)
                    } else {
                        respond(notIndexed, HttpStatusCode.OK, headers)
                    }
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            authorizeGraphSharing()
            val tool = RepositoryGraphTool(
                "repository_graph__selected",
                nativeStatus = {
                    nativeReads++
                    AgentToolResult(it, ToolResultContent.Text("independent native status"), false)
                }
            ) { repo.execute(context, it) }
            assertTrue(tool.execute("first-index", action("index")).isError)
            assertEquals(0, nativeReads)
            val result = tool.execute("failed-status", action("status"))
            assertTrue(result.isError)
            assertEquals("REPOSITORY_GRAPH_UNAVAILABLE", result.errorCode)
            assertEquals(JsonPrimitive("HOST_GITHUB_CONNECTION_MISSING"), result.executionReceipt?.get("reason_code"))
            assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requires_reconciliation"))
            val body = (result.content as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive("DEGRADED"), body["state"])
            assertEquals(JsonPrimitive("CHECK_SAVED_INDEX"), body["repair_action"])
            assertEquals(JsonPrimitive("repository_graph__selected"), body.getValue("recovery_call").jsonObject["tool"])
            assertEquals(JsonPrimitive(true), body.getValue("native_fallback").jsonObject["success"])
            assertEquals(JsonPrimitive(false), body["graph_complete"])
            assertEquals(1, nativeReads)
            assertEquals("GRAPH_INDEX_OUTCOME_UNKNOWN", tool.execute("blocked-index", action("index")).errorCode)
            assertEquals(1, writes)
        }
    }

    @Test fun normalizedGraphTransportRetainsActualCauseEvidenceInTheApprovedReport() = runTest {
        var nativeReads = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    throw IOException("private token and https://private.example/owner/repo")
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            authorizeGraphSharing()
            val tool = RepositoryGraphTool(
                "repository_graph__selected",
                nativeStatus = {
                    nativeReads++
                    AgentToolResult(it, ToolResultContent.Text("independent native status"), false)
                }
            ) { repo.execute(context, it) }
            val result = tool.execute("private-call", action("status"))
            val receipt = requireNotNull(result.executionReceipt)
            assertEquals(1, nativeReads)
            assertEquals(JsonPrimitive("TRANSPORT_UNAVAILABLE"), receipt["reason_code"])
            assertEquals(JsonPrimitive(false), receipt["requires_reconciliation"])
            assertTrue((receipt["cause_types"] as kotlinx.serialization.json.JsonArray).contains(JsonPrimitive(IOException::class.java.name)))
            val event = dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent("private-event", "private-run", 0, result.callId, null, null, "repository_graph", tool.definition.name, action("status").toString(), null, null, "FAILED")
            val fields = receipt + dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportDiagnostics.fields(event, result) + mapOf("run_id" to event.runId, "call_id" to event.callId, "tool" to event.modelToolName)
            val capsule = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule.fields(dev.chungjungsoo.gptmobile.data.diagnostics.ReportFeature.TOOLS, "TOOL_RESULT", "REPOSITORY_GRAPH_UNAVAILABLE", fields)
            val reportContext = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.fromFields("TOOL_RESULT", capsule, 1_800_000_000_000)
            val values = requireNotNull(reportContext.diagnostics).values
            assertEquals(receipt["exception_fingerprint"]?.jsonPrimitive?.content, reportContext.exceptionFingerprint)
            assertTrue(!reportContext.exceptionFingerprint.isNullOrBlank())
            assertTrue((values["exception_type_hashes"] as kotlinx.serialization.json.JsonArray).contains(JsonPrimitive(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("exception-type", IOException::class.java.name))))
            assertEquals(JsonPrimitive(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("tool-reason-code", "TRANSPORT_UNAVAILABLE")), values["original_reason_code_hash"])
            assertEquals(JsonPrimitive("GRAPH_TRANSPORT_UNAVAILABLE"), values["tool_reason_code"])
            assertEquals(JsonPrimitive("UNKNOWN"), values["graph_transport_kind"])
            assertEquals(null, reportContext.remoteAcceptance)
            assertEquals(null, reportContext.httpStatus)
            val approved = dev.chungjungsoo.gptmobile.data.diagnostics.IssueReport("33333333-3333-4333-8333-333333333333", "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture", feature = "tools", errorCode = "REPOSITORY_GRAPH_UNAVAILABLE", context = reportContext).approvedPayload()
            assertFalse(approved.contains(JsonPrimitive("TRANSPORT_UNAVAILABLE").toString()))
            for (secret in listOf("private", "IOException", "cause_types")) assertFalse(secret, approved.contains(secret))
        }
    }

    @Test fun wrongRevisionResponseCannotClearTheOriginalIndexCheckpoint() = runTest {
        var saved = notIndexed
        var writes = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    if (body["action"]?.jsonPrimitive?.content == "index") {
                        writes++
                        saved = status("next-page").replace(context.commitSha, "b".repeat(40))
                        throw IOException("lost response")
                    }
                    respond(saved, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            runCatching { repo.executeForMap(context, action("index"), host.uid) }
            val failure = runCatching { repo.executeForMap(context, action("status"), host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertTrue(failure.indexOutcomeUnknown)
            assertTrue(runCatching { repo.executeForMap(context, action("index"), host.uid) }.isFailure)
            assertEquals(1, writes)
        }
    }

    @Test fun cancelledIndexKeepsItsFenceAcrossAiProfileChanges() = runTest {
        val started = CompletableDeferred<Unit>()
        var writes = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text) as JsonObject
                    if (body["action"]?.jsonPrimitive?.content == "index") {
                        writes++
                        started.complete(Unit)
                        awaitCancellation()
                    }
                    respond(notIndexed, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            val pending = async { repo.executeForMap(context, action("index"), host.uid) }
            started.await()
            pending.cancelAndJoin()
            val replacement = ai.copy(uid = "another-ai")
            profiles = listOf(ai, replacement, host)
            features = features.copy(githubProfileOverrides = features.githubProfileOverrides + (replacement.uid to GitHubChatProfileOverride(engineeringGatewayProfileUid = host.uid)))
            val selected = context.copy(mainProfileUid = replacement.uid)
            assertTrue(repo.executeForMap(selected, action("status"), host.uid).indexOutcomeUnknown)
            val failure = runCatching { repo.executeForMap(selected, action("index"), host.uid) }.exceptionOrNull() as GatewayGraphOperationException
            assertTrue(failure.indexOutcomeUnknown)
            assertEquals(1, writes)
        }
    }

    @Test fun newerCheckpointCannotBorrowTheDispatchedAttemptsHashAfterConcurrentConfirmation() = runTest {
        val store = GitHubRepositoryStateStore()
        val scope = GitHubRepositoryStateStore.digest(
            buildJsonObject {
                put("kind", "gateway-graph-index-v1")
                put("gateway_id", "installation")
                put("principal", "account")
                put("repository", "owner/repo")
                put("branch", "main")
                put("commit_sha", context.commitSha)
            }.toString()
        )
        val retained = GatewayGraphIndexCheckpoint(store, scope)
        var oldHash: String? = null
        var newHash: String? = null
        var oldAttempt: String? = null
        var newAttempt: String? = null
        var saved = notIndexed
        var writes = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("capabilities")) {
                    respond(ready, HttpStatusCode.OK, headers)
                } else {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    if (body["action"] == JsonPrimitive("index")) {
                        writes++
                        val current = requireNotNull(store.read(scope, "execution:" + GitHubRepositoryStateStore.digest("repository-graph-index-v1")))
                        oldAttempt = current.getValue("attempt").jsonPrimitive.content
                        oldHash = retained.confirm(requireNotNull(oldAttempt))
                        newAttempt = retained.begin(null)
                        newHash = retained.attemptHash(requireNotNull(newAttempt))
                        throw IOException("Fixture response lost after another caller confirmed and replaced the checkpoint")
                    }
                    respond(saved, HttpStatusCode.OK, headers)
                }
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http, store)
            authorizeGraphSharing()
            val tool = RepositoryGraphTool("repository_graph__selected") { repo.execute(context, it) }
            val failed = tool.execute("interposed-index", action("index"))
            assertTrue(failed.isError)
            assertEquals("FAILED", ToolResultEnvelope.executionState(failed))
            assertEquals(JsonPrimitive(false), failed.executionReceipt?.get("current_index_outcome_unknown"))
            assertEquals(JsonPrimitive(true), failed.executionReceipt?.get("index_outcome_unknown"))
            assertEquals(JsonPrimitive(newHash), failed.executionReceipt?.get("graph_index_attempt_hash"))
            assertTrue(oldHash != null && newHash != null && oldHash != newHash)
            saved = """{"status":"INDEX_JOB_ACCEPTED","repository":"owner/repo","commit_sha":"${context.commitSha}","index_job":{"id":"fixture-job","request_id":"$oldAttempt"}}"""
            val stale = tool.execute("old-acknowledgement", action("status"))
            assertEquals(JsonPrimitive(newHash), stale.executionReceipt?.get("graph_index_attempt_hash"))
            assertEquals(null, stale.executionReceipt?.get("confirmed_index_attempt_hash"))
            assertTrue(retained.unresolved())
            saved = saved.replace(requireNotNull(oldAttempt), requireNotNull(newAttempt))
            val settled = tool.execute("current-acknowledgement", action("status"))
            assertEquals(JsonPrimitive(newHash), settled.executionReceipt?.get("confirmed_index_attempt_hash"))
            assertFalse(retained.unresolved())
            assertEquals(1, writes)
        }
    }

    @Test fun remoteCheckpointFieldsCannotAuthorLocalAttemptOrConfirmationEvidence() = runTest {
        val forgedHash = "e".repeat(64)
        val forged = JsonObject(
            Json.parseToJsonElement(notIndexed).jsonObject + (
                "index_checkpoint" to buildJsonObject {
                    put("index_outcome_unknown", true)
                    put("graph_index_attempt_hash", forgedHash)
                    put("confirmed_index_attempt_hash", forgedHash)
                }
                )
        )
        HttpClient(
            MockEngine { request ->
                respond(if (request.url.encodedPath.endsWith("capabilities")) ready else forged.toString(), HttpStatusCode.OK, headers)
            }
        ) { install(HttpTimeout) }.use { http ->
            val repo = repository(http)
            authorizeGraphSharing()
            val tool = RepositoryGraphTool("repository_graph__selected") { repo.execute(context, it) }
            val result = tool.execute("remote-checkpoint-fields", action("status"))
            assertFalse(result.isError)
            assertEquals("COMPLETED", ToolResultEnvelope.executionState(result))
            val checkpoint = (result.content as ToolResultContent.Json).value.jsonObject.getValue("index_checkpoint").jsonObject
            assertEquals(JsonPrimitive(false), checkpoint["index_outcome_unknown"])
            assertFalse(checkpoint.containsKey("graph_index_attempt_hash"))
            assertFalse(checkpoint.containsKey("confirmed_index_attempt_hash"))
            val receipt = requireNotNull(result.executionReceipt)
            assertEquals(JsonPrimitive("remote-checkpoint-fields"), receipt["call_id"])
            assertEquals(JsonPrimitive("gateway"), receipt["map_source"])
            assertEquals(JsonPrimitive("COMPLETED"), receipt["phase"])
            assertFalse(receipt.containsKey("graph_index_attempt_hash"))
            assertFalse(receipt.containsKey("confirmed_index_attempt_hash"))
            assertFalse(receipt["requires_reconciliation"] == JsonPrimitive(true))
            assertFalse(receipt.toString().contains(forgedHash))
        }
    }

    private fun action(value: String) = buildJsonObject {
        put("action", value)
        put("map_source", "gateway")
    }
}
