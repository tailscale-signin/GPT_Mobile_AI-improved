package dev.chungjungsoo.gptmobile.data.rag

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory
import dev.chungjungsoo.gptmobile.data.memory.MemoryGraphRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Encrypted, atomic persistence using the existing Keystore vault; no Room schema changes. */
@Singleton
class FactVaultRepository @Inject constructor(
    private val vault: SecretVault,
    private val graph: KnowledgeGraphEngine,
    private val preferences: FactVaultPreferenceStore? = null,
    private val persistentGraph: MemoryGraphRepository? = null,
    private val semantic: LocalSemanticMemory? = null,
    private val scopes: dev.chungjungsoo.gptmobile.data.knowledge.MemoryScopeResolver? = null,
    private val durable: dev.chungjungsoo.gptmobile.data.memory.v2.MemoryRepository? = null,
    private val searchEvidence: dev.chungjungsoo.gptmobile.data.research.ScopedSearchEvidenceStore? = null,
    private val assistant: dagger.Lazy<dev.chungjungsoo.gptmobile.data.workspace.AssistFeedStore>? = null,
    private val replyPatterns: dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionVault? = null
) {
    private val mutex = Mutex()
    private val enrichmentMutex = Mutex()
    private val indexScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val indexMutex = Mutex()
    private var indexJob: kotlinx.coroutines.Job? = null
    private var policyGeneration = 0L
    private var loadedStoreGeneration: Long? = null

    private fun scheduleIndexes(snapshot: FactVaultSnapshot) {
        indexJob?.cancel()
        indexJob = indexScope.launch {
            try {
                indexMutex.withLock {
                    val generation = durable?.generation() ?: 0
                    do {
                        kotlinx.coroutines.flow.combine(dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.active, dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.availability) { active, _ -> active == 0 && !dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.isExclusiveBusy }.first { it }
                        refreshDerivedIndexes(snapshot)
                        kotlinx.coroutines.yield()
                    } while (_state.value == snapshot && semantic?.status?.value?.let { it.available && it.indexed < it.total } == true)
                    if (_state.value == snapshot && _indexWarning.value == null) durable?.acknowledgeIndexes(generation)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _indexWarning.value = "Memory is saved. Search indexing will retry when memory is opened."
            }
        }
    }
    private val enrichedMessages = linkedSetOf<String>()
    private val capturedAcceptedMessages = linkedMapOf<String, String>()

    @Volatile private var hasLoaded = false
    private var indexedFacts: List<VaultFact>? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(FactVaultSnapshot())
    val state = _state.asStateFlow()
    private val _indexWarning = MutableStateFlow<String?>(null)
    val indexWarning = _indexWarning.asStateFlow()

    suspend fun scopeForChat(chatId: Int) = scopes?.resolve(chatId) ?: dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope()

    /** Metadata-only warmup. It never creates a vault, captures facts or starts native indexing. */
    suspend fun ensureLoadedReadOnly() = mutex.withLock {
        val authoritative = durable?.read()
        if (authoritative != null) {
            _state.value = authoritative
            hasLoaded = true
        } else {
            val bytes = vault.read(VAULT_REFERENCE) ?: run {
                _state.value = FactVaultSnapshot()
                hasLoaded = false
                return@withLock
            }
            try {
                val snapshot = decodeSnapshot(bytes)
                require(snapshot.version == 1) { "Unsupported memory storage version." }
                _state.value = snapshot
                hasLoaded = true
            } finally {
                bytes.fill(0)
            }
        }
    }

    suspend fun load() = mutex.withLock {
        loadLocked()
        val protected = protectedSnapshot(_state.value, scopes?.privacyLockedChatIds().orEmpty())
        if (protected != _state.value) persist(protected)
    }

    suspend fun setEnabled(enabled: Boolean) = mutex.withLock {
        loadLocked()
        policyGeneration++
        persist(_state.value.copy(enabled = enabled))
    }

    suspend fun updateSettings(settings: FactVaultSettings) = mutex.withLock {
        loadLocked()
        policyGeneration++
        persist(_state.value.copy(settings = settings.normalized()))
    }

    suspend fun setFactEnabled(id: String, enabled: Boolean) = mutex.withLock {
        loadLocked()
        persist(reviewedSnapshot(_state.value, setOf(id), enabled))
    }

    suspend fun pin(id: String, pinned: Boolean) = mutex.withLock {
        loadLocked()
        persist(_state.value.copy(facts = _state.value.facts.map { if (it.id == id) it.copy(pinned = pinned) else it }))
    }

    suspend fun deleteFact(id: String, eraseHistory: Boolean = false, expectedRevision: Int? = null) = mutex.withLock {
        loadLocked()
        val current = _state.value
        val removed = current.facts.firstOrNull { it.id == id } ?: return@withLock
        require(expectedRevision == null || removed.revision == expectedRevision) { "This memory has changed. Review it again." }
        // Dependent suggestions lose their evidence. Unrelated facts from the same chat stay intact.
        val victims = current.facts.filter { it.id == id || id in it.pendingReplacements }
        val ids = victims.mapTo(mutableSetOf()) { it.id }
        val suppressed = current.suppressedIds + ids + victims.map { scopedFactId(it.fact, it.scope) }
        val keys = victims.flatMap { fact ->
            (fact.evidenceSources + listOfNotNull(sourceKey(fact.sourceChatId, fact.sourceMessageId))).map { "${fact.scope}:$it" }
        }
        val suppressedMessages = current.suppressedMessages + keys
        val retained = current.withoutFacts(ids)
        val next = current.copy(
            facts = retained,
            topics = current.topics.filterNot { scopedFactId(topicFact(it.label), it.scope) in suppressed }.mapNotNull { topic ->
                val remaining = topic.messageKeys.filterTo(mutableSetOf()) { "${topic.scope}:$it" !in suppressedMessages }
                if (remaining.isEmpty()) null else topic.copy(messageKeys = remaining)
            },
            suppressedIds = suppressed,
            suppressedEvidence = current.suppressedEvidence + victims.filter { it.evidenceHash.isNotBlank() }.map { "${it.scope}:${it.evidenceHash}" },
            suppressedMessages = suppressedMessages
        )
        policyGeneration++
        if (eraseHistory) {
            indexJob?.cancel()
            indexMutex.withLock {
                indexedFacts = null
                graph.clear()
                semantic?.clearFacts()
                persist(next, eraseRevisions = ids)
            }
        } else {
            persist(next)
        }
    }

    suspend fun moveFact(id: String, expectedRevision: Int, destination: String) = mutex.withLock {
        loadLocked()
        val current = protectedSnapshot(_state.value, scopes?.privacyLockedChatIds().orEmpty())
        val old = requireNotNull(current.facts.singleOrNull { it.id == id && it.revision == expectedRevision }) { "Review the current memory before moving it." }
        require(destination == "personal" || destination.startsWith("project:") && destination.length > 8 && ":branch:" !in destination)
        require(!old.scope.startsWith("private:") && ":branch:" !in old.scope && old.memoryType !in setOf("QUESTION_STYLE", "ROUTINE")) { "This memory is locked to its source." }
        require(old.librarySection(System.currentTimeMillis()) == LibrarySection.SAVED && !current.hasScheduledChange(id) && current.facts.none { id in it.pendingReplacements }) { "Resolve changes before moving this memory." }
        require(current.facts.none { it.scope == destination && it.fact.target.name.equals(old.fact.target.name, true) }) { "This memory already exists at the destination." }
        val moved = old.copy(scope = destination, revision = old.revision + 1)
        persist(current.copy(facts = current.facts.map { if (it.id == id) moved else it }))
    }

    /** Cancelling a future change also restores the original expiry on every retained predecessor. */
    private fun FactVaultSnapshot.withoutFacts(ids: Set<String>): List<VaultFact> {
        if (ids.isEmpty()) return facts
        val now = System.currentTimeMillis()
        val cancelled = facts.filter { it.id in ids && (it.validFromMillis ?: 0L) > now }
            .flatMap { replacement -> replacement.scheduledReplacements.keys.map { it to replacement } }.toMap()
        return facts.filterNot { it.id in ids }.map { fact ->
            val replacement = cancelled[fact.id]
            when {
                replacement != null && fact.validUntilMillis == replacement.validFromMillis ->
                    fact.copy(validUntilMillis = replacement.scheduledReplacements[fact.id], revision = fact.revision + 1)
                fact.scheduledReplacements.keys.any { it in ids } ->
                    fact.copy(scheduledReplacements = fact.scheduledReplacements - ids, revision = fact.revision + 1)
                else -> fact
            }
        }
    }

    suspend fun forgetChat(chatId: Int, preventFutureCapture: Boolean = false) = mutex.withLock {
        loadLocked()
        persistentGraph?.releaseChatEntities(chatId)
        indexedFacts = null
        val current = protectedSnapshot(_state.value, scopes?.privacyLockedChatIds().orEmpty())
        val scope = scopeForChat(chatId).key
        val forgotten = scopes?.messageKeys(chatId).orEmpty().mapTo(mutableSetOf()) { "$scope:$it" }
        fun belongsToChat(key: String) = key.startsWith("$chatId:")
        val removed = mutableSetOf<String>()
        val remaining = mutableMapOf<String, Set<String>>()
        for (fact in current.facts) {
            val sources = fact.evidenceSources + listOfNotNull(sourceKey(fact.sourceChatId, fact.sourceMessageId), fact.lastSourceKey.takeIf { it.isNotBlank() })
            if (fact.sourceChatId != chatId && sources.none(::belongsToChat)) continue
            sources.filter(::belongsToChat).forEach { forgotten += "${fact.scope}:$it" }
            val kept = sources.filterNotTo(linkedSetOf(), ::belongsToChat)
            if (kept.isEmpty()) removed += fact.id else remaining[fact.id] = kept
        }
        // A proposal cannot be reviewed once its comparison target has been forgotten.
        current.facts.filter { it.pendingReplacements.keys.any(removed::contains) }.forEach { removed += it.id }
        val retained = current.withoutFacts(removed).map { fact ->
            val evidence = remaining[fact.id] ?: return@map fact
            val primary = sourceKey(fact.sourceChatId, fact.sourceMessageId)?.takeIf { it in evidence } ?: evidence.first()
            fact.copy(
                evidenceSources = evidence,
                occurrences = evidence.size,
                sourceChatId = primary.substringBefore(':').toIntOrNull() ?: 0,
                sourceMessageId = primary.substringAfter(':').toIntOrNull() ?: 0,
                lastSourceKey = fact.lastSourceKey.takeIf { it in evidence } ?: evidence.last()
            )
        }
        val topics = current.topics.mapNotNull { topic ->
            topic.messageKeys.filter(::belongsToChat).forEach { forgotten += "${topic.scope}:$it" }
            val kept = topic.messageKeys.filterNotTo(mutableSetOf(), ::belongsToChat)
            if (kept.isEmpty()) null else topic.copy(messageKeys = kept)
        }
        policyGeneration++
        persist(
            current.copy(
                facts = retained,
                topics = topics,
                suppressedIds = current.suppressedIds + removed,
                suppressedMessages = current.suppressedMessages + forgotten,
                suppressedChats = if (preventFutureCapture) current.suppressedChats + chatId else current.suppressedChats
            ),
            eraseRevisions = removed
        )
    }

    suspend fun forgetScope(scope: String) = mutex.withLock {
        loadLocked()
        persistentGraph?.releaseScopeEntities(scope)
        indexedFacts = null
        val current = _state.value
        val removed = current.facts.filter { it.scope == scope || it.scope.startsWith("$scope:branch:") }
        persist(current.copy(facts = current.facts - removed.toSet(), topics = current.topics.filterNot { it.scope == scope || it.scope.startsWith("$scope:branch:") }, suppressedIds = current.suppressedIds + removed.map { it.id }, suppressedEvidence = current.suppressedEvidence + removed.filter { it.evidenceHash.isNotBlank() }.map { "$scope:${it.evidenceHash}" }))
    }

    suspend fun clear() {
        clearFacts()
        replyPatterns?.reset()
        // Evidence authorization reads recall consent, so never hold the
        // fact mutex while waiting for the evidence vault.
        searchEvidence?.shared?.clear()
    }

    private suspend fun clearFacts() = mutex.withLock {
        if (durable != null) loadLocked()
        // Keep deletion markers so an older backup cannot silently resurrect erased memory.
        val previous = _state.value
        val cleared = FactVaultSnapshot(
            enabled = false,
            settings = FactVaultSettings(allowCloudRecall = false),
            suppressedIds = previous.suppressedIds + previous.facts.map { it.id },
            suppressedEvidence = previous.suppressedEvidence + previous.facts.filter { it.evidenceHash.isNotBlank() }.map { "${it.scope}:${it.evidenceHash}" },
            suppressedMessages = previous.suppressedMessages + previous.facts.flatMap { fact -> (fact.evidenceSources + sourceKey(fact.sourceChatId, fact.sourceMessageId)).map { "${fact.scope}:$it" } },
            suppressedChats = previous.suppressedChats
        )
        // Legacy recovery permits clearing an unreadable snapshot explicitly.
        persist(cleared, allowUnreadablePrevious = true, discardHistory = true)
        if (durable != null) {
            // The verified Room authority no longer needs the pre-migration recovery copy.
            val stale = runCatching { vault.references().filter { it == VAULT_REFERENCE || it.startsWith("memory-part-") } }.getOrDefault(emptyList())
            stale.forEach { reference -> runCatching { vault.delete(reference) } }
        }
        indexJob?.cancel()
        persistentGraph?.clear()
        semantic?.clearFacts()
        enrichedMessages.clear()
    }

    /** Nonmutating snapshot for background preview; semantic work is opt-in and never runs on the UI thread. */
    suspend fun recallReadOnly(query: String, chatId: Int, messageId: Int = 0, isLocal: Boolean = false, includeLocalOnly: Boolean = false, previousContext: String = "", useSemantic: Boolean = false, effort: IntelligenceEffort? = null): FactRecall {
        if (chatId <= 0 || !hasLoaded) return FactRecall()
        val boundary = scopeForChat(chatId)
        if (boundary.isTemporary) return FactRecall()
        val snapshot = _state.value
        val settings = snapshot.settings.normalized()
        if (!snapshot.enabled || !settings.recallEnabled || !isLocal && !settings.allowCloudRecall) return FactRecall()
        val now = System.currentTimeMillis()
        val history = MemoryRecallPolicy.requestsHistory(query)
        val candidates = snapshot.facts.filter {
            MemoryEligibility.accepts(it, settings, chatId, messageId, isLocal, includeLocalOnly, now, history) &&
                boundary.acceptsSource(it) &&
                boundary.accepts(it.scope)
        }

        val semanticScores = if (useSemantic && effort != IntelligenceEffort.INSTANT && settings.semanticRecall && !dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.isExclusiveBusy && query.length <= MAX_QUERY_CHARS) {
            memorySimilarityOrEmpty {
                semantic?.search(query, boundary.key, includePersonal = boundary.includePersonal, inheritedScopes = boundary.inheritedScopes, eligibleFacts = candidates, cachedOnly = effort == IntelligenceEffort.FAST).orEmpty()
            }
        } else {
            emptyMap()
        }
        val selected = MemoryRecallPolicy.selectTurn(query, candidates, settings, previousContext, now, semanticScores, effort = effort)
        // Policy/fact mutation while ranking makes the entire preview ineligible.
        return if (_state.value.sameRecallInputs(snapshot)) FactRecall(selected, includesHistory = history) else FactRecall()
    }

    suspend fun prepareTurn(query: String, chatId: Int, messageId: Int, isLocal: Boolean = false, capture: Boolean = true, scope: String? = null, previousContext: String = "", includeLocalOnly: Boolean = false, recall: Boolean = true, effort: IntelligenceEffort? = null): FactRecall = withContext(Dispatchers.Default) {
        mutex.withLock {
            val boundary = scopeForChat(chatId)
            if (boundary.isTemporary) return@withLock FactRecall()
            val scope = scope ?: boundary.key
            require(scopes == null || scope == boundary.key) { "The supplied scope must match the conversation." }
            val recallBoundary = if (scopes == null) boundary.copy(key = scope) else boundary
            loadLocked()
            if (!_state.value.enabled) return@withLock FactRecall()
            require(dev.chungjungsoo.gptmobile.data.knowledge.MemoryPrivacyPolicy.validScope(scope))
            val original = protectedSnapshot(_state.value, boundary.privateChatIds)
            val settings = original.settings.normalized()
            val now = System.currentTimeMillis()
            val cutoff = if (settings.retentionDays > 0) now - settings.retentionDays * 86_400_000L else 0L
            var current = original.copy(facts = original.facts.filter { it.source == "manual" || it.pinned || it.savedAtMillis == 0L || maxOf(it.savedAtMillis, it.lastSeenMillis) >= cutoff })
            val acceptedKey = sourceKey(chatId, messageId)?.let { "$scope:$it" }
            val acceptedHash = if (capture && acceptedKey != null) dev.chungjungsoo.gptmobile.data.research.researchHash(query) else null
            val captureThisTurn = capture &&
                settings.learningEnabled &&
                chatId !in current.suppressedChats &&
                "$scope:$chatId:$messageId" !in current.suppressedMessages &&
                (acceptedKey == null || capturedAcceptedMessages[acceptedKey] != acceptedHash)
            if (captureThisTurn) {
                val automatic = MemoryLearning.extract(query.take(MAX_QUERY_CHARS), settings.captureSensitivity, settings.meaningAwareMemory)
                if (settings.learnRecurringTopics) {
                    // Explicitly extracted facts already carry reinforcement. Do not create
                    // redundant topic memories from “I live”, “I prefer”, etc.
                    val topicInput = automatic.fold(query.take(MAX_QUERY_CHARS)) { text, fact ->
                        fact.relation.context.takeIf { it.isNotBlank() }?.let { text.replace(it, "", ignoreCase = true) } ?: text
                    }
                    // Drop stale or forgotten evidence before testing the repetition threshold.
                    val retained = current.topics.mapNotNull { topic ->
                        if (topic.lastSeenMillis < cutoff) return@mapNotNull null
                        if (current.suppressedMessages.isEmpty()) return@mapNotNull topic
                        val keys = topic.messageKeys.filterNotTo(mutableSetOf()) { "${topic.scope}:$it" in current.suppressedMessages }
                        if (keys.isEmpty()) null else topic.copy(messageKeys = keys)
                    }
                    val evidence = RecurringTopicLearning.observe(retained, topicInput, chatId, messageId, scope, now)
                        .filterNot { scopedFactId(topicFact(it.label), it.scope) in current.suppressedIds }
                    current = current.withTopicEvidence(evidence, scope, sourceKey(chatId, messageId), settings.topicRepetitions)
                    val topics = evidence.filter { it.scope == scope && it.messageKeys.size >= settings.topicRepetitions }
                        .filter { sourceKey(chatId, messageId) in it.messageKeys }
                        .map { topicFact(it.label) }
                    current = mergeAutomatic(current, topics, chatId, messageId, scope, "recurring_topic", now, effort)
                }
                current = mergeAutomatic(current, automatic, chatId, messageId, scope, "user_message", now, effort)
            }
            if (current != original) persist(current)
            if (captureThisTurn && acceptedKey != null && acceptedHash != null) {
                if (assistant != null &&
                    settings.useInAssistant &&
                    scope == "personal" &&
                    boundary.key == scope &&
                    !boundary.privacyLocked &&
                    settings.learnRecurringTopics &&
                    !settings.sameChatOnly &&
                    chatId > 0 &&
                    messageId > 0 &&
                    "$scope:$chatId:$messageId" !in current.suppressedMessages &&
                    chatId !in boundary.privateChatIds &&
                    !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
                ) {
                    assistant.get().learn(query, chatId, messageId, now, current)
                }
                // Only the latest version is a duplicate. Reverting an edit must restore the original vote.
                capturedAcceptedMessages.remove(acceptedKey)
                capturedAcceptedMessages[acceptedKey] = acceptedHash
                while (capturedAcceptedMessages.size > 2048) capturedAcceptedMessages.remove(capturedAcceptedMessages.keys.first())
            }
            if (!recall || !settings.recallEnabled || (!isLocal && !settings.allowCloudRecall)) return@withLock FactRecall()
            val history = MemoryRecallPolicy.requestsHistory(query)
            val candidates = current.facts.filter {
                MemoryEligibility.accepts(it, settings, chatId, messageId, isLocal, includeLocalOnly, now, history) &&
                    boundary.acceptsSource(it) &&
                    recallBoundary.accepts(it.scope)
            }

            // The preview and execution use identical count, duplicate and token-budget policies.
            val semanticScores = if (effort != IntelligenceEffort.INSTANT && settings.semanticRecall && query.length <= MAX_QUERY_CHARS) {
                memorySimilarityOrEmpty {
                    semantic?.search(query, scope, includePersonal = recallBoundary.includePersonal, inheritedScopes = recallBoundary.inheritedScopes, eligibleFacts = candidates, cachedOnly = effort == IntelligenceEffort.FAST).orEmpty()
                }
            } else {
                emptyMap()
            }
            val selected = MemoryRecallPolicy.selectTurn(query, candidates, settings, previousContext, now, semanticScores, effort = effort)
            FactRecall(selected, includesHistory = history)
        }
    }

    private fun VaultFact.referencesTopicSource(key: String): Boolean =
        lastSourceKey == key || key in evidenceSources || sourceKey(sourceChatId, sourceMessageId) == key

    /** Retract edited questions from promoted facts as well as from the topic counter. */
    private fun FactVaultSnapshot.withTopicEvidence(
        evidence: List<MemoryTopicEvidence>,
        scope: String,
        key: String?,
        threshold: Int
    ): FactVaultSnapshot {
        val next = copy(topics = evidence)
        if (key == null) return next
        val affected = topics.filter { it.scope == scope && key in it.messageKeys }.mapTo(mutableSetOf()) { topicName(it.label) }
        // Promoted facts keep up to 64 sources plus the original, beyond the last 16 topic votes.
        for (record in facts) {
            if (record.scope == scope && record.source == "recurring_topic" && record.referencesTopicSource(key)) {
                affected += record.fact.target.name
            }
        }
        if (affected.isEmpty()) return next
        val updated = evidence.filter { it.scope == scope }.associate { topicName(it.label) to it.messageKeys }
        val withdrawn = affected.filter { key !in updated[it].orEmpty() }.associateWith { updated[it].orEmpty() }
        if (withdrawn.isEmpty()) return next
        val retained = facts.mapNotNull { record ->
            if (record.scope != scope ||
                record.source != "recurring_topic" ||
                record.pinned ||
                record.supersededBy != null ||
                (!record.enabled && !record.awaitingReview)
            ) {
                return@mapNotNull record
            }
            val votes = withdrawn[record.fact.target.name] ?: return@mapNotNull record
            if (votes.size < threshold) return@mapNotNull null
            if (!record.referencesTopicSource(key)) return@mapNotNull record
            val original = sourceKey(record.sourceChatId, record.sourceMessageId)
            val sources = (record.evidenceSources - key).ifEmpty { setOf(votes.last()) }
            val primary = original?.takeUnless { it == key } ?: sources.first()
            record.copy(
                sourceChatId = primary.substringBefore(':').toIntOrNull() ?: 0,
                sourceMessageId = primary.substringAfter(':').toIntOrNull() ?: 0,
                evidenceSources = sources,
                lastSourceKey = record.lastSourceKey.takeUnless { it == key } ?: sources.last(),
                occurrences = (record.occurrences - 1).coerceAtLeast(1)
            )
        }
        return next.copy(facts = retained)
    }

    /** Queue preflight mirrors enrichment privacy/eligibility; the worker still rechecks before inference. */
    suspend fun canEnrich(message: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2): Boolean = mutex.withLock {
        loadLocked()
        val boundary = scopeForChat(message.chatId)
        val state = _state.value
        state.enabled &&
            !boundary.isTemporary &&
            message.platformType == null &&
            state.settings.learningEnabled &&
            state.settings.localModelLearning &&
            message.chatId !in state.suppressedChats &&
            "${boundary.key}:${sourceKey(message.chatId, message.id)}" !in state.suppressedMessages &&
            MemoryLearning.statements(message.content.take(MAX_QUERY_CHARS)).isNotEmpty()
    }

    /** Serializes enrichment across parallel AI profiles and rechecks settings after inference. */
    suspend fun enrichTurn(message: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2, extract: suspend (String) -> JsonObject?): Int? = enrichTurn(message, completeSemantic = true, extract = extract)

    suspend fun enrichTurn(message: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2, completeSemantic: Boolean, extract: suspend (String) -> JsonObject?): Int? = enrichmentMutex.withLock enrichment@{
        val boundary = scopeForChat(message.chatId)
        if (boundary.isTemporary) return@enrichment null
        val scope = boundary.key
        val key = "$scope:${message.chatId}:${message.id}:${evidenceHash(message.content)}"
        val capturedPolicyGeneration = policyGeneration
        val input = mutex.withLock {
            loadLocked()
            val state = _state.value
            if (!state.enabled || message.chatId in state.suppressedChats || !state.settings.learningEnabled || !state.settings.localModelLearning || key in enrichedMessages || "$scope:${sourceKey(message.chatId, message.id)}" in state.suppressedMessages) return@withLock ""
            MemoryLearning.statements(message.content.take(MAX_QUERY_CHARS)).joinToString(".\n")
        }
        if (input.isBlank()) return@enrichment null
        val response = extract(input) ?: return@enrichment null
        mutex.withLock {
            loadLocked()
            val current = _state.value
            if (capturedPolicyGeneration != policyGeneration || !current.enabled || !current.settings.learningEnabled || !current.settings.localModelLearning) return@withLock null
            if (scopeForChat(message.chatId) != boundary || scopes?.sourceUnchanged(message) == false) return@withLock null
            val facts = MemoryLearning.modelObservations(input, response, current.settings.captureSensitivity)
                .filter { current.settings.meaningAwareMemory || it.relation.relationType != "MEMORY_EPISODE" }
            val merged = mergeAutomatic(current, facts, message.chatId, message.id, scope, if (completeSemantic) "local_model_observation" else "local_extractor_observation", System.currentTimeMillis())
            if (merged != current) persist(merged)
            val previous = current.facts.associateBy { it.id }
            val written = merged.facts.count { it.id !in previous }
            val updated = merged.facts.count { previous[it.id]?.let { old -> old != it } == true }
            AppLogRecorder.record("Memory", "ENRICHMENT_RECORDS · message=${message.id} · examined=${facts.size} · written=$written · updated=$updated · skipped=${(facts.size - written - updated).coerceAtLeast(0)}")
            if (completeSemantic) enrichedMessages += key
            while (enrichedMessages.size > 128) enrichedMessages.remove(enrichedMessages.first())
            written + updated
        }
    }

    private suspend fun mergeAutomatic(current: FactVaultSnapshot, candidates: List<KnowledgeFact>, chatId: Int, messageId: Int, scope: String, source: String, now: Long, effort: IntelligenceEffort? = null): FactVaultSnapshot {
        if (chatId in current.suppressedChats || "$scope:${sourceKey(chatId, messageId)}" in current.suppressedMessages) return current
        val config = current.settings.normalized()
        val facts = current.facts.toMutableList()
        var admitted = if (messageId > 0) facts.count { it.sourceChatId == chatId && it.sourceMessageId == messageId && it.scope == scope && it.source in setOf("user_message", "local_model_observation", "local_extractor_observation", "recurring_topic") } else 0
        for (candidate in candidates.distinctBy(::factId)) {
            if (admitted >= config.maxCapturePerMessage) break
            val fact = normalizeFact(candidate)
            val meaning = if (config.meaningAwareMemory) {
                MemoryLearning.meaning(candidate.relation.context) ?: candidate.target.attributes["memoryKind"]
                    ?.takeIf { source == "local_model_observation" && it in setOf("INTENT", "DECISION", "REQUIREMENT", "FAILURE", "CORRECTION") }
                    ?.let { MemoryMeaning(kind = it, evidenceQuote = candidate.relation.context, status = "PROPOSED") }
            } else {
                null
            }
            if (!config.acceptsCapture(fact.relation.relationType, meaning?.kind)) continue
            val meaningNeedsReview = meaning?.kind == "CORRECTION" || meaning?.status == "PROPOSED"
            val stableId = scopedFactId(fact, scope)
            if (isMovedSource(facts, fact, scope, chatId, messageId)) continue
            val currentEpisode = currentMatch(facts, fact, scope)
            val id = currentEpisode?.id ?: newRecordId(facts, stableId)
            val evidence = evidenceHash(candidate.relation.context.ifBlank { candidate.target.name })
            if (stableId in current.suppressedIds || "$scope:$evidence" in current.suppressedEvidence) continue
            // The local model must not create a second form of an already captured statement.
            if (source in setOf("local_model_observation", "local_extractor_observation") && facts.any { it.evidenceHash == evidence && it.scope == scope }) continue
            val correctionIds = MemoryMeaningPolicy.correctionTargets(meaning, facts, scope, messageId).map { it.id }.toSet()
            val exclusive = fact.relation.relationType in setOf("LOCATED_IN", "NAMED", "TIMEZONE", "PRONOUNS", "RESPONSE_LANGUAGE")
            fun conflicts(entry: VaultFact): Boolean {
                if (entry.fact.entity.id != fact.entity.id || entry.scope != scope) return false
                val relation = entry.fact.relation.relationType
                return entry.id in correctionIds ||
                    (exclusive && relation == fact.relation.relationType) ||
                    (setOf(relation, fact.relation.relationType) == setOf("PREFERS", "AVOIDS") && entry.fact.target.id == fact.target.id)
            }
            if (messageId > 0 && facts.any { conflicts(it) && it.sourceMessageId > messageId }) continue
            val similar = if (effort != IntelligenceEffort.INSTANT && config.semanticRecall && currentEpisode == null) semantic?.search("${fact.entity.name} ${fact.relation.relationType.lowercase().replace('_', ' ')} ${fact.target.name}", scope, 12, includePersonal = false, cachedOnly = effort == IntelligenceEffort.FAST).orEmpty() else emptyMap()
            val known = currentEpisode ?: facts.firstOrNull { existing ->
                existing.supersededBy == null && existing.inPeriod(now) && MemoryConsolidation.canMerge(existing, fact, scope, similar[existing.id] ?: 0.0)
            }
            if (known != null) {
                val sourceKey = sourceKey(chatId, messageId).orEmpty()
                if (sourceKey.isNotBlank() &&
                    sourceKey !in known.evidenceSources &&
                    known.lastSourceKey != sourceKey &&
                    known.supersededBy == null &&
                    !(known.sourceChatId == chatId && known.sourceMessageId == messageId)
                ) {
                    facts[facts.indexOf(known)] = known.copy(
                        occurrences = (known.occurrences + 1).coerceAtMost(10000),
                        lastSeenMillis = now,
                        lastSourceKey = sourceKey,
                        evidenceSources = (known.evidenceSources + sourceKey).toList().takeLast(64).toSet(),
                        meaning = known.meaning ?: meaning
                    )
                }
                continue
            }
            if (facts.size >= config.maxFacts) {
                if (!config.rotateAutomaticFacts) continue
                val protectedIds = facts.flatMap { it.pendingReplacements.keys + it.scheduledReplacements.keys }.toSet()
                val victim = facts.filter { !it.pinned && it.scheduledReplacements.isEmpty() && it.pendingReplacements.isEmpty() && it.supersededBy == null && it.id !in protectedIds && !conflicts(it) && it.source in setOf("user_message", "local_model_observation", "local_extractor_observation", "recurring_topic") }
                    .minWithOrNull(compareBy<VaultFact> { it.enabled }.thenBy { it.occurrences }.thenBy { it.lastSeenMillis }) ?: continue
                facts.remove(victim)
            }
            val replacements = facts.filter { it.enabled && it.inPeriod(now) && it.supersededBy == null && conflicts(it) }
                .associate { it.id to reviewFingerprint(it) }
            facts += VaultFact(
                id, fact, enabled = !config.reviewBeforeRecall && replacements.isEmpty() && !meaningNeedsReview, awaitingReview = config.reviewBeforeRecall || replacements.isNotEmpty() || meaningNeedsReview, pendingReplacements = replacements, sourceChatId = chatId, sourceMessageId = messageId,
                savedAtMillis = now, lastSeenMillis = now, lastSourceKey = sourceKey(chatId, messageId).orEmpty(), evidenceSources = setOfNotNull(sourceKey(chatId, messageId)), source = source, confidence = if (source == "local_model_observation") 0.8f else 0.9f, scope = scope, evidenceHash = evidence,
                meaning = meaning
            )
            admitted++
        }
        return current.copy(facts = facts)
    }

    suspend fun saveManual(text: String, id: String? = null, scope: String? = null, expectedRevision: Int? = null, localOnly: Boolean? = null, memoryType: String? = null, validUntilMillis: Long? = null, clearExpiry: Boolean = false) = mutex.withLock {
        loadLocked()
        require(text.isNotBlank() && text.length <= 1000) { "Use 1–1000 characters for a memory." }
        val old = _state.value.facts.firstOrNull { it.id == id }
        val requestedScope = scope ?: old?.scope ?: "personal"
        require(dev.chungjungsoo.gptmobile.data.knowledge.MemoryPrivacyPolicy.validScope(requestedScope))
        require(old == null || (old.pendingReplacements.isEmpty() && old.supersededBy == null)) { "Resolve the change before editing." }
        require(validUntilMillis == null || validUntilMillis > (old?.validFromMillis ?: 0L)) { "Expiry must follow the start date." }
        val expiry = if (clearExpiry) null else validUntilMillis ?: old?.validUntilMillis
        if (old != null && (expiry != old.validUntilMillis || requestedScope != old.scope)) {
            require(!_state.value.hasScheduledChange(old.id)) { "Cancel the scheduled change first." }
        }
        require(expectedRevision == null || old?.revision == expectedRevision) { "This memory changed. Review the latest version." }
        require(id == null || old != null) { "This memory was removed. Add a new memory instead." }
        val fact = KnowledgeFact(
            KnowledgeEntity("user", "User", "PERSON"),
            KnowledgeRelation("user", "REMEMBERS", text.trim().lowercase(Locale.ROOT), 1f, ""),
            KnowledgeEntity(text.trim().lowercase(Locale.ROOT), text.trim(), "FACT")
        )
        val protectedOld = old?.let { dev.chungjungsoo.gptmobile.data.knowledge.MemoryPrivacyPolicy.protect(it, scopes?.privacyLockedChatIds().orEmpty()) }
        val effectiveScope = protectedOld?.scope?.takeIf { dev.chungjungsoo.gptmobile.data.knowledge.MemoryPrivacyPolicy.isPrivate(it) } ?: requestedScope
        val canonicalId = scopedFactId(fact, effectiveScope)
        require(_state.value.facts.none { it.id != old?.id && it.scope == effectiveScope && scopedFactId(it.fact, effectiveScope) == canonicalId }) { "This memory already exists. Merge the records instead." }
        // Edits keep their original ID, which may still be the hash of an older value.
        // Re-adding that older value must never replace the edited record.
        var entryId = old?.id ?: canonicalId
        while (old == null && _state.value.facts.any { it.id == entryId }) entryId = UUID.randomUUID().toString()
        val entry = VaultFact(
            entryId, fact, enabled = old?.enabled ?: true,
            sourceChatId = old?.sourceChatId ?: 0, sourceMessageId = old?.sourceMessageId ?: 0,
            savedAtMillis = System.currentTimeMillis(), source = "manual", confidence = 1f, scope = effectiveScope, pinned = old?.pinned ?: false,
            revision = (old?.revision ?: 0) + 1,
            memoryType = memoryType ?: old?.memoryType ?: "NOTE",
            meaning = MemoryLearning.meaning(text),
            localOnly = dev.chungjungsoo.gptmobile.data.knowledge.MemoryPrivacyPolicy.isPrivate(effectiveScope) || (localOnly ?: protectedOld?.localOnly ?: false),
            validFromMillis = old?.validFromMillis,
            validUntilMillis = expiry,
            awaitingReview = old?.awaitingReview ?: false,
            scheduledReplacements = old?.scheduledReplacements.orEmpty(),
            evidenceSources = old?.evidenceSources.orEmpty(),
            evidenceHash = old?.evidenceHash.orEmpty(),
            occurrences = old?.occurrences ?: 1,
            lastSeenMillis = old?.lastSeenMillis ?: System.currentTimeMillis(),
            previousValues = ((old?.previousValues.orEmpty()) + listOfNotNull(old?.fact?.target?.name?.takeIf { it != text.trim() })).takeLast(12)
        )
        val retained = _state.value.facts.filterNot { it.id == old?.id }
        require(retained.size < _state.value.settings.maxFacts) { "Memory is full." }
        persist(
            _state.value.copy(
                facts = retained + entry,
                suppressedIds = (_state.value.suppressedIds + listOfNotNull(id)) - entry.id,
                suppressedEvidence = _state.value.suppressedEvidence + if (old != null && old.fact.target.name != text.trim()) {
                    listOf(old.evidenceHash, evidenceHash(old.fact.target.name)).filter { it.isNotBlank() }.map { "${old.scope}:$it" }
                } else {
                    emptyList()
                }
            )
        )
    }

    /** One atomic user-reviewed replacement, preserving scope and correction provenance. */
    suspend fun restructure(ids: Set<String>, replacements: List<String>) = mutex.withLock {
        loadLocked()
        val current = _state.value
        val selected = current.facts.filter { it.id in ids }
        require(selected.size == ids.size && selected.isNotEmpty()) { "Select existing memories." }
        require(selected.map { it.localOnly }.distinct().size == 1) { "Memories with different sharing restrictions cannot be merged." }
        require(selected.map { it.scope }.distinct().size == 1) { "Memories in different projects cannot be merged." }
        require(selected.none { current.hasScheduledChange(it.id) || it.awaitingReview || it.supersededBy != null || it.pendingReplacements.isNotEmpty() }) { "Resolve changes before merging or splitting memories." }
        require(selected.all { it.enabled && it.memoryType !in setOf("QUESTION_STYLE", "ROUTINE") }) { "Select active ordinary memories." }
        val texts = replacements.map(String::trim).filter(String::isNotBlank).distinct()
        require(texts.size in 1..16 && texts.all { it.length <= 1000 }) { "Enter 1–16 memories, each at most 1,000 characters." }
        val template = selected.first()
        val created = texts.map { text ->
            val fact = MemoryLearning.observation(text)
            VaultFact(
                scopedFactId(fact, template.scope), fact, sourceChatId = template.sourceChatId, sourceMessageId = template.sourceMessageId,
                source = "manual", meaning = MemoryLearning.meaning(text), scope = template.scope, localOnly = template.localOnly, pinned = selected.any { it.pinned }, savedAtMillis = System.currentTimeMillis(), confidence = 1f,
                validFromMillis = selected.mapNotNull { it.validFromMillis }.maxOrNull(),
                validUntilMillis = selected.mapNotNull { it.validUntilMillis }.minOrNull(),
                evidenceSources = selected.flatMap { it.evidenceSources }.toSet(),
                previousValues = selected.flatMap { it.previousValues + it.fact.target.name }.distinct().takeLast(12)
            )
        }
        require(created.all { it.validUntilMillis == null || it.validUntilMillis > maxOf(it.validFromMillis ?: 0, System.currentTimeMillis()) }) { "These memories do not share an active period." }
        val replacementIds = created.map { it.id }.toSet()
        require(replacementIds.size == created.size && current.facts.none { it.id !in ids && it.id in replacementIds }) { "A replacement already exists." }
        val retained = current.facts.filterNot { it.id in ids }
        require(retained.size + created.size <= current.settings.maxFacts) { "Memory capacity reached." }
        persist(
            current.copy(
                facts = retained + created,
                suppressedIds = (current.suppressedIds + ids) - replacementIds,
                topics = current.topics.filterNot { scopedFactId(topicFact(it.label), it.scope) in ids },
                suppressedEvidence = current.suppressedEvidence + selected.filter { it.evidenceHash.isNotBlank() }.map { "${it.scope}:${it.evidenceHash}" }
            )
        )
    }

    private fun reviewFingerprint(entry: VaultFact): String = evidenceHash(json.encodeToString(entry))

    private fun reviewedSnapshot(current: FactVaultSnapshot, ids: Set<String>, enabled: Boolean, replaceExisting: Boolean = true): FactVaultSnapshot {
        val facts = current.facts.toMutableList()
        for (id in ids.sorted()) {
            val entry = facts.firstOrNull { it.id == id } ?: continue
            require(!current.hasScheduledChange(id)) { "Cancel the scheduled change before archiving." }
            if (enabled && entry.pendingReplacements.isNotEmpty()) {
                require(
                    entry.pendingReplacements.all { (oldId, expected) ->
                        facts.firstOrNull { it.id == oldId }?.let { old ->
                            old.scope == entry.scope && old.enabled && old.supersededBy == null && !current.hasScheduledChange(old.id) && reviewFingerprint(old) == expected
                        } == true
                    }
                ) { "This proposal is stale. The existing memory changed; capture or edit the correction again." }
                if (replaceExisting) {
                    facts.replaceAll { old ->
                        if (old.id in entry.pendingReplacements) old.copy(enabled = false, supersededBy = entry.id) else old
                    }
                }
            }
            val index = facts.indexOfFirst { it.id == id }
            facts[index] = entry.copy(
                enabled = enabled,
                localOnly = entry.localOnly || entry.pendingReplacements.keys.any { target -> facts.any { it.id == target && it.localOnly } },
                awaitingReview = false,
                supersededBy = if (enabled) null else entry.supersededBy,
                pendingReplacements = if (enabled) emptyMap() else entry.pendingReplacements,
                meaning = entry.meaning?.let { meaning ->
                    if (enabled) {
                        meaning.copy(
                            status = "ACTIVE",
                            correctsRecordIds = if (replaceExisting) meaning.correctsRecordIds + entry.pendingReplacements.keys else meaning.correctsRecordIds
                        )
                    } else {
                        meaning
                    }
                }
            )
        }
        return current.copy(facts = facts)
    }

    /** The old interval ends exactly where the new one begins. Both are committed together. */
    suspend fun scheduleChange(id: String, expectedRevision: Int, startsAt: Long) = mutex.withLock {
        loadLocked()
        val current = _state.value
        val proposal = requireNotNull(current.facts.singleOrNull { it.id == id && it.revision == expectedRevision }) { "The proposal changed. Review the latest version." }
        val now = System.currentTimeMillis()
        require(startsAt > now && proposal.pendingReplacements.isNotEmpty() && proposal.awaitingReview) { "Choose a future date for a pending change." }
        require(proposal.validUntilMillis == null || startsAt < proposal.validUntilMillis) { "Choose a date before this proposal expires." }
        val existing = current.facts.filter { it.id in proposal.pendingReplacements }
        require(existing.all { it.inPeriod(now) && it.inPeriod(startsAt) && !current.hasScheduledChange(it.id, now) }) { "A previous memory expires before then or already has a scheduled change." }
        // Reuse the same atomic fingerprints and scope checks as immediate replacement.
        val accepted = reviewedSnapshot(current, setOf(id), enabled = true, replaceExisting = false)
        val oldDates = existing.associate { it.id to it.validUntilMillis }
        val updated = accepted.facts.map { fact ->
            when (fact.id) {
                id -> fact.copy(
                    validFromMillis = startsAt,
                    scheduledReplacements = oldDates,
                    revision = fact.revision + 1,
                    localOnly = fact.localOnly || existing.any { it.localOnly },
                    meaning = fact.meaning?.copy(correctsRecordIds = oldDates.keys)
                )
                in oldDates -> fact.copy(validUntilMillis = startsAt, revision = fact.revision + 1)
                else -> fact
            }
        }
        persist(accepted.copy(facts = updated))
    }

    suspend fun keepBoth(id: String) = mutex.withLock {
        loadLocked()
        require(_state.value.facts.any { it.id == id && it.pendingReplacements.isNotEmpty() }) { "Select a pending change." }
        val proposal = _state.value.facts.first { it.id == id }
        require(
            _state.value.facts.filter { it.id in proposal.pendingReplacements }.all { existing ->
                (proposal.validUntilMillis != null && existing.validFromMillis != null && proposal.validUntilMillis <= existing.validFromMillis) ||
                    (existing.validUntilMillis != null && proposal.validFromMillis != null && existing.validUntilMillis <= proposal.validFromMillis)
            }
        ) { "Give the conflicting facts non-overlapping validity periods before keeping both." }
        persist(reviewedSnapshot(_state.value, setOf(id), enabled = true, replaceExisting = false))
    }

    suspend fun reviewFacts(ids: Set<String>, enabled: Boolean) = mutex.withLock {
        loadLocked()
        persist(reviewedSnapshot(_state.value, ids, enabled))
    }

    private fun requireToolWrite(
        current: FactVaultSnapshot,
        message: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2,
        scope: String,
        fact: KnowledgeFact,
        stableId: String,
        evidence: String
    ) {
        require(message.platformType == null && message.chatId !in current.suppressedChats) { "This source cannot save memories." }
        require(current.settings.acceptsCapture(fact.relation.relationType, MemoryLearning.meaning(fact.target.name)?.kind)) { "Learning this memory category is disabled." }
        require(
            stableId !in current.suppressedIds &&
                "$scope:$evidence" !in current.suppressedEvidence &&
                "$scope:${sourceKey(message.chatId, message.id)}" !in current.suppressedMessages &&
                !isMovedSource(current.facts, fact, scope, message.chatId, message.id)
        ) { "This memory was deleted or moved. Review it in Memory settings." }
    }

    suspend fun rememberUserText(text: String, message: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2): String = mutex.withLock {
        val boundary = scopeForChat(message.chatId)
        require(!boundary.isTemporary) { "Temporary conversations do not save memory." }
        val scope = boundary.key
        loadLocked()
        require(_state.value.enabled && _state.value.settings.learningEnabled) { "Memory learning is disabled." }
        val quote = text.trim()
        require(quote.length in 1..1000 && message.content.contains(quote, ignoreCase = true)) { "Memory must quote the current user message." }
        val fact = KnowledgeFact(
            KnowledgeEntity("user", "User", "PERSON"),
            KnowledgeRelation("user", "REMEMBERS", quote.lowercase(Locale.ROOT)),
            KnowledgeEntity(quote.lowercase(Locale.ROOT), quote, "OBSERVATION")
        )
        val current = _state.value
        val stableId = scopedFactId(fact, scope)
        requireToolWrite(current, message, scope, fact, stableId, evidenceHash(quote))
        currentMatch(current.facts, fact, scope)?.let { return@withLock it.id }
        val id = newRecordId(current.facts, stableId)
        require(current.facts.size < current.settings.maxFacts) { "Memory capacity reached. Review saved memories." }
        persist(
            current.copy(
                facts = current.facts + VaultFact(
                    id,
                    fact,
                    enabled = !current.settings.reviewBeforeRecall,
                    awaitingReview = current.settings.reviewBeforeRecall,
                    sourceChatId = message.chatId,
                    sourceMessageId = message.id,
                    savedAtMillis = System.currentTimeMillis(),
                    source = "user_observation",
                    confidence = 1f,
                    scope = scope
                )
            )
        )
        id
    }

    suspend fun rememberGraphFact(
        entityName: String,
        entityType: String,
        relationType: String,
        targetName: String,
        targetType: String,
        message: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2,
        scope: String? = null
    ): String = mutex.withLock {
        val boundary = scopeForChat(message.chatId)
        require(!boundary.isTemporary) { "Temporary conversations do not save memory." }
        val scope = scope ?: boundary.key
        require(scopes == null || scope == boundary.key) { "Memory writes must stay in the current project." }
        loadLocked()
        val current = _state.value
        require(current.enabled && current.settings.learningEnabled) { "Memory learning is disabled." }
        require(dev.chungjungsoo.gptmobile.data.knowledge.MemoryPrivacyPolicy.validScope(scope))
        val relation = relationType.trim().uppercase(Locale.ROOT)
            .replace(Regex("[^A-Z0-9_]+"), "_")
            .trim('_')
            .take(64)
        require(relation.isNotBlank()) { "Relation type is required." }
        val sourceName = entityName.trim().take(120)
        val target = targetName.trim().take(1000)
        require(sourceName.isNotBlank() && target.isNotBlank()) { "Entity and target names are required." }

        val firstPerson = sourceName.equals("User", true) ||
            sourceName.lowercase(Locale.ROOT) in setOf("i", "me", "my", "mine")
        require(
            (firstPerson && Regex("(?i)\\b(i|me|my|mine)\\b").containsMatchIn(message.content)) ||
                message.content.contains(sourceName, ignoreCase = true)
        ) { "The source entity must be grounded in the current user message." }
        require(message.content.contains(target, ignoreCase = true)) {
            "The target or observation must quote the current user message."
        }

        val source = if (firstPerson) {
            KnowledgeEntity("user", "User", "PERSON")
        } else {
            KnowledgeEntity(sourceName.lowercase(Locale.ROOT), sourceName, entityType.trim().uppercase(Locale.ROOT).ifBlank { "ENTITY" })
        }
        val targetEntity = KnowledgeEntity(
            target.lowercase(Locale.ROOT),
            target,
            targetType.trim().uppercase(Locale.ROOT).ifBlank { "ENTITY" }
        )
        val fact = normalizeFact(
            KnowledgeFact(
                source,
                KnowledgeRelation(source.id, relation, targetEntity.id, 1f, "$sourceName $relation $target"),
                targetEntity
            )
        )
        val stableId = scopedFactId(fact, scope)
        val evidence = evidenceHash("$sourceName|$relation|$target")
        requireToolWrite(current, message, scope, fact, stableId, evidence)
        currentMatch(current.facts, fact, scope)?.let { return@withLock it.id }
        val id = newRecordId(current.facts, stableId)
        require(current.facts.size < current.settings.maxFacts) { "Memory capacity reached. Review saved memories." }

        persist(
            current.copy(
                facts = current.facts + VaultFact(
                    id = id,
                    fact = fact,
                    enabled = !current.settings.reviewBeforeRecall,
                    awaitingReview = current.settings.reviewBeforeRecall,
                    sourceChatId = message.chatId,
                    sourceMessageId = message.id,
                    savedAtMillis = System.currentTimeMillis(),
                    source = "native_graph_tool",
                    confidence = 1f,
                    scope = scope,
                    evidenceHash = evidence
                )
            )
        )
        id
    }

    suspend fun visibleFacts(chatId: Int, isLocal: Boolean, includeLocalOnly: Boolean = false, includeSuperseded: Boolean = false): List<VaultFact> = mutex.withLock {
        val boundary = scopeForChat(chatId)
        if (boundary.isTemporary) return@withLock emptyList()
        loadLocked()
        val current = _state.value
        if (!current.enabled || !current.settings.recallEnabled || (!isLocal && !current.settings.allowCloudRecall)) return@withLock emptyList()
        val now = System.currentTimeMillis()
        current.facts.filter {
            MemoryEligibility.accepts(it, current.settings, chatId, 0, isLocal, includeLocalOnly, now, includeSuperseded) &&
                boundary.acceptsSource(it) &&
                boundary.accepts(it.scope)
        }
    }

    suspend fun recallGeneration(): String = mutex.withLock { "${durable?.generation() ?: 0}:$policyGeneration" }

    suspend fun recallConsent(): FactVaultSnapshot = mutex.withLock {
        loadLocked()
        _state.value
    }

    /** Revalidate canonical content and consent at each actual provider dispatch. */
    suspend fun validateRecall(recall: FactRecall, chatId: Int, isLocal: Boolean, includeLocalOnly: Boolean = false) {
        if (recall.facts.isEmpty()) return
        val allowed = visibleFacts(chatId, isLocal, includeLocalOnly = includeLocalOnly, includeSuperseded = recall.includesHistory).associateBy { it.id }
        require(recall.facts.all { old -> allowed[old.id]?.hasSameRecallContent(old) == true }) { "MEMORY_STALE: Memory changed before sending. Preparation must be rebuilt from current authorized memory." }
    }

    private suspend fun loadLocked() {
        val generation = durable?.generation()
        if (generation != null && hasLoaded && loadedStoreGeneration == generation && indexedFacts != null) return
        durable?.read()?.let { snapshot ->
            loadedStoreGeneration = generation
            if (!hasLoaded || _state.value != snapshot || indexedFacts == null) {
                _state.value = snapshot
                hasLoaded = true
                scheduleIndexes(snapshot)
            }
            return
        }
        val bytes = vault.read(VAULT_REFERENCE)
        val snapshot = if (bytes == null) {
            // Existing payloads retain their old default (disabled), including omitted fields.
            // Only a genuinely new vault starts enabled.
            FactVaultSnapshot(enabled = preferences?.enabled() ?: !hasLoaded, settings = FactVaultSettings(allowCloudRecall = false))
        } else {
            try {
                decodeSnapshot(bytes)
            } finally {
                bytes.fill(0)
            }
        }
        require(snapshot.version == 1) { "Unsupported memory storage version." }
        if (durable != null) {
            _state.value = durable.importLegacy(snapshot)
            hasLoaded = true
            scheduleIndexes(_state.value)
            return
        }
        hasLoaded = true
        if (bytes == null) {
            persist(snapshot)
        } else {
            val effective = snapshot
            runCatching { preferences?.save(effective.enabled) }
            _state.value = effective
            scheduleIndexes(effective)
        }
    }

    @Serializable
    private data class MemoryManifest(val format: String = "memory-chunks-v1", val parts: List<String>, val size: Int)

    private suspend fun decodeSnapshot(bytes: ByteArray): FactVaultSnapshot {
        val root = json.parseToJsonElement(bytes.decodeToString()).jsonObject
        if ("parts" !in root) return json.decodeFromString(bytes.decodeToString())
        val manifest = json.decodeFromString<MemoryManifest>(bytes.decodeToString())
        require(manifest.format == "memory-chunks-v1" && manifest.size in 1..MAX_MEMORY_BYTES && manifest.parts.size in 1..512)
        val output = ByteArrayOutputStream()
        manifest.parts.forEach { reference ->
            require(reference.startsWith("memory-part-"))
            val part = requireNotNull(vault.read(reference)) { "A memory storage part is missing." }
            try {
                require(output.size() + part.size <= MAX_MEMORY_BYTES)
                output.write(part)
            } finally {
                part.fill(0)
            }
        }
        val payload = output.toByteArray()
        return try {
            require(payload.size == manifest.size) { "Memory storage is incomplete." }
            json.decodeFromString<FactVaultSnapshot>(payload.decodeToString())
        } finally {
            payload.fill(0)
        }
    }

    private fun protectedSnapshot(snapshot: FactVaultSnapshot, privateChats: Set<Int>): FactVaultSnapshot =
        dev.chungjungsoo.gptmobile.data.knowledge.MemoryPrivacyPolicy.protect(snapshot, privateChats)

    private suspend fun persist(incoming: FactVaultSnapshot, allowUnreadablePrevious: Boolean = false, discardHistory: Boolean = false, eraseRevisions: Set<String> = emptySet()) {
        val snapshot = protectedSnapshot(incoming, scopes?.privacyLockedChatIds().orEmpty())
        if (durable != null) {
            _state.value = durable.commit(snapshot, _state.value, discardHistory, eraseRevisions)
            scheduleIndexes(snapshot)
            return
        }
        val bytes = json.encodeToString(snapshot).encodeToByteArray()
        val previous = try {
            vault.read(VAULT_REFERENCE)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!allowUnreadablePrevious) {
                bytes.fill(0)
                throw error
            }
            null
        }
        val oldParts = previous?.let { old ->
            try {
                runCatching { json.decodeFromString<MemoryManifest>(old.decodeToString()).parts }.getOrDefault(emptyList())
            } finally {
                old.fill(0)
            }
        }.orEmpty()
        val written = mutableListOf<String>()
        var committed = false
        try {
            require(bytes.size <= MAX_MEMORY_BYTES) { "Memory storage is full. Remove old memories before saving more." }
            if (bytes.size <= MAX_VAULT_BYTES) {
                vault.put(VAULT_REFERENCE, bytes)
            } else {
                // Publish the manifest last, so a failed or interrupted write leaves the old vault readable.
                val batch = UUID.randomUUID().toString()
                for (offset in bytes.indices step MAX_VAULT_BYTES) {
                    val reference = "memory-part-$batch-${written.size}"
                    val part = bytes.copyOfRange(offset, minOf(bytes.size, offset + MAX_VAULT_BYTES))
                    try {
                        vault.put(reference, part)
                        written += reference
                    } finally {
                        part.fill(0)
                    }
                }
                val manifest = json.encodeToString(MemoryManifest(parts = written, size = bytes.size)).encodeToByteArray()
                try {
                    vault.put(VAULT_REFERENCE, manifest)
                } finally {
                    manifest.fill(0)
                }
            }
            committed = true
            _state.value = snapshot
            scheduleIndexes(snapshot)
            // The encrypted snapshot is authoritative once committed; a preference mirror cannot roll it back.
            runCatching { preferences?.save(snapshot.enabled) }
        } finally {
            bytes.fill(0)
            // Cleanup is best effort; never report an already committed memory save as lost.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                (if (committed) oldParts else written).filter { it.startsWith("memory-part-") }.forEach { reference ->
                    runCatching { vault.delete(reference) }
                }
            }
        }
    }

    private suspend fun refreshDerivedIndexes(snapshot: FactVaultSnapshot) {
        try {
            rebuildGraph(snapshot)
            _indexWarning.value = semantic?.status?.value?.takeIf { !it.available }?.let { "Saved. Meaning-based search is unavailable; exact search still works." }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            indexedFacts = null
            _indexWarning.value = "Memories are saved. Search is degraded; reopen the memory vault to retry indexing."
            AppLogRecorder.record("Memory", "INDEX_DEGRADED · cause=${failure.javaClass.simpleName}", "W")
        }
    }

    private suspend fun rebuildGraph(snapshot: FactVaultSnapshot) {
        if (!snapshot.enabled) {
            if (indexedFacts == emptyList<VaultFact>()) return
            graph.clear()
            indexedFacts = emptyList()
            persistentGraph?.replaceFromVault(emptyList())
            semantic?.synchronize(emptyList())
            return
        }
        val cutoff = if (snapshot.settings.retentionDays > 0) {
            System.currentTimeMillis() - snapshot.settings.retentionDays * 86_400_000L
        } else {
            0L
        }
        val visible = snapshot.facts.filter {
            it.enabled && it.supersededBy == null && !it.awaitingReview && (it.source == "manual" || it.pinned || it.savedAtMillis == 0L || maxOf(it.savedAtMillis, it.lastSeenMillis) >= cutoff)
        }
        val indexed = if (snapshot.settings.semanticRecall) visible else visible.map { it.copy(evidenceHash = "semantic-disabled") }
        if (indexed == indexedFacts && semantic?.status?.value?.let { it.available && it.indexed < it.total } != true) return
        graph.clear()
        visible.forEach {
            graph.addEntity(it.fact.entity)
            graph.addEntity(it.fact.target)
            graph.addRelation(it.fact.relation)
        }
        // The canonical encrypted records feed transient recall. Do not persist plaintext graph copies.
        persistentGraph?.replaceFromVault(emptyList())
        semantic?.synchronize(if (snapshot.settings.semanticRecall) visible else emptyList(), batchSize = 8)
        indexedFacts = indexed
    }

    suspend fun rebuildSemanticIndex() {
        val engine = semantic ?: return
        mutex.withLock {
            loadLocked()
            require(_state.value.enabled && _state.value.settings.semanticRecall) { "Enable memory and semantic recall first." }
            engine.clearFacts()
        }
        do {
            val pending = mutex.withLock {
                // Re-read between small batches so deletion and settings changes win
                // without waiting for an entire restored vault to be embedded.
                val snapshot = _state.value
                if (!snapshot.enabled || !snapshot.settings.semanticRecall) return@withLock false
                val cutoff = if (snapshot.settings.retentionDays > 0) System.currentTimeMillis() - snapshot.settings.retentionDays * 86_400_000L else 0L
                engine.synchronize(snapshot.facts.filter { it.enabled && it.supersededBy == null && !it.awaitingReview && (it.source == "manual" || it.pinned || it.savedAtMillis == 0L || maxOf(it.savedAtMillis, it.lastSeenMillis) >= cutoff) }, 128)
                engine.status.value.let { it.available && it.indexed < it.total }
            }
            kotlinx.coroutines.yield()
        } while (pending)
    }

    private fun normalizeFact(fact: KnowledgeFact): KnowledgeFact {
        val source = if (fact.entity.id.lowercase(Locale.ROOT) in setOf("i", "me", "my", "user", "eu", "yo", "je", "j’ai", "ich")) {
            KnowledgeEntity("user", "User", "PERSON")
        } else {
            fact.entity.copy(name = fact.entity.name.take(80), id = fact.entity.id.take(80))
        }
        val target = fact.target.copy(name = fact.target.name.take(1000), id = fact.target.id.take(1000))
        return KnowledgeFact(source, fact.relation.copy(sourceId = source.id, targetId = target.id, context = ""), target)
    }

    companion object {
        private fun topicName(label: String) = "Recurring conversation topic: $label"
        private fun topicFact(label: String) = MemoryLearning.observation(topicName(label)).let { fact -> fact.copy(relation = fact.relation.copy(relationType = "DISCUSSES")) }
        const val VAULT_REFERENCE = "fact-vault-v1"
        private const val MAX_QUERY_CHARS = 8_000
        private const val MAX_VAULT_BYTES = 60 * 1024
        private const val MAX_MEMORY_BYTES = 24 * 1024 * 1024

        private fun sourceKey(chatId: Int, messageId: Int): String? = if (messageId > 0) "$chatId:$messageId" else null
        private fun evidenceHash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.trim().trimEnd('.', '!').lowercase(Locale.ROOT).encodeToByteArray()).joinToString("") { "%02x".format(it) }

        // Edits and moves preserve the record ID. Only the current scope and value establish identity.
        private fun KnowledgeFact.sameValue(other: KnowledgeFact) =
            entity.id.equals(other.entity.id, ignoreCase = true) &&
                relation.relationType.equals(other.relation.relationType, ignoreCase = true) &&
                target.id.equals(other.target.id, ignoreCase = true)

        private fun currentMatch(facts: List<VaultFact>, fact: KnowledgeFact, scope: String) =
            facts.firstOrNull { it.scope == scope && it.supersededBy == null && it.fact.sameValue(fact) }

        private fun isMovedSource(facts: List<VaultFact>, fact: KnowledgeFact, scope: String, chatId: Int, messageId: Int): Boolean {
            val key = sourceKey(chatId, messageId) ?: return false
            return facts.any {
                it.scope != scope &&
                    (it.sourceChatId == chatId && it.sourceMessageId == messageId || key in it.evidenceSources) &&
                    it.fact.sameValue(fact)
            }
        }

        private fun newRecordId(facts: List<VaultFact>, stableId: String): String =
            if (facts.any { it.id == stableId }) UUID.randomUUID().toString() else stableId

        internal fun factId(fact: KnowledgeFact): String {
            val key = "${fact.entity.id}|${fact.relation.relationType}|${fact.target.id}".lowercase(Locale.ROOT)
            return MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).joinToString("") { "%02x".format(it) }
        }

        private fun scopedFactId(fact: KnowledgeFact, scope: String): String =
            if (scope == "personal") factId(fact) else "$scope:${factId(fact)}"
    }
}
