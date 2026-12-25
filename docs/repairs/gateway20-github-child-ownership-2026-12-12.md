# Captured GitHub child ownership and remaining native management

## Source and implemented change

Repository: `tailscale-signin/GPT_Mobile_AI-improved`; PR #2651. This follow-up uses the integrated `318c0d536` source, including the remote `20c3e1400` discussion reply and package version implementation. The existing `workspace_github_surface.py` remains the production owner. An independently prepared duplicate child-read draft was retained locally and was not integrated.

The current read contract accepts exact node IDs only from an original retained `discussion_comments` or `packages` page. Its parent capture, original page cursor, selected repository, source revision, actor, credential, permission revision, task and admitted policy remain bound to the operation. Continuations retain their exact query and observed opaque cursor through the existing encrypted artifact store and SQLite checkpoint transaction.

This follow-up closes three gaps in that owner:

- Cached child pages now revalidate the original captured parent and query its current repository/discussion identity before delivery. The fixed identity query omits the child collection. A transferred parent, changed discussion, inaccessible node or missing original capture prevents cached delivery.
- Package version results include `package { id }` and must identify the captured package. Reply results retain their verified `replyTo` association. Neither operation can retain a row belonging to a different parent.
- Reading the private parent artifact is followed by another execution-lease, account-credential and original-scope check before the global-node query. Owner turnover or credential rotation during artifact readback stops dispatch. The existing final delivery fence still checks ownership after reading the child artifact.

Provider responses are projected before entering receipts. Package README bodies and unsupported fields remain outside retained records. GraphQL documents are fixed in source; node identities and cursors are variables. No mutation operation or credential grant is added.

## Model-facing use

The normal `github_surface` capability discovery and workspace guidance describe the required parent operation. For a first-page comment returned by `discussion_comments` under capture `comments`, a reply capture uses:

```json
{
  "action": "github_surface",
  "head_sha": "the existing accepted source SHA",
  "operation": "discussion_replies",
  "capture_id": "replies",
  "parent_capture_id": "comments",
  "comment_id": "the exact captured comment node ID"
}
```

For a parent found on a later page, include the original `parent_page_cursor` that was used to request that parent page. For package versions, use `operation: package_versions`, the original `packages` capture and its exact `package_id`. Follow each child's returned `next_cursor` with unchanged parent arguments. A complete capture describes observed pagination; it does not establish an atomic GitHub snapshot or acceptance-test success.

## Validation

`test_gateway_github_children`, `test_gateway_github_surface` and `test_gateway_workspace_discovery` passed **45 tests** against the integrated base plus this change. The new regressions exercise the real workspace dispatcher, HTTP account checks and response projection, encrypted artifact store, and durable checkpoint/reopen owner. The requests transport supplies deterministic provider responses; these tests do not claim live GitHub qualification.

The added cases verify cached package transfer, cached discussion changes and denied visibility, removal of an original parent capture, wrong or absent package associations, credential/lease turnover during parent artifact materialization, a parent selected on its second page, and interrupted child-page continuation without cursor advancement. Existing cases continue to cover unauthorized node selection, unknown cursors, workflow capability negotiation, pagination totals, duplicate rows, output bounds and private error-body exclusion.

## Architecture status and native management still to implement

AK01 and AK03 keep the upstream implementation identification **within their stated read scope**: project/item discovery and discussion/comment/reply inspection. This follow-up does not claim project or discussion mutation support. AK05 remains partial because authorized package/version management requires its own mutation owner. Read access, source guidance, repository push permission and a retained observation do not authorize a new mutation.

The following existing native paths are the integration boundary for a future management implementation. Paths are relative to `app/src/main/kotlin/dev/chungjungsoo/gptmobile/`.

| Existing path | Required integration |
| --- | --- |
| `data/github/GitHubWorkspaceClient.kt` | Register typed read/write actions and dispatch through the current selected account, repository and durable conversation/task owner. Use live preflight reads and the existing journaled HTTP/GraphQL mutation path. |
| `data/github/GitHubIssueManagement.kt` | Follow its exact field guards, unchanged credential callback, live target verification and retained-request handling as the established implementation pattern. Its issue/milestone authority does not extend to unrelated resources. |
| `data/github/GitHubExecutionJournal.kt` | Retain an exact mutation identity before sending it, preserve uncertain outcomes, and reconcile the original request without sending a second mutation. |
| `data/agent/tool/GitHubOperationTool.kt` | Expose named operation facades and bounded action schemas, with mutation fields explicitly separated from read selectors. |
| `data/agent/tool/GitHubOperationArguments.kt` | Require observed repository/project/discussion/package identities and operation-specific expected state before dispatch. |
| `data/agent/GitHubActionSchema.kt` | Keep action projections and compact schemas within the original authorized contract. |
| `data/permissions/GitHubAuthorizationBoundary.kt` | Classify new reads and writes explicitly, including any elevated operation requirements. |
| `data/permissions/ToolApprovalManager.kt` | Bind each new write to the original trust generation, selected connection, accepted scope and exact action/payload approval. Repository auto-approval must not imply authority over organization-wide projects or unrelated packages. |
| `data/agent/tool/GitHubTool.kt` | Add accurate operation-specific permission diagnostics. The existing default `Contents: write` diagnosis is insufficient for project, discussion or package management. |
| `data/agent/tool/GitHubResultViews.kt` | Preserve bounded result views and exact operation/reconciliation identities without converting a retained read into write authority. |

Concrete remaining permission and state contracts:

- **Projects:** Bind the observed project owner and project ID, selected repository's actual association, item/content identity, and exact field/value change. User-owned and organization-owned projects need distinct authority checks. GitHub documents `read:project` for classic-token queries and `project` for queries plus mutations; its App example requires organization Projects access, not merely repository project access. Some mutations also require repository permissions. See [Using the API to manage Projects](https://docs.github.com/en/issues/planning-and-tracking-with-projects/automating-your-project/using-the-api-to-manage-projects) and [Automating Projects using Actions](https://docs.github.com/en/issues/planning-and-tracking-with-projects/automating-your-project/automating-projects-using-actions).
- **Discussions:** Bind repository, discussion, optional reply target, action and exact expected content/state. Creation, reply, edit, answer selection and deletion need individually classified operations with current actor capability checks. The provider distinguishes the Discussions permission from Contents and Issues permissions; the selected credential must actually support the requested action. See the [Discussions GraphQL reference](https://docs.github.com/en/graphql/reference/discussions) and [GitHub App permission fields](https://docs.github.com/en/rest/apps/apps).
- **Packages:** Bind package owner/type/name and version identity, current repository association, accepted delete/restore/publish scope, and the original request's reconciliation state. A missing response must not trigger repeat deletion or publication. Classic-token metadata reads require `read:packages`; deletion requires `read:packages` plus `delete:packages`, and restore requires `read:packages` plus `write:packages`. Registry, package ownership/admin authority and endpoint-specific token support also matter. Implement those endpoint rules for the selected credential instead of assuming any installation token is sufficient. See [REST package endpoints](https://docs.github.com/en/rest/packages/packages) and [Package permissions](https://docs.github.com/en/packages/learn-github-packages/about-permissions-for-github-packages).

The host inspection action remains a fixed read-only surface. Future native management must complete these existing approval, credential, journal and result-view integrations before it advertises mutable operations. No generic GraphQL mutation input or unbounded remote execution fallback is introduced by this work.
