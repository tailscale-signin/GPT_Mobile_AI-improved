package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Authority travels only in transport metadata, never in model-visible tool arguments. */
internal object CrawlerCompanionGrant {
    internal data class ResearchIdentity(val root: String, val expiresAt: Long)

    internal suspend fun researchIdentity(currentScope: CrawlScope): ResearchIdentity {
        val original = kotlinx.coroutines.currentCoroutineContext()[CrawlerRunContext]?.scopeFor(currentScope) ?: currentScope
        val turnId = original.turnId
        val fields = turnId.split(':')
        require(fields.size == 3 && fields[0].toIntOrNull() == currentScope.chatId && fields[1].toIntOrNull() != null) { "Crawler original turn identity is invalid" }
        val createdAt = requireNotNull(fields[2].toLongOrNull()?.takeIf { it > 0 }) { "Crawler original turn timestamp is invalid" }
        // MessageV2.createdAt is epoch seconds; a resumed grant never receives a new expiry.
        return ResearchIdentity(crawlHash("${original.profileUid}:$turnId"), Math.addExact(createdAt, 86_400))
    }

    fun intelligence(settings: dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings, selected: CrawlerProfileSelection, acquisitionOnly: Boolean = false): JsonObject = buildJsonObject {
        val policy = settings.normalized()
        put("schemaVersion", 1)
        put("strategy", policy.strategy.name.lowercase())
        put("profileUid", selected.worker?.uid.orEmpty())
        put("model", selected.worker?.model.orEmpty())
        put("expectedRouteKind", if (selected.worker?.isPrivateDestination() != false) "local" else "cloud")
        put("deterministicOnly", acquisitionOnly || policy.deterministicOnly || !policy.enabled || selected.worker == null)
        put("acquisitionWorkers", policy.acquisitionWorkers)
        put("inferenceSlots", policy.inferenceSlots)
        put("maxPages", policy.maxPages)
        put("cloudBudgetMicrousd", policy.cloudBudgetMicros)
        put("caching", policy.caching)
        put("verification", policy.verification)
        put("adaptiveEarlyStopping", policy.adaptiveEarlyStopping)
        put("allowCloud", policy.allowCloudProcessing)
        put("fallbackProfileUid", policy.fallbackProfileUid?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
        put("maxInputTokens", 8192)
        put("maxOutputTokens", minOf(selected.worker?.maxTokens ?: 1536, 1536).coerceAtLeast(1))
    }

    fun recognizes(connection: ToolConnection): Boolean = connection.alias == "crawler_companion"
    fun reference(connection: ToolConnection): String = "crawler_grant_${crawlHash(connection.connectionUid + ":" + connection.endpointUrl).take(48)}"
    suspend fun metadata(vault: SecretVault, connection: ToolConnection, profileUid: String, message: MessageV2?, policy: String, persistent: Boolean, requestLimit: Int, intelligence: JsonObject? = null, currentScope: CrawlScope? = null): JsonObject {
        val turn = requireNotNull(message) { "Crawler companion requires an accepted conversation turn" }
        require(turn.createdAt > 0) { "Crawler companion turn identity is unavailable" }
        val turnId = "${turn.chatId}:${turn.id}:${turn.createdAt}"
        val scope = currentScope ?: CrawlScope(profileUid, turn.chatId, turnId, policy, persistent)
        require(scope.profileUid == profileUid && scope.chatId == turn.chatId && scope.turnId == turnId && scope.persistent == persistent) { "Crawler conversation or persistence permission changed" }
        val identity = researchIdentity(scope)
        check(identity.expiresAt > System.currentTimeMillis() / 1000) { "Crawler grant expired; start a new authorized crawl" }
        val key = requireNotNull(vault.read(reference(connection))) { "Set the companion grant key in Crawlers settings" }
        try {
            require(key.size >= 32) { "Crawler grant key must contain at least 32 bytes" }
            val root = identity.root
            val payload = buildJsonObject {
                put("principal", profileUid)
                put("grant_id", crawlHash("$root:$policy:${connection.connectionUid}"))
                put("root_run_id", root)
                put("work_item_id", root)
                put("policy_fingerprint", policy)
                put("generation", 0)
                put("max_requests", requestLimit.coerceIn(1, 600))
                put("max_downloaded_bytes", 64L * 1024 * 1024)
                put("expires_at", identity.expiresAt)
                put("credential_scope", crawlHash(connection.connectionUid + ":" + connection.endpointUrl))
                put("ephemeral", !persistent)
                intelligence?.let { put("intelligence", it) }
            }
            return buildJsonObject { put("gptmobile/crawlerGrant", sign(payload, key)) }
        } finally {
            key.fill(0)
        }
    }
    fun sign(payload: JsonObject, key: ByteArray): JsonObject {
        // The trusted intelligence policy is nested; recursively canonicalize every object.
        val canonical = canonical(payload).toString()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        val signature = mac.doFinal(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return buildJsonObject {
            put("payload", payload)
            put("signature", signature)
        }
    }
    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }
}
