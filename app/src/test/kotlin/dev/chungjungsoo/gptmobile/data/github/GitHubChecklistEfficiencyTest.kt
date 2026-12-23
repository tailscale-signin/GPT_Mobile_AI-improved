package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A 73-call read-only audit spent 40 calls on schema lookups and nine pages on a 40,000-run history. */
class GitHubChecklistEfficiencyTest {
    private val task = "Test all GitHub tools read only"
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val native = listOf("github_ci", "github_context", "github_context_inspect", "github_issue", "github_pr", "github_pr_inspect", "github_read", "github_release", "github_repository", "github_search")
        .map { GitHubOperationTool.definition(it, "${it}__github_api") }
    private val discover = AgentToolDefinition(
        ProgressiveToolCatalog.NAME,
        "Find tools",
        json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"},"catalog_only":{"type":"boolean"},"inventory_cursor":{"type":"integer"},"inventory_version":{"type":"string"}},"additionalProperties":false}""")
    )
    private val authorized = native + discover

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun ProviderEvent.ToolCall.action() = (arguments["action"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun ProviderEvent.ToolCall.isLookup() = name == ProgressiveToolCatalog.NAME && "names" in arguments
    private fun ProviderEvent.ToolCall.isRunHistory() = name.startsWith("github_ci") && action() == "runs" && "commit_sha" !in arguments

    private fun result(call: ProviderEvent.ToolCall): JsonObject {
        val page = (call.arguments["page"] as? JsonPrimitive)?.intOrNull ?: 1
        return when {
            call.isLookup() -> json("""{"schema":"tools.discovery.v1"}""")
            call.name == ProgressiveToolCatalog.NAME -> buildJsonObject {
                put(
                    "authorized_inventory",
                    JsonArray(
                        native.map {
                            buildJsonObject {
                                put("name", it.name)
                                put("semantic_schema_fingerprint", ToolContractFingerprint.definition(it))
                                put("invocation_contract_version", it.contractVersion.toString())
                            }
                        }
                    )
                )
                put("inventory_version", "v1")
                put("authorized_tool_count", native.size)
                put("inventory_offset", 0)
                put("returned", native.size)
                put("has_more", false)
            }
            call.action() == "status" -> json("""{"branch":"main","commit_sha":"$base"}""")
            call.name.startsWith("github_pr") && call.action() == "list" ->
                json("""{"pull_requests":[{"number":7,"state":"open","created_at":"2026-12-21T00:00:00Z","head":{"sha":"$head","ref":"f"},"base":{"sha":"$base","ref":"main"}}],"has_more":false,"page":1}""")
            call.isRunHistory() -> JsonObject(
                json("""{"workflow_runs":[{"id":${100 + page},"head_sha":"$base","status":"completed","conclusion":"skipped"}],"total_count":40000,"has_more":true,"page":$page}""") +
                    ("continuation_call" to JsonObject(mapOf("tool" to JsonPrimitive(call.name), "arguments" to JsonObject(call.arguments + ("page" to JsonPrimitive(page + 1))))))
            )
            call.name.startsWith("github_ci") && call.action() == "runs" ->
                json("""{"workflow_runs":[{"id":11,"head_sha":"$head","status":"completed","conclusion":"failure"}],"total_count":1,"has_more":false,"page":1}""")
            else -> json("""{"items":[],"has_more":false,"page":1}""")
        }
    }

    private fun receipt(call: ProviderEvent.ToolCall, index: Int): JsonObject = buildJsonObject {
        for (flag in listOf("trusted", "success", "verification_eligible", "dispatched")) put(flag, true)
        put("receipt_id", "receipt-$index")
        put("call_id", call.callId)
        put("binding", "connection")
        put("repository", "owner/repo")
        put("branch", "main")
        put("evidence_origin", "LIVE")
        put("tool", call.name)
        put("arguments", call.arguments)
        put("result", result(call))
        put("observed_at_ms", 1_000L + index)
    }

    /** Drive planning exactly as a read-only session does: bind one contract, fit, schedule, observe. */
    private fun audit(allowance: Int, bind: Boolean = true, unlimited: Boolean = false, task: String = this.task): Pair<List<ProviderEvent.ToolCall>, Map<String, JsonObject>> {
        val receipts = linkedMapOf<String, JsonObject>()
        val calls = mutableListOf<ProviderEvent.ToolCall>()
        var acquired = emptyList<AgentToolDefinition>()
        for (index in 0 until allowance) {
            val remaining = if (unlimited) null else allowance - index
            val pinned = if (receipts.isEmpty() || !bind) {
                null
            } else {
                GitHubTestChecklist.focusRead(task, authorized, authorized, receipts, remaining, 2, NOW)?.let { read ->
                    GitHubActionSchema.project(native.single { it.name == read.name }, read.action())
                }
            }
            val first = if (receipts.isEmpty()) listOf(native[1]) else emptyList()
            val advertised = (listOfNotNull(pinned) + first + acquired + discover).distinctBy { it.name }
            val next = GitHubTestChecklist.schedule(task, authorized, advertised, receipts, remaining, verificationReserve = 2, nowMillis = NOW).next ?: break
            if (next.isLookup()) {
                val action = next.action().takeIf(String::isNotBlank)
                acquired = (next.arguments["names"] as JsonArray).map { name -> native.single { it.name == (name as JsonPrimitive).content } }
                    .map { tool -> action?.let { GitHubActionSchema.project(tool, it) } ?: tool }
            }
            val call = next.copy(callId = "${next.callId}-$index")
            calls += call
            receipts[call.callId] = receipt(call, index)
        }
        return calls to receipts
    }

    @Test fun everyReadUsesItsLocallyVerifiedContractInsteadOfAnotherLookup() {
        val (calls, _) = audit(allowance = 73)
        val reads = calls.filterNot { it.name == ProgressiveToolCatalog.NAME }
        assertEquals("The verified catalog is read once", 1, calls.size - reads.size)
        assertTrue(calls.none { it.isLookup() })
        assertEquals("No read is repeated", reads.size, reads.distinctBy { it.name to it.arguments }.size)
        val covered = reads.map { it.name.substringBefore("__").removeSuffix("_inspect") to it.action() }.toSet()
        for (required in listOf(
            "github_context" to "checks",
            "github_context" to "commits",
            "github_ci" to "jobs",
            "github_ci" to "failure",
            "github_ci" to "workflows",
            "github_pr" to "context",
            "github_pr" to "reviews",
            "github_pr" to "threads",
            "github_issue" to "list",
            "github_release" to "tags",
            "github_search" to "search"
        )) {
            assertTrue("$required was not exercised by $covered", required in covered)
        }
    }

    @Test fun discoveryRemainsAvailableWhenNoContractFitsTheRound() {
        val (calls, _) = audit(allowance = 12, bind = false)
        assertTrue(calls.any { it.isLookup() })
        assertTrue(calls.any { !it.isLookup() && it.name != ProgressiveToolCatalog.NAME && it.action() != "status" })
    }

    @Test fun aHistoryThatCannotFitTheAllowanceIsSampledAndReportedAsUnfinished() {
        val (calls, receipts) = audit(allowance = 73)
        assertEquals(listOf(null, 2, 3), calls.filter { it.isRunHistory() }.map { (it.arguments["page"] as? JsonPrimitive)?.intOrNull })
        val runs = GitHubTestChecklist.inventoryCoverage(receipts, 20).map { it.jsonObject }.single { it["operation"] == JsonPrimitive("runs") && it["total"] == JsonPrimitive("40000") }
        assertEquals(JsonPrimitive(false), runs["fits_remaining_call_budget"])
        assertFalse(runs["coverage"] == JsonPrimitive("retrieval complete at observation"))
        assertTrue("The exact next page stays resumable", GitHubTestChecklist.pendingPages(receipts).any { (it["arguments"] as JsonObject)["page"] == JsonPrimitive(4) })
        assertFalse(GitHubTestChecklist.capabilitiesComplete(task, receipts, native))
    }

    @Test fun unlimitedCallsDoNotTurnACapabilityAuditIntoAHistoryExport() {
        assertEquals(3, audit(allowance = 48, unlimited = true).first.count { it.isRunHistory() })
    }

    @Test fun anInventoryRequestedByNameKeepsPagingWhileCallsRemain() {
        val request = "$task and collect all workflow runs"
        assertTrue(audit(allowance = 48, unlimited = true, task = request).first.count { it.isRunHistory() } > 3)
    }

    private companion object {
        const val NOW = 5_000L
    }
}
