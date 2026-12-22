package dev.chungjungsoo.gptmobile.data.agent

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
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
    private val onContributors: (Map<UltraAdvisoryTeam.Role, String>) -> Unit = {}
) : AgentProviderSession by primary {
    private val mutex = Mutex()
    private var selected: AgentProviderSession? = null

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
        mutex.withLock {
            val session = selected ?: if (primary.isSourceTranslation || primary.handlesToolsInternally || primary.allowsControlJsonText) {
                primary
            } else {
                val notes = ConcurrentHashMap<UltraAdvisoryTeam.Role, String>()
                val identities = ConcurrentHashMap<UltraAdvisoryTeam.Role, String>()
                coroutineScope {
                    val advisors = UltraAdvisoryTeam.rolesFor(task).map { role ->
                        async {
                            val start = System.nanoTime()
                            UltraAdvisoryTeam.collect(
                                listOf(role),
                                UltraAdvisoryTeam.deadlineMillis(task.length.toLong(), task.length <= 160),
                                { observedRole, outcome, input, output ->
                                    report(observedRole, outcome, input, output, (System.nanoTime() - start) / 1_000_000)
                                }
                            ) {
                                val advisor = openAdvisor(role, UltraAdvisoryTeam.outputTokens(task.length))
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
                        }
                    }
                    try {
                        // Preserve completed siblings when another advisor exceeds the shared wait.
                        withTimeoutOrNull(if (task.length <= 160) 6_000L else 10_000L) {
                            advisors.forEach { it.await() }
                        }
                    } finally {
                        advisors.forEach { it.cancel() }
                    }
                }
                val brief = UltraAdvisoryTeam.synthesis(UltraAdvisoryTeam.Role.entries.mapNotNull { role -> notes[role]?.let { role to it } })
                onBriefReady(brief)
                if (brief.isBlank()) {
                    primary
                } else {
                    continueWith(brief).also {
                        onBriefUsed(brief.length)
                        onContributors(identities.filter { (role, id) -> id.isNotBlank() && role in notes.keys })
                    }
                }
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
}
