package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream

/** Only identity and resource requirements are parked; request/evidence bodies remain in their existing stores. */
@Serializable
data class LocalMemoryWaitCheckpoint(
    val operation: String,
    val requiredHeadroomBytes: Long,
    val estimatedAllocationBytes: Long,
    val observedHeadroomBytes: Long,
    val authority: CapturedProviderAuthority,
    val toolCheckpoint: MemoryToolCheckpoint? = null,
    val taskDeadlineMillis: Long,
    val createdAtMillis: Long,
    val attempts: Int = 0,
    val continuationRevision: String? = null,
    val outputCheckpoint: MemoryOutputCheckpoint? = null
) {
    fun valid(nowMillis: Long): Boolean = operation.length in 1..96 &&
        requiredHeadroomBytes > 0 &&
        estimatedAllocationBytes > 0 &&
        observedHeadroomBytes >= 0 &&
        createdAtMillis >= 0 &&
        taskDeadlineMillis > nowMillis &&
        taskDeadlineMillis >= createdAtMillis &&
        attempts in 0..8

    fun hasHeadroom(): Boolean = dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.canResume(requiredHeadroomBytes + minOf(8L * 1024 * 1024, Long.MAX_VALUE - requiredHeadroomBytes), estimatedAllocationBytes)

    companion object {
        const val SCOPE_PREFIX = "local-memory:"
        const val WAKE_INTERVAL_MILLIS = 5_000L
    }
}

@Serializable
data class MemoryToolCheckpoint(
    val binding: String,
    val files: Map<String, String?>,
    val evidenceDigest: String? = null,
    val journalDigest: String? = null
)

@Serializable
data class MemoryOutputCheckpoint(val key: String, val digest: String)

/** One live root run owns this registration; child runners cannot replace its receipt journal. */
internal class LocalMemoryWaitScope(val runId: String) : AbstractCoroutineContextElement(Key) {
    var toolCheckpoint: ToolBatchCheckpoint? = null
    var taskDeadlineMillis: Long? = null
    var continuationRevision: String? = null
    var outputCheckpoint: MemoryOutputCheckpoint? = null
    companion object Key : CoroutineContext.Key<LocalMemoryWaitScope>
}

internal class LocalMemoryResumeContext(val saved: LocalMemoryWaitCheckpoint) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalMemoryResumeContext>
}

internal fun memoryDeferred(error: Throwable): JavaHeapWorkDeferred? =
    generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(16).filterIsInstance<JavaHeapWorkDeferred>().firstOrNull()

/** Stream existing message values. Parking never resolves archives or materializes a combined input string. */
internal fun memoryWaitInputDigest(messages: List<MessageV2>): String = requireNotNull(streamMemoryInputs(messages) { it })

/** At claim time read each message inside the transaction and immediately release it. */
internal suspend fun memoryWaitInputDigest(ids: List<Int>, load: suspend (Int) -> MessageV2?): String? =
    streamMemoryInputs(ids) { id -> load(id)?.takeIf { it.id == id } }

@OptIn(ExperimentalSerializationApi::class)
private inline fun <T> streamMemoryInputs(items: List<T>, load: (T) -> MessageV2?): String? {
    val digest = MessageDigest.getInstance("SHA-256")
    DigestOutputStream(
        object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        },
        digest
    ).use { output ->
        val codec = Json { encodeDefaults = true }
        for (item in items) {
            val message = load(item) ?: return null
            codec.encodeToStream(MessageV2.serializer(), message.copy(activeRevisionIndex = -1), output)
            output.write(0)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Uses the same canonical JSON encoding without constructing another checkpoint string. */
@OptIn(ExperimentalSerializationApi::class)
internal fun memoryOutputDigest(value: kotlinx.serialization.json.JsonObject): String {
    val digest = MessageDigest.getInstance("SHA-256")
    DigestOutputStream(
        object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        },
        digest
    ).use { output ->
        Json.encodeToStream(kotlinx.serialization.json.JsonObject.serializer(), value, output)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
