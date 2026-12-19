package dev.chungjungsoo.gptmobile.data.backup

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupRestorePreviewTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun inspectionReadsMetadataAndOnlyTheRequestedDatabaseWithoutInstallingAssets() {
        val sources = mapOf(
            "database.sqlite" to temp.newFile("db").apply { writeText("database bytes") },
            "external/models/sample/model.bin" to temp.newFile("model").apply { writeText("model bytes") }
        )
        val metadata = CompleteBackupManifest(
            files = sources.mapValues { it.value.length() },
            sections = setOf(CompleteBackupSection.SETTINGS.name, CompleteBackupSection.LOCAL_MODELS.name)
        )
        val archive = temp.newFile("preview.zip")
        CompleteBackupArchive.write(archive, metadata, sources)
        val stage = temp.newFolder("read-only-inspection")
        val database = File(stage, "preview.sqlite")
        val inspected = CompleteBackupArchive.inspect(archive, 1_024, database)
        assertEquals(metadata, inspected)
        assertEquals("database bytes", database.readText())
        assertEquals(setOf("preview.sqlite"), stage.listFiles().orEmpty().map { it.name }.toSet())
        assertFalse(File(temp.root, "external/models/sample/model.bin").exists())
    }

    @Test fun inspectionRejectsNewerSchemasPathTraversalAndSizeMismatchBeforeWritingDatabase() {
        val invalid = listOf(
            CompleteBackupManifest(version = LegacyBackupConverter.CURRENT_VERSION + 1),
            CompleteBackupManifest(files = mapOf("internal/../escape" to 1L)),
            CompleteBackupManifest(files = mapOf("database.sqlite" to 20L))
        )
        invalid.forEachIndexed { index, manifest ->
            val archive = temp.newFile("invalid-$index.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(Json.encodeToString(manifest).toByteArray())
                zip.closeEntry()
                manifest.files.keys.forEach { path ->
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(byteArrayOf(1))
                    zip.closeEntry()
                }
            }
            val database = File(temp.root, "invalid-$index.sqlite")
            assertThrows(IllegalArgumentException::class.java) { CompleteBackupArchive.inspect(archive, 1_024, database) }
            assertFalse(database.exists())
        }
    }

    @Test fun inspectionEnforcesTheSameFreeSpaceBudgetAsRestoration() {
        val file = temp.newFile("payload").apply { writeText("12345678") }
        val archive = temp.newFile("bounded.zip")
        CompleteBackupArchive.write(archive, CompleteBackupManifest(files = mapOf("internal/attachments/data" to file.length())), mapOf("internal/attachments/data" to file))
        assertThrows(IllegalArgumentException::class.java) { CompleteBackupArchive.inspect(archive, 7) }
        assertEquals(8L, CompleteBackupArchive.inspect(archive, 8).files.values.sum())
    }

    @Test fun restoredSelectionListsOnlyAvailableContentsAndRetainsDependencyRequirements() {
        val preview = BackupRestorePreview(
            CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.ATTACHMENTS)),
            2,
            128L,
            false,
            true,
            "a".repeat(64)
        )
        assertEquals(
            setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.ATTACHMENTS),
            preview.selectedSections(CompleteBackupSelection(setOf(CompleteBackupSection.ATTACHMENTS)))
        )
        assertTrue(preview.selectedSections(CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS))).isEmpty())
        assertEquals("a".repeat(64), preview.sourceSha256)
    }
}
