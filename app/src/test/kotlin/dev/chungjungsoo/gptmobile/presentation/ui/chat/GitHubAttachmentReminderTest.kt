package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAttachmentReminderTest {
    @Test fun incompleteRequestsNameAnExpectedAttachment() {
        listOf(
            "Analyze this log",
            "Please analyse these crash logs.",
            "Review the attached diagnostics bundle",
            "Check the uploaded ZIP",
            "Open this file",
            "Look at this screenshot",
            "I attached my crash report",
            "Analyze this log:",
            "Analyze this log\nFind the root cause.",
            "Check this crash report.\nWhat failed?",
            "See the logs attached",
            "The ZIP is attached"
        ).forEach { assertTrue(it, mentionsMissingGitHubAttachment(it)) }
    }

    @Test fun inlineEvidenceRepositoryFilesAndPreviousMessagesNeedNoUpload() {
        listOf(
            "Analyze this log:\njava.lang.RuntimeException: example",
            "Analyze this log: HTTP 403",
            "Analyze this log from the CI run",
            "Read this file src/main/App.kt",
            "Review this file README.md",
            "Review the attached logs in issue #4337",
            "Check this log https://example.org/job",
            "Check this log from the previous message",
            "Open the latest PR and look for the error",
            "Fix logging for attached devices",
            "Check this log\nHTTP 504",
            "Analyze this log\nIllegalStateException",
            "Inspect this log\n12:03:15 WARN retrying",
            "Check the ZIP I attached earlier",
            "Review the attached log in the previous message"
        ).forEach { assertFalse(it, mentionsMissingGitHubAttachment(it)) }
    }
}
