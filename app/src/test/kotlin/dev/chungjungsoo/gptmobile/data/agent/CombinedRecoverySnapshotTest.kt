package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkConfigKey
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CombinedRecoverySnapshotTest {
    private val platform = PlatformV2(uid = "primary", name = "Primary", model = "test", enabled = true)
    private val source = MessageV2(id = 2, chatId = 1, content = "Full task", platformType = null)
    private val snapshot = CombinedInputSnapshot(
        userMessage = source, history = emptyList(), replies = emptyList(),
        sources = listOf(CombinedModelResponse("primary", "Primary", content = "Original contribution")),
        prompt = "Complete frozen prompt", profileUid = platform.uid, model = platform.model,
        systemPrompt = "Original instructions", configKey = benchmarkConfigKey(platform)
    )
    private val raw = Json.encodeToString(snapshot)
    private val run = AgentRun("combined-synthesis:old", 1, 2, 3, "primary", "CUSTOM", "test", "INTERRUPTED", ownershipFence = 4, synthesisKey = researchHash(raw), synthesisSnapshot = raw)
    private val answer = MessageV2(id = 3, chatId = 1, content = "Preserved chapter 🙂", platformType = "primary", currentRunId = run.runId, ownershipFence = 4)
    private val segments = AnswerSegmentChain.append(emptyList(), run.runId, 4, answer.content)

    @Test fun sealedSnapshotPersistsDynamicDefaultsAndRetainsItsDigestAcrossSerialization() {
        val sealed = snapshot.copy(version = 6, snapshotId = "stable", revisionId = "revision", deliveryProtocol = "PASSAGES_V3").seal()
        val encoded = sealed.encode()
        org.junit.Assert.assertTrue(encoded.contains("\"createdAt\":" + source.createdAt))
        val restored = Json.decodeFromString<CombinedInputSnapshot>(encoded)
        assertEquals(sealed, restored)
        assertEquals(sealed.inputDigest, restored.contentDigest())
        assertEquals(encoded, restored.encode())
    }

    @Test fun newOutputRevisionCanReuseTheSameSealedCorpusButCannotChangeEvidenceOrGrants() {
        val original = snapshot.copy(version = 6, snapshotId = "old-snapshot", revisionId = "old-revision", deliveryProtocol = "PASSAGES_V3", prompt = "{\"original_request\":\"Full task\",\"target_revision_id\":\"old-revision\"}").seal()
        val next = original.copy(inputDigest = "", snapshotId = "new-snapshot", revisionId = "new-revision", predecessorSnapshotId = original.snapshotId, resumeFromRunId = "old-run", committedPrefix = "Retained", prompt = "{\"original_request\":\"Full task\",\"target_revision_id\":\"new-revision\"}").seal()
        org.junit.Assert.assertTrue(sameCombinedRecoveryCorpus(original, next))
        org.junit.Assert.assertFalse(sameCombinedRecoveryCorpus(original, next.copy(inputDigest = "", sources = emptyList()).seal()))
        org.junit.Assert.assertFalse(sameCombinedRecoveryCorpus(original, next.copy(inputDigest = "", acceptedTools = ChatMcpToolConfig(allowAllByDefault = false)).seal()))
        org.junit.Assert.assertFalse(sameCombinedRecoveryCorpus(original, next.copy(inputDigest = "corrupt")))
    }

    @Test fun directVerifierReadsNeedSettledReceiptsFromAcceptedProfilesAndMatchingTime() {
        val id = "verifier-read:revision:1"
        val key = "tool:VERIFIER:reader::CLIENT:$id"
        val receipt = CombinedReservation(key, "verification", CombinedRunRole.VERIFIER, CombinedBudgetPool.BASELINE, CombinedResourceQuota(toolOperations = 1), null, 2000, status = CombinedReservationStatus.SETTLED)
        val saved = mapOf(key to receipt)
        org.junit.Assert.assertTrue(hasCommittedVerifierRead(saved, listOf("primary", "reader"), id, 1, 3))
        org.junit.Assert.assertFalse(hasCommittedVerifierRead(saved, listOf("primary"), id, 1, 3))
        org.junit.Assert.assertFalse(hasCommittedVerifierRead(saved, listOf("reader"), id, 3, 4))
        org.junit.Assert.assertFalse(hasCommittedVerifierRead(mapOf(key to receipt.copy(status = CombinedReservationStatus.UNKNOWN)), listOf("reader"), id, 1, 3))
    }

    @Test fun restartRestoresOriginalSourcesAndExactPrefixWithoutPromotingTheAnswerIntoEvidence() {
        val recovered = CombinedRecoverySnapshot.prepare(run, answer, "primary", platform, segments)
        assertEquals(snapshot.sources, recovered.sources)
        assertEquals(snapshot.prompt, recovered.prompt)
        assertEquals(snapshot.history, recovered.history)
        assertEquals(answer.content, recovered.committedPrefix)
        assertEquals(run.runId, recovered.resumeFromRunId)
        assertEquals("Original contribution", recovered.sources.single().content)
    }

    @Test fun declaredInventoryIsValidatedBeforeBindingOrPreparingAFrozenRecovery() {
        val valid = kotlinx.serialization.json.buildJsonObject {
            put("claim_inventory_schema", CombinedClaimInventoryWire.schema)
            put("claim_inventory", kotlinx.serialization.json.JsonArray(emptyList()))
        }.toString()
        val sealed = snapshot.copy(version = 6, snapshotId = "inventory-schema", prompt = valid).seal()
        assertEquals(valid, sealed.bindAcceptedStage().stagePrompt)
        for (invalid in listOf(valid.replace("\"version\":1", "\"version\":2"), "{\"claim_inventory_schema\":", "[$valid]")) {
            val bad = sealed.copy(prompt = invalid, inputDigest = "").seal()
            val encoded = bad.encode()
            val persisted = run.copy(synthesisSnapshot = encoded, synthesisKey = researchHash(encoded))
            val binding = assertThrows(IllegalArgumentException::class.java) { bad.bindAcceptedStage() }
            val recovery = assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(persisted, answer, "primary", platform, segments) }
            org.junit.Assert.assertTrue(binding.message.orEmpty().contains("Combined claim inventory"))
            org.junit.Assert.assertTrue(recovery.message.orEmpty().contains("Combined claim inventory"))
            assertEquals("Preserved chapter 🙂", answer.content)
        }
    }

    @Test fun corruptStaleOrIncompatibleRecoveryCannotReplaceTheSavedAnswer() {
        assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(run, answer.copy(ownershipFence = 5), "primary", platform, segments) }
        assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(run, answer, "different-primary", platform, segments) }
        assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(run, answer, "primary", platform.copy(model = "new-model"), segments) }
        assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(run.copy(synthesisSnapshot = raw + " "), answer, "primary", platform, segments) }
        assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(run, answer.copy(content = "lost prefix"), "primary", platform, segments) }
    }

    @Test fun explicitRetryOfCompletedAnswerStartsANewRevisionWithTheSameFrozenEvidence() {
        val recovered = CombinedRecoverySnapshot.prepare(run.copy(status = "COMPLETED"), answer, "primary", platform, segments)
        assertEquals("", recovered.committedPrefix)
        assertEquals(snapshot.sources, recovered.sources)
    }

    @Test fun completedLegacyQualityFailureCannotResumeAnUnfinishedRecord() {
        val report = CombinedQualityReport(answerDigest = researchHash(answer.content), finalAssessment = true, protocolComplete = true, correctionRequired = true, lengthCompliance = "UNMET")
        val retained = answer.copy(
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, combinedQuality = report),
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, combinedFailure = CombinedRecoveryFailure.fromCode("COMBINED_PARTIAL"))
            )
        )
        val failure = assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(run.copy(status = "FAILED", terminalError = "COMBINED_PARTIAL: required checks"), retained, "primary", platform, segments) }
        org.junit.Assert.assertTrue(failure.message.orEmpty().startsWith("COMBINED_REQUIREMENTS_UNMET:"))
        assertEquals(answer.content, retained.content)
        assertEquals(CombinedRecoveryCategory.INCOMPLETE_RECORD, retained.timeline.last().combinedFailure?.category)
    }

    private fun modern(request: String = source.content): CombinedInputSnapshot {
        val accepted = CombinedRequestedPolicy(settings = ConversationCombinedSettings(collectionBias = 75, effort = 25), participantUids = listOf("pinned", "primary"), requestedModels = mapOf("primary" to "test"), preferredOwnerUid = "pinned", userPrompt = request)
        val requested = accepted.copy(requestedPolicyDigest = combinedDigest(Json.encodeToString(accepted)))
        val context = CombinedExecutionContext(requested = requested, rootBudgetId = "accepted-root", role = CombinedRunRole.SYNTHESIS)
        return snapshot.copy(userMessage = source.copy(content = request), deliveryProtocol = "PASSAGES_V2", combined = context, acceptedTools = ChatMcpToolConfig(enabledToolIds = setOf("read_url"), allowAllByDefault = false, combined = context), answerContract = CombinedAnswerPolicy.from(request))
    }

    @Test fun historicalVersionFourRecoveryPreservesFrozenContractAndSnapshotBytes() {
        for (request in listOf("Full task", "Give a concise answer in at most 100 words.", "Give a detailed explanation in at most 100 words.")) {
            val current = modern(request)
            val saved = current.copy(version = 6, snapshotId = "historical-v4", revisionId = "original", answerContract = requireNotNull(current.answerContract).copy(version = 4, responseDetail = ResponseDetail.NORMAL)).seal()
            val encoded = saved.encode()
            org.junit.Assert.assertFalse(encoded.contains("\"responseDetail\""))
            val persisted = run.copy(synthesisKey = researchHash(encoded), synthesisSnapshot = encoded)
            val recovered = CombinedRecoverySnapshot.prepare(persisted, answer, "pinned", platform, segments)
            assertEquals(saved.answerContract, recovered.answerContract)
            assertEquals(saved.inputDigest, recovered.contentDigest())
            assertEquals(encoded, recovered.copy(resumeFromRunId = null).encode())
            assertEquals(encoded, persisted.synthesisSnapshot)
        }
    }

    @Test fun historicalVersionFourRecoveryStillRejectsChangedConstraints() {
        val current = modern("Give a detailed explanation in at most 100 words.")
        val changed = current.copy(version = 6, snapshotId = "changed-v4", answerContract = requireNotNull(current.answerContract).copy(version = 4, responseDetail = ResponseDetail.NORMAL, maximumWords = 101)).seal()
        val encoded = changed.encode()
        val persisted = run.copy(synthesisKey = researchHash(encoded), synthesisSnapshot = encoded)
        val failure = assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(persisted, answer, "pinned", platform, segments) }
        assertEquals("The saved answer contract changed.", failure.message)
        assertEquals(encoded, persisted.synthesisSnapshot)
        assertEquals("Preserved chapter 🙂", answer.content)
    }

    @Test fun versionFiveRecoveryKeepsDetailExactAndRejectsFuturePolicies() {
        val current = modern("Give a detailed explanation in at most 100 words.")
        val policy = requireNotNull(current.answerContract)
        assertEquals(5, policy.version)
        assertEquals(ResponseDetail.DETAILED, policy.responseDetail)
        val saved = current.copy(version = 6, snapshotId = "current-v5").seal()
        val encoded = saved.encode()
        val recovered = CombinedRecoverySnapshot.prepare(run.copy(synthesisKey = researchHash(encoded), synthesisSnapshot = encoded), answer, "pinned", platform, segments)
        assertEquals(policy, recovered.answerContract)
        for (changed in listOf(policy.copy(responseDetail = ResponseDetail.CONCISE), policy.copy(version = 6))) {
            val altered = saved.copy(inputDigest = "", answerContract = changed).seal().encode()
            val persisted = run.copy(synthesisKey = researchHash(altered), synthesisSnapshot = altered)
            val failure = assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(persisted, answer, "pinned", platform, segments) }
            assertEquals("The saved answer contract changed.", failure.message)
            assertEquals(altered, persisted.synthesisSnapshot)
        }
    }

    @Test fun modernRecoveryUsesActualFallbackOwnerAndPreservesAcceptedPolicyAndTools() {
        val saved = modern()
        val encoded = Json.encodeToString(saved)
        val recovered = CombinedRecoverySnapshot.prepare(run.copy(synthesisKey = researchHash(encoded), synthesisSnapshot = encoded), answer, "pinned", platform, segments)
        assertEquals("", recovered.committedPrefix)
        assertEquals(saved.combined, recovered.combined)
        assertEquals(saved.acceptedTools, recovered.acceptedTools)
        assertEquals(saved.sources, recovered.sources)
        assertEquals(saved.answerContract, recovered.answerContract)
    }

    @Test fun structuredReplacementStillChecksTheArchivedPrefixAndFrozenPolicyDigest() {
        val saved = modern()
        val encoded = Json.encodeToString(saved)
        val owner = run.copy(synthesisKey = researchHash(encoded), synthesisSnapshot = encoded)
        assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(owner, answer.copy(content = "Changed"), "pinned", platform, segments) }
        val changed = saved.copy(combined = saved.combined!!.copy(requested = saved.combined.requested.copy(settings = ConversationCombinedSettings(effort = 100))))
        val changedRaw = Json.encodeToString(changed)
        assertThrows(IllegalArgumentException::class.java) { CombinedRecoverySnapshot.prepare(owner.copy(synthesisSnapshot = changedRaw, synthesisKey = researchHash(changedRaw)), answer, "pinned", platform, segments) }
    }

    @Test fun legacyInventoryCanResumeWithoutInventingModernSemanticClaims() {
        val legacy = snapshot.copy(version = 3, claimInventory = CombinedClaimInventory.freeze(snapshot.sources).copy(version = 1, claims = emptyList()))
        val encoded = Json.encodeToString(legacy)
        val recovered = CombinedRecoverySnapshot.prepare(run.copy(synthesisKey = researchHash(encoded), synthesisSnapshot = encoded), answer, "primary", platform, segments)
        assertEquals(1, recovered.claimInventory!!.version)
        assertEquals(emptyList<CombinedClaimRecord>(), recovered.claimInventory.claims)
    }
}
