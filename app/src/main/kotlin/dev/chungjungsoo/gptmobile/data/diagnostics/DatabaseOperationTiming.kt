package dev.chungjungsoo.gptmobile.data.diagnostics

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException

/** Opt-in elapsed timing for a named DAO operation; SQL, bind arguments and rows are never logged. */
internal suspend fun <T> timedDatabaseOperation(operation: String, block: suspend () -> T): T {
    val epoch = AppLogRecorder.operationCaptureEpoch() ?: return block()
    require(operation.matches(Regex("[A-Za-z0-9_.]{1,80}")))
    val start = System.nanoTime()
    val mainThread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
    val frameTrace = CombinedOperationTrace.begin("dao_$operation", CombinedOperationOwner(screen = "Database"))
    var outcome: String? = null
    try {
        return block().also { outcome = "COMPLETED" }
    } catch (cancelled: CancellationException) {
        outcome = "CANCELLED"
        throw cancelled
    } catch (error: Exception) {
        outcome = "FAILED"
        throw error
    } finally {
        CombinedOperationTrace.end(frameTrace)
        val elapsed = (System.nanoTime() - start) / 1_000_000
        if (outcome != null && (elapsed >= 100 || mainThread || outcome != "COMPLETED")) {
            AppLogRecorder.recordCapturedEvent(
                epoch,
                "Database",
                "DAO_TIMING",
                mapOf(
                    "operation" to operation,
                    "elapsedMs" to elapsed,
                    "mainThread" to mainThread,
                    "measurement" to "COROUTINE_ELAPSED",
                    "outcome" to outcome
                ),
                if (outcome == "CANCELLED") "I" else "W"
            )
        }
    }
}

/** Monotonic wall times at the protected checkpoint's Room transaction boundaries. */
internal suspend fun <T> RoomDatabase.withMeasuredCheckpointTransaction(block: suspend () -> T): T {
    val epoch = AppLogRecorder.operationCaptureEpoch() ?: return withTransaction { block() }
    val requested = System.nanoTime()
    var entered: Long? = null
    var left: Long? = null
    try {
        return withTransaction {
            entered = System.nanoTime()
            try {
                block()
            } finally {
                left = System.nanoTime()
            }
        }
    } finally {
        val finished = System.nanoTime()
        val queue = entered?.let { it - requested }
        val body = left?.let { end -> entered?.let { start -> end - start } }
        val finalization = left?.let { finished - it }
        AppLogRecorder.recordCaptured(
            epoch,
            "Database",
            "CHECKPOINT_TRANSACTION_TIMING · entryWaitNanos=$queue · bodyNanos=$body · finalizationNanos=$finalization · totalNanos=${finished - requested}"
        )
    }
}
