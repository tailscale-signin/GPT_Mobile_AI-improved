package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Decides whether an answer that the model finished appears above the app's own report.
 *
 * The check of an answer adds marks and gaps. It never decides whether the person sees the answer: a check that
 * failed, ran out of time or returned an unreadable list says nothing about the text. The draft keeps its
 * "unverified" heading, never becomes proof and never completes a task.
 */
internal object GitHubDraftDelivery {
    /** The saved state of one answer. App-written summaries and cut-off replies never get one. */
    enum class State { FINISHED, SHOWN }

    /** Every reason to hold a finished draft back. A failed check is deliberately not one of them. */
    enum class Hold {
        /** The model did not finish an answer in this publication, or the text is app-written. */
        NO_FINISHED_DRAFT,

        /** Continue already has this exact answer above it. */
        ALREADY_SHOWN,

        /** The person asked for an exact output format, which has its own delivery. */
        REQUESTED_FORMAT,

        /** The tool test, the issue checkpoint and the package repair print their own report. */
        SEPARATE_REPORT,

        /** Work of this run can still change what the draft describes. */
        UNSETTLED_WORK,

        /** The person has to decide something first, or the task is blocked. */
        PENDING_DECISION,

        /** The draft could contain data from a revoked, foreign or failed read. */
        UNTRUSTED_EVIDENCE
    }

    fun hold(
        draft: String?,
        finished: Boolean,
        alreadyShown: Boolean,
        requestedFormat: Boolean,
        separateReport: Boolean,
        unsettled: Boolean,
        report: JsonObject,
        receipts: Collection<JsonObject>
    ): Hold? = when {
        draft.isNullOrBlank() || !finished -> Hold.NO_FINISHED_DRAFT
        alreadyShown -> Hold.ALREADY_SHOWN
        requestedFormat -> Hold.REQUESTED_FORMAT
        separateReport || report["verification_strategy"] == JsonPrimitive("READ_ONLY_ISSUE_CHECKPOINT") || "test_checklist" in report -> Hold.SEPARATE_REPORT
        unsettled || report["owned_descendants_settled"] != JsonPrimitive(true) -> Hold.UNSETTLED_WORK
        report["task_outcome"] in undecided -> Hold.PENDING_DECISION
        !GitHubAnswerPresentation.canShowDraft(receipts) -> Hold.UNTRUSTED_EVIDENCE
        else -> null
    }

    /** Holds a digest only. The text itself stays in the protected claim checkpoint. */
    fun record(binding: String, draft: String, state: State): JsonObject = buildJsonObject {
        put("schema", SCHEMA)
        put("binding", binding)
        put("draft_sha256", GitHubEvidenceBook.digest(draft))
        put("state", state.name)
    }

    fun state(record: JsonObject?, draft: String): State? {
        if (record?.get("schema") != JsonPrimitive(SCHEMA) || record["draft_sha256"] != JsonPrimitive(GitHubEvidenceBook.digest(draft))) return null
        return State.entries.firstOrNull { record["state"] == JsonPrimitive(it.name) }
    }

    /** Earlier versions replaced a finished answer with the fallback report and kept no record of the answer. */
    fun hiddenByEarlierVersion(verdict: JsonObject?): Boolean =
        verdict != null &&
            ("fallback" in verdict || verdict["verification_internal_error"] == JsonPrimitive(true)) &&
            "original_failure" !in verdict &&
            (verdict[GitHubAcceptancePublicationEvidence.KEY] as? JsonObject)?.get("acceptance_publication_entry") ==
            JsonPrimitive(GitHubAcceptancePublicationEvidence.Entry.COMPLETED_DRAFT.name)

    private const val SCHEMA = "github.draft-delivery.v1"
    private val undecided = setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("WAITING_FOR_APPROVAL"), JsonPrimitive("REJECTED"))
}
