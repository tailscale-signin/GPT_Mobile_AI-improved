package dev.chungjungsoo.gptmobile.data.research

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResearchTaskStoreTest {
    @Test fun newerExecutionOrLegacyTaskIsParkedWithoutRewritingSourceOrResuming() = kotlinx.coroutines.runBlocking {
        for (kind in listOf("execution", "task")) {
            val dir = Files.createTempDirectory("research-future-schema-$kind").toFile()
            try {
                val original = ResearchTaskStore(dir)
                val accepted = original.accept(task(), true)
                val evidence = ResearchSnapshot(accepted.taskText, sources = listOf(ResearchSource("S1", "https://example.org/study", "Study", "Read", "Retained evidence before app upgrade.")))
                original.checkpoint(accepted, "run", "public", 0, evidence, true)
                val path = java.io.File(dir, researchHash("$kind:${accepted.rootWorkId}") + ".$kind")
                path.writeText(path.readText().replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2"))
                if (kind == "task") java.io.File(dir, researchHash("execution:${accepted.rootWorkId}") + ".execution").delete()
                val kept = dir.listFiles().orEmpty().filter { it.extension in setOf("execution", "task", "evidence", "manifest", "checkpoint") }.associate { it.name to researchHash(it.readText()) }
                val store = ResearchTaskStore(dir)
                assertTrue(runCatching { store.execution(accepted.rootWorkId, true) }.exceptionOrNull() is ResearchSchemaIncompatible)
                assertTrue(runCatching { store.resumeAttempt(accepted.rootWorkId, "retry", true) }.exceptionOrNull() is ResearchSchemaIncompatible)
                assertTrue(store.executions.value.isEmpty())
                val problem = store.recoveryProblems.value.values.first { it.kind == kind }
                assertEquals("RESEARCH_SCHEMA_UPGRADE_REQUIRED", problem.code)
                assertEquals(2, problem.observedSchemaVersion)
                assertEquals(1, problem.supportedSchemaVersion)
                assertEquals(kept, kept.keys.associateWith { researchHash(java.io.File(dir, it).readText()) })
                if (kind == "task") assertFalse(java.io.File(dir, researchHash("execution:${accepted.rootWorkId}") + ".execution").exists())
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test fun narrowedPlanSurvivesRestartWithoutRewritingOriginalEvidence() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("research-narrowed-plan").toFile()
        try {
            val store = ResearchTaskStore(dir)
            val accepted = store.accept(task(), true)
            val plan = ResearchPlanContract(listOf(ResearchQuestion("Q1", "First objective"), ResearchQuestion("Q2", "Second objective")), emptyList())
            store.plan(accepted.rootWorkId, plan.json().toString(), true)
            val snapshot = ResearchSnapshot(accepted.taskText, questionPlan = plan.questions, questions = plan.questions.map { it.text }, sources = listOf(ResearchSource("S1", "https://example.org/study", "Study", "Read", "Retained source evidence.")))
            store.checkpoint(accepted, "run", "public", 0, snapshot, true)
            val active = requireNotNull(store.execution(accepted.rootWorkId, true)).attempt
            store.transition(accepted.rootWorkId, active.attemptId, active.generation, ResearchAttemptState.CANCELLED, true)
            val retainedFiles = dir.listFiles().orEmpty().filter { it.extension in setOf("evidence", "plan", "manifest", "execution") }.associate { it.name to researchHash(it.readText()) }
            val review = requireNotNull(store.questionPlanReview(accepted.rootWorkId, true))
            store.narrowQuestionPlan(review, setOf("Q2"), true)
            val restarted = ResearchTaskStore(dir)
            assertEquals(listOf("Q2"), restarted.questionPlanReview(accepted.rootWorkId, true)?.plan?.questions?.map { it.id })
            assertEquals(1, restarted.questionPlanReview(accepted.rootWorkId, true)?.revision)
            assertEquals(retainedFiles, retainedFiles.keys.associateWith { researchHash(java.io.File(dir, it).readText()) })
            restarted.clearChat(accepted.chatId)
            assertTrue(dir.listFiles().orEmpty().none { it.extension == "plan-selection" })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun progressTimestampDoesNotDuplicateEvidenceButWorkCountersSurviveRestart() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("research-timestamp").toFile()
        try {
            val store = ResearchTaskStore(dir)
            val accepted = store.accept(task(), true)
            val snapshot = ResearchSnapshot(accepted.taskText, sources = listOf(ResearchSource("S1", "https://example.org/study", "Study", "Read", "Retained evidence")), updatedAt = 10)
            repeat(20) { store.checkpoint(accepted, "run", "public", 0, snapshot.copy(updatedAt = 10L + it), true) }
            assertEquals(1, store.manifest(accepted.rootWorkId, true)!!.revisions.size)
            assertEquals(1, dir.listFiles().orEmpty().count { it.extension == "evidence" })
            store.checkpoint(accepted, "run", "public", 0, snapshot.copy(attempts = 2, updatedAt = 50), true)
            val restored = ResearchTaskStore(dir).retainedEvidence(accepted.rootWorkId, setOf("public"), true).single().snapshot
            assertEquals(2, restored.attempts)
            assertEquals(snapshot.sources, restored.sources)
            assertEquals(50L, restored.updatedAt)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun recoveryProjectionAfterRestartKeepsArchiveScopeAndSourceVersionsIntact() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("research-recovery-scope").toFile()
        try {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val context = object : android.content.ContextWrapper(app) {
                override fun getFilesDir() = dir
            }
            val sessions = ResearchSessionStore(context)
            val accepted = sessions.acceptTask(1, "1:10", 10, "Compare first and second objectives", listOf("a"), "a", "settings", "authority", true)
            val plan = ResearchPlanContract(listOf(ResearchQuestion("Q1", "First objective"), ResearchQuestion("Q2", "Second objective")), emptyList())
            val journal = sessions.journal("run", 1, true, accepted.rootWorkId, authority = "public", ownerScope = "a")
            journal.publicQuestionPlan(accepted.taskText, plan)
            val source = ResearchSource("S1", "https://example.org/study", "Second objective", "Read", "Retained second objective source evidence.", versionId = "original-version")
            journal.save(journal.bindTask(ResearchSnapshot(accepted.taskText, questionPlan = plan.questions, questions = plan.questions.map { it.text }, sources = listOf(source))))
            val active = requireNotNull(sessions.execution(accepted.rootWorkId)).attempt
            sessions.updateExecution(accepted.rootWorkId, active, ResearchAttemptState.FAILED_DELIVERY, runId = "run")
            sessions.narrowQuestionPlan(requireNotNull(sessions.questionPlanReview(accepted.rootWorkId)), setOf("Q2"))
            val restarted = ResearchSessionStore(context)
            val original = restarted.exportTurn(accepted.chatId, setOf(accepted.rootWorkId), setOf("public")).single().snapshot
            val recovered = restarted.recoveryTurn(accepted.chatId, setOf(accepted.rootWorkId), setOf("public")).single().snapshot
            assertEquals(plan.questions, original.questionPlan)
            assertEquals(0, original.questionScopeRevision)
            assertEquals(listOf("Q2"), recovered.questionPlan.map { it.id })
            assertEquals(1, recovered.questionScopeRevision)
            assertEquals(original.sources, recovered.sources)
            assertEquals("original-version", recovered.sources.single().versionId)
            assertEquals(original, restarted.exportChat(accepted.chatId).single().snapshot)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun task(chat: Int = 1) = AcceptedResearchTask(taskId = researchHash("task:$chat:10"), rootWorkId = "$chat:10", chatId = chat, originatingUserMessageId = 10, taskText = "Compare the original evidence", intent = "REQUIRED", participantUids = listOf("a", "b"), primaryUid = "a", settingsRevision = "settings", sourceAuthorityRevision = "grants", acceptedAt = 100)

    @Test fun corpusAndDeliveryRetainAcceptedTaskLineageAndRejectDifferentTasks() = kotlinx.coroutines.runBlocking {
        val original = ResearchSnapshot("Compare evidence", taskId = "task-one", rootWorkId = "1:10", originatingUserMessageId = 10, taskChatId = 1)
        val restored = requireNotNull(ResearchSnapshot.parse(original.json()))
        val packet = ResearchCorpus.freeze(restored).json()
        assertEquals("task-one", packet.text("taskId"))
        assertEquals("1:10", packet.text("rootWorkId"))
        assertEquals(10, packet.number("originatingUserMessageId"))
        assertTrue(runCatching { ResearchCorpus.freezeAll(listOf(original, original.copy(taskId = "another-task"))) }.isFailure)
    }

    @Test fun journalBindsInternalStageTextToOriginalAcceptedRequest() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("accepted-journal").toFile()
        try {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val context = object : android.content.ContextWrapper(app) {
                override fun getFilesDir() = dir
            }
            val sessions = ResearchSessionStore(context)
            val accepted = sessions.acceptTask(1, "1:10", 10, "Compare the original evidence", listOf("a"), "a", "settings", "authority", true)
            val journal = sessions.journal("run", 1, true, "1:10")
            val bound = journal.bindTask(ResearchSnapshot("Internal condensed stage instruction"))
            assertEquals(accepted.taskText, bound.task)
            assertEquals(accepted.taskId, bound.taskId)
            journal.save(bound)
            assertEquals(accepted.taskId, journal.load()?.taskId)
            assertTrue(runCatching { journal.bindTask(bound.copy(taskId = "another-task")) }.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun examinationPartialOutputCanResumeOnlyForItsAcceptedTaskAndStage() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("examination-partial").toFile()
        try {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val context = object : android.content.ContextWrapper(app) {
                override fun getFilesDir() = dir
            }
            val sessions = ResearchSessionStore(context)
            val journal = sessions.journal("examination:job", 1, true, "1:10", authority = "public", shareEnabled = false)
            val partial = "{\"schemaVersion\":1,\"passages\":["
            val checkpoint = requireNotNull(journal.retainPartial("research-appraisal", "examiner", partial))

            assertEquals(partial, sessions.loadPartial("1:10", checkpoint, 1, "public", "research-appraisal", "examiner", "examination:job"))
            assertNull(sessions.loadPartial("1:10", checkpoint, 2, "public", "research-appraisal", "examiner", "examination:job"))
            assertNull(sessions.loadPartial("1:10", checkpoint, 1, "private", "research-appraisal", "examiner", "examination:job"))
            assertNull(sessions.loadPartial("1:10", checkpoint, 1, "public", "research-review", "examiner", "examination:job"))
            assertNull(sessions.loadPartial("1:10", checkpoint, 1, "public", "research-appraisal", "another-profile", "examination:job"))
            assertNull(sessions.loadPartial("1:10", checkpoint, 1, "public", "research-appraisal", "examiner", "examination:other-job"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun acceptedTaskAndRecoveryAreImmutableAcrossRestart() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("accepted-research").toFile()
        try {
            val first = ResearchTaskStore(dir)
            first.accept(task(), true)
            val second = ResearchTaskStore(dir)
            assertEquals(task(), second.accept(task().copy(acceptedAt = 200, settingsRevision = "later settings"), true))
            assertTrue(runCatching { second.accept(task().copy(taskText = "Hi"), true) }.isFailure)
            val request = ResearchResumeRequest("tap", task().taskId, "1:10", "checkpoint", "RETRY_FAILED_STAGE", "a", "evidence", "settings", 200)
            second.resume(request, true)
            assertEquals(request, second.resume(request.copy(requestedAt = 300, checkpointId = "newer display"), true))
            assertTrue(runCatching { second.resume(request.copy(destinationProfileUid = "unaccepted"), true) }.isFailure)
            assertEquals("RESEARCH_RECOVERY_ACTION_CHANGED", runCatching { second.resume(request.copy(policyRevision = "revoked permissions"), true) }.exceptionOrNull()?.message)
            assertEquals("RESEARCH_RECOVERY_ACTION_CHANGED", runCatching { second.resume(request.copy(requestedStage = "RETRY_WRITING"), true) }.exceptionOrNull()?.message)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun changedRecoveryReportsExactDifferencesAndKeepsTheOriginalActionAcrossRestart() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("research-recovery-differences").toFile()
        try {
            val first = ResearchTaskStore(dir)
            val accepted = first.accept(task(), true)
            val original = ResearchResumeRequest("tap", accepted.taskId, accepted.rootWorkId, "checkpoint", "RETRY_FAILED_STAGE", "a", "evidence", "settings", 200)
            first.resume(original, true)
            val requested = original.copy(requestedStage = "RETRY_WRITING", policyRevision = "private revoked permissions", checkpointId = "newer checkpoint", evidenceRevision = "newer evidence")
            val failure = runCatching { ResearchTaskStore(dir).resume(requested, true) }.exceptionOrNull() as dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure
            assertEquals("RESEARCH_RECOVERY_ACTION_CHANGED", failure.code)
            val event = failure.event()
            val details = requireNotNull(event.failureDetails)
            assertEquals(kotlinx.serialization.json.JsonArray(listOf("REQUESTED_STAGE", "POLICY_REVISION", "CHECKPOINT_ID", "EVIDENCE_REVISION").map { kotlinx.serialization.json.JsonPrimitive(it) }), details[ResearchRecoveryEvidence.CHANGED_FIELDS])
            assertEquals(kotlinx.serialization.json.JsonPrimitive("REVIEW_SAVED_RECOVERY"), details["next_action"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["dispatched"])
            assertFalse(event.message.contains("private revoked permissions"))
            // Newer available evidence alone never retargets an idempotent accepted action.
            assertEquals(original, ResearchTaskStore(dir).resume(original.copy(checkpointId = "newer checkpoint", evidenceRevision = "newer evidence", requestedAt = 300), true))
            // A new explicit action gets its own record after settings were reviewed.
            val next = requested.copy(actionId = "new-reviewed-tap")
            assertEquals(next, ResearchTaskStore(dir).resume(next, true))
            assertEquals(original, ResearchTaskStore(dir).resume(original, true))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun temporaryTasksNeverWriteAndDeletingOneChatPreservesTheOther() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("accepted-research").toFile()
        try {
            val store = ResearchTaskStore(dir)
            store.accept(task(), false)
            store.accept(task(2), false)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
            store.clearChat(1)
            assertNull(store.accepted("1:10", false))
            assertNotNull(store.accepted("2:10", false))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun legacyActionMigratesOnlyWithAnExactCurrentLegacyPolicyAndPreservesItsEvidence() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("legacy-research-policy").toFile()
        try {
            val legacy = researchHash("complete unchanged settings and chat configuration")
            val chat = kotlinx.serialization.json.Json.parseToJsonElement("""{"github":{"owner":"owner","repo":"repo","ref":"main","observedAtMillis":10}}""") as kotlinx.serialization.json.JsonObject
            val semantic = ResearchResumePolicy.revision("configured-permissions", chat)
            val first = ResearchTaskStore(dir)
            first.accept(task(), true)
            val old = ResearchResumeRequest("tap", task().taskId, "1:10", "accepted-checkpoint", "RETRY_FAILED_STAGE", "a", "accepted-evidence", legacy, 200)
            first.resume(old, true)
            val reopened = ResearchTaskStore(dir)
            val requested = old.copy(policyRevision = semantic, checkpointId = "newer display", evidenceRevision = "newer display", requestedAt = 300)
            assertEquals("RESEARCH_RECOVERY_ACTION_CHANGED", runCatching { reopened.resume(requested, true, "changed-permissions") }.exceptionOrNull()?.message)
            assertEquals("RESEARCH_RECOVERY_ACTION_CHANGED", runCatching { reopened.resume(requested.copy(requestedStage = "RETRY_WRITING"), true, legacy) }.exceptionOrNull()?.message)
            val migrated = reopened.resume(requested, true, legacy)
            assertEquals(old.copy(policyRevision = semantic), migrated)
            val observed = kotlinx.serialization.json.Json.parseToJsonElement("""{"github":{"owner":"owner","repo":"repo","ref":"main","observedAtMillis":20}}""") as kotlinx.serialization.json.JsonObject
            assertEquals(migrated, ResearchTaskStore(dir).resume(requested.copy(policyRevision = ResearchResumePolicy.revision("configured-permissions", observed)), true, "observation-updated-legacy"))
            assertEquals("RESEARCH_RECOVERY_ACTION_CHANGED", runCatching { reopened.resume(requested.copy(policyRevision = ResearchResumePolicy.revision("revoked-permissions", observed)), true, legacy) }.exceptionOrNull()?.message)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun checkpointCannotAdoptAnotherTaskAndRetainsExactEvidenceDependencies() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("accepted-research").toFile()
        try {
            val store = ResearchTaskStore(dir)
            val accepted = store.accept(task(), true)
            val source = ResearchSource("S1", "https://example.org", "Trial", "Read", "Methods and results retain exact evidence.", versionId = "revision", providerReceipts = listOf("physical-1"))
            store.checkpoint(accepted, "run", "private-owner", 2, ResearchSnapshot(accepted.taskText, sources = listOf(source)), true)
            val checkpoint = requireNotNull(dir.listFiles()?.singleOrNull { it.extension == "checkpoint" })
            val body = kotlinx.serialization.json.Json.decodeFromString<ResearchTaskCheckpoint>(checkpoint.readText())
            assertEquals("private-owner", body.dependencies.single().authority)
            assertEquals(researchHash(source.passage), body.dependencies.single().bodyHash)
            assertFalse(body.dependencies.single().publicCapture)
            assertTrue(runCatching { store.checkpoint(accepted, "run", "private-owner", 2, ResearchSnapshot("Hi"), true) }.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }
}
