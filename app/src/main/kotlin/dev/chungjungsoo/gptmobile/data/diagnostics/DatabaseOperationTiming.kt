package dev.chungjungsoo.gptmobile.data.diagnostics

import androidx.room.RoomDatabase
import androidx.room.withTransaction

/** Opt-in elapsed timing for a named DAO operation; SQL, bind arguments and rows are never logged. */
internal suspend fun <T> timedDatabaseOperation(operation: String, block: suspend () -> T): T {
    if (!AppLogRecorder.enabled.value) return block()
    require(operation.matches(Regex("[A-Za-z0-9_.]{1,80}")))
    val start = System.nanoTime()
    val mainThread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
    val frameTrace = CombinedOperationTrace.begin("dao_$operation", CombinedOperationOwner(screen = "Database"))
    try {
        return block()
    } finally {
        CombinedOperationTrace.end(frameTrace)
        val elapsed = (System.nanoTime() - start) / 1_000_000
        if (elapsed >= 100 || mainThread) AppLogRecorder.record("Database", "DAO_TIMING · operation=$operation · elapsedMs=$elapsed · mainThread=$mainThread · measurement=COROUTINE_ELAPSED", "W")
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
