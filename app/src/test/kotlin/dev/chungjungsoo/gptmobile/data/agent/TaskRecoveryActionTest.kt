package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskRecoveryActionTest {
    @Test fun fixEverythingPreservesTheAcceptedRootRestrictionsAndBudget() {
        val original = "Implement the parser repair. Do not publish, merge, delete files or modify src/Locked.kt. Budget: at most 12 tool calls."
        val history = mutableListOf(user(1, original))
        for ((index, control) in listOf("Fix everything", "Please fix all remaining", "fix all remaining requirements").withIndex()) {
            history += user(index + 2, control)
            val recovered = requireNotNull(resolveTaskRecovery(history))
            assertEquals(1, recovered.sourceMessageId)
            assertEquals(original, recovered.originalRequest)
            assertFalse(recovered.renewsToolBudget)
            assertFalse(recovered.retryUndispatchedBudgetFailures)
            assertEquals(original, dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.resolved(control, original))
        }
        val review = "Review parser behavior. Do not modify source."
        assertEquals(review, dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.resolved("Fix everything", review))
    }

    @Test fun quotedPastedNegatedAndExtendedFixEverythingCannotBecomeAControl() {
        for (text in listOf("\"fix everything\"", "> fix everything", "```\nfix everything\n```", "Do not fix everything", "The report says fix everything", "Fix everything\n97 requirements passed", "Fix everything and publish", "Fix all remaining\nBudget: 300 calls")) {
            assertNull(text, TaskRecoveryAction.fromText(text))
            assertNull(text, resolveTaskRecovery(listOf(user(1, "Implement the accepted repair."), user(2, text))))
        }
        assertNull(resolveTaskRecovery(listOf(user(1, "Fix everything"))))
    }

    private fun user(id: Int, text: String) = MessageV2(id = id, chatId = 1, content = text, platformType = null)

    @Test fun acceptedQueueFollowUpsKeepImmutableRecoveryIdentityAndRemainInContext() {
        val original = "Test all GitHub tools"
        val followUp = "Compare the interaction with the latest PR"
        val second = "Report the remaining work"
        val accepted = dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask(
            taskId = dev.chungjungsoo.gptmobile.data.research.researchHash("task:1:4"),
            rootWorkId = "1:4",
            chatId = 1,
            originatingUserMessageId = 4,
            taskText = original,
            intent = "REQUIRED",
            participantUids = listOf("profile"),
            primaryUid = "profile",
            settingsRevision = "settings",
            sourceAuthorityRevision = "authority",
            acceptedAt = 1
        )
        val suffix = "\n\nFollow-up from user:\n$followUp\n\nFollow-up from user:\n$second"
        val source = user(4, original + suffix)
        val descriptor = TaskResumeDescriptor("1:4", 4, "resume", TaskRecoveryAction.RETRY_FAILED_STAGE, allowUndispatchedBudgetRetry = true)
        val recovery = requireNotNull(resolveTaskRecovery(listOf(source), descriptor))
        for (consumed in listOf(listOf(followUp, second), listOf(original, followUp, second))) {
            val rebound = requireNotNull(recovery.bindAcceptedTask(source, accepted, consumed))
            assertEquals(original, rebound.originalRequest)
            assertEquals(suffix, rebound.acceptedFollowUpSuffix)
            assertEquals(recovery.action, rebound.action)
            assertEquals(recovery.sourceMessageId, rebound.sourceMessageId)
            assertTrue(rebound.retryUndispatchedBudgetFailures)
            assertFalse(rebound.renewsToolBudget)
        }
        assertNull(recovery.bindAcceptedTask(source, accepted, emptyList()))
        assertNull(recovery.bindAcceptedTask(source, accepted, listOf(second, followUp)))
        assertNull(recovery.bindAcceptedTask(source, accepted, listOf(followUp)))
        assertNull(recovery.bindAcceptedTask(source, accepted.copy(chatId = 2), listOf(followUp, second)))
        assertNull(recovery.bindAcceptedTask(source, accepted.copy(originatingUserMessageId = 5), listOf(followUp, second)))
        assertNull(recovery.bindAcceptedTask(source, accepted.copy(rootWorkId = "1:5"), listOf(followUp, second)))
        assertNull(recovery.bindAcceptedTask(source, accepted.copy(taskText = "Another task"), listOf(followUp, second)))
        val unchanged = user(4, original)
        val exact = requireNotNull(resolveTaskRecovery(listOf(unchanged), descriptor))
        assertEquals(exact, exact.bindAcceptedTask(unchanged, accepted, emptyList()))
    }

    @Test fun shortOperationalFollowUpsRetainRootAcrossRestartWithoutRenewingBudget() {
        val task = "Test all authorized GitHub integration tools.\nBudget: at most 256 tool calls and 60 minutes."
        val commands = listOf("do the remaining work", "finalize", "show the full report", "proceed", "finish the remaining work")
        val history = mutableListOf(user(1, task))
        for ((index, command) in commands.withIndex()) {
            history += user(index + 2, command)
            val resolved = requireNotNull(resolveTaskRecovery(history))
            assertEquals(1, resolved.sourceMessageId)
            assertEquals(task, resolved.originalRequest)
            assertFalse(resolved.renewsToolBudget)
            assertFalse(resolved.retryUndispatchedBudgetFailures)
        }
        assertNull(resolveTaskRecovery(history + user(10, "Explain the water cycle") + user(11, "do the remaining work")))
        assertNull(resolveTaskRecovery(listOf(user(1, "show the full report"))))
    }

    @Test fun completionWordingResumesTheSavedContractWithoutDroppingAdditionalInstructions() {
        val task = "Inspect and repair the GitHub project. Preserve all existing branches; do not merge."
        val commands = listOf("Please continue and fully finish.", "Continue and complete the saved task please!", "Continue all remaining requirements")
        val history = mutableListOf(user(1, task))
        for ((index, command) in commands.withIndex()) {
            history += user(index + 2, command)
            val recovered = requireNotNull(resolveTaskRecovery(history))
            assertEquals(1, recovered.sourceMessageId)
            assertEquals(task, recovered.originalRequest)
            assertFalse(recovered.renewsToolBudget)
            assertFalse(recovered.retryUndispatchedBudgetFailures)
        }
        val ordinary = user(20, "Compare three durable building materials with sources. At most two searches.")
        assertEquals(ordinary.content, resolveTaskRecovery(listOf(ordinary, user(21, commands.first())))?.originalRequest)
        for (instruction in listOf(
            "Continue and fully finish, then delete the branch",
            "Continue and fully finish:\nDo not publish or merge",
            "Continue\nBudget: at most 3 calls",
            "Continue and merge"
        )) {
            val revised = history + user(10, instruction)
            assertNull(resolveTaskRecovery(revised))
            val continued = requireNotNull(resolveTaskRecovery(revised + user(11, "Continue")))
            assertEquals(10, continued.sourceMessageId)
            assertEquals(instruction, continued.originalRequest)
        }
    }

    @Test fun remainingWorkReportsAndAppendedConstraintsRemainSubstantiveTurns() {
        val original = user(1, "Inspect and repair the GitHub project; preserve all branches.")
        for (instruction in listOf(
            "Continue all remaining requirements:\nDo not publish or merge.",
            "Continue all development:\nUse another repository.",
            "Continue all missing implementation:\nArchitecture implementation: 40.5%",
            "Continue all remaining requirements: include another feature"
        )) {
            assertFalse(dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.remainingWork(instruction))
            assertFalse(dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.continuation(instruction))
            assertNull(TaskRecoveryAction.fromText(instruction))
            val revised = listOf(original, user(2, instruction))
            assertNull(resolveTaskRecovery(revised))
            val resumed = requireNotNull(resolveTaskRecovery(revised + user(3, "Continue")))
            assertEquals(2, resumed.sourceMessageId)
            assertEquals(instruction, resumed.originalRequest)
        }
    }

    @Test fun savedLookupReportsAndDiagnosticsUseTheOriginalMessageOnlyInTheSameWorkspace() {
        val header = "GitHub workspace: teams/app\nBranch: main\n\n"
        for (task in listOf("Summarize PR #42", "List open issues")) {
            val source = user(4, header + task)
            for (control in listOf("Show the full report", "Why did the previous response stop?", "Retry writing")) {
                val history = listOf(source, user(6, header + control))
                val recovered = requireNotNull(resolveTaskRecovery(history))
                assertEquals("1:4", rootWorkId(history, "new-run"))
                assertEquals(source.content, recovered.originalRequest)
                assertFalse(recovered.renewsToolBudget)
                assertFalse(recovered.retryUndispatchedBudgetFailures)
                assertNull(resolveTaskRecovery(history + user(8, header.replace("main", "Main") + control)))
                assertNull(resolveTaskRecovery(history + user(8, header.replace("teams/app", "other/app") + control)))
                assertNull(resolveTaskRecovery(listOf(source, user(8, header + control).copy(chatId = 2))))
            }
            assertNull(resolveTaskRecovery(listOf(source, user(5, header + "Explain the water cycle"), user(6, header + "Show the full report"))))
            assertNull(resolveTaskRecovery(listOf(source, user(6, header + "Close issue #42"))))
            assertNull(resolveTaskRecovery(listOf(source, user(6, header + "fix it"))))
        }
    }

    @Test fun rawLookupReportsRequireTheSourceMessagesSavedRepositoryConnectionAndProfile() {
        val selected = dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext("account", "teams", "app", "main", "a".repeat(40), "profile")
        val messages = listOf(user(3, "List open issues"), user(6, "Show the full report"))
        fun recover(saved: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext?) = resolveTaskRecovery(messages) { source, latest ->
            assertEquals(3, source.id)
            dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.sharesLookupWorkspace(source.content, latest.content, selected, saved)
        }
        assertEquals(3, recover(selected.copy(commitSha = "b".repeat(40)))?.sourceMessageId)
        assertNull(resolveTaskRecovery(messages))
        assertNull(resolveTaskRecovery(listOf(user(3, "List pull requests"), user(6, "Show the full report"))))
        assertNull(recover(null))
        assertNull(recover(selected.copy(repo = "other")))
        assertNull(recover(selected.copy(ref = "Main")))
        assertNull(recover(selected.copy(connectionUid = "other-account")))
        assertNull(recover(selected.copy(mainProfileUid = "other-profile")))
    }

    @Test fun approvedCommitAndFailureQuestionsRetainTheOriginalTaskAcrossRestart() {
        val task = user(1, "Test all authorized GitHub integration tools")
        val commit = user(3, "GitHub workspace: o/r\nBranch: test-branch\n\nCommit ${"a".repeat(40)} was approved and published. Continue from the saved task using this exact commit. Subscribe with github_watch_checks when CI is pending; do not repeat the commit.")
        val messages = listOf(task, user(2, "why are you failing?"), commit)
        assertEquals(1, resolveTaskRecovery(messages)!!.sourceMessageId)
        assertEquals("1:1", rootWorkId(messages + user(4, "GitHub workspace: o/r\nBranch: test-branch\n\ncontinue"), "unused"))
        assertEquals(task.content, resolveTaskRecovery(messages)!!.originalRequest)
        assertFalse(resolveTaskRecovery(messages)!!.renewsToolBudget)
    }

    @Test fun equivalentIntegrationRequestsAndDiagnosticsKeepOriginalTask() {
        val original = user(1, "Test all GitHub tools")
        val messages = listOf(original, user(2, "continue"), user(3, "Why did the previous response stop?"), user(4, "test all"), user(5, "Why did the previous response stop?"), user(6, "continue"))
        assertEquals(1, resolveTaskRecovery(messages)!!.sourceMessageId)
        assertEquals("1:1", rootWorkId(messages, "unused"))
        assertFalse(resolveTaskRecovery(messages)!!.renewsToolBudget)
        assertEquals(8, resolveTaskRecovery(messages + user(7, "Inspect this file") + user(8, "Test all GitHub tools") + user(9, "continue"))!!.sourceMessageId)
    }

    @Test fun textualContinuationCannotCrossExplicitRepositoryOrBranchBoundaries() {
        fun workspace(branch: String, text: String, repository: String = "teams/app") =
            "GitHub workspace: $repository\nBranch: $branch\n\n$text"

        val original = user(1, workspace("main", "Test all authorized GitHub tools"))
        for (command in listOf("Continue", "Retry failed stage", "finish the remaining work", "Show the full report")) {
            assertEquals(1, resolveTaskRecovery(listOf(original, user(2, workspace("main", command))))?.sourceMessageId)
            assertNull(resolveTaskRecovery(listOf(original, user(2, workspace("release", command)))))
            assertNull(resolveTaskRecovery(listOf(original, user(2, workspace("main", command, "other/app")))))
        }

        val switched = user(2, workspace("release", "Test all authorized GitHub tools"))
        assertNull(resolveTaskRecovery(listOf(original, switched)))
        assertEquals("1:2", rootWorkId(listOf(original, switched), "new-task"))
        val continued = listOf(original, switched, user(3, workspace("release", "Continue")))
        assertEquals(2, resolveTaskRecovery(continued)?.sourceMessageId)
        assertNull(resolveTaskRecovery(listOf(original, user(2, workspace("release", "primary-only")), user(3, workspace("main", "Continue")))))
    }

    @Test fun rawContinuationChecksPersistedWorkspaceAndKeepsTheAcceptedTaskRoot() {
        val scope = dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext("account", "teams", "app", "main", "a".repeat(40), "profile")
        val task = user(1, "Test all authorized GitHub tools")
        val retry = user(2, "Continue")
        fun recover(selected: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext?, history: List<MessageV2> = listOf(task, retry), saved: Map<Int, dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext> = mapOf(1 to scope)): ResolvedTaskRecovery? =
            resolveTaskRecovery(
                history,
                hasWorkspaceConflict = { prior, target ->
                    val original = saved[prior.id]
                    val destination = if (target.id == history.last().id) selected else saved[target.id]
                    if (target.id == history.last().id || destination != null) {
                        dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.conflictsWithSelectedWorkspace(prior.content, target.content, destination, original)
                    } else {
                        false
                    }
                }
            ) { prior, latest ->
                dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.sharesLookupWorkspace(prior.content, latest.content, selected, saved[prior.id])
            }

        assertEquals(1, recover(scope.copy(commitSha = "b".repeat(40)))?.sourceMessageId)
        assertEquals(1, recover(scope, saved = emptyMap())?.sourceMessageId)
        assertNull(recover(null))
        assertNull(recover(scope.copy(repo = "other")))
        assertNull(recover(scope.copy(ref = "release")))
        assertNull(recover(scope.copy(connectionUid = "other-account")))
        assertNull(recover(scope.copy(mainProfileUid = "other-profile")))

        val newer = user(3, task.content)
        val newScope = scope.copy(ref = "release")
        val observed = mapOf(1 to scope, 3 to newScope)
        assertNull(recover(newScope, listOf(task, newer), observed))
        assertEquals(3, recover(newScope, listOf(task, newer, user(4, "Continue")), observed)?.sourceMessageId)
        assertNull(recover(scope, listOf(task, user(2, "primary-only"), user(4, "Continue")), mapOf(1 to scope, 2 to newScope)))
    }

    @Test fun compoundFailureQuestionCreatesAnIndependentEngineeringTask() {
        val original = user(1, "Review PR #42")
        val reconstruction = user(2, "Why did the previous response stop? Then reconstruct the GitHub intelligence system.")
        assertNull(resolveTaskRecovery(listOf(original, reconstruction)))
        assertEquals("1:2", rootWorkId(listOf(original, reconstruction), "new-task"))
        val resumed = requireNotNull(resolveTaskRecovery(listOf(original, reconstruction, user(3, "Continue"))))
        assertEquals(2, resumed.sourceMessageId)
        assertEquals(reconstruction.content, resumed.originalRequest)
    }

    @Test fun changedIntegrationScopeBecomesTheAuthoritativeTaskAcrossFurtherControls() {
        val original = user(1, "Test all GitHub tools and create disposable fixtures. Budget: 60 minutes.")
        val restricted = user(2, "Test all GitHub tools, read-only; do not create fixtures. Budget: 5 minutes.")
        assertNull(resolveTaskRecovery(listOf(original, restricted)))
        assertEquals("1:2", rootWorkId(listOf(original, restricted), "unused"))
        val resumed = requireNotNull(resolveTaskRecovery(listOf(original, restricted, user(3, "proceed"))))
        assertEquals(2, resumed.sourceMessageId)
        assertEquals(restricted.content, resumed.originalRequest)
        assertFalse(resumed.renewsToolBudget)
    }

    @Test fun onlyExplicitRetryDescriptorsCanReopenUndispatchedBudgetFailures() {
        val messages = listOf(user(1, "Inspect the repository"))
        val automatic = TaskResumeDescriptor("1:1", 1, "provider-resume:fixture", TaskRecoveryAction.RETRY_FAILED_STAGE)
        assertFalse(resolveTaskRecovery(messages, automatic)!!.retryUndispatchedBudgetFailures)
        assertFalse(resolveTaskRecovery(messages, automatic)!!.renewsToolBudget)
        assertTrue(resolveTaskRecovery(messages, automatic.copy(allowNewToolBudget = true))!!.renewsToolBudget)
        val explicit = automatic.copy(generationId = "user-retry", allowUndispatchedBudgetRetry = true)
        val encoded = kotlinx.serialization.json.Json.encodeToString(TaskResumeDescriptor.serializer(), explicit)
        val restored = kotlinx.serialization.json.Json.decodeFromString(TaskResumeDescriptor.serializer(), encoded)
        assertTrue(resolveTaskRecovery(messages, restored)!!.retryUndispatchedBudgetFailures)
        assertFalse(resolveTaskRecovery(messages, restored)!!.renewsToolBudget)
        for (action in TaskRecoveryAction.entries.filter { it != TaskRecoveryAction.RETRY_FAILED_STAGE }) {
            assertFalse(resolveTaskRecovery(messages, restored.copy(action = action))!!.retryUndispatchedBudgetFailures)
            assertFalse(resolveTaskRecovery(messages, restored.copy(action = action))!!.renewsToolBudget)
        }
        val legacy = """{"rootWorkId":"1:1","sourceMessageId":1,"generationId":"old","action":"RETRY_FAILED_STAGE"}"""
        val legacyRecovery = resolveTaskRecovery(messages, kotlinx.serialization.json.Json.decodeFromString<TaskResumeDescriptor>(legacy))!!
        assertFalse(legacyRecovery.retryUndispatchedBudgetFailures)
        assertFalse(legacyRecovery.renewsToolBudget)
    }

    @Test fun serializedRecoveryRequiresAnIndependentToolAllowanceGrantAndWritingNeverRenews() {
        val messages = listOf(user(1, "Inspect the repository with at most two tool calls"))
        val executionActions = setOf(TaskRecoveryAction.CONTINUE_RUN, TaskRecoveryAction.RETRY_FAILED_STAGE, TaskRecoveryAction.CONTINUE_PRIMARY_ONLY)
        for (action in TaskRecoveryAction.entries) {
            val ordinary = TaskResumeDescriptor("1:1", 1, "manual-${action.name}", action, allowUndispatchedBudgetRetry = true)
            val ordinaryJson = kotlinx.serialization.json.Json.encodeToString(TaskResumeDescriptor.serializer(), ordinary)
            assertFalse("$action must omit the ungranted tool allowance", ordinaryJson.contains("allowNewToolBudget"))
            val restoredOrdinary = kotlinx.serialization.json.Json.decodeFromString(TaskResumeDescriptor.serializer(), ordinaryJson)
            assertFalse("$action must not renew tools without an independent grant", resolveTaskRecovery(messages, restoredOrdinary)!!.renewsToolBudget)

            val grantJson = kotlinx.serialization.json.Json.encodeToString(TaskResumeDescriptor.serializer(), ordinary.copy(allowNewToolBudget = true))
            val restoredGrant = kotlinx.serialization.json.Json.decodeFromString(TaskResumeDescriptor.serializer(), grantJson)
            val grantedRecovery = requireNotNull(resolveTaskRecovery(messages, restoredGrant))
            assertEquals("$action: only execution actions may use a serialized tool allowance grant", action in executionActions, grantedRecovery.renewsToolBudget)
            assertEquals("$action: only failed-stage retry may reopen undispatched budget failures", action == TaskRecoveryAction.RETRY_FAILED_STAGE, grantedRecovery.retryUndispatchedBudgetFailures)
        }
    }

    @Test fun textRetryCommandsReopenBudgetRefusalsButContinueCommandsDoNot() {
        val original = user(1, "Inspect the repository")
        for (command in listOf("test again", "retest", "retry", "Retry full", "retry failed stage", "try again")) {
            val recovery = resolveTaskRecovery(listOf(original, user(2, command)))!!
            assertTrue(recovery.retryUndispatchedBudgetFailures)
            assertFalse(recovery.renewsToolBudget)
        }
        for (command in listOf("continue", "resume", "proceed", "retry writing", "proceed primary-only")) {
            val recovery = resolveTaskRecovery(listOf(original, user(2, command)))!!
            assertFalse(recovery.retryUndispatchedBudgetFailures)
            assertFalse(recovery.renewsToolBudget)
        }
    }

    @Test fun `persisted recovery chains retain objective and primary only mode`() {
        val task = "Write 3,000 words of French history in chronological order, with sources."
        val saved = listOf(user(1, task), user(3, "Retry full"), user(5, "Proceed primary-only"), user(7, "Continue!"))
        val recovery = requireNotNull(resolveTaskRecovery(saved))
        assertEquals(task, recovery.originalRequest)
        assertEquals(1, recovery.sourceMessageId)
        assertEquals(TaskRecoveryAction.CONTINUE_RUN, recovery.action)
        assertTrue(recovery.primaryOnly)
        assertFalse(recovery.renewsToolBudget)
        assertTrue(recovery.prompt().contains(task))
        assertTrue(recovery.prompt().contains("Do not search for the recovery command"))
    }

    @Test fun `a new objective ends the earlier primary only override`() {
        val recovery = requireNotNull(resolveTaskRecovery(listOf(user(1, "French history"), user(3, "primary-only"), user(5, "Explain eclipses"), user(7, "retry"))))
        assertEquals("Explain eclipses", recovery.originalRequest)
        assertFalse(recovery.primaryOnly)
    }

    @Test fun `ordinary requests containing control words remain new tasks`() {
        assertNull(TaskRecoveryAction.fromText("Explain primary research and elections"))
        assertNull(TaskRecoveryAction.fromText("Continue the story in a different style"))
        assertNull(resolveTaskRecovery(listOf(user(1, "Continue"))))
    }

    @Test fun rootIdentitySurvivesControlMessagesButNeverCrossesChatsOrNewTasks() {
        val initial = user(1, "Compare durable materials")
        val continued = listOf(initial, user(3, "Continue"), user(5, "Retry failed stage"))
        assertEquals("1:1", rootWorkId(continued, "new-generation"))
        assertEquals("1:7", rootWorkId(continued + user(7, initial.content), "new-task"))
        assertEquals("2:9", rootWorkId(continued + user(9, "Continue").copy(chatId = 2), "different-chat"))
    }

    @Test fun explicitRetryDescriptorPreservesOriginalObjectiveAndRejectsOtherChatOrGuessedRoot() {
        val original = user(1, "Compare fixture materials")
        val descriptor = TaskResumeDescriptor("1:1", 1, "new-generation", TaskRecoveryAction.RETRY_FAILED_STAGE)
        assertEquals(original.content, resolveTaskRecovery(listOf(original), descriptor)!!.originalRequest)
        assertNull(resolveTaskRecovery(listOf(original.copy(chatId = 2)), descriptor))
        assertNull(resolveTaskRecovery(listOf(original), descriptor.copy(rootWorkId = "1:other")))
        val encoded = kotlinx.serialization.json.Json.encodeToString(TaskResumeDescriptor.serializer(), descriptor)
        assertEquals(descriptor, kotlinx.serialization.json.Json.decodeFromString(TaskResumeDescriptor.serializer(), encoded))
    }
}
