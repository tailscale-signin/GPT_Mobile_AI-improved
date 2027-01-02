package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubProgrammerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubWorkflowRecordsTest {
    @Test fun dashboardFollowsRunChangesWithinTheSameChatAndIgnoresOtherChats() {
        val first = AgentRun("first", 42, 7, 8, "profile", "provider", "model", createdAt = 1L)
        val next = first.copy(runId = "next", createdAt = 2L)
        val foreign = first.copy(chatId = 43, runId = "foreign", createdAt = 3L)
        val message = MessageV2(chatId = 42, content = "Review", platformType = null, currentRunId = first.runId)
        val state = GitHubProgrammerState(chatId = 42, messages = listOf(message), runs = listOf(next, foreign, first))
        assertEquals(first, currentWorkflowRun(state))
        assertEquals(next, currentWorkflowRun(state.copy(messages = listOf(message.copy(currentRunId = next.runId)))))
        assertEquals(next, currentWorkflowRun(state.copy(messages = emptyList())))
        assertNull(currentWorkflowRun(state.copy(runs = listOf(foreign))))
        assertNull(currentWorkflowRun(state.copy(chatId = null)))
    }

    @Test fun longRunsRetainOneAcceptedTargetAndCurrentVerification() {
        val contract = row("bound:task_contract", 1)
        val current = row("bound:verification_current_run", 3)
        val records = (1..100).map { row("bound:ev_$it", 100L + it) } + listOf(
            contract,
            current,
            row("bound:verification_journal", 500),
            row("foreign:verification_current_run", 800),
            row("foreign:task_contract", 900).copy(runId = "other-run"),
            row("foreign:task_contract", 1_000).copy(chatId = 14),
            row("foreign:task_contract", 1_100).copy(kind = "unrelated")
        )
        assertEquals(GitHubWorkflowRecords(current, contract), GitHubWorkflowRecords.select(records, 13, "run"))
    }

    @Test fun aNewAcceptedContractCannotInheritAnOlderBindingsProof() {
        val newest = row("new:task_contract", 3)
        val records = listOf(row("old:task_contract", 1), row("old:task_source_binding", 5), row("old:verification_current_run", 6), newest)
        val selected = GitHubWorkflowRecords.select(records, 13, "run")
        assertEquals(newest, selected.contract)
        assertNull(selected.verification)
    }

    @Test fun legacyVerificationRemainsReadableWithoutInventingAnAcceptedTarget() {
        val legacy = row("old:verification_1", 1)
        assertEquals(GitHubWorkflowRecords(legacy, null), GitHubWorkflowRecords.select(listOf(legacy), 13, "run"))
        assertEquals(GitHubWorkflowRecords(null, null), GitHubWorkflowRecords.select(listOf(legacy), 13, "missing"))
    }

    @Test fun resumedRunUsesOnlyTheContractNamedByItsOwnVerificationPrefix() {
        val accepted = row("bound:task_contract", 1).copy(runId = "original-run")
        val proof = row("bound:verification_current_run", 5)
        val unrelated = row("other:task_contract", 100).copy(runId = "other-run")
        assertEquals(GitHubWorkflowRecords(proof, accepted), GitHubWorkflowRecords.select(listOf(accepted, proof, unrelated), 13, "run"))
        assertNull(GitHubWorkflowRecords.select(listOf(accepted, proof.copy(chatId = 14), unrelated), 13, "run").contract)
    }

    private fun row(suffix: String, updatedAt: Long) = WorkspaceRecord("github-evidence:$suffix", "github_evidence", "Saved evidence", "{}", 13, "run", updatedAt)
}
