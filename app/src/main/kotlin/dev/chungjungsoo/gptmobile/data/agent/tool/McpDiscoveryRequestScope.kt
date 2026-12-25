package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolBudgetScope
import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetExceeded
import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetScope
import dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.util.AttributeKey
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A shared producer retains its originating task's allowance, never a later joining caller's. */
internal class McpDiscoveryRequestScope(
    private val task: ToolMetadataBudget?,
    private val worker: WorkerRequestBudget? = null
) : AbstractCoroutineContextElement(Key) {
    val knownDeadlineExpired: Boolean get() = task?.knownDeadlineExpired == true || worker?.remainingMillis() == 0L

    suspend fun remainingMillis(): Long = minOf(task?.remainingMillis() ?: Long.MAX_VALUE, worker?.remainingMillis() ?: Long.MAX_VALUE)

    suspend fun requireAvailable() {
        currentCoroutineContext().ensureActive()
        task?.requireAvailable()
        try {
            worker?.preflight()
        } catch (failure: java.io.IOException) {
            throw ToolMetadataBudgetExceeded("TOOL_METADATA_PARENT_ALLOWANCE", failure)
        }
    }

    suspend fun reserveRequest() {
        requireAvailable()
        task?.reserveRequest()
        try {
            worker?.acquireRequest()
        } catch (failure: java.io.IOException) {
            // A preceding durable reservation stays charged when another owner's
            // outcome cannot be atomically settled. No HTTP request follows.
            throw ToolMetadataBudgetExceeded("TOOL_METADATA_PARENT_ALLOWANCE", failure)
        }
        if (knownDeadlineExpired) throw ToolMetadataBudgetExceeded("TOOL_METADATA_DEADLINE_REACHED")
        currentCoroutineContext().ensureActive()
    }

    companion object Key : CoroutineContext.Key<McpDiscoveryRequestScope> {
        fun capture(context: CoroutineContext): McpDiscoveryRequestScope? {
            context[Key]?.let { return it }
            val task = context[ToolMetadataBudgetScope]?.budget ?: context[ToolBudgetScope]?.metadataBudget
            val worker = context[WorkerRequestBudget]
            return if (task == null && worker == null) null else McpDiscoveryRequestScope(task, worker)
        }
    }
}

/** Distinguish the originating task's timeout from the independent catalogue health deadline. */
internal class McpDiscoveryTaskDeadline(val limitsProducer: Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<McpDiscoveryTaskDeadline>
}

private val discoveryOwner = AttributeKey<McpDiscoveryRequestScope>("mcp-discovery-original-owner")

/** SDK-owned coroutines receive the captured owner through the request, without retaining it on a live session. */
internal fun markMcpDiscoveryRequest(request: HttpRequestBuilder, owner: McpDiscoveryRequestScope?) {
    owner?.let { request.attributes.put(discoveryOwner, it) }
}

/** Installed only on MCP clients; each engine send/retry spends the captured metadata owner. */
internal val McpDiscoveryRequestBudget = createClientPlugin("McpDiscoveryRequestBudget") {
    onRequest { request, _ ->
        markMcpDiscoveryRequest(request, currentCoroutineContext()[McpDiscoveryRequestScope])
    }
    on(SendingRequest) { request, _ ->
        request.attributes.getOrNull(discoveryOwner)?.reserveRequest()
    }
}

internal fun Throwable.metadataBudgetFailure(): ToolMetadataBudgetExceeded? =
    generateSequence(this) { it.cause?.takeUnless { cause -> cause === it } }.take(16).filterIsInstance<ToolMetadataBudgetExceeded>().firstOrNull()
