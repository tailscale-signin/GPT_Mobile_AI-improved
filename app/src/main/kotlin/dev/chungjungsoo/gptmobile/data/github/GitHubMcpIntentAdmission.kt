package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Map reviewed official MCP effects to the original-task restrictions; never grants execution. */
internal object GitHubMcpIntentAdmission {
    fun rejection(contract: JsonObject, operation: String, arguments: JsonObject): String? {
        val action = when (operation) {
            "push_files" -> "commit_files"
            "create_or_update_file" -> "update_file"
            "issue_write" -> when ((arguments["method"] as? JsonPrimitive)?.content) {
                "create" -> "create_issue"
                "update" -> "update_issue"
                else -> return "TASK_INTENT_EFFECTS_UNVERIFIED"
            }
            "assign_copilot_to_issue", "assign_copilot_to_issue_with_intent", "create_pull_request_with_copilot" -> "copilot_create_task"
            else -> operation
        }
        val native = arguments.toMutableMap().apply {
            this["action"] = JsonPrimitive(action)
            arguments["pullNumber"]?.let { this["pull_number"] = it }
            arguments["issueNumber"]?.let { this["issue_number"] = it }
            if (operation == "create_pull_request_with_copilot") this["create_pull_request"] = JsonPrimitive(true)
            if (operation == "delete_file") {
                this["action"] = JsonPrimitive("commit_files")
                this["files"] = JsonArray(listOf(JsonObject(mapOf("path" to (arguments["path"] ?: JsonPrimitive("")), "delete" to JsonPrimitive(true)))))
            }
        }
        // A remote merge has no native CI-inventory guard. An unresolved CI
        // condition must remain blocked instead of inheriting that local proof.
        GitHubIntentAdmission.rejection(contract, "github", JsonObject(native), nativeMergeGuarded = false)?.let { return it }
        if (operation == "update_pull_request" && arguments["draft"] == JsonPrimitive(false)) {
            GitHubIntentAdmission.rejection(contract, "github", JsonObject(native + ("action" to JsonPrimitive("mark_ready_for_review"))), nativeMergeGuarded = false)?.let { return it }
        }
        if (operation in setOf("create_issue", "update_issue", "issue_write") && GitHubMcpRepositoryTool.requiresCopilotConsent(operation, arguments)) {
            GitHubIntentAdmission.rejection(contract, "github", JsonObject(native + ("action" to JsonPrimitive("copilot_create_task"))), nativeMergeGuarded = false)?.let { return it }
        }
        return null
    }
}
