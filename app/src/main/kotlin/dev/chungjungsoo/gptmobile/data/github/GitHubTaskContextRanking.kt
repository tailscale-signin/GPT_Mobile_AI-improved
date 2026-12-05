package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Callers may narrow the admitted memory policy, but cannot grant a broader one. */
internal enum class GitHubTaskContextMemoryRestriction { SESSION_ONLY, POLICY_UNAVAILABLE }

/** Invocation-local optional ranking; no global profile mutation or implicit remote embedding. */
internal class GitHubTaskContextRanking(
    val fallbackReason: String? = null,
    val memoryRestriction: GitHubTaskContextMemoryRestriction? = null,
    val rank: suspend (String, Map<String, String>, String) -> Map<String, Double>?
) : AbstractCoroutineContextElement(Key) {
    /** Embed immutable class/feature summaries before source hydration; at most48 local records. */
    suspend fun rankHybrid(query: String, files: Collection<GitHubContextFile>, lexicalScores: Map<String, Double>, account: String): Map<String, Double>? {
        val candidates = GitHubHybridRanking.semanticCandidates(files, lexicalScores)
        if (candidates.isEmpty()) return null
        val identities = candidates.associateBy { file ->
            "summary:${file.blobSha}:" + MessageDigest.getInstance("SHA-256").digest(file.path.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
        val ranked = rank(query, identities.mapValues { GitHubHybridRanking.summary(it.value) }, account) ?: return null
        val scores = ranked.mapNotNull { (identity, value) -> identities[identity]?.takeIf { value.isFinite() && value > 0 }?.let { it.path to value } }.toMap()
        if (scores.isEmpty()) return null
        return GitHubHybridRanking.fuse(lexicalScores, scores, files.mapTo(hashSetOf()) { it.path })
    }

    companion object Key : CoroutineContext.Key<GitHubTaskContextRanking>
}
