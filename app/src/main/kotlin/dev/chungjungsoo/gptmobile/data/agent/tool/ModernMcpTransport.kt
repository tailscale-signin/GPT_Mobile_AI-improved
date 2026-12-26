package dev.chungjungsoo.gptmobile.data.agent.tool

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.utils.io.readUTF8Line
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ElicitRequest
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** MCP 2026-07-28: per-request metadata, request-scoped SSE and bounded MRTR. No session replay. */
internal class ModernMcpTransport(private val http: HttpClient, private val interactions: McpInteractions? = null, private val tasks: dev.chungjungsoo.gptmobile.data.workspace.RemoteTaskStore? = null, private val nowMs: () -> Long = System::currentTimeMillis) {
    private val safeHttp = http.config {
        followRedirects = false
        expectSuccess = false
        install(McpDiscoveryRequestBudget)
    }
    private val json = Json { ignoreUnknownKeys = true }
    private data class Endpoint(val identity: String, val discovery: JsonObject?, val checkedAt: Long)
    private val endpoints = ConcurrentHashMap<String, Endpoint>()
    private val endpointDiscoveryCache = ConcurrentHashMap<String, Endpoint>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val taskLocks = Array(64) { Mutex() }
    private data class Catalog(val revision: String?, val definitions: Map<String, JsonObject>)
    private val schemas = ConcurrentHashMap<String, Catalog>()
    private val catalogueMutation = Any()
    private val catalogueRevisions = ConcurrentHashMap<String, Long>()
    internal var onToolsChanged: suspend (McpConnectionConfig) -> Unit = {}
    internal fun declarations(uid: String, revision: String?) = schemas[uid]?.takeIf { it.revision == revision }?.definitions.orEmpty()

