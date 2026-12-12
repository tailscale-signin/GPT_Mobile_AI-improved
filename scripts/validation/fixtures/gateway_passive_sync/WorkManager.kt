package androidx.work

import android.content.Context
import java.util.UUID

class Data(val values: Map<String, Any?> = emptyMap()) {
    fun getString(key: String) = values[key] as? String
}
fun workDataOf(vararg values: Pair<String, Any?>) = Data(values.toMap())
class WorkerParameters(val runAttemptCount: Int = 0, val inputData: Data = Data())
abstract class CoroutineWorker(context: Context, parameters: WorkerParameters) {
    val runAttemptCount = parameters.runAttemptCount
    val inputData = parameters.inputData
    val id: UUID = UUID.randomUUID()
    abstract suspend fun doWork(): Result
    data class Result(val kind: String, val data: Data = Data()) {
        companion object {
            fun success(data: Data = Data()) = Result("SUCCESS", data)
            fun retry() = Result("RETRY")
        }
    }
}
