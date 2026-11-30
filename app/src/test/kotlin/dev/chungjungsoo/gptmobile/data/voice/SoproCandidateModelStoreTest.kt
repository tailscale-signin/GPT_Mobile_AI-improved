package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SoproCandidateModelStoreTest {
    @get:Rule val files = TemporaryFolder()
    private val data = byteArrayOf(1, 2, 3)
    private val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val asset = LocalVoiceAsset("r6/wfp16/model.tflite", data.size.toLong(), hash, listOf("https://models.example/model"))

    private fun store(root: File, asset: LocalVoiceAsset = this.asset) = LocalVoiceModelStore(root, listOf(asset)) {
        object : LocalVoiceAssetSource {
            override fun open(url: String) = LocalVoiceAssetStream(data.inputStream(), data.size.toLong())
            override fun cancel() = Unit
        }
    }

    @Test
    fun inventoryContainsOnlyPinnedCandidateAssets() {
        val assets = SoproCandidateModelStore.ASSETS
        assertEquals(21, assets.size)
        assertEquals(SoproCandidateModelStore.TOTAL_BYTES, assets.sumOf { it.bytes })
        assertEquals(assets.size, assets.map { it.name }.distinct().size)
        val baseContract = assets.single { it.name == "contract.json" }
        assertTrue(baseContract.urls.single().contains("/resolve/${SoproCandidateModelStore.BASE_CONTRACT_REVISION}/"))
        assertTrue(
            assets.filterNot { it.name == "contract.json" }.all {
                it.urls.single().contains("/resolve/${SoproCandidateModelStore.REVISION}/") &&
                    it.sha256.length == 64
            }
        )
        assertTrue(assets.none { it.name.endsWith(".wav") })
    }

    @Test
    fun nestedAssetInstallsAndParentSymlinkInvalidatesLease() = runBlocking {
        val store = store(files.newFolder())
        store.install()
        assertTrue(store.isInstalled())
        assertTrue(store.acquireUse())
        store.releaseUse()
        val parent = File(store.modelDirectory(), "r6")
        val moved = File(store.modelDirectory().parentFile, "outside")
        assertTrue(parent.renameTo(moved))
        Files.createSymbolicLink(parent.toPath(), moved.toPath())
        assertFalse(store.acquireUse())
        assertFalse(store.isInstalled())
    }

    @Test
    fun traversalAndStagingSymlinkNeverBecomeReady() = runBlocking {
        assertTrue(runCatching { store(files.newFolder(), asset.copy(name = "../model.tflite")) }.isFailure)
        val root = files.newFolder()
        val stage = File(root, "installing").apply { mkdirs() }
        val outside = files.newFolder()
        Files.createSymbolicLink(File(stage, "r6").toPath(), outside.toPath())
        val store = store(root)
        store.install()
        assertFalse(store.isInstalled())
        assertTrue(outside.listFiles().orEmpty().isEmpty())
    }
}
