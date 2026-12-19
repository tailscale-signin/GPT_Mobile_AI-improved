package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.memory.MemoryVectorCache
import dev.chungjungsoo.gptmobile.data.memory.v2.AesGcmMemoryCipher
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubHybridVectorCacheTest {
    @Test fun summaryVectorsReopenByImmutableIdentityAndInvalidateChangedDocumentationAndFeatures() = runBlocking {
        val directory = Files.createTempDirectory("github-summary-vectors").toFile()
        try {
            val cipher = AesGcmMemoryCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
            val original = GitHubContextFile("src/Engine.kt", "a".repeat(40), symbols = "qualify", documentation = "KDoc: measured runtime. Feature: native qualification.")
            var embeddings = 0
            suspend fun lookup(file: GitHubContextFile = original, account: String = "current-account") {
                // Exercise the real summary identity, text fingerprint and encrypted
                // cache with a deterministic synthetic encoder, not native inference.
                val cache = MemoryVectorCache(directory, cipher, "synthetic-encoder-v1")
                val ranker = GitHubTaskContextRanking { _, records, current ->
                    records.mapValues { (id, summary) ->
                        cache.getOrEmbed(id, "github:source-ranges:$current:owner/repo", summary) {
                            embeddings++
                            FloatArray(100) { index -> (index + 1).toFloat() }
                        }
                        0.8
                    }
                }
                assertTrue(requireNotNull(ranker.rankHybrid("runtime qualification", listOf(file), emptyMap(), account)).containsKey(file.path))
            }
            lookup()
            lookup()
            assertEquals(1, embeddings)
            lookup(original.copy(documentation = original.documentation.replace("measured runtime", "observed latency")))
            lookup(original.copy(documentation = original.documentation.replace("native qualification", "transport conformance")))
            assertEquals(3, embeddings)
            lookup()
            assertEquals(3, embeddings)
            lookup(account = "another-account")
            lookup(original.copy(blobSha = "b".repeat(40)))
            assertEquals(5, embeddings)
        } finally {
            directory.deleteRecursively()
        }
    }
}
