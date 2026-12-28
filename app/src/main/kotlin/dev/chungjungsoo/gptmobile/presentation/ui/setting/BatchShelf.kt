package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class BatchPreset(
    val name: String,
    val text: String,
    val modelId: String?,
    val effort: IntelligenceEffort,
    val instruction: String? = null,
    val id: String = UUID.randomUUID().toString(),
    val saved: Long = System.currentTimeMillis(),
    val rowSources: Map<String, String> = emptyMap()
) {
    override fun toString() = "BatchPreset(id=$id)"
}

/** A user-requested local save. The encrypted index contains the last page count and is published last. */
internal class BatchShelf(private val vault: SecretVault) {
    private companion object {
        val mutex = Mutex()
        val format = Json { encodeDefaults = true }
        const val PREFIX = "batch-preset-"
        const val PAGE = AndroidSecretVault.MAX_SECRET_BYTES
        const val MAX_PAGES = 8
        const val MAX_ITEMS = 24
    }

    private fun key(id: String) = PREFIX + UUID.fromString(id).toString()
    private suspend fun index() = vault.references().filter { it.startsWith(PREFIX) && '_' !in it }
    private suspend fun pages(ref: String): Int {
        val data = requireNotNull(vault.read(ref))
        return try {
            data.single().toInt().also { require(it in 1..MAX_PAGES) }
        } finally {
            data.fill(0)
        }
    }

    suspend fun list(): List<BatchPreset> = withContext(Dispatchers.IO) {
        mutex.withLock {
            index().map { ref ->
                val count = pages(ref)
                val data = ByteArray(count * PAGE)
                try {
                    var offset = 0
                    repeat(count) { n ->
                        val page = requireNotNull(vault.read("${ref}_$n"))
                        try {
                            page.copyInto(data, offset)
                            offset += page.size
                        } finally {
                            page.fill(0)
                        }
                    }
                    format.decodeFromString<BatchPreset>(data.decodeToString(0, offset)).also { check(key(it.id) == ref) }
                } finally {
                    data.fill(0)
                }
            }.sortedByDescending { it.saved }
        }
    }

    suspend fun save(item: BatchPreset) = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            require(item.name.isNotBlank() && item.name.length <= 80 && item.text.length <= BATCH_MODE_MAX_CHARS)
            require(item.text.isNotBlank() || !item.instruction.isNullOrBlank())
            require((item.instruction?.length ?: 0) <= 8192)
            val ref = key(item.id)
            val current = index()
            require(current.size < MAX_ITEMS && ref !in current)
            val data = format.encodeToString(item).encodeToByteArray()
            try {
                val count = (data.size + PAGE - 1) / PAGE
                require(count in 1..MAX_PAGES)
                try {
                    repeat(count) { n ->
                        val page = data.copyOfRange(n * PAGE, minOf((n + 1) * PAGE, data.size))
                        try {
                            vault.put("${ref}_$n", page)
                        } finally {
                            page.fill(0)
                        }
                    }
                    vault.put(ref, byteArrayOf(count.toByte()))
                } catch (error: Exception) {
                    repeat(count) { n -> runCatching { vault.delete("${ref}_$n") } }
                    throw error
                }
            } finally {
                data.fill(0)
            }
        }
    }

    suspend fun remove(item: BatchPreset) = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            val ref = key(item.id)
            val count = pages(ref)
            vault.delete(ref)
            repeat(count) { n -> vault.delete("${ref}_$n") }
        }
    }
}
