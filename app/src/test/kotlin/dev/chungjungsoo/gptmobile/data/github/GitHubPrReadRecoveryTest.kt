package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPrReadRecoveryTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun unpinnedFirstPageDiscardsTheOldReadAndUsesOneFreshAttempt() = runBlocking {
        for (args in listOf("{}", """{"verify_live":true}""")) {
            val attempts = mutableListOf<Boolean>()
            val result = GitHubPrReadStage.readContext(json(args), 1) { refresh ->
                attempts += refresh
                if (!refresh) throw GitHubPrReadFailure(GitHubPrReadFailure.Reason.FILES_CHANGED)
                json("""{"files":["fresh"],"head_sha":"new"}""")
            }
            assertEquals(listOf(false, true), attempts)
            assertEquals(JsonPrimitive("new"), result["head_sha"])
            assertEquals(JsonPrimitive("HEAD_CHANGED_DURING_FILES"), result["pr_context_refresh_reason"])
        }
    }

    @Test fun collectionRaceRestartsOnlyUnpinnedFirstPage() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val result = GitHubPrReadStage.readContext(json("{}"), 1) { refresh ->
            attempts += refresh
            if (!refresh) throw GitHubPrReadFailure(GitHubPrReadFailure.Reason.CONTEXT_CHANGED)
            json("""{"head_sha":"fresh"}""")
        }
        assertEquals(listOf(false, true), attempts)
        assertEquals(JsonPrimitive("HEAD_CHANGED_DURING_COLLECTION"), result["pr_context_refresh_reason"])
        val failure = GitHubPrReadFailure(GitHubPrReadFailure.Reason.CONTEXT_CHANGED)
        assertSame(
            failure,
            runCatching {
                GitHubPrReadStage.readContext(json("""{"expected_head_sha":"old"}"""), 1) { throw failure }
            }.exceptionOrNull()
        )
    }

    @Test fun pinnedReadsOldOffsetsAndOtherFailuresCannotMoveToANewRevision() = runBlocking {
        for ((args, page) in listOf("""{"expected_head_sha":"old"}""" to 1, """{"expected_head":"old"}""" to 1, """{"expected_base_sha":"base"}""" to 1, """{"check_page":2}""" to 1, "{}" to 2)) {
            var attempts = 0
            val failure = GitHubPrReadFailure(GitHubPrReadFailure.Reason.FILES_CHANGED)
            assertSame(
                failure,
                runCatching {
                    GitHubPrReadStage.readContext(json(args), page) {
                        attempts++
                        throw failure
                    }
                }.exceptionOrNull()
            )
            assertEquals(1, attempts)
        }
        for (failure in listOf(GitHubPrReadFailure(GitHubPrReadFailure.Reason.BASE_CHANGED), CancellationException(), IllegalArgumentException())) {
            var attempts = 0
            assertSame(
                failure,
                runCatching {
                    GitHubPrReadStage.readContext(json("{}"), 1) {
                        attempts++
                        throw failure
                    }
                }.exceptionOrNull()
            )
            assertEquals(1, attempts)
        }
        var attempts = 0
        val secondRace = GitHubPrReadFailure(GitHubPrReadFailure.Reason.FILES_CHANGED)
        assertSame(
            secondRace,
            runCatching {
                GitHubPrReadStage.readContext(json("{}"), 1) {
                    attempts++
                    throw secondRace
                }
            }.exceptionOrNull()
        )
        assertEquals(2, attempts)
    }

    @Test fun fileProjectionRejectsMalformedRowsBeforeCoverageAndMarksTheDecodeStage() = runBlocking {
        val trace = GitHubPrReadStage.Trace()
        trace.observe("METADATA") { Unit }
        for (raw in listOf("[null]", """[{"patch":{"private":"value"}}]""", """[{"patch":42}]""")) {
            val failure = runCatching {
                trace.observe("FILES") { GitHubPrReadStage.filePage(Json.parseToJsonElement(raw), true) }
            }.exceptionOrNull() as GitHubApiContractFailure
            val diagnostic = failure.suppressedExceptions.filterIsInstance<GitHubPrReadStage>().single().observation
            assertEquals(JsonPrimitive("FILES"), diagnostic["pr_read_stage"])
            assertEquals(JsonPrimitive("DECODE"), diagnostic["pr_failure_phase"])
            assertEquals("""["METADATA"]""", diagnostic["pr_completed_stages"].toString())
            assertFalse(failure.evidence.toString().contains("private"))
        }
        val page = Json.parseToJsonElement("""[{},{"patch":null},{"patch":"diff"}]""")
        assertSame(page, GitHubPrReadStage.filePage(page, true))
        val unusedPatch = Json.parseToJsonElement("""[{"patch":{"future":1}}]""")
        assertSame(unusedPatch, GitHubPrReadStage.filePage(unusedPatch, false))
    }

    @Test fun malformedSuccessfulMetadataIsATypedDecodeFailureEvenAtTheFinalFence() = runBlocking {
        val sha = "a".repeat(40)
        val valid = json("""{"number":7,"head":{"sha":"$sha"},"base":{"sha":"$sha"}}""")
        assertSame(valid, GitHubPrReadStage.metadata(valid, 7))
        for (stage in listOf("METADATA", "REVISION_RECHECK")) {
            for (raw in listOf("[]", "null", """{"number":7,"head":{"sha":"$sha"},"base":{"sha":"private"}}""")) {
                var reads = 0
                val error = runCatching {
                    GitHubPrReadStage.readContext(json("{}"), 1) {
                        reads++
                        GitHubPrReadStage.Trace().observe(stage) {
                            GitHubPrReadStage.metadata(Json.parseToJsonElement(raw), 7)
                        }
                    }
                }.exceptionOrNull() as GitHubApiContractFailure
                val evidence = error.suppressedExceptions.filterIsInstance<GitHubPrReadStage>().single().observation
                assertEquals(1, reads)
                assertEquals(JsonPrimitive(stage), evidence["pr_read_stage"])
                assertEquals(JsonPrimitive("DECODE"), evidence["pr_failure_phase"])
                assertFalse(error.evidence.toString().contains("private"))
            }
        }
    }

    @Test fun metadataRejectsAnotherPullWithTheSameRevisionsAndInvalidFileCounts() {
        val sha = "a".repeat(40)
        val empty = json("""{"number":7,"changed_files":0,"head":{"sha":"$sha"},"base":{"sha":"$sha"}}""")
        for ((key, value) in listOf(
            "number" to JsonPrimitive(8),
            "number" to JsonPrimitive("7"),
            "changed_files" to JsonPrimitive(-1),
            "changed_files" to JsonPrimitive("1")
        )) {
            val invalid = kotlinx.serialization.json.JsonObject(empty + (key to value))
            val failure = runCatching { GitHubPrReadStage.metadata(invalid, 7) }.exceptionOrNull()
            assertTrue("$key=$value", failure is GitHubApiContractFailure)
        }
        assertSame(empty, GitHubPrReadStage.metadata(empty, 7))
    }

    @Test fun nullOrNonTextHeadCannotBecomeARevisionOrTriggerFreshRead() {
        for (body in listOf("{}", """{"head":{"sha":null}}""", """{"head":{"sha":101}}""", """{"head":[]}""")) {
            val failure = runCatching { GitHubPrReadStage.revisionOf(json(body), "head") }.exceptionOrNull()
            assertTrue(failure is GitHubApiContractFailure)
        }
        assertEquals("abcd", GitHubPrReadStage.revisionOf(json("""{"head":{"sha":"abcd"}}"""), "head"))
        assertEquals("", GitHubPrReadStage.revisionOf(json("{}"), "base"))
    }

    @Test fun threadReadSeparatesGraphErrorsMissingFieldsAndUnavailableResources() = runBlocking {
        suspend fun response(payload: String): Throwable? = runCatching {
            GitHubCollaboration.execute("/repos/o/r", "pr_threads", json("""{"pull_number":7}"""), "", { _, _, _ -> error("unexpected REST request") }) { _, _ -> json(payload) }
        }.exceptionOrNull()
        for (payload in listOf("""{"data":{"repository":null}}""", """{"data":{"repository":{"pullRequest":null}}}""")) {
            assertEquals("GITHUB_NOT_FOUND_OR_INACCESSIBLE", (response(payload) as GitHubPrReadFailure).reason.code)
        }
        for (payload in listOf("""{"data":{}}""", """{"data":{"repository":{}}}""")) {
            assertTrue(response(payload) is GitHubApiContractFailure)
        }
        val failure = response("""{"errors":[{"message":"private text"}],"data":{"repository":null}}""") as GitHubPrReadFailure
        assertEquals("GITHUB_UNEXPECTED_RESPONSE", failure.reason.code)
        assertFalse(failure.message.orEmpty().contains("private text"))
    }
}
