package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringFilePatch
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringRunRow
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringTaskRow
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringAuthorization
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringController
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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
@Config(sdk = [34], application = android.app.Application::class)
class GitHubFixturePatchConsentTest {
    private val origin = "a".repeat(40)
    private val first = "b".repeat(40)
    private val branch = "codex-self-test/" + "d".repeat(20)
    private val context = GitHubConversationContext("account", "owner", "repo", "main", origin, "profile")
    private val task = "Test all GitHub tools\n${GitHubIntegrationTestMode.FIXTURE.marker}"
    private val authority = GitHubFixturePatchConsent.Authority(context, 7, 11, "conversation", "a".repeat(64), "b".repeat(64), GitHubRepositoryStateStore.digest(task))
    private val root = "/repos/owner/repo"
    private fun creation() = buildJsonObject {
        put("action", "branch")
        put("fixture_plan", GitHubOwnedFixtures.PLAN)
        put("branch", branch)
        put("from_branch", "main")
        put("expected_head_sha", origin)
        put("select_created_branch", false)
    }
    private fun source() = buildJsonObject {
        put("binding", "original-task")
        put("repository", "owner/repo")
        put("receipt_id", "native-source")
    }
    private fun plan() = GitHubIntegrationPreflight.fixtureApprovalPlan(task, source(), ProviderEvent.ToolCall("branch", "github_commit", creation()), null)
    private fun args(revised: Boolean = false) = buildJsonObject {
        put("branch", branch)
        put("expected_head_sha", if (revised) first else origin)
        put("message", GitHubOwnedFixtures.message(branch, revised))
        put(
            "files",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("path", GitHubOwnedFixtures.path(branch))
                        put("content", GitHubOwnedFixtures.content(branch, revised))
                        if (revised) put("expected_blob_sha", GitHubCommitReconciliation.blobSha(GitHubOwnedFixtures.content(branch, false)))
                    }
                )
            )
        )
    }
    private fun patch(revised: Boolean = false) = GitHubFixturePatchConsent.Patch(
        if (revised) "revision-task" else "creation-task",
        branch,
        if (revised) first else origin,
        if (revised) "f".repeat(64) else "e".repeat(64),
        "main",
        GitHubOwnedFixtures.message(branch, revised),
        listOf(EngineeringFilePatch(GitHubOwnedFixtures.path(branch), if (revised) GitHubOwnedFixtures.content(branch, false) else "", GitHubOwnedFixtures.content(branch, revised)))
    )
    private suspend fun own(store: GitHubRepositoryStateStore): GitHubOwnedFixtures = GitHubOwnedFixtures(store, authority.executionScope).also {
        it.prepareCreation(root, creation())
        it.register(
            root,
            creation(),
            buildJsonObject {
                put("branch", branch)
                put("head_sha", origin)
                put("created", true)
                put("receipt_verified", true)
                put("remote_state_verified", true)
            }
        )
    }
    private suspend fun approve(decisions: GitHubChatDecisions, proposed: JsonObject = plan(), option: Int = 0): JsonObject {
        GitHubFixtureApproval.resolve(decisions, proposed, context, 7, 11, "run", "conversation", request = true)
        val card = decisions.decisions.value.single()
        assertTrue(decisions.respond(card.id, 7, card.workspace, option = option).accepted)
        return requireNotNull(GitHubFixtureApproval.resolve(decisions, proposed, context, 7, 11, "run", "conversation", request = false))
    }
    private suspend fun current(grant: JsonObject?, store: GitHubRepositoryStateStore, decisions: GitHubChatDecisions, auth: GitHubFixturePatchConsent.Authority = authority, frozen: GitHubFixturePatchConsent.Patch = patch(), automatic: Boolean = false) =
        GitHubFixturePatchConsent.current(grant, store, decisions, auth, frozen, task, automatic)

    private suspend fun acknowledge(store: GitHubRepositoryStateStore, revised: Boolean = false) {
        val frozen = patch(revised)
        GitHubOwnedFixtures(store, authority.executionScope).awaitApproval(
            root,
            args(revised),
            buildJsonObject {
                put("engineering_task_id", frozen.taskId)
                put("patch_digest", frozen.patchDigest)
                put("branch", branch)
                put("expected_head_sha", frozen.expectedHeadSha)
                put("status", "AWAITING_APPROVAL")
                put("committed", false)
                put("approval_binding_sha256", GitHubApprovalBinding.dedupeKey(7, "owner/repo", branch, frozen.expectedHeadSha, frozen.patchDigest, frozen.taskId))
            }
        )
    }

    @Test fun oneDurableExplicitChoiceCoversOnlyTheTwoExactOwnedRevisionsAcrossRestart() = runBlocking {
        val directory = Files.createTempDirectory("fixture-patch-consent").toFile()
        try {
            var store = GitHubRepositoryStateStore(directory)
            var decisions = GitHubChatDecisions(store)
            assertEquals(JsonPrimitive(false), approve(decisions)["native_patch_approval_required"])
            own(store).prepareCommit(root, args())
            val initial = requireNotNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch()))
            assertFalse(current(initial, store, decisions))
            GitHubApprovalBinding.bind(store, patch().taskId, context, branch, 7, 11, expectedHeadSha = origin, patchDigest = patch().patchDigest, fixturePatchConsent = initial)
            acknowledge(store)
            store = GitHubRepositoryStateStore(directory)
            decisions = GitHubChatDecisions(store)
            assertTrue(current(GitHubApprovalBinding.fixturePatchConsent(store, patch().taskId), store, decisions))
            val owned = GitHubOwnedFixtures(store, authority.executionScope)
            owned.acceptCommit(
                root,
                args(),
                buildJsonObject {
                    put("branch", branch)
                    put("parent_sha", origin)
                    put("sha", first)
                    put("tree_sha", "c".repeat(40))
                }
            )
            assertFalse(current(initial, store, decisions))
            owned.prepareCommit(root, args(revised = true))
            val second = requireNotNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch(revised = true)))
            acknowledge(store, revised = true)
            assertTrue(current(second, store, decisions, frozen = patch(revised = true)))
            assertEquals(initial["decision_id"], second["decision_id"])
            assertEquals(JsonPrimitive("REVISE_SYNTHETIC_FILE"), second["phase"])
            assertEquals(1, decisions.decisions.value.size)
            assertEquals(JsonPrimitive(GitHubFixturePatchConsent.SOURCE), second["approval_source"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun consentAndCreationIntentCannotInventOwnershipOrAPendingPatch() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val decisions = GitHubChatDecisions(store)
        approve(decisions)
        val owned = GitHubOwnedFixtures(store, authority.executionScope)
        owned.prepareCreation(root, creation())
        assertNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch()))
        own(store)
        assertNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch()))
        owned.prepareCommit(root, args())
        assertNotNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch()))
    }

    @Test fun changedNativePatchAndAuthorityNeverReuseTheGrant() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val decisions = GitHubChatDecisions(store)
        approve(decisions)
        own(store).prepareCommit(root, args())
        val exact = patch()
        val grant = requireNotNull(GitHubFixturePatchConsent.capture(store, decisions, authority, exact))
        acknowledge(store)
        val file = exact.files.single()
        for (changed in listOf(
            exact.copy(files = listOf(file.copy(after = file.after + "extra"))),
            exact.copy(files = listOf(file.copy(before = "preexisting"))),
            exact.copy(files = listOf(file.copy(path = "docs/other.txt"))),
            exact.copy(files = listOf(file.copy(delete = true))),
            exact.copy(files = listOf(file, file.copy(path = "extra.txt"))),
            exact.copy(message = "Different commit message"),
            exact.copy(expectedHeadSha = first),
            exact.copy(branch = "main"),
            exact.copy(defaultBranch = branch),
            exact.copy(taskId = "another-native-task"),
            exact.copy(patchDigest = "f".repeat(64))
        )) {
            assertFalse(changed.toString(), current(grant, store, decisions, frozen = changed))
        }
        for (changed in listOf(
            authority.copy(chatId = 8), authority.copy(sourceMessageId = 12), authority.copy(conversationIdentity = "new-conversation"),
            authority.copy(accountScope = "c".repeat(64)), authority.copy(permissionRevision = "c".repeat(64)), authority.copy(sourceRequestDigest = "c".repeat(64)),
            authority.copy(workspace = context.copy(connectionUid = "other-account")), authority.copy(workspace = context.copy(mainProfileUid = "other-profile")),
            authority.copy(workspace = context.copy(repo = "other")), authority.copy(workspace = context.copy(commitSha = first))
        )) {
            assertFalse(changed.toString(), current(grant, store, decisions, auth = changed))
        }
    }

    @Test fun removedChoiceAndCleanupStateRevokeOnlyTheBoundSyntheticGrant() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val decisions = GitHubChatDecisions(store)
        approve(decisions)
        own(store).prepareCommit(root, args())
        val grant = requireNotNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch()))
        acknowledge(store)
        val key = "fixture:" + GitHubRepositoryStateStore.digest("$root|$branch")
        val saved = requireNotNull(store.read(authority.executionScope, key))
        store.write(authority.executionScope, key, JsonObject(saved + ("cleanup_started" to JsonPrimitive(true))))
        val corrupt = runCatching { current(grant, store, decisions) }.exceptionOrNull()
        assertTrue(corrupt?.message.orEmpty().contains("FIXTURE_OWNERSHIP_UNAVAILABLE"))
        val deleting = JsonObject(
            saved - "pending_approval" - "pending_commit" + mapOf(
                "cleanup_started" to JsonPrimitive(true),
                "status" to JsonPrimitive("DELETE_PENDING")
            )
        )
        assertEquals(GitHubFixtureLifecycle.Phase.DELETION_PENDING, GitHubFixtureLifecycle.phase(deleting))
        store.write(authority.executionScope, key, deleting)
        assertFalse(current(grant, store, decisions))
        store.write(authority.executionScope, key, saved)
        assertTrue(current(grant, store, decisions))
        decisions.deleteChat(7)
        assertFalse(current(grant, store, decisions))
    }

    @Test fun existingAutomaticPolicyIsDistinctAndCannotReplaceARealChoiceOrGrantAnotherMode() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val decisions = GitHubChatDecisions(store)
        own(store).prepareCommit(root, args())
        val grant = requireNotNull(GitHubFixturePatchConsent.captureAutomatic(store, decisions, authority, patch(), task))
        acknowledge(store)
        assertEquals(JsonPrimitive(GitHubFixturePatchConsent.AUTOMATIC_SOURCE), grant["approval_source"])
        assertFalse(grant.containsKey("decision_id"))
        assertTrue(current(grant, store, decisions, automatic = true))
        assertFalse(current(grant, store, decisions, automatic = false))
        for (mode in listOf(GitHubIntegrationTestMode.READ_ONLY, GitHubIntegrationTestMode.MUTATION, GitHubIntegrationTestMode.PROTECTED_RESOURCE)) {
            assertNull(GitHubFixturePatchConsent.captureAutomatic(store, decisions, authority, patch(), "Test all GitHub tools\n${mode.marker}"))
        }
        assertNull(GitHubFixturePatchConsent.captureAutomatic(store, decisions, authority, patch(), "Test all GitHub tools"))
        approve(decisions, option = 1)
        assertNull(GitHubFixturePatchConsent.captureAutomatic(store, decisions, authority, patch(), task))
        assertFalse(current(grant, store, decisions, automatic = true))
    }

    @Test fun legacyPlanBytesAndNativeCardsCannotAcquireANewPatchGrant() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val decisions = GitHubChatDecisions(store)
        val old = JsonObject(GitHubFixtureApproval.canonical(plan()) - "native_patch_approval")
        val legacy = JsonObject(old + ("plan_id" to JsonPrimitive("fixture_plan_" + GitHubEvidenceBook.digest(old.toString()).take(24))))
        val approved = approve(decisions, legacy)
        own(store).prepareCommit(root, args())
        val retained = requireNotNull(GitHubFixtureApproval.resolve(decisions, plan(), context, 7, 11, "new-run", "conversation", request = false))
        assertEquals(approved["plan_id"], retained["plan_id"])
        assertEquals(old, retained["plan"])
        assertEquals(JsonPrimitive(true), retained["native_patch_approval_required"])
        assertTrue(GitHubFixtureApproval.retainedPlanMatches(plan(), retained))
        assertEquals(old, GitHubFixtureApproval.preserveLegacyPlan(GitHubFixtureApproval.canonical(plan()), retained))
        assertNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch()))
        assertNull(GitHubFixturePatchConsent.captureAutomatic(store, decisions, authority, patch(), task))
        assertEquals(1, decisions.decisions.value.size)
        val changed = JsonObject(plan() + ("source_branch" to JsonPrimitive("other")))
        assertFalse(GitHubFixtureApproval.retainedPlanMatches(changed, retained))
    }

    @Test fun frozenBindingsNeverUpgradeLegacyCardsOrTransferConsentToEditedReplacements() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val decisions = GitHubChatDecisions(store)
        approve(decisions)
        own(store).prepareCommit(root, args())
        val grant = requireNotNull(GitHubFixturePatchConsent.capture(store, decisions, authority, patch()))
        GitHubApprovalBinding.bind(store, patch().taskId, context, branch, 7, 11, expectedHeadSha = origin, patchDigest = patch().patchDigest)
        GitHubApprovalBinding.bind(store, patch().taskId, context, branch, 7, 11, expectedHeadSha = origin, patchDigest = patch().patchDigest, fixturePatchConsent = grant)
        assertNull(GitHubApprovalBinding.fixturePatchConsent(store, patch().taskId))
        val newGrant = JsonObject(grant + ("engineering_task_id" to JsonPrimitive("approved-card")))
        GitHubApprovalBinding.bind(store, "approved-card", context, branch, 7, 11, expectedHeadSha = origin, patchDigest = patch().patchDigest, fixturePatchConsent = newGrant)
        GitHubApprovalBinding.bindReplacement(store, "approved-card", "edited-card", context, branch, origin, patch().patchDigest, "f".repeat(64), 7)
        assertNull(GitHubApprovalBinding.fixturePatchConsent(store, "edited-card"))
        assertEquals(newGrant, GitHubApprovalBinding.fixturePatchConsent(store, "approved-card"))
        assertTrue(GitHubApprovalBinding.isApprovalPause(GitHubFixturePatchConsent.PENDING_MESSAGE))
    }

    @Test fun pendingProjectionRequiresNativeBindingAndPreservesMixedOrMissingReviewRequirements() {
        fun receipt(id: String, source: String? = null, exact: Boolean = true) = buildJsonObject {
            put("tool", "github_write")
            put("receipt_id", id)
            put("trusted", true)
            put("success", true)
            put("binding", "original-task")
            put("repository", "owner/repo")
            put("arguments", args())
            put(
                "result",
                buildJsonObject {
                    put("status", "AWAITING_APPROVAL")
                    put("committed", false)
                    put("engineering_task_id", id)
                    put("chat_id", 7)
                    put("patch_digest", patch().patchDigest)
                    if (source != null) {
                        put("approval_source", source)
                        put("user_input_required", false)
                        if (exact) put("fixture_consent_binding_sha256", GitHubApprovalBinding.dedupeKey(7, "owner/repo", branch, origin, patch().patchDigest, id))
                    }
                }
            )
        }
        val empty = JsonArray(emptyList())
        assertTrue(GitHubPendingApproval.requiresUserInput(empty))
        assertEquals(JsonPrimitive(true), GitHubPendingApproval.failureDetails(empty)["user_input_required"])
        assertEquals(null, GitHubPendingApproval.reviewDescriptor(empty))
        for (source in GitHubFixturePatchConsent.sources) {
            val ready = GitHubPendingApproval.snapshot(mapOf("native" to receipt("native", source)))
            assertFalse(GitHubPendingApproval.requiresUserInput(ready))
            assertEquals(JsonPrimitive(false), GitHubPendingApproval.failureDetails(ready)["user_input_required"])
            assertEquals(ready, GitHubPendingApproval.failureDetails(ready)["pending_approvals"])
            assertEquals(ready.single(), GitHubPendingApproval.reviewDescriptor(ready))
            assertEquals(JsonPrimitive(source), ready.single().jsonObject["approval_source"])
            assertEquals(JsonPrimitive(GitHubFixturePatchConsent.PENDING_MESSAGE), ready.single().jsonObject["next_action"])
            assertTrue(GitHubPendingApproval.requiresUserInput(GitHubPendingApproval.snapshot(mapOf("native" to receipt("native", source, exact = false)))))
            val mixed = GitHubPendingApproval.snapshot(mapOf("native" to receipt("native", source), "manual" to receipt("manual")))
            assertTrue(GitHubPendingApproval.requiresUserInput(mixed))
            assertEquals(JsonPrimitive(true), GitHubPendingApproval.failureDetails(mixed)["user_input_required"])
            assertEquals(JsonPrimitive("manual"), GitHubPendingApproval.reviewDescriptor(mixed)?.get("engineering_task_id"))
            assertEquals(JsonPrimitive("manual"), GitHubPendingApproval.reviewDescriptor(JsonArray(mixed.reversed()))?.get("engineering_task_id"))
        }
        assertTrue(GitHubPendingApproval.requiresUserInput(JsonArray(listOf(buildJsonObject { put("user_input_required", false) }))))
    }

    @Test fun nativeRecoveryNeverFallsThroughToAutomaticPolicyForMissingDeclinedOrMismatchedGrants() = runBlocking {
        for (kind in listOf("missing", "declined", "mismatched", "revoked")) {
            val result = nativeRecovery(kind)
            assertEquals(kind, 0, result.first)
            assertEquals(kind, 0, result.second)
        }
        val approved = nativeRecovery("exact")
        assertEquals(1, approved.first)
        assertEquals(1, approved.second)
    }

    @Test fun nativeRecoveryRechecksCurrentWorkspaceWritePreferenceInsidePublicationCallback() = runBlocking {
        for (policy in listOf("READ_ONLY", "ASK_WRITES", "TRUSTED")) {
            val revoked = nativeRecovery("exact", revokeDuringExecution = true, toolPolicy = policy)
            assertEquals(policy, 1, revoked.first)
            assertEquals(policy, 0, revoked.second)
        }
    }

    @Test fun nativeRecoveryCannotApproveAfterExplicitModeRevocationUnderAnyConnectionPolicy() = runBlocking {
        for (policy in listOf("READ_ONLY", "ASK_WRITES", "TRUSTED")) {
            val revoked = nativeRecovery("exact", initiallyRevoked = true, toolPolicy = policy)
            assertEquals(policy, 0, revoked.first)
            assertEquals(policy, 0, revoked.second)
        }
    }

    /** Exercise the real worker reconciliation with mocked Android/remote service boundaries. */
    private suspend fun nativeRecovery(kind: String, revokeDuringExecution: Boolean = false, initiallyRevoked: Boolean = false, toolPolicy: String = "ASK_WRITES"): Pair<Int, Int> {
        val store = GitHubRepositoryStateStore()
        val decisions = GitHubChatDecisions(store)
        val request = "Implement the requested fix and test all GitHub tools\n${GitHubIntegrationTestMode.FIXTURE.marker}"
        val connection = ToolConnection("account", "Account", "account", "GITHUB", null, "BEARER", "credential", null, toolPolicy = toolPolicy)
        var selected = context.copy(autoApproveTools = false)
        val nativeAuthority = authority.copy(
            workspace = selected,
            permissionRevision = GitHubAuthorizationIdentity.permission(connection.authType, connection.toolPolicy, connection.approvedReadTools, connection.endpointUrl),
            sourceRequestDigest = GitHubRepositoryStateStore.digest(request)
        )
        val owned = GitHubOwnedFixtures(store, nativeAuthority.executionScope)
        own(store).prepareCommit(root, args())
        val proposed = GitHubIntegrationPreflight.fixtureApprovalPlan(request, source(), ProviderEvent.ToolCall("branch", "github_commit", creation()), null)
        if (kind != "missing") approve(decisions, proposed, option = if (kind == "declined") 1 else 0)
        val grant = GitHubFixturePatchConsent.capture(store, decisions, nativeAuthority, patch())
        if (kind in setOf("exact", "mismatched", "revoked")) assertNotNull(grant) else assertNull(grant)
        val profile = PlatformV2(name = "Selected", uid = "profile", model = "model", apiUrl = "https://example.invalid/v1")
        GitHubApprovalBinding.bind(
            store, patch().taskId, selected, branch, 7, 11, profile.model,
            GitHubApprovalBinding.profileContract(profile.compatibleType.name, profile.apiUrl, profile.providerConnectionUid, profile.reasoning),
            origin, patch().patchDigest, integrationTestMode = GitHubIntegrationTestMode.FIXTURE, fixturePatchConsent = grant
        )
        acknowledge(store)
        if (kind == "mismatched") {
            val key = "fixture:" + GitHubRepositoryStateStore.digest("$root|$branch")
            val state = requireNotNull(owned.approvalIntent(root, branch))
            store.write(nativeAuthority.executionScope, key, JsonObject(state + ("head_sha" to JsonPrimitive(first))))
        }
        val engineering = mockk<GitHubEngineeringController>()
        val settings = mockk<SettingRepository>()
        val database = mockk<ChatDatabaseV2>(relaxed = true)
        val connections = mockk<ToolConnectionRepository>()
        val auth = mockk<GitHubPublicAuthCoordinator>()
        val queue = mockk<DurablePromptQueue>()
        val features = mockk<AppFeatureSettings>()
        every { features.conversationGitHub } answers { mapOf(7 to selected) }
        every { features.conversationIdentities } returns mapOf(7 to "conversation")
        every { features.githubProfileOverrides } returns mapOf("profile" to GitHubChatProfileOverride(githubTools = true))
        every { features.githubDecisionPreferences } returns mapOf(7 to GitHubDecisionPreference("conversation", GitHubChatDecisions.workspaceKey(context), if (kind in setOf("missing", "declined")) GitHubDecisionMode.AUTO_APPROVE else GitHubDecisionMode.ASK))
        every { features.isToolPluginEnabledForProfile(any(), any()) } returns true
        coEvery { settings.getFeatureSettings() } returns features
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        coEvery { settings.providerActivationRequired(any()) } returns false
        coEvery { connections.getConnection("account") } returns connection
        coEvery { auth.accessToken(connection) } returns "test-credential"
        coEvery { auth.durableIdentity("account") } returns authority.accountScope
        coEvery { database.agentPersistenceDao().getChatRoom(7) } returns mockk {
            every { isArchived } returns false
            every { activePlatform } returns listOf("profile")
        }
        coEvery { database.agentPersistenceDao().rawRecoveryMessage(11) } returns mockk {
            every { chatId } returns 7
            every { platformType } returns null
            every { content } returns request
        }
        coEvery { database.agentRunDao().getByChatId(7) } returns listOf(
            AgentRun("run", 7, 11, 12, "profile", "provider", "model", AgentRunStatus.WAITING_FOR_APPROVAL, terminalError = GitHubFixturePatchConsent.PENDING_MESSAGE)
        )
        val nativeTask = EngineeringTaskRow(patch().taskId, "owner", "repo", branch, origin, state = "AWAITING_APPROVAL", updatedAtEpochMs = 0)
        val patchJson = JsonArray(
            patch().files.map { file ->
                buildJsonObject {
                    put("path", file.path)
                    put("before", file.before)
                    put("after", file.after)
                }
            }
        ).toString()
        assertEquals(patch().files, GitHubEngineeringAuthorization.files(patchJson))
        val frozen = EngineeringRunRow(patch().taskId, "account", patchJson, patch().patchDigest, patch().message, 0, "main", approvalRevoked = kind == "revoked")
        coEvery { engineering.task(patch().taskId) } returns nativeTask
        coEvery { engineering.run(patch().taskId) } returns frozen
        coEvery { engineering.verifiedPublication(patch().taskId) } returns null
        coEvery { engineering.approvalStatus(any(), any(), any()) } returns buildJsonObject { put("publication_may_have_started", false) }
        var approvals = 0
        var publications = 0
        coEvery { engineering.approve(any(), any(), any()) } coAnswers {
            check(requireNotNull(thirdArg<suspend () -> Boolean>()).invoke())
            approvals++
        }
        coEvery { engineering.execute(any(), any()) } coAnswers {
            val checkAuthority = secondArg<suspend () -> Boolean>()
            check(checkAuthority())
            if (revokeDuringExecution) selected = selected.copy(toolAccess = GitHubToolAccess.REVOKED)
            if (checkAuthority()) publications++
            "retained-native-operation"
        }
        val permissionAuthority = mockk<dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore.Approval>()
        val trust = mockk<dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore> {
            every { captureApproval(connection, "github", any()) } returns permissionAuthority
            every { isApprovalCurrent(permissionAuthority, connection) } returns true
            every { explicitlyRevoked(connection, "github", any()) } returns false
        }
        if (initiallyRevoked) selected = selected.copy(toolAccess = GitHubToolAccess.REVOKED)
        GitHubNativeApprovalRecovery(engineering, store, database, settings, queue, decisions, connections, auth, trust).resume(patch().taskId)
        if (kind != "exact" || initiallyRevoked) coVerify(exactly = 0) { engineering.approve(any(), any(), any()) }
        if (kind == "exact" && !initiallyRevoked) coVerify(exactly = 1) { engineering.execute(any(), any()) }
        return approvals to publications
    }
}
