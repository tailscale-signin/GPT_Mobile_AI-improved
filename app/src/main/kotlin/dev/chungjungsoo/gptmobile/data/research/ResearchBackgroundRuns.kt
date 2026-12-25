package dev.chungjungsoo.gptmobile.data.research

import java.util.concurrent.ConcurrentHashMap

/** A tap opts this attempt into background delivery, without changing any global preferences. */
internal object ResearchBackgroundRuns {
    private val explicitAttempts = ConcurrentHashMap<String, String>()

    fun mark(rootWorkId: String, attemptId: String) {
        explicitAttempts[rootWorkId] = attemptId
    }

    fun clear(rootWorkId: String, attemptId: String) {
        explicitAttempts.remove(rootWorkId, attemptId)
    }

    fun wasRequested(rootWorkId: String, attemptId: String): Boolean = explicitAttempts[rootWorkId] == attemptId
}
