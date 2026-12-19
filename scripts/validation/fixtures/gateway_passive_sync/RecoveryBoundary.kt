package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow

class AgentRunCoordinator {
    val activeRuns = MutableStateFlow<Map<String, String>>(emptyMap())
    val recoveries = AtomicInteger()
    suspend fun recoverInterruptedGatewayRuns() {
        recoveries.incrementAndGet()
    }
}
object GatewayOutcomeRecovery {
    fun canReadSavedResult(run: AgentRun) = true
}
fun sameGatewayEndpoint(left: String, right: String) = left == right
