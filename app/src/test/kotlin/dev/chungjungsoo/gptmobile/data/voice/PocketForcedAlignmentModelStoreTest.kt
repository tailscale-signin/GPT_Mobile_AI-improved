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

class PocketForcedAlignmentModelStoreTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun modelAndVocabularyAreIndependentlyPinnedAndCoverEveryPocketLanguage() {
        val assets = PocketForcedAlignmentModelStore.MODEL_ASSETS
        assertEquals(2, assets.size)
        assertEquals(328_184_981L, assets.sumOf { it.bytes })
        assertEquals(PocketForcedAlignmentModelStore.TOTAL_BYTES, assets.sumOf { it.bytes })
        assertEquals(PocketForcedAlignmentModelStore.MODEL_SHA256, assets.single { it.name == "model.int8.onnx" }.sha256)
        assertEquals(PocketForcedAlignmentModelStore.TOKENS_SHA256, assets.single { it.name == "tokens.txt" }.sha256)
        assets.forEach { asset ->
            assertTrue(asset.urls.single().contains("/resolve/${PocketForcedAlignmentModelStore.MODEL_REVISION}/"))
            assertEquals(64, asset.sha256.length)
        }
        MediaPipeSpeechVoices.profiles(MediaPipeSpeechEngine.POCKET_MULTILINGUAL).forEach {
            assertTrue("Missing ${it.tag}", PocketForcedAlignmentModelStore.supportsLanguage(it.tag))
        }
        assertTrue(PocketForcedAlignmentModelStore.supportsLanguage("pt_BR"))
        assertFalse(PocketForcedAlignmentModelStore.supportsLanguage("ja-JP"))
        assertFalse(PocketForcedAlignmentModelStore.supportsLanguage(""))
    }

    @Test
    fun verifiedModelIsSharedReusedAndCannotBeRemovedUntilNativeLeaseCloses() = runBlocking {
        withTimeout(4_000) {
            val root = files.newFolder()
            val reads = AtomicInteger()
            val first = store(root, reads = reads)
            val second = store(root, reads = reads)
            assertNull(first.acquire())
            first.install()
            assertTrue(first.isReady())
            second.install()
            assertEquals(2, reads.get())
            val lease = requireNotNull(first.acquire())
            val removal = async(Dispatchers.IO) { second.remove() }
            try {
                delay(50)
                assertFalse(removal.isCompleted)
                assertTrue(File(lease.directory, "model.int8.onnx").isFile)
            } finally {
                lease.close()
                lease.close()
            }
            removal.await()
            assertFalse(first.isReady())
            assertFalse(first.modelDirectory().exists())
            assertNull(first.acquire())
            first.install()
            assertNotNull(first.acquire()?.also { it.close() })
        }
    }

    @Test
    fun corruptVocabularyNeverPublishesAReadyPack() = runBlocking {
        val captions = store(files.newFolder(), corruptTokens = true)
        captions.install()
        assertFalse(captions.isReady())
        assertEquals(LocalVoiceModelStatus.FAILED, captions.state.value.status)
        assertEquals(VoiceAssetFailureKind.INTEGRITY, captions.state.value.failureKind)
        assertFalse(captions.modelDirectory().exists())
        assertNull(captions.acquire())
    }

    @Test
    fun sameSizeModelCorruptionIsRejectedOnExplicitRecheck() = runBlocking {
        val captions = store(files.newFolder())
        captions.install()
        File(captions.modelDirectory(), "model.int8.onnx").writeBytes("badweights".toByteArray())
        captions.refresh(forceVerification = true)
        assertFalse(captions.isReady())
        assertNull(captions.acquire())
    }

    private fun store(root: File, reads: AtomicInteger = AtomicInteger(), corruptTokens: Boolean = false): PocketForcedAlignmentModelStore {
        val bodies = mapOf("model.int8.onnx" to "theweights".toByteArray(), "tokens.txt" to "vocabulary".toByteArray())
        val assets = bodies.map { (name, bytes) ->
            LocalVoiceAsset(name, bytes.size.toLong(), hash(bytes), listOf("https://models.example/$name"))
        }
        return PocketForcedAlignmentModelStore(
            LocalVoiceModelStore(root, assets, revision = "test-forced-captions", sourceFactory = {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        reads.incrementAndGet()
                        val name = url.substringAfterLast('/')
                        val bytes = if (corruptTokens && name == "tokens.txt") "corruption".toByteArray() else bodies.getValue(name)
                        return LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                    override fun cancel() = Unit
                }
            })
        )
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
