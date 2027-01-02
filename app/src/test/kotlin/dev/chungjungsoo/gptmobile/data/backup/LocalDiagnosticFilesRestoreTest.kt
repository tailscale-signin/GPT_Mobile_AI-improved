package dev.chungjungsoo.gptmobile.data.backup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalDiagnosticFilesRestoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun replacementSkipsManagedLogsButRestoresAttachedReportsAndSimilarNames() {
        val internal = temporary.newFolder("internal")
        val external = temporary.newFolder("external")
        val staging = temporary.newFolder("staging")
        val current = write(internal, "diagnostics/current.log", "current device log")
        val previous = write(external, "diagnostics/previous.log", "previous device log")
        val attached = "internal/attachments/diagnostics/report.txt"
        val similar = "external/diagnostics-report.txt"
        write(staging, attached, "attached report")
        write(staging, similar, "user document")
        // Managed logs were deliberately not extracted. Their missing staged files
        // must not stop installation of the selected ordinary attachments.
        val paths = linkedSetOf("internal/diagnostics/current.log", "external/diagnostics/previous.log", attached, similar)
        val replacement = CompleteBackupFiles(mapOf("internal" to internal, "external" to external)).replacement(staging, paths)

        replacement.apply()
        replacement.cleanup()

        assertEquals("current device log", current.readText())
        assertEquals("previous device log", previous.readText())
        assertEquals("attached report", File(internal, "attachments/diagnostics/report.txt").readText())
        assertEquals("user document", File(external, "diagnostics-report.txt").readText())
        assertFalse(internal.walkTopDown().any { it.name.startsWith(".full-restore-") })
    }

    @Test
    fun rollbackKeepsNewLogEntriesAndRestoresTheOriginalAttachment() {
        val internal = temporary.newFolder("rollback-internal")
        val staging = temporary.newFolder("rollback-staging")
        val current = write(internal, "diagnostics/current.log", "before")
        val attachment = write(internal, "attachments/report.txt", "original attachment")
        write(staging, "internal/diagnostics/current.log", "archived log")
        write(staging, "internal/attachments/report.txt", "archived attachment")
        val replacement = CompleteBackupFiles(mapOf("internal" to internal)).replacement(
            staging,
            linkedSetOf("internal/diagnostics/current.log", "internal/attachments/report.txt")
        )

        replacement.apply()
        current.appendText(" during restore")
        replacement.rollback()

        assertEquals("before during restore", current.readText())
        assertEquals("original attachment", attachment.readText())
    }

    @Test
    fun anOldFileNamedAsTheManagedDirectoryCannotReplaceLiveLogs() {
        val internal = temporary.newFolder("directory-internal")
        val staging = temporary.newFolder("directory-staging")
        val current = write(internal, "diagnostics/current.log", "keep")
        val replacement = CompleteBackupFiles(mapOf("internal" to internal)).replacement(staging, setOf("internal/diagnostics"))

        replacement.apply()
        replacement.cleanup()

        assertEquals("keep", current.readText())
    }

    @Test
    fun diagnosticPrefixesDoNotBypassArchivePathValidation() {
        val internal = temporary.newFolder("invalid-internal")
        val staging = temporary.newFolder("invalid-staging")
        val files = CompleteBackupFiles(mapOf("internal" to internal))
        for (path in listOf("internal/diagnostics/../file", "internal/diagnostics/.full-restore-old/file", "internal/diagnostics/invalid\\name")) {
            assertThrows(IllegalArgumentException::class.java) { files.replacement(staging, setOf(path)) }
        }
    }

    private fun write(root: File, path: String, contents: String): File = File(root, path).apply {
        check(parentFile!!.mkdirs() || parentFile!!.isDirectory)
        writeText(contents)
    }
}
