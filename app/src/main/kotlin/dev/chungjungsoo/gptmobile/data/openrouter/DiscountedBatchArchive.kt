package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * A receipt is created only for a discounted submission acknowledged on this installation.
 * The vault is separate from portable backups so restoring data cannot authorize a DELETE.
 * Pages are immutable once published. A retry resumes at the last durable step.
 */
internal class DiscountedBatchArchive(private val vault: SecretVault) {
    private companion object {
        const val PAGE = 60 * 1024
        const val LIMIT = 8 * 1024 * 1024
    }

    @Serializable
    private data class Receipt(
        val id: String,
        val model: String,
        val rowIds: Set<String>,
        val created: Long,
        val alerts: Boolean,
        val completed: Int = 0,
        val size: Int = 0,
        val digest: String = "",
        val deleted: Boolean = false,
        val acceptedModel: String? = null,
        val chargedUsd: String? = null
    ) {
        fun meta() = BatchMeta(
            id = id,
            status = "completed",
            model = model,
            createdAt = created,
            totalRequests = rowIds.size,
            completedRequests = completed,
            failedRequests = rowIds.size - completed,
            chargedUsd = chargedUsd
        )
    }

    private val admission = Mutex()
    private val locks = Array(16) { Mutex() }
    private fun lock(ref: String) = locks[ref.hashCode() and 15]
    private fun prefix(revision: String) = "discount-" + OpenRouterIdentity.digest(revision).take(20) + "-"
    private fun reference(revision: String, id: String) = prefix(revision) + OpenRouterIdentity.digest("$revision|$id")
    private suspend fun receipts(revision: String): List<String> {
        val owner = prefix(revision)
        return vault.references().filter { it.startsWith(owner) && '_' !in it }
    }

    private suspend fun receipt(ref: String): Receipt? {
        val data = vault.read(ref) ?: return null
        return try {
            Json.decodeFromString<Receipt>(data.decodeToString())
        } finally {
            data.fill(0)
        }
    }

    private suspend fun publish(ref: String, value: Receipt) {
        val data = Json.encodeToString(value).encodeToByteArray()
        try {
            vault.put(ref, data)
            check(receipt(ref) == value)
        } finally {
            data.fill(0)
        }
    }

    suspend fun hasSpace(revision: String, jobs: Int): Boolean = withContext(Dispatchers.IO) {
        jobs in 1..MAX_BATCH_JOBS && receipts(revision).size <= MAX_BATCH_JOBS - jobs
    }

    suspend fun track(
        revision: String,
        id: String,
        model: String,
        rows: Set<String>,
        alerts: Boolean = false,
        acknowledgement: BatchMeta? = null
    ) = withContext(Dispatchers.IO) {
        require(revision.isNotBlank() && id.matches(Regex("[A-Za-z0-9_-]{1,256}")))
        require(rows.size in 1..MAX_BATCH_DRAFT_ROWS && model.endsWith(":batch"))
        // A 202 receipt may pin a dated model even when the request used an alias.
        val accepted = acknowledgement?.let {
            require(it.id == id && !it.privateBatch)
            require(it.endpoint == null || it.endpoint == "/v1/chat/completions")
            require(it.totalRequests == 0 || it.totalRequests == rows.size)
            it.model?.removeSuffix(":batch")?.takeIf { value -> value.isNotBlank() && value.length <= 4096 }
        }
        val ref = reference(revision, id)
        admission.withLock {
            lock(ref).withLock {
                // Never evict the user's only remaining copy to make room for another remote deletion.
                check(receipt(ref) == null && receipts(revision).size < MAX_BATCH_JOBS)
                publish(ref, Receipt(id, model.removeSuffix(":batch"), rows, System.currentTimeMillis() / 1000, alerts, acceptedModel = accepted))
            }
        }
    }

