package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReplayManifestTest {
    private val task = AcceptedResearchTask(taskId = researchHash("task:1:10"), rootWorkId = "1:10", chatId = 1, originatingUserMessageId = 10, taskText = "Compare the evidence", intent = "REQUIRED", participantUids = listOf("worker"), primaryUid = "worker", settingsRevision = "settings", sourceAuthorityRevision = "authority", acceptedAt = 1, acceptedPolicyJson = """{"research":{"maxSources":3},"temperature":0}""", requestedModels = mapOf("worker" to "model-v1"))
    private val source = ResearchSource("S1", "https://example.org/study", "Study", "Read", "The captured source supports a recorded observation.", retrievedAt = 1000)
    private val event = ResearchModelEvent("event", "EXTRACT", "worker", "model-v1", false, "SUCCESS", 1000, requestDigest = researchHash("exact admitted prompt, budget and model parameters"))
    private val snapshot = ResearchSnapshot(task.taskText, sources = listOf(source), questionPlan = listOf(ResearchQuestion("Q1", "What was observed?")), queries = listOf("study observation"), modelEvents = listOf(event), claims = listOf(ResearchClaim("Recorded finding", source.id, source.passage, "Supported", "Q1", "Relevant", true)))

    @Test fun sameCapturedInputsCanDistinguishChangedFindingsWithoutCallingThemQualityRegression() {
        val first = ResearchReplayManifest.capture(task, "public", snapshot)
        val changed = ResearchReplayManifest.capture(task, "public", snapshot.copy(claims = snapshot.claims.map { it.copy(text = "A differently worded finding") }, updatedAt = snapshot.updatedAt + 1, modelEvents = listOf(event.copy(id = "another-invocation", startedAt = 2000))))
        val comparison = first.compare(changed)
        assertEquals(ResearchReplayComparisonKind.MATCHED_INPUTS, comparison.kind)
        assertTrue(comparison.observedFindingsChanged)
        assertTrue(comparison.changedInputs.isEmpty())
        assertTrue(comparison.unavailableInputs.isEmpty())
    }

    @Test fun changedSourcesQueriesModelsAndRequestsAreSeparateInputDifferences() {
        val first = ResearchReplayManifest.capture(task, "public", snapshot)
        val sourceChange = ResearchReplayManifest.capture(task, "public", snapshot.copy(sources = listOf(source.copy(passage = "A changed source capture."))))
        assertEquals(setOf("SOURCE_SNAPSHOT"), first.compare(sourceChange).changedInputs)
        assertEquals(ResearchReplayComparisonKind.INPUTS_CHANGED, first.compare(sourceChange).kind)
        val metadataChange = ResearchReplayManifest.capture(task, "public", snapshot.copy(sources = listOf(source.copy(population = "A newly identified population"))))
        assertEquals(setOf("SOURCE_SNAPSHOT"), first.compare(metadataChange).changedInputs)
        val queryChange = ResearchReplayManifest.capture(task, "public", snapshot.copy(queries = listOf("different query")))
        assertEquals(setOf("QUERY_HISTORY"), first.compare(queryChange).changedInputs)
        val modelChange = ResearchReplayManifest.capture(task.copy(requestedModels = mapOf("worker" to "model-v2")), "public", snapshot)
        assertEquals(setOf("MODEL_CONFIGURATION"), first.compare(modelChange).changedInputs)
        val requestChange = ResearchReplayManifest.capture(task, "public", snapshot.copy(modelEvents = listOf(event.copy(requestDigest = researchHash("different admitted input")))))
        assertEquals(setOf("OBSERVED_REQUESTS"), first.compare(requestChange).changedInputs)
        assertFalse(first.compare(requestChange).observedFindingsChanged)
    }

    @Test fun missingOrTruncatedInputIdentityCannotProveMatchingReplay() {
        val unknown = ResearchReplayManifest.capture(task.copy(requestedModels = emptyMap()), "public", snapshot.copy(modelEvents = emptyList()))
        assertEquals(ResearchReplayComparisonKind.INPUTS_UNAVAILABLE, unknown.compare(unknown).kind)
        assertEquals(setOf("MODEL_CONFIGURATION", "OBSERVED_REQUESTS"), unknown.compare(unknown).unavailableInputs)
        val bounded = ResearchReplayManifest.capture(task, "public", snapshot.copy(modelEvents = List(200) { event.copy(id = "$it") }))
        assertEquals(setOf("OBSERVED_REQUESTS"), bounded.compare(bounded).unavailableInputs)
        val otherScope = ResearchReplayManifest.capture(task, "different-authority", snapshot)
        assertEquals(ResearchReplayComparisonKind.DIFFERENT_SCOPE, unknown.compare(otherScope).kind)
    }

    @Test fun repeatedOrReorderedRequestsCannotMasqueradeAsTheSameReplayInputs() {
        val first = ResearchReplayManifest.capture(task, "public", snapshot)
        val repeated = ResearchReplayManifest.capture(task, "public", snapshot.copy(modelEvents = listOf(event, event.copy(id = "second-dispatch"))))
        assertEquals(setOf("OBSERVED_REQUESTS"), first.compare(repeated).changedInputs)
        val review = event.copy(id = "review", stage = "REVIEW", requestDigest = researchHash("review request"))
        val forward = ResearchReplayManifest.capture(task, "public", snapshot.copy(modelEvents = listOf(event, review)))
        val reversed = ResearchReplayManifest.capture(task, "public", snapshot.copy(modelEvents = listOf(review, event)))
        assertEquals(ResearchReplayComparisonKind.INPUTS_CHANGED, forward.compare(reversed).kind)
    }

    @Test fun replayUsesRetainedRawCaptureEvenWhenExpiredClaimsCannotBeReadmitted() {
        val expired = snapshot.copy(sources = listOf(source.copy(status = "Discovered", passage = "")), claims = snapshot.claims.map { it.copy(verdict = "Unreviewed", exactQuoteVerified = false) })
        val raw = expired.json()
        val replay = ResearchReplayManifest.capture(task, "public", raw)
        assertTrue(requireNotNull(ResearchSnapshot.parse(raw)).claims.isEmpty())
        assertEquals(replay, ResearchReplayManifest.capture(task, "public", raw))
        assertEquals(ResearchReplayComparisonKind.MATCHED_INPUTS, replay.compare(replay).kind)
        assertTrue(runCatching { replay.copy(sourceSnapshotDigest = "invented") }.isFailure)
    }
}
