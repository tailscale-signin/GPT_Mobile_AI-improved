package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    fun explicitInstallWaitsForCurrentPackOwnerAndReusesItsVerifiedFiles() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val root = files.newFolder()
        val first = fixture(root, reads, beforeRead = {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
        })
        val second = fixture(root, reads)
        val installing = async(Dispatchers.IO) { first.install() }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val queued = async(Dispatchers.IO) { second.install() }
            try {
                delay(100)
                assertFalse("A second explicit download must not silently finish before verification", queued.isCompleted)
            } finally {
                release.countDown()
                withTimeout(4_000) { queued.await() }
            }
            withTimeout(4_000) { installing.await() }
            assertTrue(second.isReady())
            assertEquals(3, reads.get())
        } finally {
            release.countDown()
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

    @Test
    fun enhancedVoicesUseDistinctPinnedAssetsAndTheirOwnTwoSpeakerGraph() {
        val assets = PortugueseSpeechModelStore.ENHANCED_MODEL_ASSETS
        assertEquals(3, assets.size)
        assertEquals(PortugueseSpeechModelStore.ENHANCED_TOTAL_BYTES, assets.sumOf { it.bytes })
        assertEquals(PortugueseSpeechModelStore.ENHANCED_MODEL_SHA256, assets.single { it.name == "model.onnx" }.sha256)
        assertEquals(PortugueseSpeechModelStore.ENHANCED_CONFIG_SHA256, assets.single { it.name == "config.json" }.sha256)
        assets.forEach { asset ->
            assertTrue(asset.urls.single().contains("/resolve/${PortugueseSpeechModelStore.ENHANCED_MODEL_REVISION}/"))
            assertEquals(64, asset.sha256.length)
        }
        assertEquals(4, PortugueseSpeechCatalog.VOICES.distinct().size)
        assertEquals(0, PortugueseSpeechCatalog.modelVoice(PortugueseSpeechCatalog.ENHANCED_FEMALE))
        assertEquals(1, PortugueseSpeechCatalog.modelVoice(PortugueseSpeechCatalog.ENHANCED_MALE))
        assertEquals(PortugueseSpeechCatalog.Model.ENHANCED, PortugueseSpeechCatalog.model(PortugueseSpeechCatalog.ENHANCED_FEMALE))
        assertEquals(PortugueseSpeechCatalog.Model.LEGACY, PortugueseSpeechCatalog.model("portuguese-f3"))
        assertTrue(runCatching { PortugueseSpeechCatalog.modelVoice("portuguese-f08") }.isFailure)
    }

    @Test
    fun enhancedSelectionNeverBorrowsLegacyReadinessOrStartsAnImplicitDownload() = runBlocking {
        val reads = AtomicInteger()
        val store = fixture(files.newFolder(), reads, enhanced = true)
        store.install()
        assertTrue(store.isReady("portuguese-f3"))
        assertFalse(store.isReady(PortugueseSpeechCatalog.ENHANCED_FEMALE))
        assertNull(store.acquire(PortugueseSpeechCatalog.ENHANCED_MALE))
        assertEquals(3, reads.get())
        store.install(PortugueseSpeechCatalog.ENHANCED_FEMALE)
        assertEquals(6, reads.get())
        assertTrue(store.isReady(PortugueseSpeechCatalog.ENHANCED_MALE))
        assertTrue(store.isReady("portuguese-m1"))
        assertFalse(store.modelDirectory() == store.modelDirectory(PortugueseSpeechCatalog.ENHANCED_MALE))
    }

    @Test
    fun selectedPackRemovalWaitsForItsNativeLeaseAndKeepsTheOtherVoicesInstalled() = runBlocking {
        withTimeout(4_000) {
            val store = fixture(files.newFolder(), enhanced = true)
            store.install()
            store.install(PortugueseSpeechCatalog.ENHANCED_FEMALE)
            val legacy = requireNotNull(store.acquire())
            val enhanced = requireNotNull(store.acquire(PortugueseSpeechCatalog.ENHANCED_FEMALE))
            val removing = async(Dispatchers.IO) { store.remove(PortugueseSpeechCatalog.ENHANCED_MALE) }
            try {
                delay(50)
                assertFalse(removing.isCompleted)
                assertTrue(File(enhanced.directory, "model.onnx").isFile)
                enhanced.close()
                removing.await()
                assertFalse(store.isReady(PortugueseSpeechCatalog.ENHANCED_FEMALE))
                assertTrue(store.isReady())
                assertTrue(File(legacy.directory, "model.onnx").isFile)
            } finally {
                enhanced.close()
                legacy.close()
            }
        }
    }

    @Test
    fun corruptEnhancedWeightsCannotInvalidateOrQualifyTheLegacyPack() = runBlocking {
        val store = fixture(files.newFolder(), corrupt = "enhanced/model.onnx", enhanced = true)
        store.install()
        store.install(PortugueseSpeechCatalog.ENHANCED_FEMALE)
        assertTrue(store.isReady())
        assertFalse(store.isReady(PortugueseSpeechCatalog.ENHANCED_FEMALE))
        assertEquals(VoiceAssetFailureKind.INTEGRITY, store.stateForVoice(PortugueseSpeechCatalog.ENHANCED_FEMALE).value.failureKind)
        assertNull(store.acquire(PortugueseSpeechCatalog.ENHANCED_MALE))
    }

    private fun fixture(root: File, reads: AtomicInteger = AtomicInteger(), corrupt: String? = null, beforeRead: () -> Unit = {}, enhanced: Boolean = false): PortugueseSpeechModelStore {
        val bodies = mapOf("model.onnx" to "theweights".toByteArray(), "config.json" to "configuration".toByteArray(), "MODEL_CARD.md" to "attribution".toByteArray())
        val assets = bodies.map { (name, bytes) -> LocalVoiceAsset(name, bytes.size.toLong(), hash(bytes), listOf("https://models.example/$name")) }
        fun local(directory: File, prefix: String = "") =
            LocalVoiceModelStore(directory, assets, revision = "test-portuguese", sourceFactory = {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        beforeRead()
                        reads.incrementAndGet()
                        val name = url.substringAfterLast('/')
                        val bytes = if (prefix + name == corrupt) "corruption".toByteArray() else bodies.getValue(name)
                        return LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                    override fun cancel() = Unit
                }
            })
        return PortugueseSpeechModelStore(
            local(if (enhanced) File(root, "legacy") else root),
            enhancedStore = if (enhanced) local(File(root, "enhanced"), "enhanced/") else null
        )
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
