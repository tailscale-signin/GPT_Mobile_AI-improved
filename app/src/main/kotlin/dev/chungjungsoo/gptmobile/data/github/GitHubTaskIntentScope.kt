package dev.chungjungsoo.gptmobile.data.github

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A restriction inherited from accepted task state, never from model tool arguments. */
internal class GitHubTaskIntentScope(private val contract: JsonObject, private val parent: GitHubTaskIntentScope? = null) : AbstractCoroutineContextElement(Key) {
    private fun requireFiles(arguments: JsonObject) {
        parent?.requireFiles(arguments)
        val native = JsonObject(arguments + ("action" to JsonPrimitive("commit_files")))
        GitHubIntentAdmission.rejection(contract, "github", native)?.let { reason ->
            throw GitHubReadValidation(
                reason,
                buildJsonObject {
                    put("message", "The original task restriction prevents publishing this retained patch. The saved stage and its exact targets remain available.")
                    put("failed_stage", "task_intent_admission")
                    put("reason_code", reason)
                    put("dispatched", false)
                    put("intent_source_sha256", contract.getValue("source_sha256"))
                }
            )
        }
    }

    companion object Key : CoroutineContext.Key<GitHubTaskIntentScope> {
        /** Called by the physical commit owner after resolving the task-owned stage. */
        suspend fun requireCommit(arguments: JsonObject) {
            currentCoroutineContext()[Key]?.requireFiles(arguments)
        }
    }
}
