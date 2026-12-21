package dev.chungjungsoo.gptmobile.data.agent

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The primary owns delivery. Advisors share one frozen evidence packet and never receive tools. */
internal class UltraConcurrentSession(
    private val primary: AgentProviderSession,
    private val task: String,
    private val openAdvisor: suspend (UltraAdvisoryTeam.Role, Int) -> AgentProviderSession,
    private val continueWith: suspend (String) -> AgentProviderSession,
    private val report: (UltraAdvisoryTeam.Role, String, Int?, Int?, Long) -> Unit = { _, _, _, _, _ -> },
    private val onBriefReady: (String) -> Unit = {},
    private val onBriefUsed: (Int) -> Unit = {}
) : AgentProviderSession by primary {
    private val mutex = Mutex()
    private var started = false
    private var brief = ""
    private var continued: AgentProviderSession? = null

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = channelFlow {
        mutex.withLock {
            val session = if (brief.isNotBlank()) {
                continued ?: continueWith(brief).also {
                    continued = it
                    onBriefUsed(brief.length)
                }
            } else {
                primary
            }
            if (started || primary.isSourceTranslation || primary.handlesToolsInternally || primary.allowsControlJsonText) {
                session.streamRound(tools, exchanges).collect { send(it) }
                return@withLock
            }
            started = true
            coroutineScope {
                val notes = ConcurrentHashMap<UltraAdvisoryTeam.Role, String>()
                val advisors = UltraAdvisoryTeam.rolesFor(task).map { role ->
                    async {
                        val start = System.nanoTime()
                        UltraAdvisoryTeam.collect(
                            listOf(role),
                            UltraAdvisoryTeam.deadlineMillis(task.length.toLong(), task.length <= 160),
                            { observedRole, outcome, input, output ->
                                report(observedRole, outcome, input, output, (System.nanoTime() - start) / 1_000_000)
                            }
                        ) { openAdvisor(role, UltraAdvisoryTeam.outputTokens(task.length)) }
                            .firstOrNull()?.let { notes[it.first] = it.second }
                    }
                }
                var terminal: ProviderEvent? = null
                try {
                    session.streamRound(tools, exchanges).collect { event ->
                        if (event == ProviderEvent.Completed || event is ProviderEvent.Failed) {
                            if (terminal !is ProviderEvent.Failed) terminal = event
                        } else {
                            send(event)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    terminal = ProviderEvent.Failed("The primary response stream was interrupted. Available text is retained.", errorCode = "STREAM_INTERRUPTED")
                }
                // A slow advisor never holds the completed primary response for its full deadline.
                val settled = withTimeoutOrNull(1_500L) {
                    advisors.forEach { it.await() }
                    true
                } ?: false
                if (!settled) advisors.forEach { it.cancel() }
                brief = UltraAdvisoryTeam.synthesis(UltraAdvisoryTeam.Role.entries.mapNotNull { role -> notes[role]?.let { role to it } })
                onBriefReady(brief)
                send(terminal ?: ProviderEvent.Failed("The primary response stream ended without a terminal receipt. Available text is retained.", errorCode = "STREAM_INTERRUPTED"))
            }
        }
    }
}
