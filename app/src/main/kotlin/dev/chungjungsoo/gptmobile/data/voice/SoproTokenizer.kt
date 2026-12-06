package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale

/** Independent reader of the pinned Sopro UNIGRAM/byte-fallback SentencePiece contract. */
internal class SoproTokenizer private constructor(
    private val pieces: List<Piece>,
    private val charsMap: IntArray,
    private val replacements: ByteArray,
    private val dummyPrefix: Boolean,
    private val collapseSpaces: Boolean,
    private val escapeSpaces: Boolean,
    private val unk: Int,
    private val bos: Int,
    private val eos: Int
) {
    internal data class Piece(val id: Int, val text: String, val score: Float, val type: Int)
    private class Node {
        val children = HashMap<Int, Node>()
        var piece: Piece? = null
    }

    private val trie = Node()
    private val bytes = IntArray(256) { -1 }
    private val symbols = pieces.filter { it.type == 4 }.map { it.text.toByteArray(Charsets.UTF_8) }.sortedByDescending { it.size }
    private val minimum = pieces.filter { it.type == 1 }.minOf { it.score } - 10f
    private val maximum = pieces.filter { it.type == 1 }.maxOf { it.score }

    init {
        require(pieces.size == 8_192 && pieces.all { it.score.isFinite() })
        require(listOf(unk, bos, eos).distinct().size == 3 && listOf(unk, bos, eos).all { it in pieces.indices })
        require(pieces.any { it.type == 4 && it.text == "<|lang_pt|>" }) { "SOPRO_PORTUGUESE_TAG_MISSING" }
        for (piece in pieces) {
            when (piece.type) {
                6 -> {
                    require(piece.text.matches(Regex("<0x[0-9A-F]{2}>")))
                    val value = piece.text.substring(3, 5).toInt(16)
                    require(bytes[value] < 0)
                    bytes[value] = piece.id
                }
                1, 4 -> {
                    require(piece.text.isNotEmpty())
                    var node = trie
                    for (b in piece.text.toByteArray(Charsets.UTF_8)) node = node.children.getOrPut(b.toInt() and 255) { Node() }
                    require(node.piece == null)
                    node.piece = piece
                }
            }
        }
        require(bytes.all { it >= 0 })
    }

    /** Never truncate an utterance at the AR bucket boundary. The caller can segment it first. */
    fun encode(text: String, checkActive: () -> Unit = {}): IntArray {
        require(text.isNotBlank() && text.toByteArray(Charsets.UTF_8).size <= 16_384)
        require(!text.contains("<|") && !text.contains("|>")) { "SOPRO_TEXT_RESERVED_TAG" }
        SoproTextSegments.requireWellFormedUnicode(text)
        checkActive()
        val data = normalize("<|lang_pt|> " + prepareText(text), checkActive)
        val scores = FloatArray(data.size + 1) { Float.NEGATIVE_INFINITY }
        val parent = IntArray(scores.size) { -1 }
        val token = IntArray(scores.size)
        scores[0] = 0f
        fun offer(start: Int, end: Int, id: Int, score: Float) {
            val candidate = scores[start] + score
            if (parent[end] < 0 || candidate > scores[end]) {
                parent[end] = start
                scores[end] = candidate
                token[end] = id
            }
        }
        var start = 0
        while (start < data.size) {
            checkActive()
            val width = utf8Width(data[start])
            require(start + width <= data.size)
            if (scores[start].isFinite()) {
                var node = trie
                var cursor = start
                var hasSingle = false
                while (cursor < data.size) {
                    node = node.children[data[cursor++].toInt() and 255] ?: break
                    val piece = node.piece ?: continue
                    val score = if (piece.type == 4) (cursor - start) * maximum - .1f else piece.score
                    offer(start, cursor, piece.id, score)
                    if (cursor == start + width) hasSingle = true
                }
                if (!hasSingle) offer(start, start + width, unk, minimum)
            }
            start += width
        }
        val spans = ArrayList<Triple<Int, Int, Int>>()
        var end = data.size
        while (end > 0) {
            val begin = parent[end]
            check(begin in 0 until end) { "SOPRO_TOKEN_PATH" }
            spans += Triple(begin, end, token[end])
            end = begin
        }
        val ids = ArrayList<Int>()
        ids += bos
        for ((begin, limit, id) in spans.asReversed()) {
            if (id == unk) {
                for (i in begin until limit) ids += bytes[data[i].toInt() and 255]
            } else {
                ids += id
            }
        }
        ids += eos
        checkActive()
        if (ids.size > 127) throw SoproTextTokenLimit()
        return ids.toIntArray()
    }

    private fun normalize(text: String, checkActive: () -> Unit): ByteArray {
        val input = text.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        var previousSpace = collapseSpaces
        var cursor = 0
        while (cursor < input.size) {
            checkActive()
            val (replacement, consumed) = match(input, cursor)
            var i = 0
            if (previousSpace) {
                while (i < replacement.size && replacement[i] == 32.toByte()) i++
            }
            if (i < replacement.size) {
                out.write(replacement, i, replacement.size - i)
                previousSpace = collapseSpaces && replacement.last() == 32.toByte()
            }
            cursor += consumed
            require(out.size() <= 65_536) { "SOPRO_NORMALIZED_LIMIT" }
        }
        val decoded = out.toByteArray()
        var length = decoded.size
        if (collapseSpaces) {
            while (length > 0 && decoded[length - 1] == 32.toByte()) length--
        }
        val result = ByteArrayOutputStream()
        val space = if (escapeSpaces) "▁".toByteArray(Charsets.UTF_8) else byteArrayOf(32)
        if (length > 0 && dummyPrefix) result.write(space)
        for (i in 0 until length) {
            if (decoded[i] == 32.toByte()) {
                result.write(space)
            } else {
                result.write(decoded[i].toInt())
            }
        }
        return result.toByteArray()
    }

    /** SentencePiece's serialized double-array trie is the authoritative normalization map. */
    private fun match(input: ByteArray, start: Int): Pair<ByteArray, Int> {
        symbols.firstOrNull { symbol -> start + symbol.size <= input.size && symbol.indices.all { input[start + it] == symbol[it] } }?.let {
            return it to it.size
        }
        fun offset(value: Int) = (value ushr 10) shl ((value and 512) ushr 6)
        var node = offset(charsMap[0])
        var consumed = 0
        var replacement = 0
        for (i in start until input.size) {
            val label = input[i].toInt() and 255
            node = node xor label
            if (node !in charsMap.indices) break
            val entry = charsMap[node]
            if (entry and 0x800000ff.toInt() != label) break
            node = node xor offset(entry)
            if (entry and 256 != 0) {
                require(node in charsMap.indices)
                consumed = i - start + 1
                replacement = charsMap[node] and Int.MAX_VALUE
            }
        }
        if (consumed > 0) {
            require(replacement in replacements.indices)
            var end = replacement
            while (end < replacements.size && replacements[end] != 0.toByte()) end++
            require(end < replacements.size)
            return replacements.copyOfRange(replacement, end) to consumed
        }
        val width = utf8Width(input[start])
        return input.copyOfRange(start, start + width) to width
    }

    companion object {
        private const val SIZE = 370_821L
        private const val SHA = "2d76e7a4e8dbd0a4d2137c13200ac9710ad3fd93fad20a61f71102ab7bae754d"

        fun open(file: File): SoproTokenizer {
            require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == SIZE) { "SOPRO_TOKENIZER_FILE" }
            val raw = file.readBytes()
            require(raw.size.toLong() == SIZE && MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) } == SHA) { "SOPRO_TOKENIZER_HASH" }
            val model = Proto(raw)
            val trainer = Proto(model.one(2))
            require(trainer.number(3, 1) == 1 && trainer.number(35, 0) == 1 && trainer.number(24, 0) == 0) { "SOPRO_TOKENIZER_CONTRACT" }
            val normalizer = Proto(model.one(3))
            val map = ByteBuffer.wrap(normalizer.one(2)).order(ByteOrder.LITTLE_ENDIAN)
            val length = map.int
            require(length >= 1_024 && length % 1_024 == 0 && length < map.remaining())
            val trie = IntArray(length / 4) { map.int }
            val values = ByteArray(map.remaining()).also(map::get)
            val pieces = model.all(1).mapIndexed { id, data ->
                val p = Proto(data)
                Piece(id, p.one(1).toString(Charsets.UTF_8), Float.fromBits(p.number(2, 0)), p.number(3, 1))
            }
            return SoproTokenizer(
                pieces, trie, values,
                normalizer.number(3, 1) != 0,
                normalizer.number(4, 1) != 0,
                normalizer.number(5, 1) != 0,
                trainer.number(40, 0), trainer.number(41, 1), trainer.number(42, 2)
            )
        }

        internal fun prepareText(input: String): String {
            fun space(c: Char) = Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085'
            val clean = StringBuilder()
            var pending = false
            for (c in input) {
                if (space(c)) {
                    pending = clean.isNotEmpty()
                } else {
                    if (pending) clean.append(' ')
                    clean.append(c)
                    pending = false
                }
            }
            require(clean.isNotEmpty())
            var text = clean.toString().replace("…", "...").replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'')
            val width = Character.charCount(text.codePointAt(0))
            if (Character.isLowerCase(text.codePointAt(0))) text = text.substring(0, width).uppercase(Locale.ROOT) + text.substring(width)
            for (punctuation in ",.!?;:") text = text.replace(" $punctuation", punctuation.toString())
            return if (text.last() in ".!?-,;:") text else "$text."
        }

        private fun utf8Width(byte: Byte): Int {
            val value = byte.toInt() and 255
            return when {
                value < 128 -> 1
                value in 194..223 -> 2
                value in 224..239 -> 3
                value in 240..244 -> 4
                else -> error("SOPRO_UTF8")
            }
        }
    }

    /** Bounded protobuf parser; the model bytes have already passed exact SHA verification. */
    private class Proto(private val data: ByteArray) {
        private var position = 0
        private val fields = HashMap<Int, MutableList<ByteArray>>()

        init {
            while (position < data.size) {
                val tag = varint()
                val field = tag ushr 3
                require(field > 0)
                val value = when (tag and 7) {
                    0 -> ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(varint()).array()
                    1 -> take(8)
                    2 -> take(varint())
                    5 -> take(4)
                    else -> error("SOPRO_PROTO_WIRE")
                }
                fields.getOrPut(field) { ArrayList() }.add(value)
            }
        }

        private fun take(size: Int): ByteArray {
            require(size >= 0 && size <= data.size - position) { "SOPRO_PROTO_LENGTH" }
            return data.copyOfRange(position, position + size).also { position += size }
        }

        private fun varint(): Int {
            var result = 0
            for (shift in 0 until 70 step 7) {
                require(position < data.size) { "SOPRO_PROTO_TRUNCATED" }
                val byte = data[position++].toInt() and 255
                if (shift < 32) result = result or ((byte and 127) shl shift)
                if (byte and 128 == 0) return result
            }
            error("SOPRO_PROTO_VARINT")
        }

        fun all(field: Int): List<ByteArray> = fields[field].orEmpty()
        fun one(field: Int): ByteArray = all(field).single()
        fun number(field: Int, fallback: Int): Int = fields[field]?.single()?.let {
            require(it.size == 4)
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).int
        } ?: fallback
    }
}