    internal fun inventoryVersion(uid: String): String? {
        val info = endpoints[uid]?.discovery?.get("serverInfo") as? JsonObject ?: return null
        val version = (info["version"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        return dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(version)
    }
    private data class RpcResponse(val result: JsonObject, val httpStatus: Int)

    private fun identity(config: McpConnectionConfig): String = dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(
        buildJsonObject {
            put("endpoint", config.endpointUrl)
            put("networkEpoch", dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch)
            put("authorization", config.authorizationHeader)
            put("googleApiKey", config.googleApiKey)
            put("allowCleartext", config.allowCleartext)
            // Negative protocol decisions are scoped to the durable saved
            // configuration. A settings repair must not inherit a legacy or
            // malformed-endpoint decision from the previous revision.
            put("configurationRevision", config.configurationRevision?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: "unobserved")
        }
    )

    suspend fun supports(config: McpConnectionConfig, refresh: Boolean = false): Boolean = locks.getOrPut(config.connectionUid) { Mutex() }.withLock {
        val identity = identity(config)
        val now = nowMs()
        if (endpoints[config.connectionUid]?.identity?.let { it != identity } == true) schemas.remove(config.connectionUid)
        endpoints[config.connectionUid]?.takeIf { endpoint ->
            val ttl = if (endpoint.discovery == null) LEGACY_DECISION_CACHE_MS else DISCOVERY_CACHE_MS
            !refresh && endpoint.identity == identity && now - endpoint.checkedAt < ttl
        }?.let {
            return@withLock it.discovery != null
        }
        endpointDiscoveryCache[identity]?.takeIf { shared ->
            val ttl = if (shared.discovery == null) LEGACY_DECISION_CACHE_MS else DISCOVERY_CACHE_MS
            !refresh && now - shared.checkedAt < ttl
        }?.let { shared ->
            endpoints[config.connectionUid] = shared
            return@withLock shared.discovery != null
        }
        // Explicit recovery may try once without deleting the last real observation.
        // A policy change in SendingRequest must leave that observation intact.
        if (!refresh) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.requireAvailable(config.endpointUrl)
        val endpointHost = URI(config.endpointUrl).host
        val connectivity = dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared
        val lease = connectivity.acquire(endpointHost) ?: error("DNS_RECOVERY: MCP discovery is waiting for the single connectivity probe; retryAfterMs=${connectivity.recoveryDelayMillis(endpointHost)}.")
        val discovered = try {
            val response = rpcWithStatus(config, "server/discover", JsonObject(emptyMap()))
            val discovery = response.result
            val connectionHash = java.security.MessageDigest.getInstance("SHA-256").digest(config.connectionUid.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("MCP", "DISCOVERY_RESPONSE_SHAPE · connectionHash=$connectionHash · httpStatus=${response.httpStatus} · ${mcpDiscoveryResponseShape(discovery)}")
            val versions = discoveryVersions(discovery["supportedVersions"], "supportedVersions", response.httpStatus)
            when {
                VERSION in versions -> {
                    if (discovery["capabilities"] !is JsonObject) {
                        throw McpProtocolConfigurationException("MCP_DISCOVERY_SCHEMA_INVALID", "MCP discovery must provide a capabilities object. Correct the modern server or bridge response; legacy initialization was not attempted.", response.httpStatus, "CAPABILITIES_OBJECT_REQUIRED", "capabilities")
                    }
                    val resultType = discovery["resultType"]
                    if (resultType != null && (resultType !is JsonPrimitive || !resultType.isString || resultType.content != "complete")) {
                        throw McpProtocolConfigurationException("MCP_DISCOVERY_SCHEMA_INVALID", "MCP discovery must be a complete result. Correct the modern server or bridge response; legacy initialization was not attempted.", response.httpStatus, "DISCOVERY_COMPLETE_REQUIRED", "resultType")
                    }
                    discovery
                }
                versions.any { it in LEGACY_VERSIONS } -> null
                else -> throw McpProtocolConfigurationException("MCP_PROTOCOL_VERSION_UNSUPPORTED", "The server advertises no protocol version supported by this app. Update the MCP server or app, then reconnect.", response.httpStatus, "SUPPORTED_PROTOCOL_REQUIRED", "supportedVersions")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ModernMcpError) {
            when {
                error.code == -32022 && error.status !in setOf(401, 403, 429) && !error.quotaFailure -> {
                    if (error.requestedVersion != VERSION) {
                        throw McpProtocolConfigurationException("MCP_DISCOVERY_SCHEMA_INVALID", "The version-negotiation error must identify the requested protocol version. Update the MCP server or bridge response.", error.status, "REQUESTED_PROTOCOL_MATCH_REQUIRED", "error.data.requested")
                    }
                    val versions = discoveryVersions(error.supportedVersions, "error.data.supported", error.status)
                    if (versions.none { it in LEGACY_VERSIONS } || VERSION in versions) {
                        throw McpProtocolConfigurationException("MCP_PROTOCOL_VERSION_UNSUPPORTED", "The server rejected the requested MCP protocol version without a usable alternative. Update its protocol configuration, then reconnect.", error.status, "LEGACY_PROTOCOL_ALTERNATIVE_REQUIRED", "error.data.supported")
                    }
                    // An advertised legacy revision selects the SDK initialize handshake.
                    // It is not an unchanged replay of the rejected modern request.
                    null
                }
                !error.quotaFailure && ((error.status == 400 && error.code !in MODERN_VALIDATION_ERRORS) || (error.code == -32601 && error.status == 200)) -> {
                    // 2026-07-28 Streamable HTTP compatibility: non-modern HTTP 400
                    // (including legacy -32000 session-required errors) selects initialize.
                    // This era decision is cached; no tools/call is ever replayed here.
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("MCP", "DISCOVERY_NEGOTIATION · status=${error.status} · outcome=legacy_initialization_required · connection=${config.connectionUid}")
                    null
                }
                error.status !in setOf(401, 403, 408, 429) && (error.status in 400..499 || error.code in MODERN_VALIDATION_ERRORS) && !error.quotaFailure -> {
                    val (rule, field) = when (error.code) {
                        -32601 -> "DISCOVERY_METHOD_SUPPORTED_REQUIRED" to "server_discover"
                        -32020 -> "REQUEST_METADATA_ACCEPTANCE_REQUIRED" to "request_metadata"
                        -32021 -> "CLIENT_CAPABILITY_REQUIRED" to "client_capabilities"
                        -32602 -> "REQUEST_PARAMETERS_ACCEPTANCE_REQUIRED" to "params"
                        -32700 -> "REQUEST_JSON_ACCEPTANCE_REQUIRED" to "request"
                        else -> if (error.status == 404) "ENDPOINT_ROUTE_REQUIRED" to "endpoint" else "DISCOVERY_REQUEST_ACCEPTANCE_REQUIRED" to "server_discover"
                    }
                    throw McpProtocolConfigurationException("MCP_DISCOVERY_CONFIGURATION", error.message.orEmpty(), error.status, rule, field, error.code?.takeIf { it in MCP_DECLARED_RPC_CODES })
                }
                else -> throw error
            }
        } catch (error: Exception) {
            error.metadataBudgetFailure()?.let { throw it }
            if (error !is McpProtocolConfigurationException) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.recordFailure(config.endpointUrl, error)
            // Transport failure says nothing about protocol support. Never open a second
            // legacy connection to a host that did not answer discovery.
            throw error
        } finally {
            connectivity.release(lease)
        }
        if (endpoints.size >= 64) {
            endpoints.keys.firstOrNull()?.let {
                endpoints.remove(it)
                schemas.remove(it)
                locks.remove(it)
            }
        }
        if (endpointDiscoveryCache.size >= 64) endpointDiscoveryCache.keys.firstOrNull()?.let(endpointDiscoveryCache::remove)
        val endpoint = Endpoint(identity, discovered, now)
        endpoints[config.connectionUid] = endpoint
        endpointDiscoveryCache[identity] = endpoint
        discovered != null
    }

    fun close(uid: String) {
        synchronized(catalogueMutation) {
            catalogueRevisions.compute(uid) { _, previous -> (previous ?: 0L) + 1 }
            endpoints.remove(uid)?.let { endpointDiscoveryCache.remove(it.identity, it) }
            schemas.remove(uid)
        }
    }
    fun closeAll() {
        synchronized(catalogueMutation) {
            (catalogueRevisions.keys + endpoints.keys + schemas.keys).forEach { uid -> catalogueRevisions.compute(uid) { _, previous -> (previous ?: 0L) + 1 } }
            endpoints.clear()
            schemas.clear()
            endpointDiscoveryCache.clear()
        }
    }
    private fun supportsTasks(uid: String) = ((endpoints[uid]?.discovery?.get("capabilities") as? JsonObject)?.get("extensions") as? JsonObject)?.containsKey("io.modelcontextprotocol/tasks") == true
    fun capabilities(uid: String): Set<String> = (endpoints[uid]?.discovery?.get("capabilities") as? JsonObject)?.keys.orEmpty()

    suspend fun listTools(config: McpConnectionConfig): List<Tool> {
        val revision = catalogueRevisions[config.connectionUid] ?: 0L
        val entries = try {
            withMcpConnectivityLease(config) { pages(config, "tools/list", "tools") }
        } catch (error: ModernMcpError) {
            val deterministicConfigurationFailure =
                !error.quotaFailure && (error.status in setOf(400, 404) || error.code in MODERN_VALIDATION_ERRORS)
            if (!deterministicConfigurationFailure) throw error
            val (rule, field) = if (error.status == 404) {
                "CATALOG_ROUTE_REQUIRED" to "endpoint"
            } else {
                "CATALOG_REQUEST_ACCEPTANCE_REQUIRED" to "tools_list"
            }
            throw McpProtocolConfigurationException(
                "MCP_CATALOG_CONFIGURATION",
                "The MCP endpoint rejected tools/list. Check the endpoint path, bridge protocol, and catalogue configuration, then reconnect.",
                error.status,
                rule,
                field
            )
        }
        val definitions = entries.distinct().map { element ->
            val definition = element as? JsonObject
                ?: throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "An MCP tool definition is not an object. Correct the server's tools/list response.")
            val schema = definition["inputSchema"] as? JsonObject
                ?: throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "An MCP tool definition omitted its inputSchema object. Correct the server's tools/list response.")
            if (runCatching { mirroredHeaders(schema, null) }.isFailure) {
                throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "An MCP tool has an invalid HTTP header schema. Correct its x-mcp-header annotations.")
            }
            definition
        }
        val tools = try {
            definitions.map { json.decodeFromJsonElement<Tool>(it) }
        } catch (failure: IllegalArgumentException) {
            throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "The MCP catalogue contains invalid tool definitions. Correct the server's tools/list response.")
        }
        try {
            validateMcpCatalogue(tools)
        } catch (failure: IllegalArgumentException) {
            throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", failure.message.orEmpty() + " Correct the server's tools/list response.")
        }
        synchronized(catalogueMutation) {
            if (revision != (catalogueRevisions[config.connectionUid] ?: 0L)) throw McpCatalogInvalidatedException()
            schemas[config.connectionUid] = Catalog(config.configurationRevision, definitions.associateBy { it.getValue("name").jsonPrimitive.content })
        }
        return tools
    }

