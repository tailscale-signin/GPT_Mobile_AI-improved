package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettingsSerializer
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
internal data class ConversationCombinedPortableSnapshot(
    val schemaVersion: Int = 1,
    val conversations: List<PortableConversationCombinedSettings> = emptyList()
)

@Serializable
internal data class PortableConversationCombinedSettings(
    val identity: String,
    val sourceChatId: Int,
    val settings: ConversationCombinedSettings,
    val intelligenceEffort: IntelligenceEffort? = null,
    val answerDetail: ResponseDetail? = null
)

/** Stable identity, never coincidental integer equality, owns a settings-only import. */
internal object ConversationCombinedPortable {
    const val FEATURE_KEY = "advanced_feature_settings_json"
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val ownedKeys = setOf("conversationCombined", "conversationIdentities", "combinedSettingsJournal", "combinedSettingsDeletions", "deferredConversationCombined", "conversationIntelligenceEffort", "deferredConversationIntelligenceEffort", "conversationAnswerDetail", "deferredConversationAnswerDetail")

    fun ensureIdentities(raw: String?, chatIds: Set<Int>): String {
        val root = root(raw)
        val identities = objectField(root, "conversationIdentities").toMutableMap()
        chatIds.filter { it > 0 }.forEach { id ->
            if ((identities[id.toString()] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) identities[id.toString()] = JsonPrimitive(UUID.randomUUID().toString())
        }
        return JsonObject(root + ("conversationIdentities" to JsonObject(identities))).toString()
    }

    fun capture(raw: String, chatIds: Set<Int>): ConversationCombinedPortableSnapshot {
        val root = root(raw)
        val identities = objectField(root, "conversationIdentities")
        val policies = objectField(root, "conversationCombined")
        val efforts = objectField(root, "conversationIntelligenceEffort")
        val details = objectField(root, "conversationAnswerDetail")
        val deletions = objectField(root, "combinedSettingsDeletions")
        val entries = chatIds.sorted().map { id ->
            require(id > 0)
            val identity = (identities[id.toString()] as? JsonPrimitive)?.contentOrNull
            require(!identity.isNullOrBlank()) { "Conversation identity is missing." }
            PortableConversationCombinedSettings(
                identity,
                id,
                policies[id.toString()]?.let { json.decodeFromJsonElement(ConversationCombinedSettingsSerializer, it) } ?: ConversationCombinedSettings(),
                if (id.toString() in deletions) null else effortAt(efforts, id),
                if (id.toString() in deletions) null else detailAt(details, id)
            )
        }
        return ConversationCombinedPortableSnapshot(conversations = entries).also(::validate)
    }

    fun validate(snapshot: ConversationCombinedPortableSnapshot) {
        require(snapshot.schemaVersion == 1) { "Conversation settings require a newer app version." }
        require(snapshot.conversations.all { it.identity.isNotBlank() && it.sourceChatId > 0 }) { "Invalid conversation settings identity." }
        require(snapshot.conversations.map { it.identity }.distinct().size == snapshot.conversations.size) { "Duplicate conversation settings identity." }
        require(snapshot.conversations.map { it.sourceChatId }.distinct().size == snapshot.conversations.size) { "Duplicate conversation settings ID." }
    }

    fun restore(
        currentRaw: String?,
        incomingRaw: String?,
        snapshot: ConversationCombinedPortableSnapshot?,
        restoredIdMap: Map<Int, Int>?,
        existingChatIds: Set<Int>,
        replaceGlobalSettings: Boolean,
        baseRaw: String? = null
    ): String {
        snapshot?.let(::validate)
        val current = root(currentRaw)
        val incoming = if (incomingRaw == currentRaw) current else root(incomingRaw)
        val base = when (baseRaw) {
            null -> if (replaceGlobalSettings) incoming else current
            currentRaw -> current
            incomingRaw -> incoming
            else -> root(baseRaw)
        }
        val identities = if (restoredIdMap != null) mutableMapOf() else objectField(current, "conversationIdentities").toMutableMap()
        val policies = if (restoredIdMap != null) mutableMapOf() else objectField(current, "conversationCombined").toMutableMap()
        val deferred = (objectField(current, "deferredConversationCombined") + objectField(incoming, "deferredConversationCombined")).toMutableMap()
        val entries = snapshot?.conversations ?: legacyEntries(incoming, incomingRaw.orEmpty())
        val incomingEfforts = objectField(incoming, "conversationIntelligenceEffort")
        val incomingDetails = objectField(incoming, "conversationAnswerDetail")
        val incomingIdentities = objectField(incoming, "conversationIdentities")
        val incomingDeletions = objectField(incoming, "combinedSettingsDeletions")
        val currentDeletions = objectField(current, "combinedSettingsDeletions")
        val blockedPreferenceIdentities = deletionIdentities(current, currentDeletions) +
            deletionIdentities(incoming, incomingDeletions) +
            entries.filter { it.sourceChatId.toString() in incomingDeletions }.map { it.identity }
        val deferredEfforts = (objectField(current, "deferredConversationIntelligenceEffort") + objectField(incoming, "deferredConversationIntelligenceEffort"))
            .filterKeys { it.isNotBlank() && it !in blockedPreferenceIdentities }.toMutableMap()
        val deferredDetails = (objectField(current, "deferredConversationAnswerDetail") + objectField(incoming, "deferredConversationAnswerDetail"))
            .filterKeys { it.isNotBlank() && it !in blockedPreferenceIdentities }.toMutableMap()
        val efforts = if (restoredIdMap != null) {
            mutableMapOf()
        } else {
            objectField(current, "conversationIntelligenceEffort").filterKeys { it.toIntOrNull() in existingChatIds }.toMutableMap()
        }
        val details = if (restoredIdMap != null) {
            mutableMapOf()
        } else {
            objectField(current, "conversationAnswerDetail").filterKeys { it.toIntOrNull() in existingChatIds }.toMutableMap()
        }
        fun incomingDetail(sourceId: Int, record: PortableConversationCombinedSettings?): ResponseDetail? {
            if (sourceId.toString() in incomingDeletions) return null
            record?.answerDetail?.let { return it }
            if (snapshot != null && (record == null || (incomingIdentities[sourceId.toString()] as? JsonPrimitive)?.contentOrNull != record.identity)) return null
            return detailAt(incomingDetails, sourceId)
        }
        fun incomingEffort(sourceId: Int, record: PortableConversationCombinedSettings?): IntelligenceEffort? {
            if (sourceId.toString() in incomingDeletions) return null
            record?.intelligenceEffort?.let { return it }
            // Older snapshots may have the preference only in generic settings.
            // When a snapshot is present, require the exact matching identity.
            if (snapshot != null &&
                (record == null || (incomingIdentities[sourceId.toString()] as? JsonPrimitive)?.contentOrNull != record.identity)
            ) {
                return null
            }
            return effortAt(incomingEfforts, sourceId)
        }
        if (restoredIdMap != null) {
            require(restoredIdMap.keys.all { it > 0 } && restoredIdMap.values.all { it > 0 } && restoredIdMap.values.toSet().size == restoredIdMap.size)
            val byId = entries.associateBy { it.sourceChatId }
            val restoredIdentities = HashSet<String>()
            restoredIdMap.forEach { (sourceId, targetId) ->
                val record = byId[sourceId]
                val identity = record?.identity
                    ?: (incomingIdentities[sourceId.toString()] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
                    ?: UUID.randomUUID().toString()
                require(restoredIdentities.add(identity)) { "Duplicate restored conversation identity." }
                identities[targetId.toString()] = JsonPrimitive(identity)
                if (identity !in blockedPreferenceIdentities && sourceId.toString() !in incomingDeletions) {
                    // A settings-first import is newer than the later conversation payload.
                    // Unknown future names remain dormant and round-trippable.
                    val deferredEffort = effortNamed(deferredEfforts[identity])
                    (deferredEffort ?: incomingEffort(sourceId, record))?.let { efforts[targetId.toString()] = JsonPrimitive(it.name) }
                    if (deferredEffort != null) deferredEfforts.remove(identity)
                    val deferredDetail = detailNamed(deferredDetails[identity])
                    (deferredDetail ?: incomingDetail(sourceId, record))?.let { details[targetId.toString()] = JsonPrimitive(it.name) }
                    if (deferredDetail != null) deferredDetails.remove(identity)
                }
                val policy = record?.settings ?: ConversationCombinedSettings()
                policies[targetId.toString()] = deferred.remove(identity) ?: json.encodeToJsonElement(ConversationCombinedSettingsSerializer, policy)
            }
            entries.filter { it.sourceChatId !in restoredIdMap }.forEach {
                deferred[it.identity] = json.encodeToJsonElement(ConversationCombinedSettingsSerializer, it.settings)
                if (it.identity !in blockedPreferenceIdentities) {
                    incomingEffort(it.sourceChatId, it)?.let { effort -> deferredEfforts.putIfAbsent(it.identity, JsonPrimitive(effort.name)) }
                    incomingDetail(it.sourceChatId, it)?.let { detail -> deferredDetails.putIfAbsent(it.identity, JsonPrimitive(detail.name)) }
                }
            }
        } else {
            // Index live chats once. Keep duplicates ambiguous even when a third chat has the same identity.
            val liveByIdentity = HashMap<String, String?>()
            identities.forEach { (id, value) ->
                val identity = (value as? JsonPrimitive)?.contentOrNull ?: return@forEach
                if (id.toIntOrNull() in existingChatIds) {
                    liveByIdentity[identity] = if (identity in liveByIdentity) null else id
                }
            }
            val preferenceIds = snapshot?.conversations?.map { it.sourceChatId } ?: (incomingEfforts.keys + incomingDetails.keys).mapNotNull(String::toIntOrNull)
            val byId = entries.associateBy { it.sourceChatId }
            preferenceIds.forEach { sourceId ->
                val record = byId[sourceId]
                val identity = if (snapshot != null) record?.identity else (incomingIdentities[sourceId.toString()] as? JsonPrimitive)?.contentOrNull
                if (identity.isNullOrBlank() || identity in blockedPreferenceIdentities) return@forEach
                val effort = incomingEffort(sourceId, record)
                val detail = incomingDetail(sourceId, record)
                val target = liveByIdentity[identity]?.takeUnless { it in currentDeletions }
                if (target == null) {
                    effort?.let { deferredEfforts[identity] = JsonPrimitive(it.name) }
                    detail?.let { deferredDetails[identity] = JsonPrimitive(it.name) }
                } else {
                    effort?.let {
                        efforts[target] = JsonPrimitive(it.name)
                        deferredEfforts.remove(identity)
                    }
                    detail?.let {
                        details[target] = JsonPrimitive(it.name)
                        deferredDetails.remove(identity)
                    }
                }
            }
            entries.forEach { record ->
                val matching = liveByIdentity[record.identity]
                if (matching != null) {
                    val previous = policies[matching]?.let { json.decodeFromJsonElement(ConversationCombinedSettingsSerializer, it) }
                    val incomingSettings = record.settings
                    val adopted = if (previous != null && previous.isSupported && incomingSettings.isSupported && previous.copy(revision = 0) != incomingSettings.copy(revision = 0)) {
                        incomingSettings.copy(revision = maxOf(incomingSettings.revision, Math.addExact(previous.revision, 1)))
                    } else if (previous != null && previous.isSupported && incomingSettings.isSupported) {
                        incomingSettings.copy(revision = maxOf(previous.revision, incomingSettings.revision))
                    } else {
                        incomingSettings
                    }
                    policies[matching] = json.encodeToJsonElement(ConversationCombinedSettingsSerializer, adopted)
                    deferred.remove(record.identity)
                } else {
                    deferred[record.identity] = json.encodeToJsonElement(ConversationCombinedSettingsSerializer, record.settings)
                }
            }
        }
        return JsonObject(
            base.filterKeys { it !in ownedKeys } + mapOf(
                "conversationCombined" to JsonObject(policies),
                "conversationIdentities" to JsonObject(identities),
                "conversationIntelligenceEffort" to JsonObject(efforts),
                "conversationAnswerDetail" to JsonObject(details),
                "deferredConversationCombined" to JsonObject(deferred),
                "deferredConversationIntelligenceEffort" to JsonObject(deferredEfforts),
                "deferredConversationAnswerDetail" to JsonObject(deferredDetails),
                "combinedSettingsJournal" to if (restoredIdMap == null && !replaceGlobalSettings) objectField(current, "combinedSettingsJournal") else JsonObject(emptyMap()),
                "combinedSettingsDeletions" to if (restoredIdMap == null) objectField(current, "combinedSettingsDeletions") else JsonObject(emptyMap())
            )
        ).toString()
    }

    private fun legacyEntries(incoming: JsonObject, raw: String): List<PortableConversationCombinedSettings> {
        val identities = objectField(incoming, "conversationIdentities")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        return objectField(incoming, "conversationCombined").mapNotNull { (key, payload) ->
            val id = key.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val identity = (identities[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: "legacy:$digest:$id"
            PortableConversationCombinedSettings(identity, id, json.decodeFromJsonElement(ConversationCombinedSettingsSerializer, payload))
        }
    }

    private fun deletionIdentities(root: JsonObject, deletions: JsonObject): Set<String> {
        val identities = objectField(root, "conversationIdentities")
        return deletions.flatMap { (id, expected) -> listOf(expected, identities[id]) }
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.toSet()
    }

    private fun effortAt(efforts: JsonObject, id: Int): IntelligenceEffort? = effortNamed(efforts[id.toString()])

    private fun effortNamed(value: JsonElement?): IntelligenceEffort? {
        val name = (value as? JsonPrimitive)?.contentOrNull
        return IntelligenceEffort.entries.firstOrNull { it.name == name }
    }

    private fun detailAt(details: JsonObject, id: Int): ResponseDetail? = detailNamed(details[id.toString()])

    private fun detailNamed(value: JsonElement?): ResponseDetail? {
        val name = (value as? JsonPrimitive)?.contentOrNull
        return ResponseDetail.entries.firstOrNull { it.name == name }
    }

    private fun root(raw: String?): JsonObject = json.parseToJsonElement(FeatureSettingsJson.normalize(raw ?: "{}")) as JsonObject
    private fun objectField(root: JsonObject, name: String): JsonObject = root[name] as? JsonObject ?: JsonObject(emptyMap())
}