    /** Recover an interrupted enqueue without re-submitting any prompt or reactivating a legacy job. */
    suspend fun pending(revision: String): List<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
        receipts(revision).mapNotNull { ref ->
            receipt(ref)?.takeIf { !it.deleted && reference(revision, it.id) == ref }?.let { it.id to it.alerts }
        }
    }

    suspend fun archived(revision: String): List<BatchMeta> = withContext(Dispatchers.IO) {
        receipts(revision).mapNotNull { ref ->
            receipt(ref)?.takeIf { it.size > 0 && reference(revision, it.id) == ref }?.meta()
        }.sortedByDescending { it.createdAt }
    }

    suspend fun remoteDeleted(revision: String, id: String): Boolean = withContext(Dispatchers.IO) {
        receipt(reference(revision, id))?.deleted == true
    }

    private suspend fun readExport(ref: String, saved: Receipt): String {
        check(saved.size in 1..LIMIT)
        val bytes = ByteArray(saved.size)
        try {
            for (offset in bytes.indices step PAGE) {
                val page = checkNotNull(vault.read("${ref}_${offset / PAGE}"))
                try {
                    check(page.size == minOf(PAGE, bytes.size - offset))
                    page.copyInto(bytes, offset)
                } finally {
                    page.fill(0)
                }
            }
            return bytes.decodeToString(throwOnInvalidSequence = true).also { check(OpenRouterIdentity.digest(it) == saved.digest) }
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun savedExport(revision: String, id: String): String? = withContext(Dispatchers.IO) {
        val ref = reference(revision, id)
        val saved = receipt(ref)?.takeIf { it.id == id && it.size > 0 } ?: return@withContext null
        readExport(ref, saved)
    }

    private suspend fun save(ref: String, pending: Receipt, result: BatchStatusResponse): Receipt {
        val meta = result.meta
        check(!meta.privateBatch && meta.id == pending.id)
        val returned = meta.model?.removeSuffix(":batch")
        check(returned == null || returned == pending.model || returned == pending.acceptedModel)
        check(meta.endpoint == null || meta.endpoint == "/v1/chat/completions")
        val json = checkNotNull(result.exportJson(meta))
        val rows = result.results.orEmpty()
        check(rows.map { it.customId }.toSet() == pending.rowIds)
        val successes = rows.count { row ->
            val response = row.response ?: return@count false
            val envelope = Json.parseToJsonElement(response) as JsonObject
            if (batchResponseFailed(envelope)) return@count false
            val body = (envelope["body"] ?: envelope) as JsonObject
            check(body.isNotEmpty())
            true
        }
        val bytes = json.encodeToByteArray()
        try {
            check(bytes.size in 1..LIMIT)
            for (offset in bytes.indices step PAGE) {
                val page = bytes.copyOfRange(offset, minOf(bytes.size, offset + PAGE))
                try {
                    vault.put("${ref}_${offset / PAGE}", page)
                } finally {
                    page.fill(0)
                }
            }
            val saved = pending.copy(
                created = meta.createdAt.takeIf { it > 0L } ?: pending.created,
                completed = successes,
                chargedUsd = meta.chargedUsd,
                size = bytes.size,
                digest = OpenRouterIdentity.digest(json)
            )
            check(readExport(ref, saved) == json)
            publish(ref, saved)
            return saved
        } finally {
            bytes.fill(0)
        }
    }

    /** Null means untracked. Nonterminal jobs need another poll, never a second submission. */
    suspend fun finish(
        revision: String,
        id: String,
        download: suspend () -> BatchStatusResponse,
        delete: suspend (String) -> Unit
    ): BatchMeta? = withContext(Dispatchers.IO) {
        val ref = reference(revision, id)
        lock(ref).withLock {
            val tracked = receipt(ref) ?: return@withLock null
            check(tracked.id == id)
            if (tracked.deleted) return@withLock tracked.meta()
            val saved = if (tracked.size > 0) {
                readExport(ref, tracked)
                tracked
            } else {
                val response = download()
                check(response.meta.id == id)
                if (response.meta.status != "completed") {
                    if (response.meta.finished) erase(ref)
                    return@withLock response.meta
                }
                save(ref, tracked, response)
            }
            // A previous DELETE may have succeeded before the worker lost its connection.
            // Only accept an absent remote job after verifying the encrypted local copy.
            try {
                delete(id)
            } catch (failure: BatchHttpException) {
                if (failure.status != 404 && failure.status != 410) throw failure
            }
            publish(ref, saved.copy(deleted = true))
            saved.meta()
        }
    }

    private suspend fun erase(ref: String) {
        vault.references().filter { it.startsWith("${ref}_") }.forEach { vault.delete(it) }
        vault.delete(ref)
    }

    suspend fun forget(revision: String, id: String) = withContext(Dispatchers.IO) {
        val ref = reference(revision, id)
        lock(ref).withLock { erase(ref) }
    }
}
