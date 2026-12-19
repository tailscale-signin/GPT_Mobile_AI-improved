package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Observed control state is bound to the same task and checkpoint as its job. */
@Serializable
data class GatewayEngineeringPause(
    val schema: String = "",
    val status: String = "",
    @SerialName("pause_id") val pauseId: String = "",
    @SerialName("job_id") val jobId: String = "",
    @SerialName("request_id") val requestId: String = "",
    val repository: String = "",
    val branch: String = "",
    @SerialName("task_scope") val taskScope: String = "",
    @SerialName("checkpoint_revision") val checkpointRevision: Int = -1,
    @SerialName("request_revision") val requestRevision: Int = -1,
    @SerialName("requested_at") val requestedAt: Double? = null,
    @SerialName("confirmed_revision") val confirmedRevision: Int? = null,
    @SerialName("confirmed_at") val confirmedAt: Double? = null,
    @SerialName("resumed_revision") val resumedRevision: Int? = null,
    @SerialName("resumed_at") val resumedAt: Double? = null,
    val phase: String? = null,
    @SerialName("head_sha") val headSha: String? = null,
    val reason: String? = null
)

/** This projection never grants merge approval or substitutes a source selection. */
object GatewayEngineeringControlPolicy {
    const val FRESH_OBSERVATION_MILLIS = 30_000L
    enum class Status { AVAILABLE, PAUSE_PENDING, PAUSED, UNCONFIRMED, TERMINAL }

    data class Snapshot(
        val jobId: String,
        val requestId: String?,
        val repository: String,
        val branch: String,
        val taskScope: String?,
        val state: String,
        val revision: Int,
        val headSha: String?,
        val acceptedOwner: Boolean,
        val supported: Boolean,
        val deadline: Double,
        val observedAt: Double?,
        val pause: GatewayEngineeringPause?,
        val observationAgeMillis: Long? = null
    )

    data class Presentation(
        val status: Status,
        val canPause: Boolean = false,
        val canResume: Boolean = false,
        val canWithdraw: Boolean = false,
        val detail: String? = null,
        val isCurrent: Boolean = false
    ) {
        val progressActive: Boolean get() = status == Status.AVAILABLE || status == Status.PAUSE_PENDING && isCurrent
        val progressLabel: String?
            get() = when (status) {
                Status.PAUSED -> if (isCurrent) "Paused at a saved checkpoint" else "Last observed paused"
                Status.PAUSE_PENDING -> if (isCurrent) "Pause pending · waiting for current work" else "Last observed pause pending"
                Status.UNCONFIRMED -> "Task control status is unconfirmed"
                else -> null
            }
    }

    private val terminal = setOf("COMPLETED", "CANCELLED", "FAILED", "CANCELLING")
    private val phases = setOf("PLAN", "READ", "IMPLEMENT", "REVIEW", "COMMIT", "OPEN_PR", "CI", "PROMOTE", "MERGE_READY", "MERGE", "VERIFY", "NEEDS_INPUT")

    /** Refresh can update the clock, never adopt another checkpoint or source for a queued tap. */
    fun sameControlTarget(expected: Snapshot, observed: Snapshot): Boolean =
        expected.copy(observedAt = observed.observedAt, observationAgeMillis = observed.observationAgeMillis) == observed

    /** A single local timer drops live eligibility; this never starts a network poll. */
    fun refreshAfterMillis(job: Snapshot): Long? {
        val age = job.observationAgeMillis ?: return null
        if (age !in 0..FRESH_OBSERVATION_MILLIS) return null
        val validity = FRESH_OBSERVATION_MILLIS - age
        val remaining = job.observedAt?.takeIf { it.isFinite() && job.deadline.isFinite() }
            ?.let { ((job.deadline - it) * 1000 - age).toLong() }
        return minOf(validity, remaining?.takeIf { it >= 0 } ?: validity) + 1
    }

