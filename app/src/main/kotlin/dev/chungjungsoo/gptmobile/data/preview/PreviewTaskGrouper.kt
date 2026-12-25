package dev.chungjungsoo.gptmobile.data.preview

/** A parent task under construction. Its position fixes its identity, so later events never rename it. */
internal class PreviewTaskDraft(val ordinal: Int, val agent: String?) {
    private data class Work(val tool: String?, val operation: PreviewOperation, val key: String)

    val activities = ArrayList<MiniPreviewActivity>()
    var track: PreviewTrack? = null
        private set
    var connection: String? = null
        private set

    /** Fixed by the first recorded call, like the track. */
    var objective: PreviewObjective? = null
        private set
    var searching = false
        private set

    /** Steps recorded since the last finding. A finding with no later work can end the task. */
    var workSinceFinding = 0
        private set

    /** The model chose to publish a finding here. */
    var milestone = false
        private set

    /** The app published a finding from recorded results. */
    var appFinding = false
        private set
    var hasTools = false
        private set
    private val objectives = HashMap<PreviewObjective, Int>()
    private val latest = HashMap<Work, Int>()

    val hasFindings: Boolean get() = milestone || appFinding
    val atMilestone: Boolean get() = milestone && workSinceFinding == 0
    val running: List<MiniPreviewActivity>
        get() = activities.filter { it.state == PreviewTaskState.ACTIVE || it.state == PreviewTaskState.PENDING || it.state == PreviewTaskState.RETRYING }

    fun dominantObjective(): PreviewObjective? = objectives.entries.sortedBy { it.key.ordinal }.maxByOrNull { it.value }?.key

    fun add(step: PreviewSignal.Step) {
        val activity = step.activity
        val operation = activity.operation
        if (!operation.supporting) {
            // Only recorded calls decide what kind of work this is. Notices and counters join it.
            if (activity.toolName != null) {
                if (track == null) {
                    objective = operation.objective
                    searching = operation.searching
                }
                track = track ?: operation.objective.track
                connection = connection ?: step.connection
            }
            objectives[operation.objective] = (objectives[operation.objective] ?: 0) + 1
        }
        hasTools = hasTools || activity.toolName != null
        workSinceFinding++
        // Only a repeat after a failure is another attempt. Reading a second page is new work.
        val work = Work(activity.toolName, operation, step.work)
        val previous = if (activity.toolName == null) null else latest[work]?.let(activities::get)?.takeIf { it.state == PreviewTaskState.FAILED }
        val attempt = (previous?.attempt ?: 0) + 1
        if (previous != null && activity.state == PreviewTaskState.COMPLETED) recover(work)
        latest[work] = activities.size
        activities += activity.copy(
            attempt = attempt,
            state = if (previous != null && activity.state == PreviewTaskState.ACTIVE) PreviewTaskState.RETRYING else activity.state
        )
        works += step.work
    }

    fun add(finding: PreviewSignal.Finding) {
        activities += finding.activity
        works += ""
        if (finding.activity.modelAuthored) milestone = true else appFinding = true
        workSinceFinding = 0
    }

    private val works = ArrayList<String>()

    private fun recover(work: Work) {
        for (index in activities.indices) {
            val earlier = activities[index]
            if (earlier.state == PreviewTaskState.FAILED && Work(earlier.toolName, earlier.operation, works[index]) == work) activities[index] = earlier.copy(recovered = true)
        }
    }
}

/**
 * Splits ordered signals into tasks. A boundary needs a recorded call with another objective, the turn
 * from searching to reading, another connection or agent, or a finding that closed the previous milestone.
 * Notices and counts never split.
 */
internal object PreviewTaskGrouper {
    fun group(signals: List<PreviewSignal>): List<PreviewTaskDraft> {
        val drafts = ArrayList<PreviewTaskDraft>()
        fun open(agent: String?): PreviewTaskDraft = PreviewTaskDraft(drafts.size, agent).also(drafts::add)
        signals.forEach { signal ->
            when (signal) {
                is PreviewSignal.Step -> {
                    val agent = signal.activity.agent
                    val current = drafts.lastOrNull { it.agent == agent }
                    val target = if (current == null || startsNewTask(current, signal)) open(agent) else current
                    target.add(signal)
                }
                is PreviewSignal.Finding -> (drafts.lastOrNull { it.agent == null } ?: open(null)).add(signal)
                PreviewSignal.Thinking, PreviewSignal.Answer -> Unit
            }
        }
        return drafts
    }

    private fun startsNewTask(current: PreviewTaskDraft, step: PreviewSignal.Step): Boolean {
        // The first work after a finding the model chose to publish belongs to the next milestone.
        if (current.atMilestone) return true
        val operation = step.activity.operation
        if (operation.supporting || step.activity.toolName == null) return false
        val track = current.track ?: return false
        if (track != operation.objective.track || current.objective != operation.objective || current.searching != operation.searching) return true
        // An unknown tool is only known by its connection.
        return track == PreviewTrack.TOOLS && current.connection != null && step.connection != null && current.connection != step.connection
    }
}
