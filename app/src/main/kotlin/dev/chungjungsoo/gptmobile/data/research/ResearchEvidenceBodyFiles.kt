package dev.chungjungsoo.gptmobile.data.research

import android.util.AtomicFile
import java.io.File

/** Logical chunk IDs remain stable; protected copies survive collectors from older binaries. */
internal object ResearchEvidenceBodyFiles {
    fun protectedName(logicalName: String): String {
        require(logicalName.matches(Regex("[a-f0-9]{64}\\.chunk"))) { "RESEARCH_EVIDENCE_BODY_REFERENCE_INVALID" }
        return logicalName.removeSuffix(".chunk") + ".evidence-chunk"
    }

    fun logicalName(file: File): String = if (file.extension == "evidence-chunk") file.name.removeSuffix(".evidence-chunk") + ".chunk" else file.name

    fun read(directory: File, logicalName: String, maximumBytes: Int = 64 * 1024): String? {
        val protectedName = protectedName(logicalName)
        for (name in listOf(logicalName, protectedName)) {
            val path = File(directory, name)
            val body = ResearchAtomicFiles.locked(path) {
                val backup = File(path.path + ".bak")
                if ((!path.isFile && !backup.isFile) || maxOf(path.length(), backup.length()) !in 1..maximumBytes.toLong()) return@locked null
                runCatching {
                    AtomicFile(path).openRead().use { input ->
                        require(input.channel.size() in 1..maximumBytes.toLong())
                        input.readBytes().decodeToString(throwOnInvalidSequence = true)
                    }
                }.getOrNull()?.takeIf { researchHash(it) + ".chunk" == logicalName }
            }
            if (body != null) return body
        }
        return null
    }
}
