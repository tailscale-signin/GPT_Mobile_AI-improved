package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.DataInputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** The Blender worker writes ordered, uncompressed PNG entries. Never extract arbitrary ZIP paths. */
internal class MeshFrames(private val file: File, val count: Int, val edge: Int) {
    init {
        require(count in 8..48 && edge in 128..1024)
    }

    private fun name(i: Int) = "frame-" + i.toString().padStart(3, '0') + ".png"

    // Budget the entire decoded loop, including the largest 48-frame job, for 16 MiB of RGBA.
    val sample: Int = generateSequence(1) { it * 2 }.first {
        val side = (edge + it - 1) / it
        side * side * 4 * count <= 16 * 1024 * 1024
    }

    private fun entry(archive: ZipFile, index: Int): ZipEntry {
        require(index in 0 until count && archive.size() == count)
        val entry = requireNotNull(archive.getEntry(name(index)))
        require(entry.method == ZipEntry.STORED && entry.size == entry.compressedSize && entry.size in 57L..(edge * edge * 9L + 65536L))
        return entry
    }

    private fun checkHeader(input: DataInputStream) {
        require(input.readLong() == -8552249625308161526L) // PNG signature
        require(input.readInt() == 13 && input.readInt() == 0x49484452)
        require(input.readInt() == edge && input.readInt() == edge)
    }

    fun validate() {
        require(file.length() in 1L..96L * 1024 * 1024)
        ZipFile(file).use { archive ->
            repeat(count) { index ->
                DataInputStream(archive.getInputStream(entry(archive, index))).use { checkHeader(it) }
            }
        }
    }

    fun read(index: Int): ByteArray = ZipFile(file).use { archive ->
        val expected = entry(archive, index)
        val data = ByteArray(expected.size.toInt())
        DataInputStream(archive.getInputStream(expected)).use {
            it.readFully(data)
            require(it.read() == -1)
        }
        require(CRC32().apply { update(data) }.value == expected.crc)
        checkHeader(DataInputStream(data.inputStream()))
        data
    }
}
