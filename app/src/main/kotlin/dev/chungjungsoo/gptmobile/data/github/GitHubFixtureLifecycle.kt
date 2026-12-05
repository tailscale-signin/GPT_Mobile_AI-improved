package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** A typed view of the existing durable record, not a second mutation journal. */
internal object GitHubFixtureLifecycle {
    enum class Phase {
        CREATION_PENDING,
        READY,
        PUBLICATION_PENDING,
        APPROVAL_PENDING,
        WORKFLOW_PENDING,
        WORKFLOW_ASSOCIATED,
        DELETION_PENDING,
        COMPLETED,
        INVALID
    }

    fun phase(record: JsonObject): Phase {
        val ownership = record["ownership_verified"]
        val cleanup = record["cleanup_started"] == JsonPrimitive(true)
        val publication = record["pending_commit"]
        val approval = record["pending_approval"]
        val workflow = record["workflow_dispatch"]
        val invalidPublication = publication != null && publication !is JsonObject
        val invalidApproval = approval != null && approval !is JsonObject
        val invalidWorkflow = workflow != null && workflow !is JsonObject
        val orphanedApproval = approval != null && publication == null
        val overlappingMutation = workflow != null && publication != null
        if (invalidPublication || invalidApproval || invalidWorkflow || orphanedApproval || overlappingMutation) return Phase.INVALID
        return when (record["status"]) {
            JsonPrimitive("CREATION_PENDING") ->
                if (ownership == JsonPrimitive(false) && !cleanup && publication == null && workflow == null) Phase.CREATION_PENDING else Phase.INVALID
            JsonPrimitive("COMPLETED") ->
                if (
                    ownership == JsonPrimitive(true) &&
                    cleanup &&
                    publication == null &&
                    (record["cleanup_receipt"] as? JsonObject)?.get("absence_verified") == JsonPrimitive(true)
                ) {
                    Phase.COMPLETED
                } else {
                    Phase.INVALID
                }
            JsonPrimitive("DELETE_PENDING") ->
                if (ownership == JsonPrimitive(true) && cleanup && publication == null) Phase.DELETION_PENDING else Phase.INVALID
            JsonPrimitive("RUNNING") -> when {
                ownership != JsonPrimitive(true) || cleanup || record["commits"] !is JsonArray -> Phase.INVALID
                approval != null -> Phase.APPROVAL_PENDING
                publication != null -> Phase.PUBLICATION_PENDING
                workflow is JsonObject -> when (workflow["status"]) {
                    JsonPrimitive("DISPATCH_PENDING"), JsonPrimitive("RUN_ASSOCIATION_UNVERIFIED") ->
                        if (workflow["run_id"] == null) Phase.WORKFLOW_PENDING else Phase.INVALID
                    JsonPrimitive("DISPATCH_ACCEPTED") ->
                        if ((workflow["run_id"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true) Phase.WORKFLOW_ASSOCIATED else Phase.INVALID
                    else -> Phase.INVALID
                }
                else -> Phase.READY
            }
            else -> Phase.INVALID
        }
    }

    fun requirePhase(record: JsonObject, vararg allowed: Phase) {
        val observed = phase(record)
        require(observed in allowed) { "FIXTURE_RECONCILE_REQUIRED: Fixture lifecycle is ${observed.name}; retain the saved operation and reconcile it before another mutation." }
    }
}
