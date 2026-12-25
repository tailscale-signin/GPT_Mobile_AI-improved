# Follow-up issue review — 25 December 2026

These reports refer to build 153 at e4b646b. The fixes below are based on the current main revision after PR #4220. Reports contain redacted diagnostics, so the exact original prompts and upstream responses could not be replayed. The changes preserve authorization, evidence and acceptance requirements.

| Issue | Action | Verification |
| --- | --- | --- |
| #4242 | Reject noncanonical source handles before dispatch and return a scoped repository recovery call. | GitHubReplayRecoveryTest |
| #4243 | Preserve stale status and refresh only receipts mapped to required claims when the mapping is complete. Review the existing conservative fallback for incomplete mappings. | GitHubReportFreshnessTest |
| #4244 | Give an explicit inspection step for an unrecorded operation blocker; retain dependency and permission gates. | GitHubAcceptanceWorkTest |
| #4245 | Recover bounded multiline JSON search results from fenced MCP text while excluding failed or incomplete blocks. The report does not establish the upstream provider's exact response. | WebSearchResultsTest |
| #4246 | Direct unmatched CI claims to read the accepted revision and workflow attempt, without rerunning jobs to manufacture proof. | GitHubAcceptanceWorkTest |
| #4247 | Provide clause-specific mapping guidance for unmatched informational claims and retain unsupported claims as unverified. | GitHubAcceptanceWorkTest |
| #4248 | Use the same clause mapping guidance for blocked request-specific criteria, preserving recorded permission gates. | GitHubAcceptanceWorkTest |

The original reports remain evidence of the earlier build. Confirmation on the reporter's device requires installing a build containing these changes.
