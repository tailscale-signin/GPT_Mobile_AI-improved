package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KokoroModelVariantTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun defaultInstallationKeepsTheExistingCompactModelIdentity() {
        val directory = files.newFolder()
        val default = KokoroModelPack.store(directory)
        val explicit = KokoroModelPack.store(directory, variant = KokoroModelVariant.INT8)
        assertEquals(default.modelDirectory(), explicit.modelDirectory())
        assertEquals(KokoroModelPack.MODEL, KokoroModelVariant.INT8.modelFile)
        assertEquals(KokoroModelPack.MODEL_SHA256, KokoroModelVariant.INT8.modelSha256)
        assertEquals(KokoroModelPack.DOWNLOAD_BYTES, default.state.value.totalBytes)
    }

    @Test fun downloadsUseExactPublisherSnapshotsAndPreserveTheInstalledPackIdentity() {
        val snapshots = mapOf(
            KokoroModelVariant.INT8 to "57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2",
            KokoroModelVariant.ORIGINAL_FP32 to "f7b96bb6bef5c5da4d3aa4f4e0498fbbf62dc78b"
        )
        for ((variant, commit) in snapshots) {
            val files = KokoroModelPack.files(variant)
            assertEquals(setOf(variant.modelFile, "voices.bin", "tokens.txt", "lexicon-us-en.txt", "lexicon-gb-en.txt", "LICENSE"), files.map { it.name }.toSet())
            assertEquals(6, files.size)
            assertEquals(variant.downloadBytes, files.sumOf { it.bytes })
            val model = files.single { it.name == variant.modelFile }
            assertEquals(variant.modelBytes, model.bytes)
            assertEquals(variant.modelSha256, model.sha256)
            files.forEach { file ->
                assertEquals(listOf("https://huggingface.co/csukuangfj/${variant.revision}/resolve/$commit/${file.name}"), file.urls)
                assertTrue(file.bytes > 0 && file.sha256.matches(Regex("[0-9a-f]{64}")))
            }
            assertEquals(variant.archiveSha256, VoiceInstallPlan.legacy(variant).identity.substringAfterLast('|'))
        }
    }

    @Test fun incorrectPublisherSizeFailsBeforeAnyPackIsPublished() = runBlocking {
        for (variant in KokoroModelVariant.entries) {
            val source = object : LocalVoiceAssetSource {
                override fun open(url: String): LocalVoiceAssetStream {
                    assertEquals("${variant.assetBaseUrl}/${variant.modelFile}", url)
                    return LocalVoiceAssetStream(ByteArrayInputStream(byteArrayOf()), variant.modelBytes + 1)
                }
                override fun cancel() = Unit
            }
            val store = KokoroModelPack.store(files.newFolder(), { source }, variant)
            store.install()
            assertEquals(LocalVoiceModelStatus.FAILED, store.state.value.status)
            assertEquals(VoiceAssetFailureKind.INTEGRITY, store.state.value.failureKind)
            assertFalse(store.modelDirectory().exists())
        }
    }

    @Test fun variantsHaveIndependentStorageProgressAndWeightIdentity() = runBlocking {
        val directory = files.newFolder()
        val compact = KokoroModelPack.store(directory)
        val original = KokoroModelPack.store(directory, variant = KokoroModelVariant.ORIGINAL_FP32)
        assertNotEquals(compact.modelDirectory(), original.modelDirectory())
        assertNotEquals(KokoroModelVariant.INT8.modelSha256, KokoroModelVariant.ORIGINAL_FP32.modelSha256)
        assertEquals(366_097_081L, original.state.value.totalBytes)
        compact.refresh()
        assertEquals(LocalVoiceModelStatus.NOT_INSTALLED, compact.state.value.status)
        assertEquals(LocalVoiceModelStatus.CHECKING, original.state.value.status)
        assertFalse(original.verifyInstalledFiles())
    }

    @Test fun removingOneVariantPreservesTheOtherInstalledDirectory() = runBlocking {
        val directory = files.newFolder()
        val compact = KokoroModelPack.store(directory)
        val original = KokoroModelPack.store(directory, variant = KokoroModelVariant.ORIGINAL_FP32)
        compact.modelDirectory().mkdirs()
        original.modelDirectory().mkdirs()
        val other = File(original.modelDirectory(), "retained-test-fixture").apply { writeText("original variant") }
        compact.remove()
        assertFalse(compact.modelDirectory().exists())
        assertTrue(other.isFile)
    }
}
