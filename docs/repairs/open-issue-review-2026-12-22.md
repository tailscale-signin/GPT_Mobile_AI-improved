# Open issue review — 2026-12-22

Reviewed the 25 open debug reports on PR #2651's working branch. The reports
refer to older installed revisions. The table records the action or existing
mitigation reviewed for each report. Closing a report records that action;
it does not establish that a handset has received or verified the fix.

| Issues | Action and remaining boundary |
| --- | --- |
| #4176, #4179 | Narrow HTTP 401 suppression to the affected URL in ReadUrlTool. Add a same-origin public-page regression. HTTP 403 origin protection remains. An authenticated page still requires authorization. |
| #4177, #4168 | Review bounded read transport recovery and page timeout handling. ReadUrlTool records timeouts and permits independent sources; GitHubTransportWait retains transport recovery state. DNS and upstream availability remain external. |
| #4178, #4169 | Review the active-revision and PR prerequisite fixes in fa4243fe and f069e8c6. GitHubVerifiedSession refreshes changed PR context and GitHubSelfTestWorkflowJobs schedules the PR read before CI. Live revision checks remain required. |
| #4180, #4172, #4170 | Review the grouped GitHub failure reports against the revision-bound reads, transport recovery and pagination boundaries. Preserve partial results and incomplete pagination evidence. |
| #4175, #4167 | Review effective policy and merge readback in fa4243fe, including status evidence and prerequisite scheduling. Missing check or review observations remain unverified. |
| #4174, #4162, #4163, #4161, #4160, #4159, #4158, #4157 | Review search attempt windows, evidence contracts and independent-source recovery in 61dbef8f and 1a68bb8c. Preview evidence is distinguished from a successful page read. Upstream challenges can still prevent retrieval. |
| #4171 | Review saved-view identity checks and bounded source restoration in GitHubReplayRecovery. Unissued cursors remain rejected and only witnessed immutable reads may be restored. |
| #4173 | Review GitHubReplayRecovery and GitHubVerifiedSession's retained evidence and publication handling. Missing matching claims cannot establish completion. |
| #4166, #4165, #4164, #4156 | Review context admission, continuation and dispatch-policy protections in GitHubVerifiedSession and the request-capacity owners. Preserve accepted work while requiring a valid current policy and usable output capacity. |
| #4158, #4163, #4166 | Batched reports include GitHub evidence failures as well as search failures. Apply the corresponding revision-bound and retrieval actions above. |

The HTTP regression is covered by ReadUrlCrawlerPolicyTest. Android execution
requires the hosted Android qualification gate. No physical-device, live-provider
or successful release verification is implied by this review.