    suspend fun callTool(config: McpConnectionConfig, name: String, arguments: JsonObject, callId: String? = null, metadata: JsonObject? = null, beforeDispatch: (suspend () -> Unit)? = null): CallToolResult {
        val revision = catalogueRevisions[config.connectionUid] ?: 0L
        if (name !in declarations(config.connectionUid, config.configurationRevision)) listTools(config)
        val declaration = declarations(config.connectionUid, config.configurationRevision)[name]
        val schema = requireNotNull(declaration?.get("inputSchema") as? JsonObject) { "Tool was removed or has an invalid HTTP header schema. Refresh the connection." }
        fun requireCurrentContract() = synchronized(catalogueMutation) {
            if (revision != (catalogueRevisions[config.connectionUid] ?: 0L) || declarations(config.connectionUid, config.configurationRevision)[name] != declaration) {
                throw McpLocalToolRejection("MCP_SCHEMA_CHANGED", "The tool catalogue changed before dispatch. Prepare a new call using its current schema.")
            }
        }
        val admittedDispatch: suspend () -> Unit = {
            requireCurrentContract()
            beforeDispatch?.invoke()
            requireCurrentContract()
        }
        val result = request(
            config,
            "tools/call",
            buildJsonObject {
                put("name", name)
                put("arguments", arguments)
                metadata?.let { put("_meta", it) }
            },
            mirroredHeaders(schema, arguments),
            admittedDispatch
        )
        if ((result["resultType"] as? JsonPrimitive)?.content == "task") {
            check(tasks != null && supportsTasks(config.connectionUid)) { "Server returned an unadvertised task." }
            var task = requireNotNull(result["task"] as? JsonObject)
            var record = tasks.save(config, task, callId)
            repeat(120) {
                record = refreshTask(config, record)
                task = json.decodeFromString<dev.chungjungsoo.gptmobile.data.workspace.RemoteTaskHandle>(record.payload).task
                when (task["status"]?.jsonPrimitive?.content) {
                    "completed" -> return json.decodeFromJsonElement(requireNotNull(task["result"]))
                    "failed", "cancelled" -> error("Remote task ${task["status"]}. Inspect it in Workspaces; the original action was not replayed.")
                    "input_required" -> error("Remote task is waiting for input. Open Workspaces to continue the saved task.")
                }
                kotlinx.coroutines.delay((task["pollIntervalMs"] as? JsonPrimitive)?.content?.toLongOrNull()?.coerceIn(1000, 300_000) ?: 2000)
            }
            error("Remote task is still running. Its handle is saved in Workspaces.")
        }
        return json.decodeFromJsonElement(result)
    }

