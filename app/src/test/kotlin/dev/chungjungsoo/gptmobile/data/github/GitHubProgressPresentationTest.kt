package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubProgressPresentationTest {
    @Test fun repeatedHistoryHasOneStableMeaningAndNoUnverifiedSuccessClaim() {
        val a = GitHubProgressPresentation.semanticActivityKey("Reading recent changes")
        val b = GitHubProgressPresentation.semanticActivityKey("Commit history result received")
        assertEquals(a, b)
        assertEquals(a, GitHubProgressPresentation.semanticActivityKey("Commit-history data retrieved for inspection"))
        val story = GitHubPreviewSequence("Test the GitHub integration")
        val start = GitHubPreviewEvent("github_context", "commits", "", GitHubPreviewPhase.STARTED, "Reading recent changes")
        val result = start.copy(phase = GitHubPreviewPhase.RESULT)
        org.junit.Assert.assertTrue(story.offer(start)!!.contains("integration audit"))
        assertEquals("Commit-history data retrieved for inspection", story.offer(result))
        assertEquals("Rechecking recent commits for new evidence", story.offer(start))
        assertEquals(null, story.offer(result))
        assertEquals(null, story.offer(start))
        assertEquals(null, story.offer(result))
    }

    @Test fun previewComparisonUsesDisplayedTextAndNormalizedWhitespace() {
        assertEquals(GitHubProgressPresentation.lineKey("Reading the source files."), GitHubProgressPresentation.lineKey("  READING   the source files... "))
        org.junit.Assert.assertNotEquals(GitHubProgressPresentation.lineKey("Reviewing schema receipt"), GitHubProgressPresentation.lineKey("Reviewing dispatch checkpoint"))
    }

    @Test fun previewSymbolsDistinguishWebFileEditsChecksAndWaiting() {
        val examples = mapOf(
            "Searching the internet for relevant information." to GitHubProgressPresentation.PreviewKind.WEB,
            "Reading the relevant web page." to GitHubProgressPresentation.PreviewKind.WEB,
            "Examining files." to GitHubProgressPresentation.PreviewKind.INSPECT,
            "Searching for the code and files related to the task." to GitHubProgressPresentation.PreviewKind.INSPECT,
            "Reading the relevant source files." to GitHubProgressPresentation.PreviewKind.INSPECT,
            "Editing the source files." to GitHubProgressPresentation.PreviewKind.EDIT,
            "Inspecting the build and test results." to GitHubProgressPresentation.PreviewKind.CHECKS,
            "Check 2/8" to GitHubProgressPresentation.PreviewKind.CHECKS,
            "Checks: 3/8 complete" to GitHubProgressPresentation.PreviewKind.CHECKS,
            "Checking the pull request and its current review state." to GitHubProgressPresentation.PreviewKind.BRANCH,
            "Waiting for the build checks." to GitHubProgressPresentation.PreviewKind.WAIT,
            "A step needs attention." to GitHubProgressPresentation.PreviewKind.ATTENTION,
            "Reviewing the latest result." to GitHubProgressPresentation.PreviewKind.REVIEW,
            "Preparing the next repository operation." to GitHubProgressPresentation.PreviewKind.ACTIVITY,
            "" to GitHubProgressPresentation.PreviewKind.ACTIVITY,
            "Contest information." to GitHubProgressPresentation.PreviewKind.ACTIVITY
        )
        examples.forEach { (text, kind) -> assertEquals(text, kind, GitHubProgressPresentation.previewKind(text)) }
    }

    @Test fun taskIntroductionIsSpecificAndBoundedAndHidesCredentialsInAPrivateChatOnly() {
        val introduction = GitHubProgressPresentation.introduction("status")
        org.junit.Assert.assertTrue(introduction.contains("repository status") && introduction.contains("pull requests"))
        val request = "Fix login ghp_" + "12345678901234567890\nDo not expose this hidden second line"
        assertEquals("Fix login ghp_" + "12345678901234567890", GitHubProgressPresentation.taskLabel(request))
        assertEquals("Read password: example", GitHubProgressPresentation.preview("Read password: example"))
        assertEquals("Fix login [redacted]", GitHubProgressPresentation.preview("Fix login ghs_" + "12345678901234567890"))
        org.junit.Assert.assertFalse(GitHubProgressPresentation.preview("Used Bearer example-token-value", privateChat = true).contains("example-token-value"))
        val task = dev.chungjungsoo.gptmobile.data.privacy.inPrivateConversation { GitHubProgressPresentation.taskLabel(request) }
        org.junit.Assert.assertTrue(task.contains("Fix login"))
        org.junit.Assert.assertFalse(task.contains("ghp_") || task.contains("hidden second line"))
        org.junit.Assert.assertTrue(GitHubProgressPresentation.taskLabel("a".repeat(500)).length <= 120)
    }

    @Test fun openingUsesTheQuestionInsideTheWorkspaceEnvelope() {
        val task = "Explain why the build preview failed"
        val envelope = "GitHub workspace: example/project\nBranch: topic/review\n\n$task"
        assertEquals(task, GitHubProgressPresentation.taskLabel(envelope))
        assertEquals(GitHubProgressPresentation.introduction(task), GitHubProgressPresentation.introduction(envelope))
    }

    @Test fun differentPromptsProduceDifferentConciseOpeningsWithoutStatusScaffolding() {
        val summaries = GitHubProgressPresentation.introduction(
            "Exaine repo summaries, the updates are repetitive and should be shorter."
        )
        val audio = GitHubProgressPresentation.introduction("Fix microphone capture failure in voice chat")
        assertEquals("repo summaries", GitHubProgressPresentation.taskFocus("Exaine repo summaries, the updates are repetitive."))
        org.junit.Assert.assertTrue(summaries.contains("summaries") && summaries.contains("same wording repeats"))
        org.junit.Assert.assertTrue(audio.contains("microphone capture") && audio.contains("voice chat"))
        org.junit.Assert.assertFalse(summaries.contains("Next,") || summaries.contains("Repository findings"))
        org.junit.Assert.assertFalse(audio.contains("Next,") || audio.contains("Repository findings"))
        org.junit.Assert.assertTrue(summaries.length < 240 && audio.length < 240)
    }

    @Test fun diagnosticRequestsNeverBecomeClippedSubjectsInsideAnotherSentence() {
        val analysis = "Do a very deep analysis Of this current interaction with GitHub and see what can be improved compared to the latest PR branch"
        val runs = "Show recent workflow runs"
        val reviewed = GitHubProgressPresentation.introduction(analysis)
        val listed = GitHubProgressPresentation.introduction(runs)
        assertFalse(reviewed.contains("work through") || reviewed.contains("Do a very deep"))
        assertFalse(listed.contains("work through") || listed.contains("Show recent"))
        assertTrue(listed.contains("workflow runs"))
        assertNotEquals(reviewed, listed)
        assertTrue(reviewed.length < 240 && listed.length < 240)
    }

    @Test fun longUnknownRequestsAndSummarySubjectsCannotLeakIntoTheOpening() {
        val unknown = "UNRECOGNIZED_REQUEST_TEXT ".repeat(100)
        val summary = "Summarize how UNRECOGNIZED_REQUEST_TEXT ".repeat(100)
        listOf(unknown, summary).forEach { task ->
            val text = GitHubProgressPresentation.introduction(task)
            assertFalse(text.contains("UNRECOGNIZED_REQUEST_TEXT"))
            assertTrue(text.length < 240)
        }
    }

    @Test fun inspectionOpeningsDoNotPromiseWritesEvenWhenTheSubjectMentionsRepairs() {
        listOf(
            "Explain how the microphone capture repair works; do not modify anything.",
            "Review the summary redesign without changing files.",
            "Show PR #2651 before any merge or release.",
            "Design a repair for issue #42; do not implement it yet."
        ).forEach { request ->
            val text = GitHubProgressPresentation.introduction(request)
            assertFalse(text, Regex("""(?i)\b(?:make the change|apply|write|implement|merge it|publish it)\b""").containsMatchIn(text))
        }
        assertTrue(GitHubProgressPresentation.introduction("Show PR #2651").contains("PR #2651"))
        assertTrue(GitHubProgressPresentation.introduction("Inspect issue #42").contains("issue #42"))
    }

    @Test fun onlyTheExactLegacyOpeningCanBeReprojected() {
        val old = "I’ll work through Show recent workflow runs in the current branch and check the result against what you requested."
        assertTrue(GitHubProgressPresentation.isLegacyIntroduction(old))
        assertTrue(GitHubProgressPresentation.isLegacyIntroduction(old.replace("I’ll", "I'll")))
        assertFalse(GitHubProgressPresentation.isLegacyIntroduction(old + " The build failed."))
        assertFalse(GitHubProgressPresentation.isLegacyIntroduction("I’ll work through the failed build logs next."))
        assertFalse(GitHubProgressPresentation.isLegacyIntroduction(GitHubProgressPresentation.introduction("Show recent workflow runs")))
    }

    @Test fun knownMechanicalLoopsShareRowsWithoutMergingTargetsOrFindings() {
        val pairs = listOf(
            "Resolving exact review comparison revisions" to "Checking which revisions to compare",
            "Inspecting PR changes · PR #2651" to "Pull request inspection result received · PR #2651",
            "Inspecting repository information" to "Repository operation result received"
        )
        pairs.forEach { (start, result) ->
            val key = GitHubProgressPresentation.semanticActivityKey(start)
            assertTrue(key != null)
            assertEquals(key, GitHubProgressPresentation.semanticActivityKey(result))
            assertEquals(key, GitHubProgressPresentation.semanticActivityKey(GitHubProgressPresentation.legacyNarrative(result)))
        }
        assertEquals("Pull request details are ready to review · PR #2651", GitHubProgressPresentation.legacyNarrative(pairs[1].second))
        val first = "Repository operation result received · src/Reader.kt"
        assertNotEquals(GitHubProgressPresentation.semanticActivityKey(first), GitHubProgressPresentation.semanticActivityKey(first.replace("Reader.kt", "reader.kt")))
        assertNotEquals(GitHubProgressPresentation.semanticActivityKey(pairs[1].second), GitHubProgressPresentation.semanticActivityKey(pairs[1].second.replace("2651", "2652")))
        listOf(
            "Pull request inspection needs attention · PR #2651",
            "Pull request inspection result received; merge is blocked · PR #2651",
            "Repository operation result received with 2 failures",
            "Resolving exact review comparison revisions failed",
            "PR #2651 is open.",
            "PR #2651 is merged.",
            "Tracing recent commits relevant to the requested tests revealed a failure"
        ).forEach { text ->
            assertNull(text, GitHubProgressPresentation.semanticActivityKey(text))
            assertEquals(text, GitHubProgressPresentation.legacyNarrative(text))
        }
    }

    @Test fun typedReadPreviewsNameTheirPurposeAndSuppressRepeatedReceiptLabels() {
        val actions = listOf(
            Triple("github_pr", "get", "PR #2651"),
            Triple("github_pr", "context", "PR #2651"),
            Triple("github_issue", "get", "Issue #42"),
            Triple("github_ci", "runs", "branch main"),
            Triple("github_ci", "run", "Run 123"),
            Triple("github_watch_checks", "artifacts", "Run 123"),
            Triple("github_context", "repository", "owner/project")
        )
        actions.forEach { (family, action, target) ->
            val sequence = GitHubPreviewSequence("Review the current work")
            val start = GitHubPreviewEvent(family, action, target, GitHubPreviewPhase.STARTED, "old result received")
            val result = start.copy(phase = GitHubPreviewPhase.RESULT)
            listOf(sequence.offer(start), sequence.offer(result)).forEach { text ->
                assertTrue(text.orEmpty().contains(target))
                assertFalse(text.orEmpty().contains("result received"))
                assertFalse(Regex("""(?i)\b(?:passed|fixed|merged|published|complete)\b""").containsMatchIn(text.orEmpty()))
            }
            assertNull(sequence.offer(start))
            assertNull(sequence.offer(result))
            assertTrue(sequence.offer(result.copy(target = "$target changed")) != null)
        }
    }

    @Test fun previewIdentityPreservesCaseSensitiveSourceTargetsAndMutationFallbacks() {
        val sequence = GitHubPreviewSequence("Inspect source")
        val upper = GitHubPreviewEvent("github_read", "", "src/Reader.kt", GitHubPreviewPhase.RESULT, "unused")
        assertTrue(sequence.offer(upper) != null)
        assertTrue(sequence.offer(upper.copy(target = "src/reader.kt")) != null)
        assertNull(sequence.offer(upper))
        listOf("github_pr" to "merge", "github_ci" to "dispatch", "github_issue" to "close").forEach { (family, action) ->
            val fallback = "Change response needs verification"
            assertEquals(fallback, sequence.offer(GitHubPreviewEvent(family, action, "", GitHubPreviewPhase.RESULT, fallback)))
        }
    }

    @Test fun previewHidesInternalExecutionVocabulary() {
        assertEquals("Validating tool definition recorded result before request", GitHubProgressPresentation.preview("Validating schema receipt before dispatch"))
        assertEquals("Reviewing the source files.", GitHubProgressPresentation.preview("Reviewing the source files."))
        assertEquals("", GitHubProgressPresentation.preview("  "))
    }

    @Test fun heartbeatShowsCurrentActivityWithoutRepeatingItsTaskOrElapsedTime() {
        assertEquals("Checking workflows", GitHubProgressPresentation.activity("Implement the requested change\nChecking workflows · 47s elapsed\nVerified the branch"))
    }

    @Test fun statusPrefixAndInlineClockAreRemovedWithoutChangingMeaningfulStatusText() {
        assertEquals("Indexing", GitHubProgressPresentation.activity("Status: Indexing · 00:04:12"))
        assertEquals("Reading files", GitHubProgressPresentation.activity("Status\nReading files"))
        assertEquals("Checking commit status", GitHubProgressPresentation.activity("Checking commit status"))
    }

    @Test fun longAndEmptyActivitiesHaveOneStableAccessibleLabel() {
        assertEquals("Reading files", GitHubProgressPresentation.activity("  Reading   files... \nAnother milestone"))
        assertEquals("Preparing the requested repository checks", GitHubProgressPresentation.activity("Status"))
        assertEquals("Preparing the requested repository checks", GitHubProgressPresentation.activity("\n  "))
    }

    @Test fun detailedPreviewsPreserveRealSourcePathsAndQuotedIdentifiers() {
        listOf(
            "Reading gateway/github_client.py and docs/schema.json.",
            "Inspecting tool_config.yaml, receipt.txt and dispatch-worker.kt.",
            "Comparing `schema` with `github_read` in the implementation.",
            "Opening C:\\source\\github_client.py."
        ).forEach { assertEquals(it, GitHubProgressPresentation.preview(it)) }
        assertEquals("Reviewing read before request", GitHubProgressPresentation.preview("Reviewing github_read before dispatch"))
    }

    @Test fun onlyExactApplicationStagingLinesAreTransient() {
        listOf("Putting the response together.", "  PREPARING   the requested repository checks... ", "Locating the relevant repository evidence").forEach {
            org.junit.Assert.assertTrue(it, GitHubProgressPresentation.isTransientActivity(it))
        }
        listOf("Waiting for your approval", "Checks: 47/70 verified", "The source read failed", "Putting the response together after reading Reader.kt", "The model is preparing the requested repository checks.").forEach {
            org.junit.Assert.assertFalse(it, GitHubProgressPresentation.isTransientActivity(it))
        }
    }
}
