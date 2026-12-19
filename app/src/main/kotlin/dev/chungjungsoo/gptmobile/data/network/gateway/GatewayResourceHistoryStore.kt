package dev.chungjungsoo.gptmobile.data.network.gateway

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.memory.v2.AesGcmMemoryCipher
import dev.chungjungsoo.gptmobile.data.memory.v2.MemoryCipherContext
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val HOUR_MS = 3_600_000L
private const val RETENTION_MS = 7 * 24 * HOUR_MS

@Serializable
internal data class GatewayLongHistory(
    val instanceId: String? = null,
    val series: Map<GatewayResourceMetric, List<GatewayResourcePoint>> = emptyMap(),
    val storageAvailable: Boolean = true
) {
    /** One latest observation per UTC hour, including explicit missing values. */
    fun append(observation: GatewayDashboardObservation): GatewayLongHistory {
        val at = observation.receivedAtMillis
        val base = takeIf { instanceId == observation.snapshot.instanceId } ?: GatewayLongHistory()
        if (observation.snapshot.resources == null) return base
        val measured = GatewayResourceHistory().append(observation).series
        val next = measured.mapValues { (metric, points) ->
            val retained = base.series[metric].orEmpty().filter { it.atMillis in (at - RETENTION_MS)..at }
            val point = points.lastOrNull() ?: return@mapValues retained
            val last = retained.lastOrNull()
            when {
                last != null && point.atMillis <= last.atMillis -> retained
                last != null && point.atMillis / HOUR_MS == last.atMillis / HOUR_MS -> retained.dropLast(1) + point
                else -> retained + point
            }.takeLast(169)
        }
        return GatewayLongHistory(observation.snapshot.instanceId, next)
    }
}

/** Only called after a successful authenticated dashboard read. No background collection. */
@Singleton
internal class GatewayResourceHistoryStore @Inject constructor(@ApplicationContext context: Context) {
    private val directory = File(context.noBackupFilesDir, "gateway-resource-history-v1")
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = false }
    private var cachedIdentity: String? = null
    private var cached: GatewayLongHistory? = null
    private var writtenAt = 0L

    private fun cipher(create: Boolean): AesGcmMemoryCipher {
        val alias = "gateway-resource-history-v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        val key = existing ?: run {
            check(create) { "History key unavailable" }
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                )
                generateKey()
            }
        }
        return AesGcmMemoryCipher(key)
    }

    suspend fun record(identity: String, observation: GatewayDashboardObservation): GatewayLongHistory = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val digest = researchHash(identity)
                val file = AtomicFile(File(directory, "$digest.bin"))
                val context = MemoryCipherContext("gateway-resource-history", digest, 1, "dashboard")
                if (cachedIdentity != digest || cached == null) {
                    // Decryption failure preserves the existing file for explicit cleanup.
                    cached = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
                        val bytes = file.openRead().use { it.readBytes() }
                        require(bytes.size <= 1_048_606)
                        json.decodeFromString<GatewayLongHistory>(cipher(false).decrypt(bytes, context).decodeToString())
                    } else {
                        GatewayLongHistory()
                    }
                    cachedIdentity = digest
                    writtenAt = 0
                }
                val oldInstance = cached?.instanceId
                val next = requireNotNull(cached).append(observation)
                cached = next
                val at = observation.receivedAtMillis
                if (writtenAt == 0L || at < writtenAt || at - writtenAt >= 60_000L || next.instanceId != oldInstance) {
                    directory.mkdirs()
                    val bytes = cipher(true).encrypt(json.encodeToString(GatewayLongHistory.serializer(), next).encodeToByteArray(), context)
                    val stream = file.startWrite()
                    try {
                        stream.write(bytes)
                        file.finishWrite(stream)
                    } catch (error: Exception) {
                        file.failWrite(stream)
                        throw error
                    }
                    writtenAt = at
                    directory.listFiles().orEmpty().filter { it.name.endsWith(".bin") && it != file.baseFile }
                        .sortedByDescending { it.lastModified() }.drop(7).forEach { AtomicFile(it).delete() }
                }
                next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                cached = null
                cachedIdentity = null
                GatewayLongHistory(storageAvailable = false)
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            cached = null
            cachedIdentity = null
            writtenAt = 0
            directory.listFiles().orEmpty().forEach { AtomicFile(it).delete() }
        }
    }
}
