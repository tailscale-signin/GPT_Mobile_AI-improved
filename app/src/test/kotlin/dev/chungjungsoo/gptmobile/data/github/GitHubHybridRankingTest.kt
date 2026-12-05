package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubHybridRankingTest {
    private val sha = "a".repeat(40)

    @Test fun retainedCallersCanEnterTheBoundedSemanticPoolWithoutMatchingTheQuestion() {
        val primary = GitHubContextFile("core/Store.kt", sha, symbols = "resumeTask")
        val caller = GitHubContextFile("zz/tests/ProcessRecovery.kt", sha, references = "resumeTask\notherCall")
        val distractors = (0..200).map { GitHubContextFile("module$it/File.kt", sha, symbols = "Unrelated$it") }
        val selected = GitHubHybridRanking.semanticCandidates(distractors + primary + caller, mapOf(primary.path to 10.0))
        assertEquals(48, selected.size)
        assertEquals(primary, selected.first())
        assertTrue(caller in selected)
        assertTrue(GitHubHybridRanking.summary(caller).contains("Reference candidates: resumeTask"))
    }

    @Test fun nonfiniteScoresAndRepetitiveReferencesCannotCrowdOutDiverseCandidates() {
        val primary = GitHubContextFile("core/Store.kt", sha, symbols = "resumeTask")
        val callers = (0..99).map { GitHubContextFile("callers/Caller$it.kt", sha, references = "resumeTask\n".repeat(2100)) }
        val unrelated = (0..39).map { GitHubContextFile("module$it/Other.kt", sha, symbols = "Other$it") }
        val scores = mapOf(primary.path to 10.0, unrelated.first().path to Double.POSITIVE_INFINITY)
        val selected = GitHubHybridRanking.semanticCandidates(listOf(primary) + callers + unrelated, scores)
        assertEquals(48, selected.size)
        assertEquals(48, selected.map { it.path }.distinct().size)
        assertEquals(primary, selected.first())
        assertTrue(selected.count { it.path.startsWith("module") } >= 30)
    }

    @Test fun sourceRootWordsDoNotPromoteUnrelatedFilesIntoThePrimarySet() {
        val files = listOf(GitHubContextFile("app/src/main/RepairStore.kt", sha, symbols = "repairReceipt"), GitHubContextFile("app/src/main/Screen.kt", sha), GitHubContextFile("app/build.gradle.kts", sha))
        val scores = GitHubHybridRanking.score("repairReceipt in app/src/main/RepairStore.kt", files)
        assertTrue(scores.getValue(files[0].path) > 0)
        assertEquals(0.0, scores.getValue(files[1].path), 0.0)
        assertEquals(0.0, scores.getValue(files[2].path), 0.0)
    }

    @Test fun symbolsAndDocumentationFindDomainFilesWithoutExactPathNames() {
        val files = listOf(
            GitHubContextFile("app/Generic.kt", sha, documentation = "implementation details"),
            GitHubContextFile("app/CursorStore.kt", sha, symbols = "resumePagination", documentation = "Resumes repository traversal at a retained cursor."),
            GitHubContextFile("docs/PaginationNotes.kt", sha, documentation = "pagination ".repeat(100))
        )
        val scores = GitHubHybridRanking.score("resume pagination cursor", files)
        assertTrue(scores.getValue("app/CursorStore.kt") > scores.getValue("docs/PaginationNotes.kt"))
        assertEquals(0.0, scores.getValue("app/Generic.kt"), 0.0)
    }

    @Test fun rareTermsLengthNormalizationAndTermSaturationPreventMetadataSpam() {
        val files = listOf(
            GitHubContextFile("app/Small.kt", sha, symbols = "cursor replay"),
            GitHubContextFile("app/Noisy.kt", sha, symbols = "cursor ".repeat(300) + "unrelated ".repeat(100)),
            GitHubContextFile("app/Other.kt", sha, documentation = "cursor data")
        )
        val scores = GitHubHybridRanking.score("cursor replay", files)
        assertTrue(scores.getValue("app/Small.kt") > scores.getValue("app/Noisy.kt"))
        assertTrue(scores.values.all(Double::isFinite))
        assertEquals(scores, GitHubHybridRanking.score("cursor replay", files.reversed()))
    }

    @Test fun explicitPathsAndVerifiedFeatureMappingsRetainPriority() {
        val files = listOf(GitHubContextFile("app/Target.kt", sha), GitHubContextFile("app/Test.kt", sha), GitHubContextFile("app/Entry.kt", sha))
        val scores = GitHubHybridRanking.score("inspect app/Target.kt", files, setOf("app/Test.kt"), setOf("app/Entry.kt"))
        assertTrue(scores.getValue("app/Target.kt") > scores.getValue("app/Test.kt"))
        assertTrue(scores.getValue("app/Test.kt") > scores.getValue("app/Entry.kt"))
    }

    @Test fun localSummaryRankingCanIntroduceNonlexicalFilesBeforeHydration() = runBlocking {
        val files = listOf(
            GitHubContextFile("app/Keywords.kt", sha, symbols = "prepareTask"),
            GitHubContextFile("core/Packet.kt", "b".repeat(40), symbols = "assemble", documentation = "Construct compact working context from relevant implementation windows.")
        )
        val lexical = mapOf(files[0].path to 4.0, files[1].path to 0.0)
        var calls = 0
        val ranker = GitHubTaskContextRanking { _, records, account ->
            calls++
            assertEquals("current-account", account)
            assertTrue(records.values.any { it.contains("working context") })
            records.mapValues { (_, text) -> if (text.contains("core/Packet.kt")) 0.9 else 0.0 } + ("unissued-identity" to 999.0)
        }
        val scores = requireNotNull(ranker.rankHybrid("make the task prompt smaller", files, lexical, "current-account"))
        assertTrue(scores.getValue(files[1].path) > 0)
        assertFalse(scores.containsKey("unissued-identity"))
        assertEquals(1, calls)
    }

    @Test fun semanticCandidatesAreBoundedDiverseAndHaveAnHonestUnavailableFallback() = runBlocking {
        val files = (0..99).map { GitHubContextFile("module${it % 10}/File$it.kt", sha, symbols = "Declaration$it") }
        val selected = GitHubHybridRanking.semanticCandidates(files, emptyMap())
        assertEquals(48, selected.size)
        assertEquals(48, selected.map { it.path }.distinct().size)
        assertEquals(10, selected.map { it.path.substringBefore('/') }.distinct().size)
        val ranker = GitHubTaskContextRanking { _, _, _ -> null }
        assertEquals(null, ranker.rankHybrid("test", files, emptyMap(), "account"))
    }
}
