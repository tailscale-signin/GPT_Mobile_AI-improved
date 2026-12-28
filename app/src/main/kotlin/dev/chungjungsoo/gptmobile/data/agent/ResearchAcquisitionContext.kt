package dev.chungjungsoo.gptmobile.data.agent

/** App-owned context: tool arguments cannot opt into this accounting or evidence retention. */
internal class ResearchAcquisitionContext(
    val budget: ResearchBudget,
    val root: dev.chungjungsoo.gptmobile.data.research.ResearchRootRuntime? = null,
    val retainBody: suspend (String) -> List<String>
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ResearchAcquisitionContext>
    var pendingQueries: Int = 1
}

/** In-process handoff. No file references are accepted from a model or remote tool. */
internal class ResearchPaperCapture : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ResearchPaperCapture>
    var text: String? = null
}

internal suspend fun researchCaptureCachingAllowed(): Boolean =
    kotlinx.coroutines.currentCoroutineContext()[ResearchAcquisitionContext]?.root?.policy?.caching != false

/** Only physical adapters take these permits. Composite tool coordinators never occupy them. */
internal suspend fun <T> withResearchAcquisitionPermit(endpoint: String, work: suspend () -> T): T {
    val root = kotlinx.coroutines.currentCoroutineContext()[ResearchAcquisitionContext]?.root ?: return work()
    root.awaitAdmission()
    val host = runCatching { java.net.URI(endpoint).host.orEmpty() }.getOrDefault("")
    return root.scheduler.withPermit(
        dev.chungjungsoo.gptmobile.data.research.ResearchWorkScheduler.Lane.ACQUISITION,
        dev.chungjungsoo.gptmobile.data.research.ResearchWorkScheduler.Priority.EVIDENCE,
        host
    ) {
        root.requireAdmission()
        work()
    }
}
