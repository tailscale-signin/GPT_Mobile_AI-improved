package dev.chungjungsoo.gptmobile.data.github

import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Collections
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One immutable projection per receipt revision; only changed receipts are hashed again. */
internal class GitHubReceiptLedger : AbstractMap<String, JsonObject>() {
    private val records = linkedMapOf<String, JsonObject>()
    private val fingerprints = linkedMapOf<String, String>()
    private var revision = 0L
    private var retainedSnapshot: GitHubReceiptSnapshot? = null
    override val entries: Set<Map.Entry<String, JsonObject>> get() = Collections.unmodifiableMap(records).entries

    internal var hashedReceipts = 0L
        private set

    operator fun set(id: String, receipt: JsonObject) {
        if (records[id] == receipt) return
        // JsonObject can wrap a caller-owned mutable map. Copy every container
        // before caching an identity; later mutation of that input cannot alter proof.
        val frozen = freeze(receipt) as JsonObject
        records[id] = frozen
        fingerprints[id] = fingerprint(frozen)
        hashedReceipts++
        revision++
        retainedSnapshot = null
    }

    fun snapshot(): GitHubReceiptSnapshot = retainedSnapshot ?: GitHubReceiptSnapshot(records, fingerprints, revision).also { retainedSnapshot = it }

    companion object {
        const val DIGEST_SCHEME = "sha256-receipt-leaves-v1"

        fun digest(receipts: Map<String, JsonObject>): String = if (receipts is GitHubReceiptSnapshot) receipts.digest else root(receipts.mapValues { fingerprint(it.value) })

        private fun freeze(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(Collections.unmodifiableMap(value.mapValues { freeze(it.value) }))
            is JsonArray -> JsonArray(Collections.unmodifiableList(value.map(::freeze)))
            else -> value
        }

        internal fun fingerprint(value: JsonObject): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(value: Int) = Unit
                override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
            }
            OutputStreamWriter(DigestOutputStream(sink, digest), Charsets.UTF_8).use { writer ->
                fun write(element: JsonElement) {
                    when (element) {
                        is JsonObject -> {
                            writer.write('{'.code)
                            element.entries.sortedBy { it.key }.forEachIndexed { index, entry ->
                                if (index > 0) writer.write(','.code)
                                writer.write(JsonPrimitive(entry.key).toString())
                                writer.write(':'.code)
                                write(entry.value)
                            }
                            writer.write('}'.code)
                        }
                        is JsonArray -> {
                            writer.write('['.code)
                            element.forEachIndexed { index, child ->
                                if (index > 0) writer.write(','.code)
                                write(child)
                            }
                            writer.write(']'.code)
                        }
                        else -> writer.write(element.toString())
                    }
                }
                write(value)
            }
            return hex(digest.digest())
        }

        internal fun root(fingerprints: Map<String, String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update((DIGEST_SCHEME + "\n").toByteArray(Charsets.UTF_8))
            for (id in fingerprints.keys.sorted()) {
                val bytes = id.toByteArray(Charsets.UTF_8)
                digest.update((bytes.size.toString() + ":").toByteArray(Charsets.UTF_8))
                digest.update(bytes)
                digest.update(':'.code.toByte())
                digest.update(fingerprints.getValue(id).toByteArray(Charsets.UTF_8))
                digest.update('\n'.code.toByte())
            }
            return hex(digest.digest())
        }

        private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            val alphabet = "0123456789abcdef"
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(alphabet[value ushr 4])
                append(alphabet[value and 15])
            }
        }
    }
}

/** Cached values contain only immutable receipt projections, never authorization decisions. */
internal class GitHubReceiptSnapshot internal constructor(
    records: Map<String, JsonObject>,
    fingerprints: Map<String, String>,
    val revision: Long
) : Map<String, JsonObject> by Collections.unmodifiableMap(LinkedHashMap(records)) {
    // Interface delegation does not delegate Any equality. Restored snapshots must
    // keep the value semantics of the Map returned by the evidence book.
    override fun equals(other: Any?): Boolean = this === other || other is Map<*, *> && entries == other.entries
    override fun hashCode(): Int = entries.hashCode()

    private val leaves = Collections.unmodifiableMap(LinkedHashMap(fingerprints))
    val digest: String = GitHubReceiptLedger.root(leaves)
    val trusted: List<JsonObject> by lazy { Collections.unmodifiableList(values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }) }
    val withoutReadSources: GitHubReceiptSnapshot by lazy {
        val retained = filterValues { it["repository_role"] != JsonPrimitive("READ_SOURCE") }
        if (retained.size == size) this else GitHubReceiptSnapshot(retained, leaves.filterKeys { it in retained }, revision)
    }
    private var pages: List<JsonObject>? = null
    private var samples: List<JsonObject>? = null

    @Synchronized fun pendingPages(compute: () -> List<JsonObject>): List<JsonObject> = pages ?: Collections.unmodifiableList(compute().toList()).also { pages = it }

    @Synchronized fun remoteSamples(compute: () -> List<JsonObject>): List<JsonObject> = samples ?: Collections.unmodifiableList(compute().toList()).also { samples = it }

    fun withAdditional(additions: Iterable<JsonObject>): GitHubReceiptSnapshot {
        val added = linkedMapOf<String, JsonObject>()
        additions.forEach { receipt ->
            val id = (receipt["receipt_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@forEach
            if (id !in this) added.putIfAbsent(id, receipt)
        }
        if (added.isEmpty()) return this
        val extension = GitHubReceiptLedger()
        added.forEach { (id, value) -> extension[id] = value }
        val snapshot = extension.snapshot()
        return GitHubReceiptSnapshot(this + snapshot, leaves + snapshot.leaves, revision)
    }
}
