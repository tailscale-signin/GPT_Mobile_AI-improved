package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val PLUGIN_INPUT_BYTES = 16_384
internal const val PLUGIN_PATH = "/gateway/marketplace/plugins"
private val managementKey = Regex("[a-f0-9]{64}")
private val pluginId = Regex("[a-z0-9][a-z0-9_.-]{0,79}")
private val catalogOperation = Regex("[a-z][a-z0-9_]{0,63}")

internal val GatewayControlSnapshot.offersPlugins: Boolean
    get() = role == "owner" && "update_mode" in writableFields && capabilities["marketplace.plugins.v1"] == JsonPrimitive(true)

internal val GatewayControlSnapshot.offersInstallAndEnable: Boolean
    get() = offersPlugins && capabilities["marketplace.install_enable.v1"] == JsonPrimitive(true)

/** Metadata from the installed PC catalog. This never grants a profile access. */
@Serializable
internal data class GatewayCatalogSearch(val operation: String, val mode: String, val limit: Int) {
    fun valid() = catalogOperation.matches(operation) &&
        ((mode == "query" && limit in 1..250) || (mode == "coordinates" && limit == 0))
}

@Serializable
internal data class GatewayPlugin(
    val id: String,
    val title: String,
    val description: String,
    val category: String,
    val example: String,
    val state: String,
    @SerialName("managed_by") val managedBy: String? = null,
    val reviewed: List<String> = emptyList(),
    @SerialName("can_link") val canLink: Boolean = false,
    @SerialName("skip_auto_install") val skipAutoInstall: Boolean = false,
    @SerialName("quick_search") val quickSearch: GatewayCatalogSearch? = null
) {
    val publicConnection: Boolean get() = id.startsWith("paired.")

    fun installAction(instant: Boolean): String = if (publicConnection && instant) "install_enable" else "install"
}

@Serializable
internal data class GatewayPluginPack(val id: String, val title: String, val description: String, val plugins: List<String>)

internal sealed interface GatewayPluginResponse

@Serializable
internal data class GatewayPluginOutput(val version: Int, val id: String, val output: String) : GatewayPluginResponse

@Serializable
internal data class GatewayPluginCatalog(val version: Int, val plugins: List<GatewayPlugin>, val packs: List<GatewayPluginPack>) : GatewayPluginResponse {
    fun filter(query: String, category: String?, installed: Boolean): List<GatewayPlugin> {
        val terms = query.trim().split(Regex("\\s+"))
        return plugins.filter { item ->
            (!installed || item.state != "available") &&
                (category == null || item.category == category) &&
                terms.all { term -> listOf(item.title, item.category, item.description, item.id).any { it.contains(term, ignoreCase = true) } }
        }
    }

    fun validate() {
        require(version == 1 && plugins.size in 1..512 && packs.size <= 64)
        val ids = plugins.map { it.id }.toSet()
        require(ids.size == plugins.size && packs.distinctBy { it.id }.size == packs.size)
        require(
            plugins.all {
                pluginId.matches(it.id) &&
                    (it.managedBy == null || it.id.startsWith("paired.") && it.state != "available" && managementKey.matches(it.managedBy)) &&
                    (!it.canLink || it.publicConnection && it.state == "enabled" && it.managedBy == null) &&
                    (it.quickSearch == null || it.publicConnection && it.state == "enabled" && it.quickSearch.valid()) &&
                    (!it.skipAutoInstall || it.publicConnection && it.state == "available" && it.reviewed.isEmpty()) &&
                    it.reviewed.size <= 128 &&
                    it.reviewed.all { name -> name.length in 1..128 } &&
                    it.title.length in 1..128 &&
                    it.category.length in 1..64 &&
                    it.description.length <= 1024 &&
                    it.state in setOf("available", "enabled", "disabled") &&
                    it.example.toByteArray().size <= PLUGIN_INPUT_BYTES
            }
        )
        require(
            packs.all {
                pluginId.matches(it.id) &&
                    it.title.length in 1..128 &&
                    it.description.length <= 1024 &&
                    it.plugins.isNotEmpty() &&
                    it.plugins.distinct().size == it.plugins.size &&
                    ids.containsAll(it.plugins)
            }
        )
    }
}

internal class GatewayPluginRequest(val action: String, val id: String, private val input: String? = null, val managedBy: String? = null) {
    fun encode(): String {
        require(action in setOf("install", "install_enable", "install_pack", "enable", "disable", "remove", "run") && pluginId.matches(id))
        require(action != "install_enable" || id.startsWith("paired."))
        require((input != null) == (action == "run"))
        return buildJsonObject {
            put("action", action)
            put("id", id)
            if (managedBy != null) {
                require(action != "install_pack" && id.startsWith("paired.") && managementKey.matches(managedBy))
                put("managed_by", managedBy)
            }
            if (input != null) {
                require(input.isNotBlank() && '\u0000' !in input && input.toByteArray().size <= PLUGIN_INPUT_BYTES)
                put("input", input)
            }
        }.toString()
    }
}

internal class GatewayPluginFailure(status: Int, direct: Boolean = false) : Exception() {
    // Storage verification can fail after a write has already committed.
    val uncertainWrite = status in 500..599
    val requiresRefresh = status !in setOf(413, 422, 429, 502)
    val guidance = when (status) {
        401, 403 -> if (direct) "Check Open Network on the PC and connect over a trusted private network." else "Reconnect as an owner with permission to manage plugins."
        404, 405 -> "Update Windows Gateway to use this plugin catalog, then refresh."
        409 -> if (direct) "Reopen the Gateway tab to check the PC, network and installed tools." else "The plugin is busy or its status changed. Refresh before trying again."
        412 -> "The PC or network changed. Reopen the Gateway tab to check this connection."
        413 -> "The input or result is too large. Try a smaller sample."
        422 -> "Check the input format against the example."
        429 -> "This Gateway plugin has reached its daily limit."
        502 -> "The provider could not be reached from the PC."
        503 -> "Check storage on the PC, then refresh."
        else -> "Gateway couldn’t confirm this action. Refresh to check the current state."
    }
}

internal fun GatewayControlResponse.pluginResult(request: GatewayPluginRequest?, json: Json): GatewayPluginResponse {
    if (status != 200) throw GatewayPluginFailure(status)
    if (request?.action == "run") {
        return json.decodeFromString<GatewayPluginOutput>(body).also {
            require(it.version == 1 && it.id == request.id && it.output.toByteArray().size <= 65_536)
        }
    }
    return json.decodeFromString<GatewayPluginCatalog>(body).also { catalog ->
        catalog.validate()
        if (request != null) {
            val states = catalog.plugins.associate { it.id to it.state }
            val confirmed = when (request.action) {
                "install_pack" -> catalog.packs.single { it.id == request.id }.plugins.all { states[it] != "available" }
                "install" -> states[request.id] in setOf("enabled", "disabled")
                "remove" -> states[request.id] == "available"
                "install_enable" -> catalog.plugins.single { it.id == request.id }.let {
                    it.state == "enabled" && it.managedBy == request.managedBy && (it.canLink || request.managedBy != null)
                }
                "enable" -> states[request.id] == "enabled"
                "disable" -> states[request.id] == "disabled"
                else -> false
            }
            check(confirmed)
            if (request.managedBy != null) {
                val item = catalog.plugins.single { it.id == request.id }
                check(item.managedBy == request.managedBy.takeUnless { request.action == "remove" })
                if (request.action == "install") check(item.state == "disabled")
            }
        }
    }
}
