package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubHybridRankingTest {
    private val sha = "a".repeat(40)

    @Test fun retainedCallersCanEnterTheBoundedSemanticPoolWithoutMatchingTheQuestion() {
        val primary = retainedFile("core/Store.kt", "class ResumeStore {\nfun resumeTask() = true\nfun closeStore() {}\n}")
        val caller = retainedFile("zz/tests/ProcessRecovery.kt", "fun recoverScreen() = resumeTask()")
        val differentCase = retainedFile("zz/tests/DifferentCase.kt", "fun recoverOtherScreen() = ResumeTask()")
        val distractors = (0..200).map { GitHubContextFile("module$it/File.kt", sha, symbols = "Unrelated$it") }
        val files = distractors + primary + caller + differentCase
        val scores = GitHubHybridRanking.score("Inspect core/Store.kt", files)
        assertEquals("resume store task close", primary.symbols)
        assertEquals(listOf("ResumeStore", "resumeTask", "closeStore"), primary.declaredNames)
        assertEquals(0.0, scores.getValue(caller.path), 0.0)
        val selected = GitHubHybridRanking.semanticCandidates(files, scores)
        assertEquals(48, selected.size)
        assertEquals(primary, selected.first())
        assertTrue(caller in selected)
        assertFalse(differentCase in selected)
        assertTrue(GitHubHybridRanking.summary(caller).contains("resumeTask"))
        assertEquals(scores, GitHubHybridRanking.score("Inspect core/Store.kt", files.map { it.copy(declaredNames = emptyList()) }))
    }

    @Test fun legacySearchTokensCannotInventExactNamesAndRetainedSourceCanUpgradeThem() {
        val index = GitHubLocalIndex.build("class ResumeStore {\nfun resumeTask() = true\nfun closeStore() {}\n}")
        val retained = GitHubContextSymbols.retain(index)
        val legacy = JsonObject(retained - "declared_names")
        val before = GitHubContextSymbols.file("core/Store.kt", sha, 0, legacy)
        assertTrue(before.declaredNames.isEmpty())
        val upgraded = GitHubContextSymbols.retain(index, legacy, fillOnly = true)
        val after = GitHubContextSymbols.file(before.path, sha, 0, upgraded)
        assertEquals(before.symbols, after.symbols)
        assertEquals(before.references, after.references)
        assertEquals(listOf("ResumeStore", "resumeTask", "closeStore"), after.declaredNames)
        assertEquals(upgraded, GitHubContextSymbols.retain(index, upgraded, fillOnly = true))
        val caller = retainedFile("zz/tests/ProcessRecovery.kt", "fun recoverScreen() = resumeTask()")
        val distractors = (0..200).map { GitHubContextFile("module$it/File.kt", sha, symbols = "unrelated") }
        val scores = mapOf(before.path to 10.0)
        assertFalse(caller in GitHubHybridRanking.semanticCandidates(distractors + before + caller, scores))
        assertTrue(caller in GitHubHybridRanking.semanticCandidates(distractors + after + caller, scores))
    }

    @Test fun nonfiniteScoresAndRepetitiveReferencesCannotCrowdOutDiverseCandidates() {
        val primary = retainedFile("core/Store.kt", "fun resumeTask() = true")
        val callers = (0..99).map { GitHubContextFile("callers/Caller$it.kt", sha, references = "resumeTask\n".repeat(2100)) }
        val unrelated = (0..39).map { GitHubContextFile("module$it/Other.kt", sha, symbols = "Other$it") }
        val scores = mapOf(primary.path to 10.0, unrelated.first().path to Double.POSITIVE_INFINITY)
        val selected = GitHubHybridRanking.semanticCandidates(listOf(primary) + callers + unrelated, scores)
        assertEquals(48, selected.size)
        assertEquals(48, selected.map { it.path }.distinct().size)
        assertEquals(primary, selected.first())
        assertTrue(selected.count { it.path.startsWith("module") } >= 30)
    }

    private fun retainedFile(path: String, source: String): GitHubContextFile {
        val catalog = GitHubContextSymbols.retain(GitHubLocalIndex.build(source))
        val restored = Json.parseToJsonElement(catalog.toString())
        return GitHubContextSymbols.file(path, sha, source.toByteArray().size.toLong(), restored)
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
