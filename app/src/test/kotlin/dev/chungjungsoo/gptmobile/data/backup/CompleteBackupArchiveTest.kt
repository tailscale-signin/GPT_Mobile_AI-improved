package dev.chungjungsoo.gptmobile.data.backup

import android.app.Application
import android.net.Uri
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CompleteBackupArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun documentWriterTruncatesAnOlderFileAndReaderGetsTheSameBytes() = runBlocking {
        val file = temp.newFile("prior.gptbackup").apply { writeBytes(ByteArray(400_000)) }
        val uri = Uri.fromFile(file)
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val bytes = ByteArray(132_011) { (it % 239).toByte() }
        val totals = mutableListOf<Long>()
        RestoreDocument.write(resolver, uri, totals::add) { it.write(bytes) }
        assertEquals(bytes.size.toLong(), totals.last())
        assertEquals(bytes.size.toLong(), file.length())
        RestoreDocument.read(resolver, uri) { input, _ ->
            org.junit.Assert.assertArrayEquals(bytes, input.readBytes())
        }
    }

    @Test
    fun archivePreservesFilesAndExplicitPreferenceValues() {
        val sources = mapOf("database.sqlite" to temp.newFile("db").apply { writeText("db") }, "internal/attachments/file" to temp.newFile("file").apply { writeText("attachment") })
        val manifest = CompleteBackupManifest(
            preferences = mapOf("disabled" to BackupValue("boolean", "false"), "zero" to BackupValue("int", "0")),
            sharedPreferences = mapOf("llama_settings" to mapOf("advanced_settings" to BackupValue("string", "{}"))),
            secrets = mapOf("credential" to "c2VjcmV0"),
            files = sources.mapValues { it.value.length() }
        )
        val archive = temp.newFile("backup.zip")
        CompleteBackupArchive.write(archive, manifest, sources)
        val staging = temp.newFolder("staging")
        val updates = mutableListOf<Pair<Long, Long>>()
        val restored = CompleteBackupArchive.read(archive, staging, 1024) { done, total ->
            updates += done to total
        }
        assertEquals(manifest, restored)
        assertEquals(0L, updates.first().first)
        assertEquals(manifest.files.values.sum(), updates.last().first)
        assertEquals(manifest.files.values.sum(), updates.last().second)
        assertEquals("attachment", File(staging, "internal/attachments/file").readText())
    }

    @Test
    fun traversalUnknownEntriesAndInsufficientSpaceAreRejected() {
        for (path in listOf("../outside", "internal/../outside", "internal/a/../../outside", "internal/datastore/config", "/internal/file", "internal/C:\\file")) {
            assertThrows(IllegalArgumentException::class.java) { CompleteBackupArchive.validatePath(path) }
        }
        val manifest = CompleteBackupManifest(preferences = emptyMap(), sharedPreferences = emptyMap(), secrets = emptyMap(), files = mapOf("database.sqlite" to 2L))
        val archive = temp.newFile("bad.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((name, bytes) in mapOf("manifest.json" to Json.encodeToString(manifest), "database.sqlite" to "db", "extra" to "unexpected")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes.toByteArray())
                zip.closeEntry()
            }
        }
        assertThrows(IllegalArgumentException::class.java) { CompleteBackupArchive.read(archive, temp.newFolder("stage"), 1024) }
        CompleteBackupArchive.write(archive, manifest, mapOf("database.sqlite" to temp.newFile("db").apply { writeText("db") }))
        assertThrows(IllegalArgumentException::class.java) { CompleteBackupArchive.read(archive, temp.newFolder("small"), 1) }
    }

    @Test
    fun failedFileInstallationRestoresOriginalFiles() {
        val internal = temp.newFolder("internal")
        val external = temp.newFolder("external")
        val existing = File(internal, "new").apply { writeText("original") }
        val datastore = File(internal, "datastore/prefs").apply {
            parentFile!!.mkdirs()
            writeText("live preferences")
        }
        val staging = temp.newFolder("staging")
        File(staging, "internal/new/child.txt").apply {
            parentFile!!.mkdirs()
            writeText("new")
        }
        val replacement = CompleteBackupFiles(mapOf("internal" to internal, "external" to external))
            .replacement(staging, linkedSetOf("internal/new/child.txt", "external/missing.txt"))
        assertThrows(Exception::class.java) { replacement.apply() }
        replacement.rollback()
        assertEquals("original", existing.readText())
        assertEquals("live preferences", datastore.readText())
        assertFalse(File(internal, "new/child.txt").exists())
    }

    @Test
    fun interruptedRestoreRecoversFilesWhenDatabaseDidNotCommit() {
        val internal = temp.newFolder("journal-internal")
        val external = temp.newFolder("journal-external")
        val journal = File(temp.root, "restore-journal.json")
        val original = File(internal, "attachment.bin").apply { writeText("original") }
        val staging = temp.newFolder("journal-stage")
        File(staging, "internal/attachment.bin").apply {
            parentFile!!.mkdirs()
            writeText("restored")
        }
        val storage = CompleteBackupFiles(mapOf("internal" to internal, "external" to external), transactionJournal = journal)

        storage.replacement(staging, setOf("internal/attachment.bin"), "interrupted").apply()
        assertEquals("restored", original.readText())
        storage.recoverInterruptedRestore(committedTransactionId = null)

        assertEquals("original", original.readText())
        assertFalse(journal.exists())
    }

    @Test
    fun interruptedBatchUsesOnePlanAndRollsBackOnlyStartedFiles() {
        val internal = temp.newFolder("batch")
        val journal = File(temp.root, "batch.json")
        val staging = temp.newFolder("batch-stage")
        val paths = (0 until 128).mapTo(linkedSetOf()) { "internal/photos/$it" }
        paths.forEach { path ->
            File(staging, path).apply {
                parentFile!!.mkdirs()
                writeText("from backup")
            }
        }
        val original = File(internal, "photos/0").apply {
            parentFile!!.mkdirs()
            writeText("original")
        }
        val conflict = File(internal, "directory/keep").apply {
            parentFile!!.mkdirs()
            writeText("unrelated")
        }
        File(staging, "internal/directory").writeText("must not replace a directory")
        paths += "internal/directory"
        paths += "internal/later"
        fun storage() = CompleteBackupFiles(mapOf("internal" to internal), transactionJournal = journal)

        assertThrows(IllegalStateException::class.java) {
            storage().replacement(staging, paths, "batch").apply()
        }
        assertEquals("from backup", original.readText())
        assertEquals("from backup", File(internal, "photos/127").readText())
        // Progress no longer rewrites every entry in the plan as the batch advances.
        assertFalse(journal.readText().contains("\"started\":true"))
        val later = File(internal, "later").apply { writeText("created independently") }
        storage().recoverInterruptedRestore(committedTransactionId = null)

        assertEquals("original", original.readText())
        assertEquals(listOf("0"), original.parentFile!!.list().orEmpty().toList())
        assertEquals("unrelated", conflict.readText())
        assertEquals("created independently", later.readText())
        assertFalse(journal.exists())
        assertFalse(temp.root.walkTopDown().any { it.name.startsWith(".full-restore-") })
    }

    @Test
    fun previousJournalFormatStillRecoversStartedFilesAndLeavesUnstartedFilesAlone() {
        val internal = temp.newFolder("legacy")
        val original = File(internal, ".full-restore-old/existing").apply {
            parentFile!!.mkdirs()
            writeText("original")
        }
        val restored = File(internal, "existing").apply { writeText("restored") }
        val added = File(internal, "added").apply { writeText("new") }
        val later = File(internal, "later").apply { writeText("independent") }
        val journal = temp.newFile("old.json").apply {
            writeText(
                """{"id":"old","entries":[
                    {"path":"internal/existing","existedBefore":true,"started":true},
                    {"path":"internal/added","existedBefore":false,"started":true},
                    {"path":"internal/later","existedBefore":false,"started":false}
                ]}"""
            )
        }
        CompleteBackupFiles(mapOf("internal" to internal), transactionJournal = journal)
            .recoverInterruptedRestore(committedTransactionId = null)

        assertEquals("original", restored.readText())
        assertFalse(original.exists())
        assertFalse(added.exists())
        assertEquals("independent", later.readText())
        assertFalse(journal.exists())
    }

    @Test
    fun committedRestoreRecoveryKeepsNewFilesAndCleansJournal() {
        val internal = temp.newFolder("committed-internal")
        val external = temp.newFolder("committed-external")
        val journal = File(temp.root, "committed-restore-journal.json")
        val staging = temp.newFolder("committed-stage")
        File(staging, "internal/new.bin").apply {
            parentFile!!.mkdirs()
            writeText("restored")
        }
        val storage = CompleteBackupFiles(mapOf("internal" to internal, "external" to external), transactionJournal = journal)

        storage.replacement(staging, setOf("internal/new.bin"), "committed").apply()
        storage.recoverInterruptedRestore(committedTransactionId = "committed")

        assertEquals("restored", File(internal, "new.bin").readText())
        assertFalse(journal.exists())
    }

    @Test
    fun oldMediaIsValidatedButOnlySelectedFilesUseStagingSpaceAndProgress() {
        val files = mapOf(
            "database.sqlite" to temp.newFile("db").apply { writeText("db") },
            "internal/attachments/file" to temp.newFile("photo").apply { writeBytes(ByteArray(4096)) },
            "external/models/pack/model.bin" to temp.newFile("model").apply { writeBytes(ByteArray(8192)) }
        )
        val manifest = CompleteBackupManifest(files = files.mapValues { it.value.length() })
        val archive = temp.newFile("older.zip")
        CompleteBackupArchive.write(archive, manifest, files)
        val stage = temp.newFolder("small")
        val progress = mutableListOf<Pair<Long, Long>>()
        val restored = CompleteBackupArchive.read(archive, stage, 2, includePath = { it == "database.sqlite" }) { done, total ->
            progress += done to total
        }
        assertEquals(manifest, restored)
        assertEquals(2L to 2L, progress.last())
        assertEquals(listOf("database.sqlite"), stage.list().orEmpty().toList())
        assertEquals("db", File(stage, "database.sqlite").readText())
        assertThrows(IllegalArgumentException::class.java) {
            CompleteBackupArchive.read(archive, temp.newFolder("full"), 2)
        }
    }
}
