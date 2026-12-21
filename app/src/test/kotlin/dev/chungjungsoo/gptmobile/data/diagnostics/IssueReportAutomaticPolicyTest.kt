package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueReportAutomaticPolicyTest {
    private val approved = IssueReportRoute(
        IssueReportRoute.Kind.GITHUB,
        connectionUid = "connection",
        accountId = "42",
        accountLogin = "author"
    )

    @Test fun onlyTheApprovedAvailableDestinationCanReceiveAutomaticReports() {
        assertTrue(IssueReportAutomaticPolicy.allowed(true, false, approved, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, null, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, approved, emptyList()))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, approved, listOf(approved.copy(accountId = "43"))))
        val invalid = approved.copy(accountId = null)
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, invalid, listOf(invalid)))
    }

    @Test fun debugAndNonPrivateSessionAreRequired() {
        assertFalse(IssueReportAutomaticPolicy.allowed(false, false, approved, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, true, approved, listOf(approved)))
    }
}
