package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChecklistScheduleTest {
    private val discovery = AgentToolDefinition("discover_available_tools", "Discover", json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}}},"additionalProperties":false}"""))
    private val context = GitHubOperationTool.definition("github_context")
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun call(name: String = context.name, action: String = "repository") = ProviderEvent.ToolCall("$name-$action", name, json("""{"action":"$action"}"""))
    private fun select(
        candidates: List<ProviderEvent.ToolCall> = listOf(call()),
        advertised: List<AgentToolDefinition> = listOf(discovery),
        authorized: List<AgentToolDefinition> = listOf(context, discovery),
        receipts: Map<String, JsonObject> = emptyMap(),
        planned: ProviderEvent.ToolCall? = null,
        acquire: Boolean = true
    ) = GitHubChecklistSchedule.select(authorized, advertised, receipts, candidates, planned, null, acquire)

    @Test fun authorizedInventoryWithMoreUnresolvedSelectorsRunsFirst() {
        val pull = GitHubOperationTool.definition("github_pr_inspect")
        val release = GitHubOperationTool.definition("github_release")
        val inventory = call(pull.name, "list")
        val other = call(release.name, "tags")
        val tools = listOf(context, pull, release)
        val plan = select(listOf(call(), inventory, other), tools, tools)
        assertEquals(inventory, plan.next)
        assertEquals(JsonPrimitive(2), plan.snapshot.getValue("candidates").jsonArray.first().jsonObject["potential_downstream_actions"])
        val observed = json("""{"trusted":true,"success":true,"tool":"github_pr_inspect","arguments":{"action":"headers"}}""")
        assertEquals(other, select(listOf(inventory, other), tools, tools, mapOf("headers" to observed)).next)
        assertEquals(call(), select(listOf(inventory, other), listOf(context), listOf(context), planned = call()).next)
    }

    @Test fun stalledContinuationSelectsUntriedInventoryInsteadOfRepeatingIssueDiscovery() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val issue = GitHubOperationTool.definition("github_issue")
        val pull = GitHubOperationTool.definition("github_pr")
        val ci = GitHubOperationTool.definition("github_ci")
        val tools = listOf(directory, issue, pull, ci, context)
        val rows = linkedMapOf<String, JsonObject>()
        rows["issue"] = json("""{"trusted":true,"success":true,"tool":"github_issue","arguments":{"action":"list"}}""")
        for (action in listOf("commit_search", "changes", "branch_dependencies")) {
            rows[action] = json("""{"trusted":true,"success":false,"tool":"github_context","arguments":{"action":"$action"},"error_code":"GITHUB_TRANSIENT_NETWORK"}""")
        }
        val candidates = listOf(call(issue.name, "list"), call(ci.name, "runs"), call(pull.name, "list"))
        fun resume() = select(candidates, listOf(directory), tools, rows, planned = candidates.first()).next
        val expected = json("""{"names":["github_pr"],"action":"list"}""")
        assertEquals(expected, resume()?.arguments)
        rows["continue"] = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_issue"],"action":"list"}}""")
        assertEquals(expected, resume()?.arguments)
        rows["pull"] = json("""{"trusted":true,"success":false,"tool":"discover_available_tools","arguments":$expected}""")
        assertEquals(json("""{"names":["github_ci"],"action":"runs"}"""), resume()?.arguments)
    }

    @Test fun retryExhaustionBlocksOnlyTheExactFailedOperation() {
        val failed = call(action = "repository")
        val healthy = call(action = "resolve")
        val receipt = json("""{"trusted":true,"success":false,"tool":"github_context","arguments":${failed.arguments},"error_code":"GITHUB_TRANSIENT_NETWORK","execution":{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0,"retry_allowance":{"schema":"github.retry-allowance.v1","retries_remaining":0}}}""")
        val plan = select(listOf(failed, healthy), listOf(context), listOf(context), mapOf("failed" to receipt), planned = failed)
        assertEquals(healthy, plan.next)
        assertEquals(JsonPrimitive(1), plan.snapshot["retry_exhausted_candidate_count"])
        assertEquals(JsonPrimitive("RETRY_ALLOWANCE_EXHAUSTED"), plan.snapshot.getValue("candidates").jsonArray.first().jsonObject["admission"])
        assertFalse(GitHubTransportRecovery.exhaustedRead(listOf(receipt), healthy.name, healthy.arguments))
        // A later trusted success can settle the prior failed read, but an
        // untrusted success must not retire the durable failure.
        val success = json("""{"trusted":true,"success":true,"tool":"github_context","arguments":${failed.arguments}}""")
        assertTrue(GitHubTransportRecovery.exhaustedRead(listOf(receipt, JsonObject(success + ("trusted" to JsonPrimitive(false)))), failed.name, failed.arguments))
        assertFalse(GitHubTransportRecovery.exhaustedRead(listOf(receipt, success), failed.name, failed.arguments))
    }

    @Test fun exhaustedContinuationDoesNotBlockDifferentPagesOrSavedLocalViews() {
        val page = json("""{"action":"commits","page":2,"per_page":10}""")
        val failed = ProviderEvent.ToolCall("failed-page", context.name, page)
        val next = failed.copy(callId = "other-page", arguments = JsonObject(page + ("page" to JsonPrimitive(3))))
        val receipt = json("""{"trusted":true,"success":false,"dispatched":false,"tool":"github_context","arguments":$page,"error_code":"RETRY_ALLOWANCE_EXHAUSTED"}""")
        assertTrue(GitHubTransportRecovery.exhaustedRead(listOf(receipt), failed.name, failed.arguments))
        assertFalse(GitHubTransportRecovery.exhaustedRead(listOf(receipt), next.name, next.arguments))
        val local = JsonObject(page + ("view_cursor" to JsonPrimitive("saved-view")))
        assertFalse(GitHubTransportRecovery.exhaustedRead(listOf(JsonObject(receipt + ("arguments" to local))), failed.name, local))
        assertFalse(GitHubTransportRecovery.exhaustedRead(listOf(JsonObject(receipt + ("repository_role" to JsonPrimitive("READ_SOURCE")))), failed.name, failed.arguments))
    }

    @Test fun anObservedJobPrerequisitePrecedesAnotherWorkflowHistoryPage() {
        val ci = GitHubOperationTool.definition("github_ci")
        val history = ProviderEvent.ToolCall("history", ci.name, json("""{"action":"runs","page":9,"commit_sha":"${"a".repeat(40)}"}"""))
        val jobs = ProviderEvent.ToolCall("jobs", ci.name, json("""{"action":"jobs","run_id":17,"run_attempt":2,"expected_head_sha":"${"a".repeat(40)}"}"""))
        val plan = select(listOf(jobs), listOf(ci), listOf(ci), planned = history)
        assertEquals(jobs, plan.next)
        assertEquals(JsonPrimitive("WORKFLOW_JOB_PREREQUISITE"), plan.snapshot["selection_reason"])
    }

    @Test fun aHiddenJobPrerequisiteAcquiresOnlyItsExactActionAndDoesNotRepeatUnchangedDiscovery() {
        val ci = GitHubOperationTool.definition("github_ci")
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val jobs = ProviderEvent.ToolCall("jobs", ci.name, json("""{"action":"jobs","run_id":17,"run_attempt":2,"expected_head_sha":"${"a".repeat(40)}"}"""))
        val runsOnly = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema.project(ci, "runs"))
        val first = select(listOf(jobs), listOf(directory, runsOnly), listOf(directory, ci))
        assertEquals(json("""{"names":["github_ci"],"action":"jobs"}"""), first.next?.arguments)
        val receipt = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":${first.next?.arguments},"result":{"catalog_unchanged":true}}""")
        val blocked = select(listOf(jobs), listOf(directory, runsOnly), listOf(directory, ci), mapOf("discovery" to receipt))
        assertNull(blocked.next)
        val admitted = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema.project(ci, "jobs"))
        val ready = select(listOf(jobs), listOf(directory, admitted), listOf(directory, ci), mapOf("discovery" to receipt))
        assertEquals(jobs, ready.next)
    }

    @Test fun pendingActionSchemaDiscoveryPrecedesUnrelatedInventoryContinuation() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val pullRequest = GitHubOperationTool.definition("github_pr")
        val pending = call(pullRequest.name, "comments")
        val priorAction = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_pr"],"action":"headers"}}""")
        val receipts = mapOf("prior-action" to priorAction)
        val unrelatedInventoryRead = call(context.name, "repository")

        val plan = GitHubChecklistSchedule.select(
            listOf(context, pullRequest, directory),
            listOf(directory, context),
            receipts,
            listOf(pending),
            null,
            unrelatedInventoryRead,
            true
        )

        assertEquals(directory.name, plan.next?.name)
        assertEquals(json("""{"names":["github_pr"],"action":"comments"}"""), plan.next?.arguments)
        assertEquals(JsonPrimitive("ACTION_SCHEMA_DISCOVERY_REQUIRED"), plan.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
    }

    @Test fun anUnusedPrSchemaYieldsToAnExecutableReadBeforeRequestingAnotherSchema() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val pull = GitHubOperationTool.definition("github_pr")
        val hidden = ProviderEvent.ToolCall("reviews", pull.name, json("""{"action":"reviews","pull_number":17}"""))
        val ready = call()
        val receipts = linkedMapOf("comments-schema" to json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_pr"],"action":"comments"}}"""))
        val advertised = listOf(context, directory)
        val authorized = advertised + pull
        val first = select(listOf(hidden, ready), advertised, authorized, receipts)
        assertEquals(ready, first.next)
        assertEquals(JsonPrimitive("READY_READ_BEFORE_REDISCOVERY"), first.snapshot["selection_reason"])
        receipts["read"] = json("""{"trusted":true,"success":true,"tool":"github_context","arguments":${ready.arguments}}""")
        val second = select(listOf(hidden), advertised, authorized, receipts)
        assertEquals(directory.name, second.next?.name)
        assertEquals(JsonPrimitive("reviews"), second.next?.arguments?.get("action"))
    }

    @Test fun highDiscoveryShareConsumesAReadyReadWithoutStarvingTheHiddenOperation() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val pull = GitHubOperationTool.definition("github_pr")
        val hidden = ProviderEvent.ToolCall("reviews", pull.name, json("""{"action":"reviews","pull_number":17}"""))
        val ready = call()
        val rows = linkedMapOf(
            "schema" to json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_pr"],"action":"headers"}}"""),
            "headers" to json("""{"trusted":true,"success":true,"tool":"github_pr","arguments":{"action":"headers","pull_number":17}}""")
        )
        val advertised = listOf(context, directory)
        val authorized = advertised + pull
        val first = select(listOf(hidden, ready), advertised, authorized, rows)
        assertEquals(ready, first.next)
        assertEquals(JsonPrimitive("READY_READ_BEFORE_REDISCOVERY"), first.snapshot["selection_reason"])
        rows["read"] = json("""{"trusted":true,"success":true,"tool":"github_context","arguments":${ready.arguments}}""")
        val second = select(listOf(hidden, call(action = "efficiency")), advertised, authorized, rows)
        assertEquals(directory.name, second.next?.name)
        assertEquals(JsonPrimitive("reviews"), second.next?.arguments?.get("action"))
    }

    @Test fun partialReadSchemaDiscoveryValidatesSuppliedFieldsWithoutRequiringSelectors() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val pullRequest = GitHubOperationTool.definition("github_pr")
        val pending = call(pullRequest.name, "comments")
        val plan = GitHubChecklistSchedule.select(
            listOf(context, pullRequest, directory),
            listOf(directory, context),
            emptyMap(),
            listOf(pending),
            null,
            call(context.name, "repository"),
            true
        )
        assertEquals(directory.name, plan.next?.name)
        assertEquals(json("""{"names":["github_pr"]}"""), plan.next?.arguments)
        assertEquals(JsonPrimitive("EXACT_SCHEMA_DISCOVERY_REQUIRED"), plan.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])

        val invalid = pending.copy(arguments = json("""{"action":"comments","page":"two"}"""))
        val rejected = GitHubChecklistSchedule.select(
            listOf(context, pullRequest, directory),
            listOf(directory, context),
            emptyMap(),
            listOf(invalid),
            null,
            null,
            true
        )
        assertNull(rejected.next)
        assertEquals(JsonPrimitive("ACTION_ARGUMENTS_REJECTED"), rejected.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
    }

    @Test fun sixPreparedIndependentReadsContinueAfterUnrelatedOperationFailures() {
        val actions = listOf("resolve", "index", "efficiency", "capabilities", "repository", "recovery")
        val tools = listOf(context)
        val receipts = linkedMapOf("failed-pr" to json("""{"trusted":true,"success":false,"dispatched":false,"tool":"github_pr","arguments":{"action":"agent_merge_status","pull_number":2254,"expected_head_sha":"${"a".repeat(40)}"},"error_code":"INVALID_ARGUMENTS"}"""))
        val executed = mutableListOf<String>()
        repeat(6) {
            val candidates = GitHubSelfTestReads.available(tools, receipts.values.toList())
            val plan = select(candidates, tools, tools, receipts)
            assertEquals(JsonPrimitive(6 - it), plan.snapshot["admitted_candidate_count"])
            val next = requireNotNull(plan.next)
            executed += (next.arguments.getValue("action") as JsonPrimitive).content
            receipts[next.callId] = json("""{"trusted":true,"success":true,"tool":"${next.name}","arguments":${next.arguments},"result":{}}""")
        }
        assertEquals(actions.toSet(), executed.toSet())
        assertTrue(GitHubSelfTestReads.available(tools, receipts.values.toList()).isEmpty())
        assertEquals(JsonPrimitive(false), receipts.getValue("failed-pr")["success"])
    }

    @Test fun hiddenReadyToolIsDiscoveredByExactNameDespiteAnEarlierReceiptOrCatalogFailure() {
        val receipts = mapOf(
            "catalog" to json("""{"trusted":true,"success":false,"tool":"discover_available_tools","arguments":{},"error_code":"CATALOG_CONTRACT_CHANGED"}"""),
            "old-action" to json("""{"trusted":true,"success":true,"tool":"github_context","arguments":{"action":"resolve"}}""")
        )
        val plan = select(receipts = receipts)
        assertEquals(discovery.name, plan.next?.name)
        assertEquals(json("""{"names":["github_context"]}"""), plan.next?.arguments)
        assertEquals(JsonPrimitive("EXACT_SCHEMA_DISCOVERY_REQUIRED"), plan.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
        assertEquals(JsonPrimitive(true), plan.snapshot["catalog_denominator_unchanged"])
    }

    @Test fun currentIndependentReadExecutesWhileAnotherToolNeedsDiscovery() {
        val hidden = context.copy(name = "github_context__hidden")
        val visible = call()
        val plan = select(listOf(call(hidden.name), visible), listOf(discovery, context), listOf(discovery, hidden, context))
        assertEquals(visible, plan.next)
        assertEquals(JsonPrimitive(1), plan.snapshot["admitted_candidate_count"])
        assertEquals(JsonPrimitive(1), plan.snapshot["blocked_candidate_count"])
    }

    @Test fun unsuccessfulAndNonExposedSchemaAcquisitionRetainReasonsWithoutRetryLoops() {
        for (success in listOf(false, true)) {
            val receipts = mapOf("discovered" to json("""{"receipt_id":"discovered","trusted":true,"success":$success,"tool":"discover_available_tools","arguments":{"names":["github_context"]},"error_code":"SCHEMA_UNAVAILABLE"}"""))
            val plan = select(receipts = receipts)
            assertNull(plan.next)
            val row = plan.snapshot.getValue("candidates").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(if (success) "TOOL_NOT_ADVERTISED_AFTER_DISCOVERY" else "SCHEMA_DISCOVERY_FAILED"), row["admission"])
            assertEquals(JsonPrimitive("discovered"), row["discovery_receipt_id"])
            assertEquals(JsonPrimitive(false), row["selected"])
            assertEquals(JsonPrimitive(false), row["discovery_selected"])
        }
    }

    @Test fun budgetExcludedSchemaGetsOneExactActionRetryAndThenExecutes() {
        val actionDiscovery = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val receipts = linkedMapOf("batch" to json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_ci","github_context"]},"result":{"schema_budget_excluded":["github_context"]}}"""))
        val retry = select(advertised = listOf(actionDiscovery), receipts = receipts)
        assertEquals(json("""{"names":["github_context"],"action":"repository"}"""), retry.next?.arguments)
        assertEquals(JsonPrimitive("SCHEMA_BUDGET_RECOVERY_REQUIRED"), retry.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
        receipts["scoped"] = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":${retry.next!!.arguments},"result":{"schema_budget_excluded":[]}}""")
        assertEquals(call(), select(advertised = listOf(actionDiscovery, context), receipts = receipts).next)
        assertNull(select(advertised = listOf(actionDiscovery), receipts = receipts).next)
    }

    @Test fun repeatedBudgetExclusionExhaustsItsRecoveryWithoutLooping() {
        val receipts = linkedMapOf("batch" to json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_ci","github_context"]},"result":{"schema_budget_excluded":["github_context"]}}"""))
        val retry = requireNotNull(select(receipts = receipts).next)
        assertEquals(json("""{"names":["github_context"]}"""), retry.arguments)
        receipts["scoped"] = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":${retry.arguments},"result":{"schema_budget_excluded":["github_context"]}}""")
        val exhausted = select(receipts = receipts)
        assertNull(exhausted.next)
        assertEquals(JsonPrimitive("SCHEMA_BUDGET_RECOVERY_EXHAUSTED"), exhausted.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
        assertNull(select(receipts = receipts, acquire = false).next)
    }

    @Test fun successfulBatchWhoseSchemasLeftTheWireGetsOneTargetedAttempt() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array"},"action":{"type":"string"}}}"""))
        for (result in listOf("{}", """{"context_budget_excluded":["github_context"]}""")) {
            val receipts = linkedMapOf("batch" to json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_ci","github_context"]},"result":$result}"""))
            val scoped = requireNotNull(select(advertised = listOf(directory), receipts = receipts).next)
            assertEquals(json("""{"names":["github_context"],"action":"repository"}"""), scoped.arguments)
            receipts["scoped"] = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":${scoped.arguments}}""")
            assertNull(select(advertised = listOf(directory), receipts = receipts).next)
            assertEquals(call(), select(advertised = listOf(context, directory), receipts = receipts).next)
            assertNull(select(advertised = listOf(directory), authorized = listOf(directory), receipts = receipts).next)
        }
    }

    @Test fun successfulSingleNameDiscoveryGetsOneActionScopedRetryWhenTheSchemaIsStillHidden() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array"},"action":{"type":"string"}}}"""))
        val attempt = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_context"]}}""")
        val retry = select(advertised = listOf(directory), receipts = mapOf("first" to attempt))
        assertEquals(json("""{"names":["github_context"],"action":"repository"}"""), retry.next?.arguments)
        assertEquals(JsonPrimitive("ACTION_SCHEMA_DISCOVERY_REQUIRED"), retry.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])

        val exact = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":${retry.next!!.arguments}}""")
        val exhausted = select(advertised = listOf(directory), receipts = mapOf("first" to attempt, "exact" to exact))
        assertNull(exhausted.next)
        assertEquals(JsonPrimitive("TOOL_NOT_ADVERTISED_AFTER_DISCOVERY"), exhausted.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])

        val excluded = JsonObject(attempt + ("result" to json("""{"context_budget_excluded":["github_context"]}""")))
        val recover = select(advertised = listOf(directory), receipts = mapOf("first" to excluded))
        assertEquals(json("""{"names":["github_context"],"action":"repository"}"""), recover.next?.arguments)
    }

    @Test fun anotherSelectorCanReacquireAnEvictedActionOnlyAfterAnObservedRead() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array"},"action":{"type":"string"}}}"""))
        val branch = call(action = "commits").copy(arguments = json("""{"action":"commits","page":2}"""))
        val scoped = json("""{"names":["github_context"],"action":"commits"}""")
        val discovered = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":$scoped}""")
        val receipts = linkedMapOf("first" to discovered)
        assertNull(select(candidates = listOf(branch), advertised = listOf(directory), receipts = receipts).next)
        receipts["page-one"] = json("""{"trusted":true,"success":true,"tool":"github_context_inspect","arguments":{"action":"commits","page":1}}""")
        val reopened = requireNotNull(select(candidates = listOf(branch), advertised = listOf(directory), receipts = receipts).next)
        assertEquals(scoped, reopened.arguments)
        assertFalse(reopened.callId == "checklist-discovery-" + GitHubEvidenceBook.digest(scoped.toString()).take(20))
        assertEquals(reopened.callId, select(candidates = listOf(branch), advertised = listOf(directory), receipts = receipts).next?.callId)
        receipts["second"] = JsonObject(discovered.toMap())
        assertNull(select(candidates = listOf(branch), advertised = listOf(directory), receipts = receipts).next)
    }

    @Test fun completedDifferentReadCanReopenAPreviouslyDisplacedPullRequestAction() {
        val directory = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array"},"action":{"type":"string"}}}"""))
        val pr = GitHubOperationTool.definition("github_pr")
        val pending = call(pr.name, "copilot_tasks")
        val arguments = json("""{"names":["github_pr"],"action":"copilot_tasks"}""")
        val receipts = linkedMapOf(
            "scoped" to json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":$arguments}"""),
            "other-read" to json("""{"trusted":true,"success":true,"tool":"github_pr","arguments":{"action":"headers","pull_number":17}}""")
        )
        val result = select(listOf(pending), listOf(directory), listOf(directory, pr), receipts)
        assertEquals(arguments, result.next?.arguments)
        receipts["reopened"] = receipts.getValue("scoped")
        assertNull(select(listOf(pending), listOf(directory), listOf(directory, pr), receipts).next)
    }

    @Test fun anotherProjectedActionCanAcquireItsOwnSchemaOnlyOnce() {
        val actionDiscovery = discovery.copy(inputSchema = json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
        val receipts = linkedMapOf("resolve" to json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_context"],"action":"resolve"},"result":{}}"""))
        val retry = select(advertised = listOf(actionDiscovery), receipts = receipts)
        assertEquals(json("""{"names":["github_context"],"action":"repository"}"""), retry.next?.arguments)
        receipts["repository"] = json("""{"trusted":true,"success":false,"tool":"discover_available_tools","arguments":${retry.next!!.arguments},"error_code":"TOOL_NOT_AUTHORIZED"}""")
        assertNull(select(advertised = listOf(actionDiscovery), receipts = receipts).next)
    }

    @Test fun authorizedAdvertisedFacadeIsPreferredOnlyWithinTheSelectedConnection() {
        val full = GitHubOperationTool.definition("github_context", "github_context__github_api")
        val inspect = GitHubOperationTool.definition("github_context_inspect", "github_context_inspect__github_api")
        val other = inspect.copy(name = "github_context_inspect__other")
        val request = call(full.name)
        val tools = listOf(discovery, full, inspect, other)
        val admitted = select(listOf(request), listOf(discovery, other, inspect), tools)
        assertEquals(inspect.name, admitted.next?.name)
        assertEquals(request.arguments, admitted.next?.arguments)
        assertEquals(inspect.name, select(listOf(request), listOf(inspect), tools, planned = request, acquire = false).next?.name)
        assertEquals(discovery.name, select(listOf(request), listOf(discovery, other), tools).next?.name)
        assertEquals(discovery.name, select(listOf(request), listOf(discovery, inspect), listOf(discovery, full)).next?.name)
        assertNull(select(listOf(request), listOf(inspect), listOf(inspect)).next)
    }

    @Test fun completedFacadeReadDoesNotReappearAsAFullToolCandidate() {
        val full = GitHubOperationTool.definition("github_context", "github_context__github_api")
        val inspect = GitHubOperationTool.definition("github_context_inspect", "github_context_inspect__github_api")
        val receipt = json("""{"trusted":true,"success":true,"tool":"${inspect.name}","arguments":{"action":"repository"},"result":{}}""")
        val remaining = GitHubSelfTestReads.available(listOf(full, inspect), listOf(receipt))
        assertFalse(remaining.any { it.arguments["action"] == JsonPrimitive("repository") })
        val otherConnection = JsonObject(receipt + ("tool" to JsonPrimitive("github_context_inspect__other")))
        assertTrue(GitHubSelfTestReads.available(listOf(full, inspect), listOf(otherConnection)).any { it.arguments["action"] == JsonPrimitive("repository") })
    }

    @Test fun unavailableDiscoveryAndInvalidActionContractsNeverDispatchOrVanish() {
        val absent = select(advertised = emptyList())
        assertNull(absent.next)
        assertEquals(JsonPrimitive("DISCOVERY_TOOL_NOT_ADVERTISED"), absent.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
        val pr = GitHubOperationTool.definition("github_pr")
        val invalid = ProviderEvent.ToolCall("invalid", pr.name, json("""{"action":"agent_merge_status","pull_number":2254,"expected_head_sha":"${"a".repeat(40)}"}"""))
        val rejected = select(listOf(invalid), listOf(discovery, pr), listOf(discovery, pr))
        assertNull(rejected.next)
        assertEquals(JsonPrimitive("ACTION_ARGUMENTS_REJECTED"), rejected.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
    }

    @Test fun verificationAndCleanupReservesCannotFundNewReadsOrSchemaDiscovery() {
        assertNull(select(advertised = listOf(context), acquire = false).next)
        assertNull(select(acquire = false).next)
        val admittedVerification = call()
        assertEquals(admittedVerification, select(advertised = listOf(context), planned = admittedVerification, acquire = false).next)
        assertNull(select(planned = admittedVerification, acquire = false).next)
    }

    @Test fun finalAdmissionPlanMustMatchTheExactCurrentReceiptContents() {
        val original = mapOf("same-id" to json("""{"success":false}"""))
        val plan = select(receipts = original).snapshot
        assertEquals(plan, GitHubChecklistSchedule.current(plan, original))
        assertNull(GitHubChecklistSchedule.current(plan, original + ("new-id" to json("{}"))))
        assertNull(GitHubChecklistSchedule.current(plan, mapOf("same-id" to json("""{"success":true}"""))))
        assertFalse(plan.getValue("candidates").jsonArray.isEmpty())
    }

    @Test fun nineSchemaLookupsCannotStarveTheFirstAuthorizedInventoryPage() {
        val receipts = linkedMapOf("read" to json("""{"trusted":true,"success":true,"tool":"github_context","arguments":{"action":"resolve"}}"""))
        repeat(9) { index ->
            receipts["schema-$index"] = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_pr"],"action":"schema_$index"}}""")
        }
        val catalog = ProviderEvent.ToolCall("first-catalog", discovery.name, json("{}"))
        val plan = GitHubChecklistSchedule.select(listOf(context, discovery), listOf(context, discovery), receipts, listOf(call()), null, catalog, true)
        assertEquals(catalog, plan.next)
        assertEquals(JsonPrimitive("FIRST_CATALOG_PAGE"), plan.snapshot["selection_reason"])
        val reserve = GitHubChecklistSchedule.select(listOf(context, discovery), listOf(context, discovery), receipts, listOf(call()), null, catalog, false)
        assertNull(reserve.next)
    }

    @Test fun exactIssuedPagePrecedesFreshMetadataAndReconstructsTheSameQueue() {
        val release = GitHubOperationTool.definition("github_release")
        val page = ProviderEvent.ToolCall("tags-two", release.name, json("""{"action":"tags","page":2,"per_page":10}"""))
        val issuer = json("""{"trusted":true,"success":true,"tool":"github_release","arguments":{"action":"tags","page":1,"per_page":10},"result":{"continuation_call":{"tool":"github_release","arguments":${page.arguments}},"local_page_complete":true}}""")
        val receipts = mapOf("tags-one" to issuer)
        fun plan(rows: Map<String, JsonObject>) = GitHubChecklistSchedule.select(listOf(context, release), listOf(context, release), rows, listOf(call(), page), call(), null, true)
        val first = plan(receipts)
        assertEquals(page, first.next)
        assertEquals(JsonPrimitive("ISSUED_PENDING_PAGE"), first.snapshot["selection_reason"])
        val restored = plan(Json.parseToJsonElement(JsonObject(receipts).toString()).jsonObject.mapValues { it.value.jsonObject })
        assertEquals(first.next, restored.next)
        assertEquals(first.snapshot["pending_queue_sha256"], restored.snapshot["pending_queue_sha256"])
        assertEquals(JsonPrimitive(1), first.snapshot["pending_ready_count"])
    }

    @Test fun expiringIssuedPagesPrecedeARecentlyAcquiredSchemaAndRetainTheExactRecipe() {
        val release = GitHubOperationTool.definition("github_release")
        val page = ProviderEvent.ToolCall("tags-two", release.name, json("""{"action":"tags","page":2,"per_page":10}"""))
        val issuer = json("""{"trusted":true,"success":true,"tool":"github_release","arguments":{"action":"tags","page":1,"per_page":10},"result":{"continuation_call":{"tool":"github_release","arguments":${page.arguments}},"local_page_complete":true,"pagination_progress":{"continuation_expiry":110000}}}""")
        val schema = json("""{"trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_context"]}}""")
        fun plan(rows: Map<String, JsonObject>, now: Long) = GitHubChecklistSchedule.select(listOf(context, release), listOf(context, release), rows, listOf(call(), page), call(), null, true, now)
        val ledger = GitHubReceiptLedger()
        ledger["tags"] = issuer
        ledger["schema"] = schema
        val before = plan(ledger.snapshot(), 20_000)
        assertEquals(call(), before.next)
        val urgent = plan(ledger.snapshot(), 100_000)
        assertEquals(page, urgent.next)
        assertEquals(JsonPrimitive("EXPIRING_PENDING_PAGE"), urgent.snapshot["selection_reason"])
        assertEquals(JsonPrimitive(110_000), urgent.snapshot["next_page_expiry_ms"])
        val expired = plan(ledger.snapshot(), 110_001)
        assertEquals(page, expired.next)
        assertEquals(JsonPrimitive("EXPIRED_PAGE_RECOVERY"), expired.snapshot["selection_reason"])
        assertEquals(JsonPrimitive(1), expired.snapshot["pending_expired_count"])
        ledger["tags"] = JsonObject(issuer + ("trusted" to JsonPrimitive(false)))
        assertEquals(call(), plan(ledger.snapshot(), 110_001).next)
    }

    @Test fun admissionEvidenceBecomesStaleWhenCallAllowanceOrReservesChange() {
        val plan = JsonObject(select(advertised = listOf(context)).snapshot + ("selection_budget" to json("""{"remaining_calls_known":true,"remaining_calls":12,"verification_reserve":2,"cleanup_reserve":4}""")))
        assertTrue(GitHubChecklistSchedule.budgetMatches(plan, 12, 2, 4))
        assertFalse(GitHubChecklistSchedule.budgetMatches(plan, 11, 2, 4))
        assertFalse(GitHubChecklistSchedule.budgetMatches(plan, null, 2, 4))
        assertFalse(GitHubChecklistSchedule.budgetMatches(plan, 12, 3, 4))
        assertFalse(GitHubChecklistSchedule.budgetMatches(plan, 12, 2, 5))
    }
}