    suspend fun refreshTask(config: McpConnectionConfig, record: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord, cancel: Boolean = false, answerInputs: Boolean = false): dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord = taskLocks[(record.id.hashCode() and Int.MAX_VALUE) % taskLocks.size].withLock {
        val store = requireNotNull(tasks)
        val handle = json.decodeFromString<dev.chungjungsoo.gptmobile.data.workspace.RemoteTaskHandle>((store.latest(record.id) ?: record).payload)
        check(handle.identity == dev.chungjungsoo.gptmobile.data.workspace.RemoteTaskStore.identity(config)) { "Connection credentials or endpoint changed. Task recovery requires its original connection." }
        val id = handle.task.getValue("taskId")
        if (cancel && !handle.cancellationRequested && handle.task["status"]?.jsonPrimitive?.content !in setOf("completed", "failed", "cancelled")) {
            val pending = store.save(config, handle.task, null, handle.answered, true)
            rpc(config, "tasks/cancel", buildJsonObject { put("taskId", id) })
            return@withLock pending
        }
        val result = rpc(config, "tasks/get", buildJsonObject { put("taskId", id) })
        check(result["taskId"] == id) { "Mismatched task response." }
        val answered = handle.answered.toMutableSet()
        if (answerInputs && result["status"]?.jsonPrimitive?.content == "input_required") {
            val inputs = (result["inputRequests"] as? JsonObject).orEmpty().filterKeys { it !in answered }
            check(inputs.size <= 8)
            for ((key, input) in inputs) {
                check(input.jsonObject["method"]?.jsonPrimitive?.content == "elicitation/create" && interactions != null) { "Unsupported task input capability." }
                val response = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { interactions.request(config.endpointUrl, json.decodeFromJsonElement<ElicitRequest>(input), kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolRunContext]?.runId) }
                // Store answered keys before the network boundary: ambiguous updates are never silently repeated.
                answered += key
                store.save(config, result, null, answered, handle.cancellationRequested)
                rpc(
                    config,
                    "tasks/update",
                    buildJsonObject {
                        put("taskId", id)
                        put("inputResponses", buildJsonObject { put(key, json.encodeToJsonElement(response)) })
                    }
                )
            }
        }
        store.save(config, result, null, answered, handle.cancellationRequested)
    }

    suspend fun browse(config: McpConnectionConfig): McpBrowserData {
        val discovery = endpoints[config.connectionUid]?.discovery
        val capabilities = capabilities(config.connectionUid)
        val resources = if ("resources" in capabilities) pages(config, "resources/list", "resources").map { json.decodeFromJsonElement<io.modelcontextprotocol.kotlin.sdk.types.Resource>(it) } else emptyList()
        val prompts = if ("prompts" in capabilities) pages(config, "prompts/list", "prompts").map { json.decodeFromJsonElement<io.modelcontextprotocol.kotlin.sdk.types.Prompt>(it) } else emptyList()
        val name = ((discovery?.get("_meta") as? JsonObject)?.get("io.modelcontextprotocol/serverInfo") as? JsonObject)?.get("name")?.jsonPrimitive?.content.orEmpty()
        return McpBrowserData(resources, prompts, name, System.currentTimeMillis(), VERSION, capabilities.toList())
    }

    suspend fun readResource(config: McpConnectionConfig, uri: String): String {
        val result = request(config, "resources/read", buildJsonObject { put("uri", uri) })
        return (result["contents"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }.joinToString("\n").take(64000)
    }

    suspend fun getPrompt(config: McpConnectionConfig, name: String, arguments: Map<String, String>): String {
        val result = request(
            config,
            "prompts/get",
            buildJsonObject {
                put("name", name)
                put("arguments", JsonObject(arguments.mapValues { JsonPrimitive(it.value) }))
            }
        )
        return (result["messages"] as? JsonArray).orEmpty().mapNotNull { item ->
            val message = item as? JsonObject ?: return@mapNotNull null
            val text = (message["content"] as? JsonObject)?.get("text")?.jsonPrimitive?.content ?: return@mapNotNull null
            "${message["role"]?.jsonPrimitive?.content}: $text"
        }.joinToString("\n\n").take(64000)
    }

    private suspend fun pages(config: McpConnectionConfig, method: String, field: String): List<JsonElement> {
        val values = mutableListOf<JsonElement>()
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        repeat(40) {
            val result = rpc(config, method, buildJsonObject { cursor?.let { put("cursor", it) } })
            val page = result[field] as? JsonArray
                ?: throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "The $method response must contain a $field array. Correct the server or bridge response.")
            if (field == "tools") {
                val names = mutableSetOf<String>()
                for (entry in page) {
                    val name = ((entry as? JsonObject)?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    if (!names.add(name)) throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "Duplicate MCP tool names in one catalogue page. Correct the server's tools/list response.")
                }
            }
            values.addAll(page)
            if (values.size > 1000) throw McpProtocolConfigurationException("MCP_CATALOG_LIMIT_EXCEEDED", "The MCP catalogue exceeds 1,000 entries. Reduce the server catalogue or split it between connections.")
            val next = result["nextCursor"]
            cursor = when {
                next == null || next is kotlinx.serialization.json.JsonNull -> null
                next is JsonPrimitive && next.isString && next.content.length in 1..4096 -> next.content
                else -> throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "The $method response contains an invalid nextCursor. Correct the server pagination response.")
            }
            if (cursor == null) return values
            if (!seen.add(requireNotNull(cursor))) throw McpProtocolConfigurationException("MCP_CATALOG_SCHEMA_INVALID", "The MCP catalogue repeated a pagination cursor. Correct the server pagination response.")
        }
        throw McpProtocolConfigurationException("MCP_CATALOG_LIMIT_EXCEEDED", "The MCP catalogue exceeds 40 pages. Reduce the server catalogue or split it between connections.")
    }

    private suspend fun request(config: McpConnectionConfig, method: String, original: JsonObject, headers: Map<String, String> = emptyMap(), beforeDispatch: (suspend () -> Unit)? = null): JsonObject {
        var parameters = original
        repeat(8) { round ->
            try {
                beforeDispatch?.invoke()
            } catch (rejected: McpLocalToolRejection) {
                if (round == 0) throw rejected
                throw McpContinuationAdmissionRejected(rejected.code, "Permission was revoked after the server received the original request. No continuation was sent. Reconcile the existing operation before any new submission.")
            }
            val result = rpc(config, method, parameters, headers)
            if ((result["resultType"] as? JsonPrimitive)?.content != "input_required") return result
            val inputs = (result["inputRequests"] as? JsonObject).orEmpty()
            check(inputs.size <= 8 && (inputs.isNotEmpty() || result["requestState"] != null)) { "Invalid MCP input request." }
            val responses = inputs.mapValues { (_, input) ->
                val item = input.jsonObject
                check(item["method"]?.jsonPrimitive?.content == "elicitation/create" && interactions != null) { "The server requested a capability this client did not advertise." }
                val answer = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { interactions.request(config.endpointUrl, json.decodeFromJsonElement<ElicitRequest>(item), kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolRunContext]?.runId) }
                json.encodeToJsonElement(answer)
            }
            parameters = JsonObject(
                original + buildMap {
                    if (inputs.isNotEmpty()) put("inputResponses", JsonObject(responses))
                    result["requestState"]?.let { put("requestState", it) }
                }
            )
        }
        error("MCP exceeded eight input rounds; the operation was not replayed.")
    }

    private suspend fun rpc(config: McpConnectionConfig, method: String, params: JsonObject, mirrored: Map<String, String> = emptyMap()): JsonObject =
        rpcWithStatus(config, method, params, mirrored).result

    private suspend fun rpcWithStatus(config: McpConnectionConfig, method: String, params: JsonObject, mirrored: Map<String, String> = emptyMap()): RpcResponse =
        withMcpReadRecovery(method) { rpcOnce(config, method, params, mirrored) }

    private suspend fun rpcOnce(config: McpConnectionConfig, method: String, params: JsonObject, mirrored: Map<String, String>): RpcResponse = withMcpRequestDeadline(60_000, method) {
        val id = UUID.randomUUID().toString()
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put(
                "params",
                JsonObject(
                    params + (
                        "_meta" to buildJsonObject {
                            (params["_meta"] as? JsonObject)?.forEach { (key, value) -> put(key, value) }
                            put("io.modelcontextprotocol/protocolVersion", VERSION)
                            put(
                                "io.modelcontextprotocol/clientInfo",
                                buildJsonObject {
                                    put("name", "gpt-mobile")
                                    put("version", dev.chungjungsoo.gptmobile.BuildConfig.VERSION_NAME)
                                }
                            )
                            put(
                                "io.modelcontextprotocol/clientCapabilities",
                                buildJsonObject {
                                    if (tasks != null && method == "tools/call" && supportsTasks(config.connectionUid)) put("extensions", buildJsonObject { put("io.modelcontextprotocol/tasks", JsonObject(emptyMap())) })
                                    if (interactions != null) put("elicitation", buildJsonObject { put("form", JsonObject(emptyMap())) })
                                }
                            )
                        }
                        )
                )
            )
        }
        val trigger = kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryContext]?.trigger
        val discoveryTimeout = when {
            isLocalMcpEndpoint(config.endpointUrl) -> LOCAL_DISCOVERY_TIMEOUT_MS
            trigger == McpDiscoveryTrigger.USER_RECONNECT || trigger == McpDiscoveryTrigger.EXPLICIT_UNSPECIFIED -> MANUAL_DISCOVERY_TIMEOUT_MS
            else -> REMOTE_DISCOVERY_TIMEOUT_MS
        }
        safeHttp.preparePost(config.endpointUrl) {
            contentType(ContentType.Application.Json)
            header("Accept", "application/json, text/event-stream")
            header("MCP-Protocol-Version", VERSION)
            header("Mcp-Method", method)
            (params["name"] ?: params["uri"])?.jsonPrimitive?.content?.let { header("Mcp-Name", headerValue(it)) }
            mirrored.forEach { (name, value) -> header(name, value) }
            config.authorizationHeader?.let { header("Authorization", it) }
            config.googleApiKey?.let { header("X-Goog-Api-Key", it) }
            timeout {
                requestTimeoutMillis = if (method == "server/discover") discoveryTimeout else 60_000
                connectTimeoutMillis = if (method == "server/discover") minOf(discoveryTimeout, 8_000L) else 5_000
                socketTimeoutMillis = if (method == "server/discover") discoveryTimeout else 60_000
            }
            setBody(body.toString())
        }.execute { response ->
            kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.MetadataResponseObservation]?.responded()
            // Any actual HTTP response proves this host is reachable, even an auth or protocol error.
            dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.success(URI(config.endpointUrl).host)
            val status = response.status.value
            val successful = status in 200..299
            val channel = response.bodyAsChannel()
            val streaming = response.headers["Content-Type"].orEmpty().startsWith("text/event-stream")
            val buffer = StringBuilder()
            var bytes = 0
            var envelope: JsonObject? = null
            fun readMessage(): JsonObject? {
                val parsed = try {
                    json.parseToJsonElement(buffer.toString())
                } catch (_: kotlinx.serialization.SerializationException) {
                    if (successful) throw McpIncompleteResponseException(method, bytes)
                    return null
                }
                val message = parsed as? JsonObject
                if (message == null && successful) throw invalidRpcEnvelope(status, "RESPONSE_OBJECT_REQUIRED", "response")
                return message
            }
            suspend fun readStreamMessage(): JsonObject? {
                val message = readMessage() ?: return null
                if (!isRpcNotification(message)) return message
                if (successful && message["method"] == JsonPrimitive("notifications/tools/list_changed") && (message["params"] == null || message["params"] is JsonObject)) {
                    val accepted = synchronized(catalogueMutation) {
                        if (endpoints[config.connectionUid]?.identity?.let { it != identity(config) } == true) {
                            false
                        } else {
                            catalogueRevisions.compute(config.connectionUid) { _, previous -> (previous ?: 0L) + 1 }
                            schemas.remove(config.connectionUid)
                            true
                        }
                    }
                    if (accepted) onToolsChanged(config)
                }
                return null
            }
            try {
                while (envelope == null) {
                    val line = if (streaming) {
                        withMcpStreamIdleDeadline(30_000L) { channel.readUTF8Line(1_048_576) }
                    } else {
                        channel.readUTF8Line(1_048_576)
                    }
                    if (line == null) {
                        if (buffer.isNotEmpty()) envelope = if (streaming) readStreamMessage() else readMessage()
                        break
                    }
                    bytes += line.toByteArray().size
                    check(bytes <= 4_194_304) { "MCP response exceeded 4 MB." }
                    if (!streaming) {
                        buffer.append(line)
                        continue
                    }
                    if (line.isEmpty() && buffer.isNotEmpty()) {
                        envelope = readStreamMessage()
                        buffer.clear()
                    } else if (line.startsWith("data:")) {
                        if (buffer.isNotEmpty()) buffer.append('\n')
                        buffer.append(line.removePrefix("data:").removePrefix(" "))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (successful) throw failure
                throw rpcFailure(status, method, null)
            }
            if (!successful) {
                val responseId = envelope?.get("id")
                if (status == 400 && envelope?.get("error") is JsonObject && (responseId == null || responseId == JsonNull)) {
                    // A transport-level rejection may have no JSON-RPC request ID.
                    // It cannot qualify a successful response or legacy negotiation.
                    throw McpProtocolConfigurationException(
                        "MCP_ENDPOINT_CONFIGURATION",
                        "HTTP 400 rejected the MCP handshake without a matching request ID. Check the endpoint, session and protocol version.",
                        status,
                        "RESPONSE_ID_MATCH_REQUIRED",
                        "id",
                        ((envelope["error"] as JsonObject)["code"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in MCP_DECLARED_RPC_CODES }
                    )
                }
                val error = envelope?.takeIf { frame -> RPC_RESPONSE_FIELDS.any(frame::containsKey) }?.let { frame ->
                    try {
                        validateRpcEnvelope(frame, id, status)
                    } catch (invalid: McpProtocolConfigurationException) {
                        // A malformed RPC rejection cannot authorize HTTP 400's legacy handshake.
                        if (status == 400) throw invalid
                        null
                    }
                }
                throw rpcFailure(status, method, error)
            }
            val frame = envelope ?: throw McpIncompleteResponseException(method, bytes)
            validateRpcEnvelope(frame, id, status)?.let { throw rpcFailure(status, method, it) }
            RpcResponse(frame.getValue("result") as JsonObject, status)
        }
    }

    private fun isRpcNotification(frame: JsonObject): Boolean =
        frame["jsonrpc"] == JsonPrimitive("2.0") &&
            "id" !in frame &&
            "result" !in frame &&
            "error" !in frame &&
            (frame["method"] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true

    private fun validateRpcEnvelope(frame: JsonObject, id: String, status: Int): JsonObject? {
        val responseId = frame["id"]
        if (responseId != null && responseId != JsonNull && responseId != JsonPrimitive(id)) {
            throw McpProtocolConfigurationException("MCP_RESPONSE_ID_MISMATCH", "The server returned a response for a different request. Check the MCP bridge and proxy routing.", status, "RESPONSE_ID_MATCH_REQUIRED", "id")
        }
        if (frame["jsonrpc"] != JsonPrimitive("2.0")) throw invalidRpcEnvelope(status, "JSON_RPC_VERSION_REQUIRED", "jsonrpc")
        if (responseId != JsonPrimitive(id)) {
            throw McpProtocolConfigurationException("MCP_RESPONSE_ID_MISMATCH", "The server response omitted its matching request ID. Check the MCP bridge and proxy routing.", status, "RESPONSE_ID_MATCH_REQUIRED", "id")
        }
        if ("method" in frame || "result" in frame && "error" in frame) throw invalidRpcEnvelope(status, "RESPONSE_RESULT_OR_ERROR_REQUIRED", "response")
        if ("error" !in frame) {
            if (frame["result"] !is JsonObject) throw invalidRpcEnvelope(status, "RESULT_OBJECT_REQUIRED", "result")
            return null
        }
        val error = frame["error"] as? JsonObject ?: throw invalidRpcEnvelope(status, "ERROR_OBJECT_REQUIRED", "error")
        val code = error["code"] as? JsonPrimitive
        val message = error["message"] as? JsonPrimitive
        if (code == null || code.isString || code.intOrNull == null || message?.isString != true) {
            throw invalidRpcEnvelope(status, "ERROR_OBJECT_REQUIRED", "error")
        }
        return error
    }

    private fun invalidRpcEnvelope(status: Int, rule: String, field: String) =
        McpProtocolConfigurationException("MCP_RESPONSE_SCHEMA_INVALID", "The MCP endpoint returned an invalid JSON-RPC response. Check the server or bridge response schema.", status, rule, field)

    private fun rpcFailure(status: Int, method: String, error: JsonObject?): ModernMcpError {
        val quota = isMcpQuotaFailure((error?.get("message") as? JsonPrimitive)?.content.orEmpty())
        val code = (error?.get("code") as? JsonPrimitive)?.intOrNull
        val guidance = when {
            status in setOf(401, 403) -> "Reconnect or update the MCP credential in Manage connection."
            status == 404 && code == -32601 -> "The endpoint answered JSON-RPC but does not implement $method. Verify the MCP protocol and repair the bridge's negotiation, then reconnect."
            status == 404 -> "Check the configured MCP endpoint path and running service."
            code == -32020 -> "The server rejected request metadata headers; check protocol compatibility and proxy header forwarding."
            code == -32021 -> "The server requires a client capability this app has not enabled."
            code == -32022 -> "The server rejected the requested protocol version."
            status == 400 -> "The endpoint rejected the request; validate the MCP endpoint, initialization handshake and protocol schema."
            else -> "Check the MCP service and connection settings."
        }
        val message = if (quota) "MCP provider quota exhausted. Try later or configure provider credentials." else "MCP $method failed (HTTP $status, code=${code ?: "unavailable"}). $guidance"
        val data = error?.get("data") as? JsonObject
        return ModernMcpError(status, code, message, data?.get("supported"), quota, (data?.get("requested") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull)
    }

    private fun isLocalMcpEndpoint(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        val parts = host.split('.').mapNotNull(String::toIntOrNull)
        if (parts.size != 4) return false
        val a = parts[0]
        val b = parts[1]
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127)
    }
    companion object {
        const val VERSION = "2026-07-28"
        private val RPC_RESPONSE_FIELDS = setOf("jsonrpc", "id", "result", "error")
        private val MODERN_VALIDATION_ERRORS = setOf(-32020, -32021, -32022, -32600, -32602, -32700)
        private val LEGACY_VERSIONS = setOf("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")
        private const val DISCOVERY_CACHE_MS = 60 * 60 * 1000L

        // An unsupported discovery method is a capability decision, not a transient outage.
        // Endpoint/credential changes and explicit reconnect bypass this cache.
        private const val LEGACY_DECISION_CACHE_MS = DISCOVERY_CACHE_MS
        private const val LOCAL_DISCOVERY_TIMEOUT_MS = 12_000L
        private const val REMOTE_DISCOVERY_TIMEOUT_MS = 5_000L

        // A user-requested check can wait for a cold public server within the existing catalogue deadline.
        private const val MANUAL_DISCOVERY_TIMEOUT_MS = 15_000L
        private val MODERN_ERRORS = (-32029..-32020).toSet() + -32601
        fun headerValue(value: String): String = if (value != value.trim() || value.any { it.code !in 0x20..0x7e && it != '\t' } || value.startsWith("=?base64?") && value.endsWith("?=")) {
            "=?base64?${Base64.getEncoder().encodeToString(value.encodeToByteArray())}?="
        } else {
            value
        }

        fun mirroredHeaders(schema: JsonObject, arguments: JsonObject?): Map<String, String> {
            val names = mutableSetOf<String>()
            val result = linkedMapOf<String, String>()
            fun walk(node: JsonObject, value: JsonElement?, reachable: Boolean, depth: Int) {
                require(depth <= 16) { "Tool schema is too deeply nested." }
                node["x-mcp-header"]?.let { annotation ->
                    val name = (annotation as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                    val type = (node["type"] as? JsonPrimitive)?.content
                    require(reachable && name.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) && names.add(name.lowercase()) && type in setOf("string", "integer", "boolean")) { "Invalid or duplicate MCP header annotation." }
                    if (value != null && value != kotlinx.serialization.json.JsonNull) {
                        val primitive = value as? JsonPrimitive ?: error("MCP header value must be primitive.")
                        if (type == "string") require(primitive.isString)
                        if (type == "boolean") require(!primitive.isString && primitive.content in setOf("true", "false"))
                        if (type == "integer") require(!primitive.isString && primitive.content.toLongOrNull()?.let { it in -9_007_199_254_740_991L..9_007_199_254_740_991L } == true)
                        result["Mcp-Param-$name"] = headerValue(primitive.content)
                    }
                }
                node.forEach { (key, child) ->
                    if (key == "properties" && child is JsonObject) {
                        child.forEach { (property, definition) ->
                            if (definition is JsonObject) walk(definition, (value as? JsonObject)?.get(property), reachable, depth + 1)
                        }
                    } else if (key != "x-mcp-header") {
                        when (child) {
                            is JsonObject -> walk(child, null, false, depth + 1)
                            is JsonArray -> child.filterIsInstance<JsonObject>().forEach { walk(it, null, false, depth + 1) }
                            else -> Unit
                        }
                    }
                }
            }
            // The root is not a parameter; an annotation directly on it is invalid.
            require(schema["x-mcp-header"] == null)
            walk(schema, arguments, true, 0)
            return result
        }
    }
}

internal class ModernMcpError(val status: Int, val code: Int?, message: String, val supportedVersions: JsonElement? = null, val quotaFailure: Boolean = false, val requestedVersion: String? = null) : IllegalStateException(message)

/** A deterministic capability/configuration failure needs a change or explicit reconnect. */
internal class McpProtocolConfigurationException(
    val diagnosticCode: String,
    detail: String,
    val httpStatus: Int? = null,
    val validationRule: String? = null,
    val validationField: String? = null,
    /** A recognized code declared by the remote JSON-RPC error, not independent cause verification. */
    val declaredRpcErrorCode: Int? = null
) : IllegalStateException("$diagnosticCode: $detail Automatic discovery is paused until configuration changes or you reconnect.")

private fun discoveryVersions(value: JsonElement?, field: String, httpStatus: Int): List<String> {
    val invalidRule = when {
        value !is JsonArray -> "PROTOCOL_VERSIONS_ARRAY_REQUIRED"
        value.isEmpty() -> "PROTOCOL_VERSIONS_NONEMPTY_REQUIRED"
        value.size > 32 -> "PROTOCOL_VERSIONS_LIMIT_EXCEEDED"
        else -> null
    }
    if (invalidRule != null) {
        throw McpProtocolConfigurationException("MCP_DISCOVERY_SCHEMA_INVALID", "MCP discovery must provide a nonempty array of implemented protocol revisions in $field. Repair or update the server/bridge; do not add a revision it does not implement. A successful HTTP response with invalid discovery metadata cannot select legacy initialization. After repair, reconnect to verify negotiation and tools/list.", httpStatus, invalidRule, field)
    }
    return (value as JsonArray).map { version ->
        if (version !is JsonPrimitive || !version.isString || !Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(version.content)) {
            throw McpProtocolConfigurationException("MCP_DISCOVERY_SCHEMA_INVALID", "MCP $field contains an invalid protocol version. Update the server or bridge response.", httpStatus, "PROTOCOL_VERSION_FORMAT_REQUIRED", field)
        }
        version.content
    }
}
