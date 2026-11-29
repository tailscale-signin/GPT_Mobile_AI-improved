package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PortugueseSpeechModelStoreTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun inspectionAndAcquisitionNeverDownloadMissingAssets() = runBlocking {
        val reads = AtomicInteger()
        val store = fixture(files.newFolder(), reads)
        store.refresh()
        assertFalse(store.isReady())
        assertNull(store.acquire())
        assertEquals(0, reads.get())
    }

    @Test
    fun sharedVerifiedInstallationWaitsForTheActualNativeLeaseBeforeRemoval() = runBlocking {
        withTimeout(4_000) {
            val root = files.newFolder()
            val reads = AtomicInteger()
            val first = fixture(root, reads)
            val second = fixture(root, reads)
            first.install()
            second.install()
            assertEquals(3, reads.get())
            assertTrue(first.isReady())
            val lease = requireNotNull(first.acquire())
            val removal = async(Dispatchers.IO) { second.remove() }
            try {
                delay(50)
                assertFalse(removal.isCompleted)
                assertTrue(File(lease.directory, "model.onnx").isFile)
            } finally {
                lease.close()
                lease.close()
            }
            removal.await()
            assertFalse(first.isReady())
            assertNull(first.acquire())
        }
    }

    @Test
    fun aCorruptModelOrConfigurationCannotBecomeReady() = runBlocking {
        for (damaged in listOf("model.onnx", "config.json")) {
            val store = fixture(files.newFolder(), corrupt = damaged)
            store.install()
            assertEquals(LocalVoiceModelStatus.FAILED, store.state.value.status)
            assertEquals(VoiceAssetFailureKind.INTEGRITY, store.state.value.failureKind)
            assertFalse(store.isReady())
            assertNull(store.acquire())
        }
    }

    @Test
    fun replacingInstalledBytesInvalidatesTheLeaseEvenWhenLengthMatches() = runBlocking {
        val store = fixture(files.newFolder())
        store.install()
        assertNotNull(store.acquire()?.also { it.close() })
        File(store.modelDirectory(), "model.onnx").writeText("badweights")
        store.refresh(forceVerification = true)
        assertFalse(store.isReady())
        assertNull(store.acquire())
    }

    @Test
    fun publisherPinsBindModelConfigurationAndRetainedModelCardToOneRevision() {
        val assets = PortugueseSpeechModelStore.MODEL_ASSETS
        assertEquals(3, assets.size)
        assertEquals(PortugueseSpeechModelStore.TOTAL_BYTES, assets.sumOf { it.bytes })
        assertEquals(PortugueseSpeechModelStore.MODEL_SHA256, assets.single { it.name == "model.onnx" }.sha256)
        assertEquals(PortugueseSpeechModelStore.CONFIG_SHA256, assets.single { it.name == "config.json" }.sha256)
        assets.forEach { asset ->
            assertTrue(asset.urls.single().contains("/resolve/${PortugueseSpeechModelStore.MODEL_REVISION}/"))
            assertEquals(64, asset.sha256.length)
        }
        assertEquals("pt-PT", PortugueseSpeechCatalog.profile.tag)
        assertEquals(0, PortugueseSpeechCatalog.modelVoice("portuguese-f3"))
        assertEquals(1, PortugueseSpeechCatalog.modelVoice("portuguese-m1"))
    }

    private fun fixture(root: File, reads: AtomicInteger = AtomicInteger(), corrupt: String? = null): PortugueseSpeechModelStore {
        val bodies = mapOf("model.onnx" to "theweights".toByteArray(), "config.json" to "configuration".toByteArray(), "MODEL_CARD.md" to "attribution".toByteArray())
        val assets = bodies.map { (name, bytes) -> LocalVoiceAsset(name, bytes.size.toLong(), hash(bytes), listOf("https://models.example/$name")) }
        return PortugueseSpeechModelStore(
            LocalVoiceModelStore(root, assets, revision = "test-portuguese", sourceFactory = {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        reads.incrementAndGet()
                        val name = url.substringAfterLast('/')
                        val bytes = if (name == corrupt) "corruption".toByteArray() else bodies.getValue(name)
                        return LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                    override fun cancel() = Unit
                }
            })
        )
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
