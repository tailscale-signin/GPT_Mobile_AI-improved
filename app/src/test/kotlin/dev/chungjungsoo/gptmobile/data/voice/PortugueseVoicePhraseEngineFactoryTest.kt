package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PortugueseVoicePhraseEngineFactoryTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun absentPackCannotOpenInferenceOrInitiateAnImplicitDownload() {
        val reads = AtomicInteger()
        val store = store(reads = reads)
        var opened = false
        val factory = PortugueseVoicePhraseEngineFactory(store, openSession = { _, _ ->
            opened = true
            Session()
        })
        assertFalse(factory.isReady())
        assertTrue(runCatching { factory.create(files.root, "", 2) }.isFailure)
        assertFalse(opened)
        assertEquals(0, reads.get())
    }

    @Test
    fun memoryAdmissionHappensBeforeTheNativeConstructor() = runBlocking {
        val store = store(memoryCheck = { error("memory pressure") })
        store.install()
        var opened = false
        val factory = PortugueseVoicePhraseEngineFactory(store, openSession = { _, _ ->
            opened = true
            Session()
        })
        assertTrue(runCatching { factory.create(files.root, "", 2) }.isFailure)
        assertFalse(opened)
        store.remove()
        assertFalse(store.isReady())
    }

    @Test
    fun cancellationDuringConstructionClosesTheReturnedSessionAndReleasesItsLease() = runBlocking {
        val store = store()
        store.install()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = AtomicInteger()
        val failure = AtomicReference<Throwable?>()
        val factory = PortugueseVoicePhraseEngineFactory(store, openSession = { _, _ ->
            entered.countDown()
            check(release.await(3, TimeUnit.SECONDS))
            object : Session() {
                override fun close() {
                    closed.incrementAndGet()
                }
            }
        })
        val worker = thread { failure.set(runCatching { factory.create(files.root, "", 2) }.exceptionOrNull()) }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        factory.cancelPending()
        release.countDown()
        worker.join(2_000)
        assertFalse(worker.isAlive)
        assertTrue(failure.get() is CancellationException)
        assertEquals(1, closed.get())
        store.remove()
        assertFalse(store.isReady())
    }

    @Test
    fun failedNativeRetirementBlocksFactoryReuse() = runBlocking {
        val store = store()
        store.install()
        val factory = PortugueseVoicePhraseEngineFactory(store, openSession = { _, _ ->
            object : Session() {
                override fun close() = error("retirement unconfirmed")
            }
        })
        val engine = factory.create(files.root, "", 2)
        assertTrue(runCatching { engine.close() }.isFailure)
        assertTrue(factory.nativeCleanupPending)
        assertFalse(factory.isReady())
        assertTrue(runCatching { factory.create(files.root, "", 2) }.isFailure)
    }

    @Test
    fun profileChangesInvalidateResidencyWhileIdleSpeakerChangesReuseTheSameModel() {
        val store = store()
        val standard = PortugueseVoicePhraseEngineFactory(store, "portuguese-m1")
        val female = PortugueseVoicePhraseEngineFactory(store, "portuguese-f3")
        val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
        val regional = PortugueseVoicePhraseEngineFactory(store, portugueseProfile = profile)
        assertEquals(standard.residentIdentity, female.residentIdentity)
        assertNotEquals(standard.identity, female.identity)
        assertNotEquals(standard.residentIdentity, regional.residentIdentity)
        assertNotEquals(regional.residentIdentity, PortugueseVoicePhraseEngineFactory(store, portugueseProfile = profile.copy(accentStrength = 1f)).residentIdentity)
        assertFalse(standard.requiresKokoroAssets)
        assertEquals(VoiceSpeechBackend.PORTUGUESE_CPU, standard.selectedBackend)
        val enhancedFemale = PortugueseVoicePhraseEngineFactory(store, PortugueseSpeechCatalog.ENHANCED_FEMALE)
        val enhancedMale = PortugueseVoicePhraseEngineFactory(store, PortugueseSpeechCatalog.ENHANCED_MALE)
        assertEquals(enhancedFemale.residentIdentity, enhancedMale.residentIdentity)
        assertNotEquals(standard.residentIdentity, enhancedMale.residentIdentity)
        assertTrue(enhancedMale.residentIdentity.contains(PortugueseSpeechModelStore.ENHANCED_MODEL_SHA256))
        assertTrue(enhancedMale.residentIdentity.contains(PortugueseSpeechFrontend.V2_VERSION))
        assertTrue(enhancedMale.residentIdentity.startsWith(PortugueseSpeechCatalog.ENHANCED_IMPLEMENTATION_ID))
    }

    @Test
    fun installedLegacyPackCannotPrepareAnEnhancedVoiceOrReuseItsNativeModel() = runBlocking {
        val store = store()
        store.install()
        var opens = 0
        val enhanced = PortugueseVoicePhraseEngineFactory(store, PortugueseSpeechCatalog.ENHANCED_FEMALE, openSession = { _, _ ->
            opens++
            Session()
        })
        assertFalse(enhanced.isReady())
        assertTrue(runCatching { enhanced.create(files.root, "", 2) }.isFailure)
        assertEquals(0, opens)
        val legacy = PortugueseVoicePhraseEngineFactory(store, openSession = { _, _ -> Session() })
        legacy.create(files.root, "", 2).use { engine ->
            assertTrue(runCatching { enhanced.prepareForPlayback(engine) }.isFailure)
            legacy.prepareForPlayback(engine)
        }
    }

    @Test
    fun enhancedFactoryOpensOnlyTheSelectedVerifiedGraph() = runBlocking {
        val store = store(enhanced = true)
        store.install()
        store.install(PortugueseSpeechCatalog.ENHANCED_MALE)
        var modelPath: String? = null
        val factory = PortugueseVoicePhraseEngineFactory(store, PortugueseSpeechCatalog.ENHANCED_MALE, openSession = { path, _ ->
            modelPath = path
            Session()
        })
        assertTrue(factory.isReady())
        factory.create(files.root, "", 2).use { engine -> factory.prepareForPlayback(engine) }
        assertEquals(File(store.modelDirectory(PortugueseSpeechCatalog.ENHANCED_FEMALE), PortugueseSpeechModelStore.MODEL_FILE).absolutePath, modelPath)
        assertNotEquals(File(store.modelDirectory(), PortugueseSpeechModelStore.MODEL_FILE).absolutePath, modelPath)
    }

    private fun store(reads: AtomicInteger = AtomicInteger(), memoryCheck: () -> Unit = {}, enhanced: Boolean = false): PortugueseSpeechModelStore {
        val bytes = "verified fixture".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val asset = LocalVoiceAsset("model.onnx", bytes.size.toLong(), hash, listOf("https://models.example/model.onnx"))
        fun local() = LocalVoiceModelStore(files.newFolder(), listOf(asset), revision = "factory-test", sourceFactory = {
            object : LocalVoiceAssetSource {
                override fun open(url: String): LocalVoiceAssetStream {
                    reads.incrementAndGet()
                    return LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                }
                override fun cancel() = Unit
            }
        })
        return PortugueseSpeechModelStore(local(), memoryCheck, if (enhanced) local() else null)
    }

    private open class Session : PortugueseSpeechSession {
        override fun generate(tokens: LongArray, stress: LongArray, voice: Int): PortugueseSpeechAudio = error("No inference needed by this fixture")
        override fun cancel() = Unit
        override fun resetCancellation() = Unit
        override fun close() = Unit
    }
}
