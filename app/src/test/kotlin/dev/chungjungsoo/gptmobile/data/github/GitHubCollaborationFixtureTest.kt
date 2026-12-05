package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCollaborationFixtureTest {
    @Test fun malformedThreadPageRetainsOnlyPublicContractEvidenceAndCannotBecomeAnEmptySuccess() = kotlinx.coroutines.runBlocking {
        val args = buildJsonObject {
            put("pull_number", 42)
        }
        val malformed = buildJsonObject {
            put(
                "data",
                buildJsonObject {
                    put("repository", "private malformed payload")
                }
            )
        }
        val failure = runCatching {
            GitHubCollaboration.execute("/repos/owner/repo", "pr_threads", args, "test", { _, _, _ -> error("Unexpected REST request") }) { _, _ -> malformed }
        }.exceptionOrNull()
        assertTrue(failure is GitHubApiContractFailure)
        val evidence = (failure as GitHubApiContractFailure).evidence
        assertEquals(JsonArray(listOf(JsonPrimitive("repository:object_or_null"))), evidence["missing_or_invalid_fields"])
        assertFalse(evidence.toString().contains("private malformed payload"))

        val valid = buildJsonObject {
            put(
                "data",
                buildJsonObject {
                    put(
                        "repository",
                        buildJsonObject {
                            put(
                                "pullRequest",
                                buildJsonObject {
                                    put("headRefOid", "a".repeat(40))
                                    put(
                                        "reviewThreads",
                                        buildJsonObject {
                                            put("nodes", JsonArray(emptyList()))
                                            put("pageInfo", buildJsonObject { put("hasNextPage", false) })
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
        }
        val result = GitHubCollaboration.execute("/repos/owner/repo", "pr_threads", args, "test", { _, _, _ -> error("Unexpected REST request") }) { _, _ -> valid }
        assertEquals(JsonArray(emptyList()), result.getValue("threads").jsonObject["nodes"])
        assertNull(result["threads_continuation"])
    }

    private val branch = "codex-self-test/" + "d".repeat(20)
    private val origin = "a".repeat(40)
    private val head = "b".repeat(40)
    private val timestamp = "2026-11-29T12:00:00Z"
    private val tools = listOf("github_pr", "github_issue").map { name ->
        AgentToolDefinition(
            name,
            name,
            buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("action", buildJsonObject { put("enum", JsonArray(listOf("create", "context", "update", "headers").map(::JsonPrimitive))) })
                        listOf("title", "body", "head", "base", "state", "expected_head_sha", "expected_base_sha", "expected_updated_at").forEach { put(it, buildJsonObject { put("type", "string") }) }
                        listOf("pull_number", "issue_number", "per_page").forEach {
                            put(
                                it,
                                buildJsonObject {
                                    put("type", "integer")
                                    put("minimum", 1)
                                }
                            )
                        }
                        listOf("draft", "verify_live", "include_files", "include_checks", "include_health").forEach { put(it, buildJsonObject { put("type", "boolean") }) }
                    }
                )
                put("required", JsonArray(listOf(JsonPrimitive("action"))))
                put("additionalProperties", false)
            }
        )
    }
    private fun creation(resources: List<String> = listOf("pull_request", "issue")) = buildJsonObject {
        put("binding", "task")
        put("repository", "owner/repo")
        put(
            "arguments",
            buildJsonObject {
                put("branch", branch)
                put("from_branch", "main")
                put("expected_head_sha", origin)
                put("fixture_resources", JsonArray(resources.map(::JsonPrimitive)))
            }
        )
    }
    private fun value(kind: String, closed: Boolean = false) = buildJsonObject {
        put("id", if (kind == "pull_request") 101 else 102)
        put("number", if (kind == "pull_request") 1 else 2)
        put("title", GitHubCollaborationFixture.title(kind, branch))
        put("body", GitHubCollaborationFixture.body(kind, branch, head))
        put("state", if (closed) "closed" else "open")
        put("updated_at", timestamp)
        if (kind == "pull_request") {
            put("draft", true)
            put("merged", false)
            put(
                "head",
                buildJsonObject {
                    put("ref", branch)
                    put("sha", head)
                }
            )
            put(
                "base",
                buildJsonObject {
                    put("ref", "main")
                    put("sha", origin)
                }
            )
        }
    }
    private fun receipt(call: ProviderEvent.ToolCall, success: Boolean = true, result: JsonObject? = null): JsonObject {
        val kind = if (call.name.githubOperationFamily() == "github_pr") "pull_request" else "issue"
        val action = call.arguments.getValue("action").jsonPrimitive.content
        val item = value(kind, action == "headers" || action == "update")
        return buildJsonObject {
            put("receipt_id", call.callId)
            put("binding", "task")
            put("repository", "owner/repo")
            put("trusted", true)
            put("success", success)
            put("tool", call.name)
            put("arguments", call.arguments)
            put(
                "result",
                result ?: when (action) {
                    "headers" -> JsonObject(item.filterKeys { it != "body" } + if (kind == "pull_request") mapOf("head_sha" to JsonPrimitive(head)) else emptyMap())
                    "context" -> buildJsonObject {
                        put(kind, if (kind == "pull_request") JsonObject(item - "body") else item)
                        if (kind == "pull_request") put("body_sha256", GitHubEvidenceBook.digest(GitHubCollaborationFixture.body(kind, branch, head)))
                    }
                    else -> buildJsonObject { put(kind, item) }
                }
            )
        }
    }

    @Test fun selectedResourcesCreateVerifyCloseAndRetainAuditRecordsAcrossRestart() {
        val observed = mutableListOf<JsonObject>()
        val calls = mutableListOf<ProviderEvent.ToolCall>()
        repeat(8) {
            val step = GitHubCollaborationFixture.next(creation(), head, tools, observed.toList(), allowCreate = true, cleanupOnly = false)
            assertFalse(step.settled)
            val call = requireNotNull(step.call)
            calls += call
            if (call.arguments["action"] == JsonPrimitive("update")) {
                assertEquals(JsonPrimitive(timestamp), call.arguments["expected_updated_at"])
                assertEquals(JsonPrimitive("closed"), call.arguments["state"])
                if (call.name == "github_pr") assertEquals(JsonPrimitive(head), call.arguments["expected_head_sha"])
            }
            observed += receipt(call)
        }
        assertEquals(listOf("create", "context", "update", "headers", "create", "context", "update", "headers"), calls.map { it.arguments.getValue("action").jsonPrimitive.content })
        val next = GitHubCollaborationFixture.next(creation(), head, tools, observed, allowCreate = true, cleanupOnly = false)
        assertTrue(next.settled)
        assertNull(next.call)
        val checkpoints = GitHubCollaborationFixture.checkpoint(creation(), head, observed).map { it.jsonObject }
        assertEquals(2, checkpoints.size)
        assertTrue(checkpoints.all { it["cleanup_status"] == JsonPrimitive("CLOSED_RETAINED") && it["exercised"] == JsonPrimitive(true) })
        assertTrue(checkpoints.all { it["cleanup_call_reserve"] == JsonPrimitive(0) })
    }

    @Test fun noApprovalCannotCreateChildrenAndCleanupOnlySkipsUncreatedResources() {
        assertNull(GitHubCollaborationFixture.next(creation(), head, tools, emptyList(), allowCreate = false, cleanupOnly = false).call)
        assertFalse(GitHubCollaborationFixture.next(creation(), head, tools, emptyList(), allowCreate = false, cleanupOnly = false).settled)
        assertTrue(GitHubCollaborationFixture.next(creation(), head, tools, emptyList(), allowCreate = false, cleanupOnly = true).settled)
        assertTrue(GitHubCollaborationFixture.checkpoint(creation(), head, emptyList()).all { it.jsonObject["exercised"] == JsonPrimitive(false) })
    }

    @Test fun cleanupContinuesWithoutCreatingTheNextChildAfterApprovalIsWithdrawn() {
        val create = requireNotNull(GitHubCollaborationFixture.next(creation(), head, tools, emptyList(), true, false).call)
        val observed = mutableListOf(receipt(create))
        repeat(3) {
            val call = requireNotNull(GitHubCollaborationFixture.next(creation(), head, tools, observed, false, true).call)
            assertFalse(call.arguments["action"] == JsonPrimitive("create"))
            observed += receipt(call)
        }
        assertTrue(GitHubCollaborationFixture.next(creation(), head, tools, observed, false, true).settled)
        assertEquals(listOf(JsonPrimitive("CLOSED_RETAINED"), JsonPrimitive("NOT_CREATED")), GitHubCollaborationFixture.checkpoint(creation(), head, observed).map { it.jsonObject["cleanup_status"] })
    }

    @Test fun uncertainCreationKeepsOwnershipBlockerAndNeverCreatesOrClosesAnotherResource() {
        val create = requireNotNull(GitHubCollaborationFixture.next(creation(), head, tools, emptyList(), true, false).call)
        val observed = listOf(receipt(create, success = false, result = buildJsonObject { put("status", "RECONCILE_REQUIRED") }))
        for (cleanup in listOf(false, true)) {
            val next = GitHubCollaborationFixture.next(creation(), head, tools, observed, true, cleanup)
            assertNull(next.call)
            assertFalse(next.settled)
        }
        val status = GitHubCollaborationFixture.checkpoint(creation(), head, observed).first().jsonObject
        assertEquals(JsonPrimitive("FIXTURE_CREATION_OWNERSHIP_UNVERIFIED"), status["blocker_code"])
        assertEquals(JsonPrimitive(4), status["cleanup_call_reserve"])
    }

    @Test fun uncertainCloseUsesOnlyIndependentFinalStateVerification() {
        val observed = mutableListOf<JsonObject>()
        repeat(3) {
            val call = requireNotNull(GitHubCollaborationFixture.next(creation(listOf("issue")), head, tools, observed, true, false).call)
            observed += receipt(call, success = it != 2)
        }
        val verify = requireNotNull(GitHubCollaborationFixture.next(creation(listOf("issue")), head, tools, observed, false, true).call)
        assertEquals(JsonPrimitive("headers"), verify.arguments["action"])
        observed += receipt(verify)
        val status = GitHubCollaborationFixture.checkpoint(creation(listOf("issue")), head, observed).single().jsonObject
        assertEquals(JsonPrimitive("CLOSED_RETAINED"), status["cleanup_status"])
        assertEquals(JsonArray(listOf(observed[2].getValue("receipt_id"))), status["reconciled_mutation_receipts"])
    }

    @Test fun modifiedOwnershipEvidenceAndForeignTaskReceiptsCannotAuthorizeClosing() {
        val create = requireNotNull(GitHubCollaborationFixture.next(creation(), head, tools, emptyList(), true, false).call)
        val observed = mutableListOf(receipt(create))
        val read = requireNotNull(GitHubCollaborationFixture.next(creation(), head, tools, observed, true, false).call)
        val changed = JsonObject(
            value("pull_request") + (
                "head" to buildJsonObject {
                    put("ref", branch)
                    put("sha", "c".repeat(40))
                }
                )
        )
        observed += receipt(
            read,
            result = buildJsonObject {
                put("pull_request", changed)
                put("body_sha256", GitHubEvidenceBook.digest(GitHubCollaborationFixture.body("pull_request", branch, head)))
            }
        )
        assertNull(GitHubCollaborationFixture.next(creation(), head, tools, observed, true, true).call)
        val foreign = observed.map { JsonObject(it + ("binding" to JsonPrimitive("another-task"))) }
        val status = GitHubCollaborationFixture.checkpoint(creation(), head, foreign).first().jsonObject
        assertEquals(JsonPrimitive(false), status["creation_attempted"])
        assertFalse(GitHubCollaborationFixture.next(creation(), head, tools, foreign, false, false).settled)
    }

    @Test fun provenUnsentCreationDoesNotStrandBranchCleanupOrReplayTheMutation() {
        val selected = creation(listOf("pull_request"))
        val create = requireNotNull(GitHubCollaborationFixture.next(selected, head, tools, emptyList(), true, false).call)
        val rejected = JsonObject(
            receipt(create, success = false) + (
                "execution" to buildJsonObject {
                    put("schema", "github.dispatch.v1")
                    put("phase", "PREFLIGHT_REJECTED")
                    put("requires_reconciliation", false)
                    listOf("mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations").forEach { put(it, 0) }
                }
                )
        )
        val next = GitHubCollaborationFixture.next(selected, head, tools, listOf(rejected), true, true)
        assertTrue(next.settled)
        assertNull(next.call)
        val status = GitHubCollaborationFixture.checkpoint(selected, head, listOf(rejected)).single().jsonObject
        assertEquals(JsonPrimitive("NOT_CREATED_VERIFIED"), status["cleanup_status"])
        assertEquals(JsonPrimitive(false), status["exercised"])
        assertEquals(JsonPrimitive(0), status["cleanup_call_reserve"])
    }

    @Test fun legacyContentOnlyCreationsNeverAcquireNewChildren() {
        val legacy = creation(emptyList())
        assertTrue(GitHubCollaborationFixture.next(legacy, head, tools, emptyList(), true, false).settled)
        assertTrue(GitHubCollaborationFixture.checkpoint(legacy, head, emptyList()).isEmpty())
        assertEquals(listOf("pull_request", "issue"), GitHubCollaborationFixture.available(tools, branch, "main", origin))
        assertNotNull(GitHubCollaborationFixture.plan(listOf("pull_request"), branch).single()["cleanup"])
    }
}
