package dev.chungjungsoo.gptmobile.data.readiness

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.rag.FactRecall
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.sameRecallInputs
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Exact ephemeral identity, no text/hash logging or persistence. All facts retain their original authority. */
@Singleton
class MemoryPreviewCoordinator @Inject constructor(
    private val vault: FactVaultRepository,
    @dev.chungjungsoo.gptmobile.di.ReadinessScope private val scope: CoroutineScope
) {
    private data class Key(val chat: Int, val profile: String, val text: String, val local: Boolean, val localOnly: Boolean, val history: String, val effort: IntelligenceEffort?)
    private data class Preview(val key: Key, val revision: Long, val snapshot: dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot, val boundary: dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope, val recall: FactRecall, val semanticAttempted: Boolean = false, val epoch: Long = ReadinessInvalidation.epoch)
    internal class VoiceSearch(val chat: Int, val profile: String)
    private val voiceOwners = mutableMapOf<Pair<Int, String>, VoiceSearch>()
    private val voicePreviews = mutableMapOf<VoiceSearch, LinkedHashMap<Key, Preview>>()

    @Synchronized
    internal fun openVoice(chat: Int, profile: String): VoiceSearch {
        val owner = VoiceSearch(chat, profile)
        voiceOwners.put(chat to profile, owner)?.let { voicePreviews.remove(it) }
        voicePreviews[owner] = linkedMapOf()
        return owner
    }

    @Synchronized
    internal fun closeVoice(owner: VoiceSearch) {
        voiceOwners.remove(owner.chat to owner.profile, owner)
        voicePreviews.remove(owner)
    }

    internal suspend fun previewVoice(owner: VoiceSearch, text: String, local: Boolean, localOnly: Boolean, history: String, effort: IntelligenceEffort? = null) {
        if (text.length !in 3..8000 || sensitiveDraft.containsMatchIn(text)) return
        val key = Key(owner.chat, owner.profile, text, local, localOnly, history, effort)
        val epoch = ReadinessInvalidation.epoch
        vault.ensureLoadedReadOnly()
        val snapshot = vault.state.value
        if (!snapshot.enabled || !snapshot.settings.recallEnabled || !local && !snapshot.settings.allowCloudRecall) return
        val boundary = vault.scopeForChat(owner.chat)
        if (boundary.isTemporary) return
        val done = synchronized(this) { voicePreviews[owner]?.get(key) }
        if (done?.snapshot == snapshot && done.boundary == boundary && done.revision == epoch && (done.semanticAttempted || !snapshot.settings.semanticRecall)) return
        suspend fun rank(semantic: Boolean) {
            val result = vault.recallReadOnly(text, owner.chat, isLocal = local, includeLocalOnly = localOnly, previousContext = history, useSemantic = semantic, effort = effort)
            if (vault.scopeForChat(owner.chat) != boundary) return
            synchronized(this) {
                val entries = voicePreviews[owner] ?: return
                if (epoch != ReadinessInvalidation.epoch || snapshot != vault.state.value) return
                entries.entries.removeAll { it.value.snapshot != snapshot }
                entries.remove(key)
                entries[key] = Preview(key, epoch, snapshot, boundary, result, semanticAttempted = semantic)
                if (entries.size > 6) entries.remove(entries.keys.first())
            }
        }
        rank(false)
        if (effort != IntelligenceEffort.INSTANT && snapshot.settings.semanticRecall && !dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission.isExclusiveBusy) rank(true)
    }

    internal suspend fun voiceRecall(chat: Int, profile: String, text: String, messageId: Int, local: Boolean, localOnly: Boolean, history: String, requireSemantic: Boolean = false, effort: IntelligenceEffort? = null): FactRecall? {
        val key = Key(chat, profile, text, local, localOnly, history, effort)
        val (owner, ready) = synchronized(this) {
            val owner = voiceOwners[chat to profile] ?: return null
            owner to (voicePreviews[owner]?.get(key) ?: return null)
        }
        if (requireSemantic && effort != IntelligenceEffort.INSTANT && ready.snapshot.settings.semanticRecall && !ready.semanticAttempted) return null
        val boundary = vault.scopeForChat(chat)
        val usable = synchronized(this) {
            voiceOwners[chat to profile] === owner && ready.revision == ReadinessInvalidation.epoch && ready.snapshot == vault.state.value && ready.boundary == boundary && !boundary.isTemporary
        }
        if (!usable) return null
        val now = System.currentTimeMillis()
        return ready.recall.copy(
            facts = ready.recall.facts.filter { fact ->
                dev.chungjungsoo.gptmobile.data.rag.MemoryEligibility.accepts(fact, ready.snapshot.settings, chat, messageId, local, localOnly, now, ready.recall.includesHistory)
            }
        )
    }

    private val sensitiveDraft = Regex("(?i)(password|api[_ -]?key|bearer|secret)\\s*[:=]")
    private var revision = 0L
    private var job: Job? = null
    private var preview: Preview? = null
    private val captured = linkedSetOf<String>()
    suspend fun warmMetadata() {
        vault.ensureLoadedReadOnly()
    }

    @Synchronized
    fun clear() {
        revision++
        preview = null
        job?.cancel()
        job = null
    }

    @Synchronized
    fun draft(chat: Int, profile: String, text: String, local: Boolean, localOnly: Boolean, history: String = "", resolveEffort: suspend () -> IntelligenceEffort?) {
        clear()
        if (chat <= 0 || text.length !in 16..16_384 || sensitiveDraft.containsMatchIn(text)) return
        val expected = revision
        val epoch = ReadinessInvalidation.epoch
        job = scope.launch {
            try {
                kotlinx.coroutines.delay(300)
                val effort = resolveEffort() ?: return@launch
                if (epoch != ReadinessInvalidation.epoch) return@launch
                val key = Key(chat, profile, text, local, localOnly, history, effort)
                vault.ensureLoadedReadOnly()
                val snapshot = vault.state.value
                if (!snapshot.enabled || !snapshot.settings.recallEnabled || !local && !snapshot.settings.allowCloudRecall) return@launch
                val boundary = vault.scopeForChat(chat)
                if (boundary.isTemporary) return@launch
                val lexical = vault.recallReadOnly(text, chat, isLocal = local, includeLocalOnly = localOnly, previousContext = history, effort = effort)
                synchronized(this@MemoryPreviewCoordinator) {
                    if (revision == expected && epoch == ReadinessInvalidation.epoch && vault.state.value == snapshot) preview = Preview(key, expected, snapshot, boundary, lexical, epoch = epoch)
                }
                if (effort == IntelligenceEffort.INSTANT || !snapshot.settings.semanticRecall || epoch != ReadinessInvalidation.epoch) return@launch
                val result = vault.recallReadOnly(text, chat, isLocal = local, includeLocalOnly = localOnly, previousContext = history, useSemantic = true, effort = effort)
                val currentBoundary = vault.scopeForChat(chat)
                synchronized(this@MemoryPreviewCoordinator) {
                    if (revision == expected && epoch == ReadinessInvalidation.epoch && vault.state.value == snapshot && boundary == currentBoundary) preview = Preview(key, expected, snapshot, boundary, result, semanticAttempted = true, epoch = epoch)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { }
        }
    }

    internal suspend fun submitted(chat: Int, profile: String, text: String, messageId: Int, local: Boolean, localOnly: Boolean, history: String, budgetMillis: Long, effort: IntelligenceEffort? = null): FactRecall {
        if (budgetMillis <= 0 || chat <= 0) return FactRecall()
        val key = Key(chat, profile, text, local, localOnly, history, effort)
        val epoch = ReadinessInvalidation.epoch
        val ready = synchronized(this) { preview?.takeIf { it.key == key && it.revision == revision && it.epoch == epoch } }
        // Capture of an accepted turn can finish during ranking. Bind the fallback to the
        // exact records/permissions it used and retry lexical retrieval once on a real change.
        val fallback = java.util.concurrent.atomic.AtomicReference<Pair<FactVaultSnapshot, FactRecall>?>(null)
        val lookup = scope.async(start = CoroutineStart.LAZY) {
            // Direct sends may beat startup warmup. Count this read against the same deadline.
            if (!vault.state.value.enabled) vault.ensureLoadedReadOnly()
            repeat(2) { attempt ->
                val snapshot = vault.state.value
                if (!snapshot.enabled || !snapshot.settings.recallEnabled || !local && !snapshot.settings.allowCloudRecall) return@async
                val usable = ready?.takeIf { it.snapshot.sameRecallInputs(snapshot) && it.boundary == vault.scopeForChat(chat) }
                val lexical = usable?.recall ?: vault.recallReadOnly(text, chat, messageId, local, localOnly, history, effort = effort)
                if (!snapshot.sameRecallInputs(vault.state.value)) return@repeat
                fallback.set(snapshot to lexical)
                if (effort == IntelligenceEffort.INSTANT || attempt > 0 || usable?.semanticAttempted == true || !snapshot.settings.semanticRecall) return@async
                val ranked = vault.recallReadOnly(text, chat, messageId, local, localOnly, history, useSemantic = true, effort = effort)
                if (snapshot.sameRecallInputs(vault.state.value)) {
                    fallback.set(snapshot to ranked)
                    return@async
                }
            }
        }
        try {
            withTimeoutOrNull(budgetMillis) { lookup.await() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A completed authorized lexical result remains usable without the optional index.
        } catch (_: LinkageError) {
            // The optional semantic runtime may be absent.
        } finally {
            lookup.cancel()
        }
        val (snapshot, result) = fallback.get() ?: return FactRecall()
        if (epoch != ReadinessInvalidation.epoch || !snapshot.sameRecallInputs(vault.state.value)) return FactRecall()
        // Typing previews precede the final message ID. Reapply expiry and self-reference rules.
        val now = System.currentTimeMillis()
        val eligible = result.facts.filter {
            dev.chungjungsoo.gptmobile.data.rag.MemoryEligibility.accepts(it, snapshot.settings, chat, messageId, local, localOnly, now, result.includesHistory)
        }
        return if (eligible.size == result.facts.size) result else result.copy(facts = eligible)
    }

    fun captureAccepted(text: String, chatId: Int, messageId: Int, local: Boolean, history: String, effort: IntelligenceEffort? = null, stillAllowed: suspend () -> Boolean = { true }) {
        if (chatId <= 0 || messageId <= 0) return
        val key = "$chatId:$messageId:${dev.chungjungsoo.gptmobile.data.research.researchHash(text)}"
        synchronized(captured) {
            if (!captured.add(key)) return
            while (captured.size > 512) captured.remove(captured.first())
        }
        scope.launch {
            try {
                if (!stillAllowed()) {
                    synchronized(captured) { captured.remove(key) }
                    return@launch
                }
                vault.prepareTurn(text, chatId, messageId, isLocal = local, previousContext = history, recall = false, effort = effort)
            } catch (cancelled: CancellationException) {
                synchronized(captured) { captured.remove(key) }
                throw cancelled
            } catch (_: Exception) {
                synchronized(captured) { captured.remove(key) }
            }
        }
    }
}
