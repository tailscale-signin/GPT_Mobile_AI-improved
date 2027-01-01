package dev.chungjungsoo.gptmobile.data.agent

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Advisors prepare a bounded brief before the primary owns streaming and tool execution. */
internal class UltraConcurrentSession(
    private val primary: AgentProviderSession,
    private val task: String,
    private val openAdvisor: suspend (UltraAdvisoryTeam.Role, Int) -> AgentProviderSession,
    private val continueWith: suspend (String) -> AgentProviderSession,
    private val report: (UltraAdvisoryTeam.Role, String, Int?, Int?, Long) -> Unit = { _, _, _, _, _ -> },
    private val onBriefReady: (String) -> Unit = {},
    private val onBriefUsed: (Int) -> Unit = {},
    private val onContributors: (Map<UltraAdvisoryTeam.Role, String>) -> Unit = {},
    /** Runs once after the advisors and before the writer, in the caller's own coroutine. */
    private val followUp: suspend (Collection<String>) -> Unit = {},
    private val roles: List<UltraAdvisoryTeam.Role> = UltraAdvisoryTeam.rolesFor(task),
    /** Writes one interim summary for the user beside the preparation. */
    private val preview: (suspend () -> Unit)? = null,
    private val specialists: Map<String, suspend () -> AgentProviderSession> = emptyMap(),
    private val reportSpecialist: (String, String, Int?, Int?, Long) -> Unit = { _, _, _, _, _ -> },
    private val communityReviewer: (suspend () -> AgentProviderSession)? = null,
    private val specialistLabel: String = "COMMUNITY",
    private val reportCommunity: (String, Int?, Int?, Long) -> Unit = { _, _, _, _ -> }
) : AgentProviderSession by primary {
    private val mutex = Mutex()
    private var selected: AgentProviderSession? = null

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
        mutex.withLock {
            val session = selected ?: if (primary.isSourceTranslation || primary.handlesToolsInternally || primary.allowsControlJsonText) {
                primary
            } else {
                prepareBeside(preview) { prepareWriter() }
            }.also { selected = it }
            var terminal: ProviderEvent? = null
            session.streamRound(tools, exchanges).catch { failure ->
                if (failure is CancellationException) throw failure
                emit(ProviderEvent.Failed("The primary response stream was interrupted. Available text is retained.", errorCode = "STREAM_INTERRUPTED"))
            }.collect { event ->
                if (event == ProviderEvent.Completed || event is ProviderEvent.Failed) {
                    if (terminal !is ProviderEvent.Failed) terminal = event
                } else {
                    emit(event)
                }
            }
            emit(terminal ?: ProviderEvent.Failed("The primary response stream ended without a terminal receipt. Available text is retained.", errorCode = "STREAM_INTERRUPTED"))
        }
    }

    /** The preview shares the preparation time. An unfinished one is dropped shortly after the writer could start. */
    private suspend fun prepareBeside(preview: (suspend () -> Unit)?, prepare: suspend () -> AgentProviderSession): AgentProviderSession {
        if (preview == null) return prepare()
        return coroutineScope {
            val beside = launch {
                try {
                    preview()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                } catch (_: Exception) {
                    // An optional summary never changes the outcome of the work it describes.
                }
            }
            try {
                prepare().also { withTimeoutOrNull(PREVIEW_GRACE_MILLIS) { beside.join() } }
            } finally {
                beside.cancel()
            }
        }
    }

    private suspend fun prepareWriter(): AgentProviderSession {
        val notes = ConcurrentHashMap<UltraAdvisoryTeam.Role, String>()
        val identities = ConcurrentHashMap<UltraAdvisoryTeam.Role, String>()
        val specialistNotes = ConcurrentHashMap<String, String>()
        var communityNote: String? = null
        coroutineScope {
            val advisors = roles.distinct().map { role ->
                async {
                    val start = System.nanoTime()
                    UltraAdvisoryTeam.collect(
                        listOf(role),
                        UltraAdvisoryTeam.deadlineMillis(task.length.toLong(), task.length <= 160),
                        { observedRole, outcome, input, output ->
                            report(observedRole, outcome, input, output, (System.nanoTime() - start) / 1_000_000)
                        }
                    ) {
                        val advisor = openAdvisor(role, UltraAdvisoryTeam.OUTPUT_TOKENS)
                        object : AgentProviderSession by advisor {
                            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                                advisor.streamRound(tools, exchanges).onEach { event ->
                                    if (event is ProviderEvent.Usage) {
                                        event.invocationId?.takeIf { it.isNotBlank() }?.let { id ->
                                            identities.merge(role, id) { old, next -> if (old == next) old else "" }
                                        }
                                    }
                                }
                        }
                    }
                        .firstOrNull()?.let { notes[it.first] = it.second }
                    Unit
                }
            }
            val advisorDeadline = UltraAdvisoryTeam.deadlineMillis(task.length.toLong(), task.length <= 160)
            val reviewers = specialists.map { (assignment, open) ->
                async {
                    val start = System.nanoTime()
                    UltraAdvisoryTeam.collect(
                        listOf(UltraAdvisoryTeam.Role.APPROACH),
                        advisorDeadline,
                        { _, outcome, input, output ->
                            reportSpecialist(assignment, outcome, input, output, (System.nanoTime() - start) / 1_000_000)
                        }
                    ) { open() }.singleOrNull()?.let { specialistNotes[assignment] = it.second }
                    Unit
                }
            }
            val community = communityReviewer?.let { open ->
                async {
                    val start = System.nanoTime()
                    communityNote = UltraAdvisoryTeam.collect(
                        listOf(UltraAdvisoryTeam.Role.CHALLENGE),
                        advisorDeadline,
                        { _, outcome, input, output ->
                            reportCommunity(outcome, input, output, (System.nanoTime() - start) / 1_000_000)
                        }
                    ) { open() }.singleOrNull()?.second
                    Unit
                }
            }
            try {
                // Preserve completed siblings when another advisor exceeds the shared wait.
                withTimeoutOrNull(advisorDeadline + 500L) {
                    val pending = (advisors + reviewers + listOfNotNull(community)).toMutableList()
                    if (IntelligenceExecutionPolicy.classify(task) == IntelligenceTaskKind.RESEARCH || community != null || reviewers.isNotEmpty()) {
                        // Research roles have distinct assignments. A fast approach
                        // must not consume the challenge or community reviewer's
                        // remaining authorized deadline.
                        pending.awaitAll()
                    } else {
                        // For lightweight non-research work, retain the fast-path
                        // grace period after the first useful brief.
                        while (pending.isNotEmpty() && notes.isEmpty()) {
                            val finished = select<Deferred<Unit>> {
                                pending.forEach { advisor -> advisor.onAwait { advisor } }
                            }
                            pending.remove(finished)
                        }
                        if (pending.isNotEmpty()) {
                            withTimeoutOrNull(siblingGraceMillis(task.length)) { pending.awaitAll() }
                        }
                    }
                }
            } finally {
                community?.cancel()
                reviewers.forEach { it.cancel() }
                advisors.forEach { it.cancel() }
            }
        }
        val collected = UltraAdvisoryTeam.Role.entries.mapNotNull { role -> notes[role]?.let { role to it } }
        val additional = communityNote?.let { listOf(specialistLabel to it) }.orEmpty()
        val specialistBriefs = specialists.keys.mapNotNull { label ->
            specialistNotes[label]?.let { label to it }
        }
        val distinctSpecialists = additional + specialistBriefs
        val brief = UltraAdvisoryTeam.synthesis(
            collected,
            research = IntelligenceExecutionPolicy.classify(task) == IntelligenceTaskKind.RESEARCH,
            specialistNotes = distinctSpecialists
        )
        onBriefReady(brief)
        val requests = (collected.map { it.second } + distinctSpecialists.map { it.second })
            .map(String::trim).filter(String::isNotBlank).distinct()
        if (requests.isNotEmpty()) {
            try {
                followUp(requests)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional retrieval can fail independently. Keep the original evidence
                // and let the writer and citation checks handle the outstanding gaps.
                currentCoroutineContext().ensureActive()
            }
        }
        return if (brief.isBlank()) {
            primary
        } else {
            continueWith(brief).also {
                onBriefUsed(brief.length)
                onContributors(identities.filter { (role, id) -> id.isNotBlank() && role in notes.keys })
            }
        }
    }

    companion object {
        const val PREVIEW_GRACE_MILLIS = 750L

        fun siblingGraceMillis(taskCharacters: Int): Long = if (taskCharacters <= 160) 1_500L else 3_000L
    }
}
