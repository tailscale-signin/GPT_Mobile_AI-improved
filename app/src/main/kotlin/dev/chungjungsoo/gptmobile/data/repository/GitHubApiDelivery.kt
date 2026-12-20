package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.github.GitHubFailurePresentation
import dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Only local, undispatched repository selection failures can add a status to an ordinary chat. */
internal class GitHubAdmissionDelivery(private val profileToolsDisabled: Boolean, private val chatToolsDisabled: Boolean) {
    fun status(error: ApiState.Error): String? {
        val details = error.failureDetails ?: return null
        if (error.errorCode != "REPOSITORY_TARGET_UNVERIFIED" ||
            error.taskOutcome != "BLOCKED" ||
            error.providerLimit != null ||
            details["failure_origin"] != JsonPrimitive("APPLICATION") ||
            details["failed_stage"] != JsonPrimitive("repository_admission") ||
            details["dispatched"] != JsonPrimitive(false) ||
            details["remote_acceptance"] != JsonPrimitive("NO") ||
            details["request_replay_allowed"] != JsonPrimitive(false) ||
            details["requires_reconciliation"] == JsonPrimitive(true)
        ) {
            return null
        }
        val reason = when {
            profileToolsDisabled && chatToolsDisabled -> "Tools are disabled for both this profile and this chat."
            profileToolsDisabled -> "Tools are disabled for this profile."
            chatToolsDisabled -> "Tools are disabled for this chat."
            else -> "This profile needs a single GitHub repository and connection for this request."
        }
        val action = if (profileToolsDisabled || chatToolsDisabled) {
            "If you want this profile to access GitHub, review the tool settings and select the intended connection and repository."
        } else {
            "Select the intended GitHub connection and repository for this profile before continuing."
        }
        return "$reason This profile sent no repository request during this check.\n\n$action"
    }
}

/** Covers preparation failures as well as the agent loop, while preserving the original failure metadata. */
internal fun Flow<ApiState>.withGitHubApiDelivery(enabled: Boolean, runId: String? = null, admission: GitHubAdmissionDelivery? = null): Flow<ApiState> {
    if (!enabled && admission == null) return this
    val upstream = this
    return flow {
        // A status may occupy the visible surface without satisfying delivery.
        // Keep the two facts separate so a trailing Done cannot promote a notice.
        var visible = false
        var answerDelivered = false
        var failed = false
        var done = false
        suspend fun ensureVisible(error: ApiState.Error? = null, status: String? = null) {
            if (visible) return
            if (error?.providerLimit?.mayWait == true) {
                emit(ApiState.ProgressCheckpoint("The provider limited this request before accepting it. The saved request is being checked for a safe wait and resume.", invocationId = error.invocationId))
                visible = true
                return
            }
            val text = status ?: githubFailureDeliveryText(error)
            runId?.let { run ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.traceOutput(run, dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceBoundary.REDUCER, text, invocationId = error?.invocationId, outputOrigin = dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR)
                }
            }
            emit(ApiState.Success(text, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR, error?.invocationId)))
            visible = true
        }
        // Ordinary and Multi chats keep their own lifecycle, exceptions and terminal states.
        if (!enabled) {
            upstream.collect { state ->
                if (state is ApiState.Success && state.textChunk.isNotBlank()) visible = true
                if (!visible && state is ApiState.Error) admission?.status(state)?.let { ensureVisible(state, it) }
                emit(state)
            }
            return@flow
        }
        upstream.catch { error ->
            if (dev.chungjungsoo.gptmobile.data.agent.memoryDeferred(error) != null) throw error
            if (error is CancellationException || error !is Exception || error is dev.chungjungsoo.gptmobile.data.research.ResearchProviderDeferred) throw error
            val classified = ErrorClassification.classify(error)
            val detail = dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partialOutput = answerDelivered)
            emit(ApiState.Error(detail?.message ?: classified.userMessage, errorCode = detail?.code ?: classified.errorCode, failureDetails = detail?.failureDetails))
        }.collect { state ->
            if (done) return@collect
            when (state) {
                is ApiState.Success -> if (!failed) {
                    if (state.textChunk.isNotBlank()) {
                        visible = true
                        if (state.lineage.origin != OutputOrigin.SYSTEM_ERROR && state.lineage.origin != OutputOrigin.PROGRESS_NOTICE) {
                            answerDelivered = true
                        }
                    }
                    emit(state)
                }
                is ApiState.Error -> if (!failed) {
                    ensureVisible(state, admission?.status(state))
                    failed = true
                    emit(state)
                }
                is ApiState.Done -> {
                    if (!answerDelivered && !failed) {
                        ensureVisible()
                        emit(
                            ApiState.Error(
                                "No verified final answer was delivered.",
                                errorCode = "FINAL_RESPONSE_REQUIRED",
                                failureDetails = buildJsonObject { put("failed_stage", "delivery") }
                            )
                        )
                    }
                    done = true
                    emit(state)
                }
                else -> emit(state)
            }
        }
        if (!done) {
            ensureVisible()
            if (!failed) {
                emit(
                    ApiState.Error(
                        "The workflow ended before its final status was delivered.",
                        errorCode = "GITHUB_RUN_INTERRUPTED",
                        failureDetails = buildJsonObject { put("failed_stage", "delivery") }
                    )
                )
            }
            emit(ApiState.Done)
        }
    }
}

internal fun githubFailureDeliveryText(error: ApiState.Error?): String {
    val details = error?.failureDetails
    val uncertain = details?.get("requires_reconciliation") == JsonPrimitive(true) ||
        details?.get("remote_acceptance") == JsonPrimitive("UNKNOWN")
    if (uncertain) {
        return GitHubFailurePresentation.explain(error.errorCode.orEmpty(), details, authorityChanged = false, uncertainOutcome = true).text()
    }
    if (details?.get("failure_origin") == JsonPrimitive("local_recovery")) {
        return "The saved task could not resume. This recovery attempt was blocked before dispatch and earlier tool results remain retained. Review the recorded recovery condition before continuing."
    }
    val unsent = details?.get("dispatched") == JsonPrimitive(false) && details["remote_acceptance"] == JsonPrimitive("NO")
    if (unsent) {
        // This is evidence for the rejected request only. Earlier operations may already be settled.
        if (details["failed_stage"] == JsonPrimitive("repository_admission")) {
            val repair = when (error.errorCode) {
                "GITHUB_REF_UNAVAILABLE" -> "Refresh the selected branch or commit and confirm it belongs to this repository."
                "GITHUB_REPOSITORY_UNAVAILABLE" -> "Refresh access or change the selected repository."
                else -> "Check the selected GitHub account, connection and repository before continuing."
            }
            return "This repository request was blocked before execution. $repair"
        }
        return GitHubFailurePresentation.explain(error.errorCode.orEmpty(), details, authorityChanged = false, uncertainOutcome = false).text()
    }
    return "The GitHub request stopped before a verified result was delivered. Review the recorded failure before resuming. Saved action outcomes must be reconciled before any uncertain operation is repeated."
}
