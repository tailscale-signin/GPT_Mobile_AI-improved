package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplacePackage
import dev.chungjungsoo.gptmobile.data.database.dao.AgentToolBindingWithConnection
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry
import dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation
import dev.chungjungsoo.gptmobile.data.marketplace.PublicCatalogAdapter
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceSync
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import dev.chungjungsoo.gptmobile.data.network.gateway.pairedProvider
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A remembered destination stays remote even when the current probe cannot reach it. */
internal fun PlatformV2.ownsMarketplaceRoute(settings: AppFeatureSettings): Boolean {
    val key = gatewayExclusiveConnectionKey(uid, apiUrl)
    return key in settings.gatewayVerifiedConnections || key in settings.gatewayExclusiveConnections
}

/** A tool selection narrows the reviewed server catalogue. It never includes URLs, secrets or client schemas. */
internal fun gatewayMarketplaceSelection(
    profile: PlatformV2,
    settings: AppFeatureSettings,
    chat: ChatMcpToolConfig?,
    installed: Map<String, NativePluginInstallation>,
    bindings: List<AgentToolBindingWithConnection>
): JsonObject? {
    if (!profile.enabled ||
        profile.disableAllTools ||
        profile.disableRemoteTools ||
        chat?.allToolsDisabled == true ||
        chat?.maxToolCalls == 0 ||
        chat?.maxTools == 0
    ) {
        return null
    }
    val selected = sortedMapOf<String, JsonObject>()
    fun allowed(id: String) = settings.isToolPluginEnabledForProfile(profile.uid, id)
    fun chosen(id: String, operation: String, modelName: String) =
        chat?.isToolEnabled(listOf(id, operation, "$id:$operation", modelName)) != false
    var remaining = chat?.maxTools?.coerceIn(0, 128) ?: 128
    for ((id, item) in installed.toSortedMap()) {
        val entry = GitHubMarketplaceCatalog.find(id) ?: continue
        val adapter = PublicCatalogAdapter.find(entry.provider) ?: continue
        val operation = adapter.operation
        if (remaining == 0 ||
            !item.enabled ||
            !item.ready(entry) ||
            operation in item.disabledOperations ||
            !allowed(id) ||
            !allowed(ToolServiceCatalog.forPackage(entry).id) ||
            !allowed(ToolPluginId.nativeOperation(id, operation)) ||
            !chosen(id, operation, "${entry.preset.alias}__$operation")
        ) {
            continue
        }
        selected[adapter.provider] = buildJsonObject {
            put("tools", JsonArray(listOf(JsonPrimitive(operation))))
            put("maxResults", item.maxResults)
            put("dailyLimit", item.dailyLimit)
        }
        remaining--
    }
    if (settings.remoteMcpConnections) {
        val reads = sortedMapOf<String, MutableSet<String>>()
        for ((binding, connection) in bindings) {
            if (connection == null || binding.profileUid != profile.uid || binding.connectionUid != connection.connectionUid) continue
            val provider = pairedProvider(connection) ?: continue
            val name = binding.toolName
            if (!allowed(ToolPluginId.connection(connection.connectionUid)) ||
                !allowed(ToolServiceCatalog.forConnection(connection).id) ||
                !chosen(connection.connectionUid, name, namespaceMcpToolName(connection.alias, name)) ||
                ToolServiceCatalog.isWebConnection(connection) &&
                !settings.isToolPluginEnabled(ToolPluginId.WEB_ACCESS)
            ) {
                continue
            }
            // A detached job cannot show an Android approval prompt. Only previously approved reads travel.
            if (connection.toolPolicy != "TRUSTED" && name !in connection.approvedReadTools.lines().map(String::trim)) continue
            reads.getOrPut(provider) { sortedSetOf() }.add(name)
        }
        for ((provider, names) in reads) {
            if (remaining <= 0) break
            val admitted = names.take(remaining)
            selected[provider] = buildJsonObject { put("tools", JsonArray(admitted.map(::JsonPrimitive))) }
            remaining -= admitted.size
        }
    }
    return selected.takeIf { it.isNotEmpty() }?.let(::JsonObject)
}

internal class PairedMcpRoute(
    private val profileUid: String,
    private val provider: String,
    private val sync: PairedMarketplaceSync
) {
    private var receipts = emptyMap<String, String>()

    suspend fun declarations(names: Set<String>): Map<String, JsonObject> {
        val input = buildJsonObject {
            put("action", "discover")
            put("names", JsonArray(names.sorted().map(::JsonPrimitive)))
        }
        val output = Json.parseToJsonElement(sync.runPaired(profileUid, provider, input.toString())).jsonArray
        val tools = output.map { it.jsonObject }.associateBy { it.getValue("name").jsonPrimitive.content }
        require(tools.size == output.size && names.containsAll(tools.keys))
        receipts = tools.mapValues { (_, tool) ->
            tool.getValue("pairedContract").jsonPrimitive.content.also { require(it.matches(Regex("[0-9a-f]{64}"))) }
        }
        return tools.mapValues { (_, tool) -> JsonObject(tool - "pairedContract") }
    }

    suspend fun call(name: String, args: JsonObject, declaration: JsonObject): CallToolResult {
        val input = buildJsonObject {
            put("name", name)
            put("arguments", args)
            require(declaration["name"] == JsonPrimitive(name))
            put("expected", receipts.getValue(name))
        }
        return Json.decodeFromString(CallToolResult.serializer(), sync.runPaired(profileUid, provider, input.toString()))
    }
}

internal class PairedNativeRead(
    override val definition: AgentToolDefinition,
    private val entry: GitHubMarketplacePackage,
    private val profileUid: String,
    private val registry: NativeMarketplaceRegistry,
    private val sync: PairedMarketplaceSync,
    private val allowed: suspend () -> Boolean
) : AgentTool {
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        var sent = false
        return try {
            val name = definition.name.substringAfterLast("__")
            NativeMarketplaceCatalog.validate(entry.provider, name, arguments)
            check(allowed())
            val installation = registry.configuration(entry).installation
            val input = buildJsonObject {
                put("name", name)
                put("arguments", arguments)
                put("maxResults", installation.maxResults)
                put("dailyLimit", installation.dailyLimit)
            }
            check(allowed())
            sent = true
            val result = Json.decodeFromString(CallToolResult.serializer(), sync.runPaired(profileUid, entry.provider, input.toString()))
            check(allowed())
            mapMcpToolResult(callId, result, null, null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AgentToolResult(
                callId,
                ToolResultContent.Text("Gateway couldn’t confirm this lookup. Check the paired PC and the plugin’s profile access."),
                true,
                dispatched = sent
            )
        }
    }
}
