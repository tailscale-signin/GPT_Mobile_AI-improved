package dev.chungjungsoo.gptmobile.data.agent

/** New intent and acknowledgement of retained results have distinct admission boundaries. */
internal object GatewayHandoffQueuePolicy {
    enum class Action { WAIT, RETURN_RESULTS, RETIRE_RECOVERY, DISPATCH_NEW }

    fun recoveryId(runId: String, jobId: String): String = java.util.UUID.nameUUIDFromBytes("gateway-handoff:$runId:$jobId".toByteArray(Charsets.UTF_8)).toString()

    fun action(recovery: Boolean, originalJobSettled: Boolean, activeJobId: String?, expectedJobId: String, sameTask: Boolean, waitingForResults: Boolean): Action = when {
        recovery && originalJobSettled -> Action.RETIRE_RECOVERY
        !recovery && originalJobSettled && activeJobId == null -> Action.DISPATCH_NEW
        recovery && !originalJobSettled && activeJobId == expectedJobId && sameTask && waitingForResults -> Action.RETURN_RESULTS
        else -> Action.WAIT
    }
}
