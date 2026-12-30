package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPhotoEngineUnavailable
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebSession
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One verified Gateway owns the lookup and every preview. No Android HTTP client is available here. */
internal class GatewayPhotoTransport(
    private val session: GatewayWebSession,
    private val rules: WebTurnRules = WebTurnRules(),
    private val maxPreviews: Int = 4,
    chatId: Int? = null,
    private val permitted: suspend () -> Boolean
) {
    private val enabled = (session.filterCapabilities["photoSearchEngines"] as? JsonArray).orEmpty()
    private val previews = PhotoPreviewSession(chatId)
    private val bytes = ConcurrentHashMap<String, String>()
    private val remaining = AtomicInteger(14 * 1024 * 1024)

    private val unavailable = ConcurrentHashMap.newKeySet<FreePhotoSource>()
    private val gates = FreePhotoSource.entries.associateWith { Mutex() }
    val engineUnavailable: Boolean get() = unavailable.isNotEmpty()

    fun available(source: FreePhotoSource) = source !in unavailable && JsonPrimitive(source.engine) in enabled && remaining.get() >= RESPONSE_LIMIT

    suspend fun search(request: PhotoRequest): String? {
        val source = request.source ?: return null
        // Parallel topics may share one engine. Recheck after any previous refusal, before spending bytes.
        return gates.getValue(source).withLock {
            if (!available(source) || !permitted()) return@withLock null
            try {
                execute(request, source)
            } catch (_: GatewayPhotoEngineUnavailable) {
                unavailable.add(source)
                null
            }
        }
    }

    private suspend fun execute(request: PhotoRequest, source: FreePhotoSource): String? {
        // Reserve before I/O. A failed or cancelled read can have consumed the full allocation.
        if (remaining.getAndUpdate { if (it >= RESPONSE_LIMIT) it - RESPONSE_LIMIT else it } < RESPONSE_LIMIT) return null
        val response = session.execute(
            buildJsonObject {
                put("schemaVersion", 1)
                put("operation", "photo_search")
                put("operationId", UUID.randomUUID().toString())
                put("engine", source.engine)
                put("query", request.query)
                put("maxPreviews", maxPreviews.coerceIn(1, 4))
                if (rules.include.isNotEmpty()) put("includeDomains", JsonArray(rules.include.map { JsonPrimitive(it) }))
                if (rules.exclude.isNotEmpty()) put("excludeDomains", JsonArray(rules.exclude.map { JsonPrimitive(it) }))
            }
        )
        if (!permitted() || response["engine"] != JsonPrimitive(source.engine)) return null
        val text = response.toString()
        val size = text.encodeToByteArray().size
        if (size > RESPONSE_LIMIT) return null
        if (response["engineUnavailable"] == JsonPrimitive(true)) unavailable.add(source)
        remaining.addAndGet(RESPONSE_LIMIT - size)
        return text
    }

    fun parse(source: FreePhotoSource, text: String): List<PhotoHit> {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        if (root["engine"] != JsonPrimitive(source.engine) || JsonPrimitive(source.engine) !in enabled) return emptyList()
        val rows = root["results"] as? JsonArray ?: return emptyList()
        return rows.take(6).filterIsInstance<JsonObject>().mapNotNull { row ->
            val hit = FreePhotoSources.gatewayHit(source, row) ?: return@mapNotNull null
            val encoded = (row["preview"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            if (encoded.length !in 4..409600) return@mapNotNull null
            bytes.putIfAbsent(hit.thumbnail, encoded)
            hit
        }
    }

    suspend fun preview(hit: PhotoHit): PhotoHit? {
        val encoded = bytes.remove(hit.thumbnail) ?: return null
        if (!permitted()) return null
        return withContext(Dispatchers.Default) {
            val data = try {
                Base64.getDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                return@withContext null
            }
            // Without an address, the phone never contacts the image host for a chat its Gateway serves.
            previews.admit(hit.copy(thumbnail = ""), data)
        }
    }

    companion object {
        private const val RESPONSE_LIMIT = 2_000_000

        fun supported(session: GatewayWebSession, owner: GatewayQueuedSelection?): Boolean {
            val caps = session.filterCapabilities
            if (caps["photoSearchV1"] != JsonPrimitive(true)) return false
            if (owner?.gatewayId != null &&
                (caps["gateway_id"] != JsonPrimitive(owner.gatewayId) || caps["principal_id"] != JsonPrimitive(owner.principalId))
            ) {
                return false
            }
            return FreePhotoSource.entries.any { JsonPrimitive(it.engine) in (caps["photoSearchEngines"] as? JsonArray).orEmpty() }
        }
    }
}
