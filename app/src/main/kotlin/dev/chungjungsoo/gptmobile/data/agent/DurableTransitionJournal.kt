package dev.chungjungsoo.gptmobile.data.agent

import android.util.AtomicFile
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * Small durable transitions between atomic snapshots. The checkpoint's mutex owns
 * both files. An incomplete or changed frame is an unknown journal, never a
 * licence to replay the last operation. Snapshot publication precedes rotation.
 */
internal class DurableTransitionJournal(private val file: File) {
    data class Position(val sequence: Long, val digest: String)
    data class Replay(val position: Position, val records: Int, val bytes: Long)
    private val head = File(file.path + ".head")

    /** Establish both files before publishing a schema-three snapshot. */
    fun initialize(position: Position) {
        require(!hasRetainedState()) { "Retained transition files cannot be reinitialized; reconcile the original checkpoint." }
        reset()
        writeHead(position)
    }

    /** An empty rotated journal still belongs to its committed snapshot and head. */
    fun hasRetainedState(): Boolean = listOf(file, head).any { retained ->
        listOf(retained, File(retained.path + ".bak"), File(retained.path + ".new")).any {
            Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
    }

    fun replay(after: Position, accept: (String) -> Unit): Replay {
        require(file.isFile || File(file.path + ".bak").isFile) { "Tool transition journal is missing; reconcile retained operations." }
        require(maxOf(head.length(), File(head.path + ".bak").length()) == 44L) { "Tool transition journal head is missing or invalid." }
        val committed = DataInputStream(AtomicFile(head).openRead()).use { input ->
            require(input.readInt() == MAGIC) { "Tool transition journal head changed." }
            Position(input.readLong(), hex(ByteArray(32).also(input::readFully)))
        }
        require(committed.sequence >= 0) { "Tool transition journal head is invalid." }
        require(maxOf(file.length(), File(file.path + ".bak").length()) <= MAX_FILE_BYTES) { "Tool transition journal exceeds capacity." }
        var position = after
        var previous: Position? = null
        var records = 0
        var bytes = 0L
        DataInputStream(AtomicFile(file).openRead().buffered()).use { input ->
            val retainedLength = file.length()
            val scratch = ByteArray(8192)
            while (true) {
                val first = input.read()
                if (first < 0) break
                try {
                    val header = ByteArray(HEADER_BYTES)
                    header[0] = first.toByte()
                    input.readFully(header, 1, HEADER_BYTES - 1)
                    val fields = ByteBuffer.wrap(header)
                    require(fields.int == MAGIC) { "Tool transition journal has an invalid frame." }
                    val sequence = fields.long
                    val length = fields.int
                    require(sequence > 0 && length in 1..MAX_RECORD_BYTES) { "Tool transition journal has an invalid length or sequence." }
                    require(records < MAX_RECORDS && bytes + HEADER_BYTES + length <= MAX_FILE_BYTES) { "Tool transition journal exceeds capacity." }
                    if (length > retainedLength - bytes - HEADER_BYTES) throw EOFException("Incomplete frame body")
                    val parent = ByteArray(32).also(fields::get)
                    val expected = ByteArray(32).also(fields::get)
                    val frame = frameDigest(parent, sequence)
                    // A snapshot already owns this prefix. Verify every byte without
                    // hydrating the redundant record into a body-sized allocation.
                    val body = if (sequence <= after.sequence) {
                        var remaining = length
                        while (remaining > 0) {
                            val chunk = minOf(remaining, scratch.size)
                            input.readFully(scratch, 0, chunk)
                            frame.update(scratch, 0, chunk)
                            remaining -= chunk
                        }
                        null
                    } else {
                        ByteArray(length).also {
                            input.readFully(it)
                            frame.update(it)
                        }
                    }
                    require(MessageDigest.isEqual(expected, frame.digest())) { "Tool transition journal integrity failed." }
                    val current = Position(sequence, hex(expected))
                    if (sequence == committed.sequence) require(current.digest == committed.digest) { "Tool transition journal committed head changed." }
                    if (sequence <= after.sequence) {
                        // A crash after snapshot publication can leave its old
                        // journal prefix. It is redundant, but never trusted blindly.
                        previous?.let {
                            require(sequence == it.sequence + 1 && hex(parent) == it.digest) { "Tool transition journal prefix changed." }
                        }
                        if (sequence == after.sequence) require(current.digest == after.digest) { "Tool transition journal does not match its snapshot." }
                    } else {
                        require(sequence == position.sequence + 1 && hex(parent) == position.digest) { "Tool transition journal is missing a transition." }
                        accept(requireNotNull(body).toString(Charsets.UTF_8))
                        position = current
                    }
                    previous = current
                    bytes += HEADER_BYTES + length
                    records++
                } catch (failure: EOFException) {
                    throw IllegalStateException("Tool transition journal has an incomplete durable outcome; reconcile the original operation.", failure)
                }
            }
        }
        require(committed.sequence <= position.sequence && (committed.sequence != position.sequence || committed.digest == position.digest)) { "Tool transition journal lost a committed outcome; reconcile the original operation." }
        return Replay(position, records, bytes)
    }

    /** Return only after the exact transition is durable, including dispatch claims. */
    fun append(previous: Position, body: String): Position {
        require(body.length in 1..MAX_RECORD_BYTES && previous.sequence in 0 until Long.MAX_VALUE) { "Tool transition journal capacity reached before dispatch." }
        val bytes = ReplayUtf8.byteCount(body)
        require(bytes in 1L..MAX_RECORD_BYTES.toLong()) { "Tool transition journal capacity reached before dispatch." }
        require(file.length() + HEADER_BYTES + bytes <= MAX_FILE_BYTES) { "Tool transition journal capacity reached before dispatch." }
        val parent = unhex(previous.digest)
        val sequence = previous.sequence + 1
        // The same wire format and hash chain; two bounded encoding passes avoid
        // allocating a second copy of a potentially 32 MiB transition.
        val frame = frameDigest(parent, sequence)
        ReplayUtf8.forEachEncodedChunk(body) { frame.update(it) }
        val checksum = frame.digest()
        val header = ByteBuffer.allocate(HEADER_BYTES).putInt(MAGIC).putLong(sequence).putInt(bytes.toInt()).put(parent).put(checksum).array()
        FileOutputStream(file, true).use { output ->
            output.write(header)
            ReplayUtf8.forEachEncodedChunk(body) { output.write(it) }
            output.fd.sync()
        }
        return Position(sequence, hex(checksum)).also(::writeHead)
    }

    /** Constant-size durable watermark detects loss of an otherwise valid log tail. */
    private fun writeHead(position: Position) {
        val atomic = AtomicFile(head)
        val output = atomic.startWrite()
        try {
            output.write(ByteBuffer.allocate(44).putInt(MAGIC).putLong(position.sequence).put(unhex(position.digest)).array())
            atomic.finishWrite(output)
        } catch (failure: Throwable) {
            atomic.failWrite(output)
            throw failure
        }
    }

    /** Called only after an atomic snapshot contains every transition being removed. */
    fun reset() {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            atomic.finishWrite(output)
        } catch (failure: Throwable) {
            atomic.failWrite(output)
            throw failure
        }
    }

