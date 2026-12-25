package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed
import dev.chungjungsoo.gptmobile.data.agent.withResearchAcquisitionPermit
import dev.chungjungsoo.gptmobile.data.research.ResearchDocumentResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The Research workflow owns discovery, depth and source selection. Delegate exactly one permitted URL. */
internal class GatewayResearchReader(
    private val local: AgentTool,
    private val controller: GatewayCrawlController
) : AgentTool {
    override val definition = local.definition

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val context = currentCoroutineContext()
        val acquisition = context[ResearchAcquisitionContext]
        val ledger = acquisition?.budget?.ledger
        // Document cursors, domain restrictions and custom policy readers need the native adapter.
        if (acquisition == null ||
            ledger == null ||
            context[CrawlerAcquisitionOnly] == null ||
            context[CrawlerRequestPolicy] != null ||
            arguments.keys.any { it !in setOf("url", "includeLinks") } ||
            arguments["includeLinks"] != JsonPrimitive(true) ||
            !researchCaptureCachingAllowed()
        ) {
            return local.execute(callId, arguments)
        }
        val url = CrawlPolicy.url(arguments.crawlString("url"))
        CrawlerOriginCooldown.requireAvailable(url)
        val remote = controller.session() ?: return local.execute(callId, arguments)
        val id = crawlHash("research-read:v1:${ledger.fingerprint}:$callId:$url")
        val plan = controller.plan.bounded(1, 0).copy(requests = 4, seconds = 12, bytes = 2 * 1024 * 1024)
        val request = plan.request(id, listOf(url), "", searchAllowed = false, background = false)
        fun failure(code: String, message: String, dispatched: Boolean) = AgentToolResult(
            callId,
            ToolResultContent.Text(message),
            true,
            errorCode = code,
            dispatched = dispatched
        )
        return withResearchAcquisitionPermit(url) {
            controller.requireAllowed()
            val settle = ledger.reserveGatewayRead(id, plan.requests.toLong(), plan.bytes.toLong())
                ?: return@withResearchAcquisitionPermit failure("BUDGET_EXHAUSTED", "A Gateway page read would exceed the remaining research allowance.", false)
            try {
                val response = remote.execute(request)
                val progress = GatewayCrawlProgress(remote.owner, plan.level, 1).observe(response, 1)
                require(response.crawlString("state") in setOf("partial", "completed", "cancelled"))
                settle(progress.physicalRequests.toLong(), progress.downloadedBytes)
                controller.requireAllowed()
                val row = (response["results"] as? JsonArray)?.singleOrNull() as? JsonObject
                    ?: return@withResearchAcquisitionPermit failure("SOURCE_ACCESS_BLOCKED", "The Gateway could not return a permitted page. The result was withheld.", true)
                val page = gatewayCapture(row)
                require(page.url == url && (response["evidenceIds"] as? JsonArray)?.singleOrNull() == JsonPrimitive(page.sourceId))
                val chunks = acquisition.retainBody(page.content)
                controller.requireAllowed()
                val document = ResearchDocumentResult(
                    url = page.finalUrl,
                    content = page.content,
                    truncated = page.truncated,
                    links = page.links,
                    bodyChunks = chunks,
                    status = if (page.truncated) "partially_read" else "read",
                    sourceComplete = !page.truncated,
                    extractedTextCharacters = page.content.length,
                    citationMetadata = mapOf("title" to page.title, "reader" to page.engine, "evidenceId" to page.sourceId, "contentHash" to page.contentHash)
                )
                val provenance = mapOf(
                    "sourceId" to JsonPrimitive(page.sourceId),
                    "contentHash" to JsonPrimitive(page.contentHash),
                    "retrievedAt" to JsonPrimitive(page.retrievedAt),
                    "reader" to JsonPrimitive(page.engine)
                )
                val full = ToolResultContent.Json(JsonObject(document.toJson() + provenance))
                val excerpt = if (page.content.length <= 2400) {
                    full
                } else {
                    ToolResultContent.Json(
                        JsonObject(document.copy(content = page.content.take(2400).dropLastWhile { it.isHighSurrogate() }, truncated = true, status = "partially_read").toJson() + provenance)
                    )
                }
                AgentToolResult(callId, excerpt, false, retainedContent = full, sharedResult = row["cacheHit"] == JsonPrimitive(true), dispatched = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure("SOURCE_ACCESS_BLOCKED", "The Gateway read could not be verified. The result was withheld.", true)
            }
        }
    }
}
