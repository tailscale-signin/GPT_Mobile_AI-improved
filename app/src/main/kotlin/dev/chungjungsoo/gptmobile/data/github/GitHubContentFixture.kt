package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Receipt-driven fixture recipes; transport ownership is independently enforced by GitHubOwnedFixtures. */
internal object GitHubContentFixture {
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    private fun arguments(receipt: JsonObject) = receipt["arguments"] as? JsonObject
    private fun root(receipt: JsonObject): JsonObject? = (receipt["result"] as? JsonObject)?.let { it["data"] as? JsonObject ?: it }
    private fun eligible(receipt: JsonObject) = receipt["trusted"] == JsonPrimitive(true) && receipt["verification_eligible"] != JsonPrimitive(false)
    private fun successful(receipt: JsonObject) = eligible(receipt) && receipt["success"] == JsonPrimitive(true)
    private fun String.sha() = matches(Regex("[a-f0-9]{40}"))
    private data class Recipe(val tool: String, val arguments: JsonObject)

    fun isCreation(receipt: JsonObject): Boolean = receipt.text("tool").githubOperationFamily() == "github_commit" && arguments(receipt)?.text("action") == "branch" && arguments(receipt)?.text("fixture_plan") == GitHubOwnedFixtures.PLAN

    private fun cleanup(branch: String, origin: String, head: String) = Recipe(
        "github_commit",
        buildJsonObject {
            put("action", "delete_fixture_branch")
            put("branch", branch)
            put("origin_head_sha", origin)
            put("expected_head_sha", head)
        }
    )

    private fun creation(branch: String, source: String, sha: String, resources: List<String> = emptyList(), workflow: JsonObject? = null) = Recipe(
        "github_commit",
        buildJsonObject {
            put("action", "branch")
            put("branch", branch)
            put("from_branch", source)
            put("expected_head_sha", sha)
            put("select_created_branch", false)
            put("fixture_plan", GitHubOwnedFixtures.PLAN)
            if (resources.isNotEmpty()) put("fixture_resources", JsonArray(resources.map(::JsonPrimitive)))
            workflow?.let { put("fixture_workflow", it) }
        }
    )