    fun present(job: Snapshot): Presentation {
        if (job.state in terminal) return Presentation(Status.TERMINAL)
        val pause = job.pause
        if (pause != null && !valid(job, pause)) {
            return Presentation(Status.UNCONFIRMED, detail = "Refresh the saved job to confirm its current control state.")
        }
        val age = job.observationAgeMillis
        val current = age != null && age in 0..FRESH_OBSERVATION_MILLIS && job.observedAt?.isFinite() == true
        val supported = current && job.supported && job.acceptedOwner && job.state in phases && job.revision >= 0
        val withinDeadline = current && job.observedAt?.let { it.isFinite() && job.deadline.isFinite() && it + requireNotNull(age) / 1000.0 < job.deadline } == true
        return when (pause?.status) {
            "REQUESTED" -> Presentation(
                Status.PAUSE_PENDING,
                canWithdraw = supported && withinDeadline,
                isCurrent = current,
                detail = if (!current) {
                    "Last observed pause pending. Check status on the original Gateway before changing this control."
                } else {
                    when (pause.reason) {
                        "EXTERNAL_OUTCOME_UNCONFIRMED" -> "Pause pending: a dispatched write still needs an observed outcome. It will not be repeated."
                        "AGENT_OPERATION_UNCONFIRMED", "DELEGATED_WORK_ACTIVE" -> "Pause pending: an existing delegated worker or its request still needs observation."
                        "MODEL_OUTCOME_UNCONFIRMED" -> "Pause pending: the existing model request has no confirmed outcome."
                        "WORKSPACE_OUTCOME_UNCONFIRMED" -> "Pause pending: a workspace request or integration still needs an observed outcome."
                        "VALIDATION_WORK_UNCONFIRMED" -> "Pause pending: the original validation container has not been confirmed retired."
                        "TERMINAL_WORK_UNCONFIRMED" -> "Pause pending: existing terminal processes have not been confirmed idle."
                        else -> "Pause pending: the current step will finish at a saved checkpoint. Accepted work is retained."
                    }
                }
            )
            "PAUSED" -> Presentation(
                Status.PAUSED,
                canResume = supported && withinDeadline,
                isCurrent = current,
                detail = if (!current) {
                    "Last observed paused. This saved observation does not confirm current authority or availability. Check status to refresh."
                } else if (withinDeadline) {
                    "Paused at an observed checkpoint. Resume rechecks this task's source and authority; its deadline and budget stay unchanged."
                } else {
                    "Paused. The saved deadline does not permit resume; retained results and Stop remain available."
                }
            )
            else -> Presentation(Status.AVAILABLE, canPause = supported, isCurrent = current)
        }
    }

    private fun valid(job: Snapshot, pause: GatewayEngineeringPause): Boolean {
        val requestedAt = pause.requestedAt ?: return false
        val confirmedRevision = pause.confirmedRevision
        if (pause.schema != "gateway.engineering-pause.v1" ||
            !pause.pauseId.matches(Regex("pause_[a-f0-9]{32}")) ||
            pause.jobId != job.jobId ||
            pause.requestId != job.requestId ||
            pause.repository != job.repository ||
            pause.branch != job.branch ||
            pause.taskScope != job.taskScope ||
            pause.taskScope !in setOf("read", "plan", "implement") ||
            pause.checkpointRevision != job.revision ||
            pause.requestRevision !in 0..job.revision ||
            !requestedAt.isFinite() ||
            requestedAt < 0
        ) {
            return false
        }
        return when (pause.status) {
            "REQUESTED" -> pause.confirmedRevision == null && pause.confirmedAt == null && pause.resumedRevision == null
            "PAUSED" ->
                confirmedRevision != null &&
                    confirmedRevision == job.revision &&
                    confirmedRevision >= pause.requestRevision &&
                    pause.confirmedAt?.let { it.isFinite() && it >= requestedAt } == true &&
                    pause.phase == job.state &&
                    pause.headSha == job.headSha &&
                    pause.resumedRevision == null
            "RESUMED" -> pause.confirmedRevision?.let { confirmed ->
                confirmed >= pause.requestRevision && pause.resumedRevision?.let { it in (confirmed + 1)..job.revision } == true
            } == true &&
                pause.resumedAt?.isFinite() == true
            "WITHDRAWN" ->
                pause.confirmedRevision == null &&
                    pause.confirmedAt == null &&
                    pause.resumedRevision?.let { it in pause.requestRevision..job.revision } == true &&
                    pause.resumedAt?.isFinite() == true
            else -> false
        }
    }
}