    fun bytes(): Long = maxOf(file.length(), File(file.path + ".bak").length())

    companion object {
        private const val MAGIC = 0x47544a31
        private const val HEADER_BYTES = 80
        private const val MAX_RECORD_BYTES = 32 * 1024 * 1024
        private const val MAX_FILE_BYTES = 64L * 1024 * 1024
        private const val MAX_RECORDS = 16_384

        private fun frameDigest(parent: ByteArray, sequence: Long): MessageDigest = MessageDigest.getInstance("SHA-256").apply {
            update(parent)
            update(ByteBuffer.allocate(8).putLong(sequence).array())
        }

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        private fun unhex(value: String): ByteArray {
            require(value.matches(Regex("[a-f0-9]{64}"))) { "Tool transition journal has an invalid snapshot digest." }
            return ByteArray(32) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        /** Nanosecond timestamps and file identity invalidate only this instance's read cache. */
        fun stamp(file: File): List<Any?> = listOf(file, File(file.path + ".bak"), File(file.path + ".new")).flatMap { path ->
            if (!path.exists()) {
                listOf(null)
            } else {
                val attributes = Files.readAttributes(path.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                require(attributes.isRegularFile && !attributes.isSymbolicLink) { "Tool checkpoint is not a regular file." }
                listOf(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey())
            }
        }
    }
}