    private fun write(branch: String, origin: String) = Recipe(
        "github_write",
        buildJsonObject {
            put("action", "commit")
            put("branch", branch)
            put("expected_head_sha", origin)
            put("message", GitHubOwnedFixtures.message(branch, false))
            put(
                "files",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", GitHubOwnedFixtures.path(branch))
                            put("content", GitHubOwnedFixtures.content(branch, false))
                        }
                    )
                )
            )
        }
    )

    private fun stage(branch: String, head: String) = Recipe(
        "github_stage_patch",
        buildJsonObject {
            put("branch", branch)
            put("expected_head_sha", head)
            put("commit_sha", head)
            put(
                "edits",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", GitHubOwnedFixtures.path(branch))
                            put("expected_blob_sha", GitHubCommitReconciliation.blobSha(GitHubOwnedFixtures.content(branch, false)))
                            put("old_text", "phase: created")
                            put("new_text", "phase: staged")
                        }
                    )
                )
            )
        }
    )

    private fun commit(branch: String, head: String, stageId: String) = Recipe(
        "github_commit",
        buildJsonObject {
            put("action", "commit_staged_patch")
            put("branch", branch)
            put("expected_head_sha", head)
            put("stage_id", stageId)
            put("message", GitHubOwnedFixtures.message(branch, true))
        }
    )

    private fun evidence(branch: String, origin: String, head: String, revised: Boolean) = listOf(
        Recipe(
            "github_read",
            buildJsonObject {
                put("action", "ranges")
                put("commit_sha", head)
                put(
                    "ranges",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", GitHubOwnedFixtures.path(branch))
                                put("start_line", 1)
                                put("end_line", 3)
                            }
                        )
                    )
                )
            }
        ),
        Recipe(
            "github_search",
            buildJsonObject {
                put("action", "search")
                put("commit_sha", head)
                put("query", "phase: ${if (revised) "staged" else "created"}")
                put("mode", "literal")
                put("path_prefix", GitHubOwnedFixtures.path(branch))
            }
        ),
        Recipe(
            "github_context",
            buildJsonObject {
                put("action", "changes")
                put("base_sha", origin)
                put("commit_sha", head)
                put("include_patches", true)
            }
        )
    )

    private fun tool(recipe: Recipe, tools: List<AgentToolDefinition>) = githubFamilyTools(tools, recipe.tool).firstOrNull {
        ToolArgumentValidator.errors(recipe.arguments, it.inputSchema).isEmpty()
    }

    fun available(tools: List<AgentToolDefinition>, branch: String, source: String, sha: String): Boolean {
        val recovery = Recipe(
            "github_context",
            buildJsonObject {
                put("action", "recovery")
                put("fixture_plan", GitHubOwnedFixtures.PLAN)
                put("branch", branch)
                put("base_sha", sha)
                put("commit_sha", sha)
                put("verify_live", true)
            }
        )
        return (listOf(creation(branch, source, sha), write(branch, sha), stage(branch, sha), commit(branch, sha, "fixture-stage"), cleanup(branch, sha, sha), recovery) + evidence(branch, sha, sha, false)).all { tool(it, tools) != null }
    }

    private fun prior(recipe: Recipe, observations: List<JsonObject>): JsonObject? {
        val matching = observations.filter { GitHubActionIdentity.matches(recipe.tool, recipe.arguments, it) }
        return matching.lastOrNull(::successful) ?: matching.lastOrNull()
    }
    private fun resolvedApproval(receipt: JsonObject?, observations: List<JsonObject>): JsonObject? {
        if (receipt == null) return null
        return GitHubPendingApproval.resolution(receipt, observations) ?: receipt
    }
    private fun call(recipe: Recipe, tools: List<AgentToolDefinition>, observations: List<JsonObject>): ProviderEvent.ToolCall? {
        if (prior(recipe, observations) != null) return null
        val tool = tool(recipe, tools) ?: return null
        return ProviderEvent.ToolCall("fixture-" + GitHubEvidenceBook.digest("${tool.name}:${recipe.arguments}").take(24), tool.name, recipe.arguments)
    }

    private fun contentReceipt(receipt: JsonObject?, branch: String, parent: String, revised: Boolean): String? {
        if (receipt == null || !successful(receipt)) return null
        val result = root(receipt) ?: return null
        val head = result.text("sha")
        val file = (result["files"] as? JsonArray)?.singleOrNull() as? JsonObject
        return head.takeIf { it.sha() && it != parent && result.text("parent_sha") == parent && result.text("branch") == branch && file?.text("path") == GitHubOwnedFixtures.path(branch) && file.text("blob_sha") == GitHubCommitReconciliation.blobSha(GitHubOwnedFixtures.content(branch, revised)) }
    }

    private fun evidenceVerified(recipe: Recipe, receipt: JsonObject?, branch: String, origin: String, head: String, revised: Boolean): Boolean {
        if (receipt == null || !successful(receipt)) return false
        val result = root(receipt) ?: return false
        val path = GitHubOwnedFixtures.path(branch)
        val blob = GitHubCommitReconciliation.blobSha(GitHubOwnedFixtures.content(branch, revised))
        return when (recipe.tool) {
            "github_read" -> result.text("commit_sha") == head && (result["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { it.text("path") == path && it.text("sha") == blob && it.text("content").trimEnd() == GitHubOwnedFixtures.content(branch, revised).trimEnd() }
            "github_search" -> result.text("commit_sha") == head && result["matches_complete"] == JsonPrimitive(true) && (result["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { it.text("path") == path && it.text("sha") == blob && (it["matches"] as? JsonArray).orEmpty().isNotEmpty() }
            "github_context" -> result.text("base_sha") == origin &&
                result.text("head_sha") == head &&
                result["files_total"] == JsonPrimitive(1) &&
                (result["files"] as? JsonArray)?.singleOrNull()?.let { raw ->
                    val file = raw as? JsonObject
                    file?.text("filename") == path && file.text("sha") == blob && file["patch_available"] == JsonPrimitive(true) && file.text("patch").lineSequence().any { it == "+phase: ${if (revised) "staged" else "created"}" }
                } == true
            else -> false
        }
    }

    fun next(
        source: JsonObject,
        creationReceipt: JsonObject?,
        tools: List<AgentToolDefinition>,
        receipts: Map<String, JsonObject>,
        allowCreate: Boolean,
        cleanupOnly: Boolean,
        abortIncomplete: Boolean
    ): ProviderEvent.ToolCall? {
        val status = root(source) ?: return null
        val origin = status.text("commit_sha")
        val branch = "codex-self-test/" + GitHubEvidenceBook.digest(source.text("binding") + source.text("receipt_id")).take(20)
        val sourceBranch = status.text("branch")
        val observations = (if (creationReceipt == null) receipts.values else listOf(creationReceipt) + GitHubSelfTestFixtures.lifecycle(creationReceipt, receipts))
            .filter { eligible(it) && it["binding"] == source["binding"] && it["repository"] == source["repository"] }
        if (creationReceipt == null) {
            if (cleanupOnly) return null
            GitHubCiFixture.preparation(source, tools, observations)?.let { return it }
            val workflow = GitHubCiFixture.selection(source, tools, observations).takeIf { it["state"] == JsonPrimitive("READY") }
            // The requested branch -> content -> PR -> CI lifecycle cannot become
            // a passing content-only fixture when its dedicated workflow is absent.
            if (GitHubCiFixture.requested(tools) && workflow == null) return null
            val resources = GitHubCollaborationFixture.available(tools, branch, sourceBranch, origin) + if (workflow == null) emptyList() else listOf(GitHubCiFixture.RESOURCE)
            return if (allowCreate && available(tools, branch, sourceBranch, origin)) call(creation(branch, sourceBranch, origin, resources, workflow), tools, observations) else null
        }
        if (!owned(source, creationReceipt)) return null
        val savedCheckpoint = checkpoint(creationReceipt, receipts)
        if (savedCheckpoint["final_state_verified"] == JsonPrimitive(true) ||
            savedCheckpoint["lifecycle_state"] == JsonPrimitive("DELIBERATELY_RETAINED") &&
            savedCheckpoint["lifecycle_reason"] == JsonPrimitive("FIXTURE_INTENTIONALLY_RETAINED_BY_USER")
        ) {
            return null
        }
        val deletions = observations.filter {
            it.text("tool").githubOperationFamily() == "github_commit" &&
                arguments(it)?.text("action") == "delete_fixture_branch" &&
                arguments(it)?.text("branch") == branch &&
                arguments(it)?.text("origin_head_sha") == origin &&
                arguments(it)?.text("expected_head_sha")?.sha() == true
        }
        val deletion = deletions.lastOrNull()
        if (deletion != null) {
            val head = requireNotNull(arguments(deletion)).text("expected_head_sha")
            if (GitHubTransportRecovery.provenNoMutation(deletion)) {
                // A retry uses the same owned branch and head, and repeats all cleanup guards.
                // The second preflight failure stops the automatic retry path.
                if (deletions.size != 1 || !GitHubTransportRecovery.retryable(deletion)) return null
                val recipe = cleanup(branch, origin, head)
                val tool = tool(recipe, tools) ?: return null
                return ProviderEvent.ToolCall(
                    "fixture-preflight-" + GitHubEvidenceBook.digest(deletion.text("receipt_id")).take(24),
                    tool.name,
                    recipe.arguments
                )
            }
            val recovery = Recipe(
                "github_context",
                buildJsonObject {
                    put("action", "recovery")
                    put("fixture_plan", GitHubOwnedFixtures.PLAN)
                    put("branch", branch)
                    put("base_sha", origin)
                    put("commit_sha", head)
                    put("verify_live", true)
                }
            )
            return call(recovery, tools, observations)
        }
        var head = origin
        val write = write(branch, origin)
        val written = resolvedApproval(prior(write, observations), observations)
        val firstHead = contentReceipt(written, branch, origin, false)
        if (written != null && firstHead == null) {
            if (root(written)?.text("approval_state") == "CANCELLED_BEFORE_PUBLICATION") {
                if (root(written)?.get("keep_fixture") == JsonPrimitive(true)) return null
                return call(cleanup(branch, origin, head), tools, observations)
            }
            // A queued exact review may still publish later. It cannot be turned
            // into permission to remove its destination or to repeat the write.
            if (successful(written)) return null
            return recoveryCleanup(branch, origin, head, tools, observations)
        }
        if (firstHead == null) {
            if (abortIncomplete) return call(cleanup(branch, origin, head), tools, observations)
            return if (cleanupOnly) null else call(write, tools, observations)
        }
        head = firstHead
        for (recipe in evidence(branch, origin, head, false)) {
            val receipt = prior(recipe, observations)
            if (!evidenceVerified(recipe, receipt, branch, origin, head, false)) {
                if (receipt != null || abortIncomplete) return call(cleanup(branch, origin, head), tools, observations)
                return if (cleanupOnly) null else call(recipe, tools, observations)
            }
        }
        val stage = stage(branch, head)
        val staged = prior(stage, observations)
        if (staged == null) {
            if (abortIncomplete) return call(cleanup(branch, origin, head), tools, observations)
            return if (cleanupOnly) null else call(stage, tools, observations)
        }
        val stageResult = root(staged)
        if (!successful(staged) || stageResult?.text("stage_id").isNullOrBlank() || stageResult.text("expected_head_sha") != head || stageResult.text("branch") != branch) return call(cleanup(branch, origin, head), tools, observations)
        val commit = commit(branch, head, stageResult.text("stage_id"))
        val committed = resolvedApproval(prior(commit, observations), observations)
        val finalHead = contentReceipt(committed, branch, head, true)
        if (committed != null && finalHead == null) {
            if (root(committed)?.text("approval_state") == "CANCELLED_BEFORE_PUBLICATION") {
                if (root(committed)?.get("keep_fixture") == JsonPrimitive(true)) return null
                return call(cleanup(branch, origin, head), tools, observations)
            }
            if (successful(committed)) return null
            return recoveryCleanup(branch, origin, head, tools, observations)
        }
        if (finalHead == null) {
            if (abortIncomplete) return call(cleanup(branch, origin, head), tools, observations)
            return if (cleanupOnly) null else call(commit, tools, observations)
        }
        head = finalHead
        for (recipe in evidence(branch, origin, head, true)) {
            val receipt = prior(recipe, observations)
            if (!evidenceVerified(recipe, receipt, branch, origin, head, true)) {
                if (receipt != null || abortIncomplete) return call(cleanup(branch, origin, head), tools, observations)
                return if (cleanupOnly) null else call(recipe, tools, observations)
            }
        }
        val children = GitHubCollaborationFixture.next(creationReceipt, head, tools, observations, allowCreate, cleanupOnly || abortIncomplete)
        if (!children.settled) return children.call
        val workflow = GitHubCiFixture.next(creationReceipt, head, tools, observations, allowCreate, cleanupOnly || abortIncomplete)
        if (!workflow.settled) return workflow.call
        return call(cleanup(branch, origin, head), tools, observations)
    }

    private fun recoveryCleanup(branch: String, origin: String, knownHead: String, tools: List<AgentToolDefinition>, observations: List<JsonObject>): ProviderEvent.ToolCall? {
        val inspect = Recipe(
            "github_context",
            buildJsonObject {
                put("action", "branch")
                put("branch", branch)
                put("verify_live", true)
            }
        )
        val observed = prior(inspect, observations)
        if (observed == null) return call(inspect, tools, observations)
        val value = root(observed) ?: return null
        val details = value["branch"] as? JsonObject
        if (details != null && details.text("name") != branch) return null
        val head = value.text("head_sha").ifBlank { (details?.get("commit") as? JsonObject)?.text("sha").orEmpty() }.ifBlank { (value["commit"] as? JsonObject)?.text("sha").orEmpty() }.ifBlank { value.text("commit_sha") }
        if (!successful(observed) || !head.sha()) return null
        // The cleanup transport must reconcile a pending exact publication and
        // prove its whole tree. An arbitrary observed head never grants ownership.
        return call(cleanup(branch, origin, head.ifBlank { knownHead }), tools, observations)
    }

    private fun owned(source: JsonObject?, creation: JsonObject): Boolean {
        if (source == null || !successful(source) || !successful(creation) || source["binding"] != creation["binding"] || source["repository"] != creation["repository"]) return false
        val args = arguments(creation) ?: return false
        val origin = args.text("expected_head_sha")
        val branch = args.text("branch")
        val result = root(creation) ?: return false
        return isCreation(creation) &&
            origin.sha() &&
            root(source)?.text("commit_sha") == origin &&
            root(source)?.text("branch") == args.text("from_branch") &&
            branch == "codex-self-test/" + GitHubEvidenceBook.digest(source.text("binding") + source.text("receipt_id")).take(20) &&
            result.text("branch") == branch &&
            result.text("head_sha") == origin &&
            result["created"] == JsonPrimitive(true) &&
            result["receipt_verified"] == JsonPrimitive(true) &&
            (result["fixture_resources"] ?: JsonArray(emptyList())) == (args["fixture_resources"] ?: JsonArray(emptyList())) &&
            result["fixture_workflow"] == args["fixture_workflow"] &&
            result["ownership_verified"] == JsonPrimitive(true)
    }

    fun checkpoint(creation: JsonObject, receipts: Map<String, JsonObject>): JsonObject {
        val args = arguments(creation).orEmpty()
        val branch = (args["branch"] as? JsonPrimitive)?.content.orEmpty()
        val origin = (args["expected_head_sha"] as? JsonPrimitive)?.content.orEmpty()
        val observations = GitHubSelfTestFixtures.lifecycle(creation, receipts).filter(::eligible)
        val source = receipts.values.firstOrNull { it.text("tool").githubOperationFamily() == "github_context" && arguments(it)?.text("action") == "status" && owned(it, creation) }
        val ownership = owned(source, creation)
        val writeProposal = prior(write(branch, origin), observations)
        val written = resolvedApproval(writeProposal, observations)
        val first = contentReceipt(written, branch, origin, false)
        val staged = first?.let { prior(stage(branch, it), observations) }
        val stageId = staged?.let(::root)?.text("stage_id").orEmpty()
        val commitProposal = first?.takeIf { stageId.isNotBlank() }?.let { prior(commit(branch, it, stageId), observations) }
        val committed = resolvedApproval(commitProposal, observations)
        val final = first?.let { contentReceipt(committed, branch, it, true) }
        val children = GitHubCollaborationFixture.checkpoint(creation, final ?: first ?: origin, observations).filterIsInstance<JsonObject>() + listOfNotNull(GitHubCiFixture.checkpoint(creation, final ?: first ?: origin, observations))
        val childrenSettled = children.all { it["final_state_verified"] == JsonPrimitive(true) }
        val childrenExercised = children.all { it["exercised"] == JsonPrimitive(true) }
        val childMutations = children.flatMap { (it["mutation_receipts"] as? JsonArray).orEmpty() }
        val proved = listOfNotNull(creation, written, staged, committed).mapNotNull { it["receipt_id"] } + childMutations
        val stageVerified = staged != null && successful(staged) && root(staged)?.text("expected_head_sha") == first && root(staged)?.text("branch") == branch
        val complete = ownership && stageVerified && final != null && listOf(requireNotNull(first) to false, final to true).all { (head, revised) -> evidence(branch, origin, head, revised).all { recipe -> evidenceVerified(recipe, prior(recipe, observations), branch, origin, head, revised) } }
        val approvalProofs = if (complete) {
            listOf(writeProposal to written, commitProposal to committed).mapNotNull { (proposal, publication) ->
                if (proposal == null || publication == null || proposal == publication || GitHubPendingApproval.publication(proposal, observations) != publication) return@mapNotNull null
                buildJsonObject {
                    put("proposal_receipt", proposal.getValue("receipt_id"))
                    put("publication_receipt", publication.getValue("receipt_id"))
                    put("engineering_task_id", requireNotNull(GitHubPendingApproval.taskId(proposal)))
                    put("binding", creation.getValue("binding"))
                    put("repository", creation.getValue("repository"))
                    put("branch", branch)
                    arguments(proposal)?.get("stage_id")?.let { put("stage_id", it) }
                    put("proposal_arguments_sha256", GitHubEvidenceBook.digest(arguments(proposal).toString()))
                    put("expected_parent_sha", requireNotNull(root(publication)).getValue("parent_sha"))
                    put("resulting_commit_sha", requireNotNull(root(publication)).getValue("sha"))
                    put("content_verified", true)
                    put("dispatch_attribution", "REMOTE_STATE_VERIFIED_SEPARATELY_FROM_DISPATCH")
                }
            }
        } else {
            emptyList()
        }
        val cleanups = observations.filter {
            val arguments = arguments(it) ?: return@filter false
            arguments.text("branch") == branch &&
                (
                    it.text("tool").githubOperationFamily() == "github_commit" &&
                        arguments.text("action") == "delete_fixture_branch" ||
                        it.text("tool").githubOperationFamily() == "github_context" &&
                        arguments.text("action") == "recovery" &&
                        arguments.text("fixture_plan") == GitHubOwnedFixtures.PLAN
                    )
        }
        fun cleanupHead(cleanup: JsonObject) = arguments(cleanup)?.text(if (cleanup.text("tool").githubOperationFamily() == "github_context") "commit_sha" else "expected_head_sha")
        fun cleanupOrigin(cleanup: JsonObject) = arguments(cleanup)?.text(if (cleanup.text("tool").githubOperationFamily() == "github_context") "base_sha" else "origin_head_sha")
        fun verified(cleanup: JsonObject) = ownership && successful(cleanup) && (!complete || cleanupHead(cleanup) == final) && cleanupOrigin(cleanup) == origin && root(cleanup)?.text("origin_head_sha") == origin && root(cleanup)?.text("branch") == branch && root(cleanup)?.text("observed_head_sha") == cleanupHead(cleanup) && root(cleanup)?.get("ownership_verified") == JsonPrimitive(true) && root(cleanup)?.get("deleted") == JsonPrimitive(true) && root(cleanup)?.get("absence_verified") == JsonPrimitive(true)
        val verifiedCleanup = cleanups.lastOrNull(::verified)
        val cleaned = verifiedCleanup != null && childrenSettled
        val reconciledDeletions = if (verifiedCleanup?.text("tool")?.githubOperationFamily() == "github_context") {
            val expected = requireNotNull(cleanupHead(verifiedCleanup))
            cleanups.takeWhile { it != verifiedCleanup }.filter {
                GitHubActionIdentity.matches("github_commit", cleanup(branch, origin, expected).arguments, it)
            }.mapNotNull { it["receipt_id"] }
        } else {
            emptyList()
        }
        val cleanup = verifiedCleanup ?: cleanups.lastOrNull()
        val deletionWasUnsent = !cleaned &&
            cleanups.lastOrNull {
                arguments(it)?.text("action") == "delete_fixture_branch"
            }?.let(GitHubTransportRecovery::provenNoMutation) == true
        val approvals = GitHubPendingApproval.snapshot(observations.mapIndexed { index, receipt -> index.toString() to receipt }.toMap())
        val fixtureKept = observations.any { receipt ->
            val resolution = root(receipt)
            receipt["evidence_origin"] == JsonPrimitive("LOCAL_DURABLE_APPROVAL_EVENT") &&
                receipt["local_resolution_event"] in setOf(JsonPrimitive("approval_card_rejected"), JsonPrimitive("approval_card_keep_fixture")) &&
                receipt["binding"] == creation["binding"] &&
                receipt["repository"] == creation["repository"] &&
                resolution?.text("branch") == branch &&
                resolution?.get("keep_fixture") == JsonPrimitive(true)
        }
        return buildJsonObject {
            put("branch", branch)
            put("fixture_plan", GitHubOwnedFixtures.PLAN)
            put("ownership_verified", ownership)
            put("content_verified", complete)
            put("resource_fixtures", JsonArray(children))
            put("resource_coverage_complete", childrenExercised)
            put("reconciled_mutation_receipts", JsonArray(children.flatMap { (it["reconciled_mutation_receipts"] as? JsonArray).orEmpty() }))
            put("cleanup_call_reserve", if (cleaned) 0 else 4 + children.sumOf { (it["cleanup_call_reserve"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 4 })
            put("final_state_verified", cleaned)
            put("purpose", "BOUNDED_SYNTHETIC_CONTENT_INTEGRATION_TEST")
            put("owner_task_binding", creation["binding"] ?: JsonPrimitive("unknown"))
            put(
                "lifecycle_state",
                if (cleaned) {
                    "REMOVED_VERIFIED"
                } else if (fixtureKept) {
                    "DELIBERATELY_RETAINED"
                } else if (ownership && approvals.isNotEmpty()) {
                    "DELIBERATELY_RETAINED"
                } else {
                    "CLEANUP_PENDING"
                }
            )
            put(
                "lifecycle_reason",
                when {
                    cleaned -> "REMOTE_REF_ABSENCE_VERIFIED"
                    fixtureKept -> "FIXTURE_INTENTIONALLY_RETAINED_BY_USER"
                    !ownership -> "OWNERSHIP_NOT_ESTABLISHED"
                    approvals.isNotEmpty() -> "EXACT_PATCH_APPROVAL_PENDING"
                    deletionWasUnsent -> "CLEANUP_PREFLIGHT_REJECTED"
                    cleanup != null -> "CLEANUP_ATTEMPT_NOT_VERIFIED"
                    else -> "LIFECYCLE_IN_PROGRESS_OR_INTERRUPTED"
                }
            )
            if (deletionWasUnsent) put("cleanup_dispatched", false)
            put(
                "next_action",
                if (cleaned) {
                    "NONE"
                } else if (fixtureKept) {
                    "NONE"
                } else if (approvals.isNotEmpty()) {
                    "APPROVE_OR_CANCEL_EXISTING_PATCH"
                } else {
                    "RECONCILE_OWNED_HEAD_THEN_AUTHORIZED_CLEANUP"
                }
            )
            put(
                "cleanup_status",
                if (!ownership) {
                    "OWNERSHIP_NOT_ESTABLISHED"
                } else if (cleaned) {
                    "CLEANED"
                } else if (fixtureKept) {
                    "KEPT_BY_USER"
                } else if (approvals.isNotEmpty()) {
                    "WAITING_FOR_APPROVAL"
                } else {
                    "PENDING_OR_BLOCKED"
                }
            )
            put("creation_receipt", creation["receipt_id"] ?: JsonPrimitive("unknown"))
            cleanup?.get("receipt_id")?.let { put("cleanup_receipt", it) }
            put("cleanup_attempt_receipts", JsonArray(cleanups.takeLast(8).mapNotNull { it["receipt_id"] }))
            put("reconciled_deletion_receipts", JsonArray(reconciledDeletions))
            put("mutation_receipts", JsonArray(proved))
            put("approval_resolutions", JsonArray(approvalProofs))
            put("pending_approvals", approvals)
            put(
                "cleanup_obligation",
                when {
                    cleaned -> "VERIFIED_ABSENT"
                    fixtureKept -> "USER_REQUESTED_RETENTION"
                    else -> "DURABLE_UNTIL_VERIFIED_ABSENT"
                }
            )
            put(
                "fixture_retention_statement",
                when {
                    fixtureKept && approvals.isNotEmpty() -> "Fixture intentionally retained pending approval at the user's request."
                    fixtureKept -> "Fixture intentionally retained at the user's request after approval resolution."
                    approvals.isNotEmpty() -> "Fixture intentionally retained pending approval."
                    else -> "Fixture cleanup remains required until remote branch absence is verified."
                }
            )
            if (fixtureKept) put("fixture_retention_decision", "USER_REQUESTED")
            put("cleanup_after_cancellation", if (fixtureKept) "The user chose to retain this fixture; report its current verified state without deleting or recreating it." else "Reconcile the exact native approval and current owned head; cancellation cannot erase this obligation or authorize replay.")
            put("mutation_scope", "Owned branch, exact nonempty synthetic content, staged revision, pinned content reads/searches and nonempty diff; absence verified after cleanup.")
        }
    }
}
