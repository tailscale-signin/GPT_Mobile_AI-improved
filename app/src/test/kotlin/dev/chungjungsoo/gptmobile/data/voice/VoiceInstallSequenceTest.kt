package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceInstallSequenceTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun multilingualInstallRunsEverySelectedPackAndStopsAtTheFirstFailure() = runBlocking {
        val names = listOf("NEMOTRON", "POCKET_MULTILINGUAL", "POCKET_PORTUGAL", "POCKET_FORCED_ALIGNMENT")
        for (failed in listOf(null, "POCKET_PORTUGAL")) {
            val started = mutableListOf<String>()
            val parts = names.map { name ->
                val state = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
                VoiceInstallPart(name, state) {
                    started.add(name)
                    state.value = state.value.copy(status = if (name == failed) LocalVoiceModelStatus.FAILED else LocalVoiceModelStatus.READY)
                }
            }
            assertEquals(failed == null, installVoiceParts(parts, names.toSet()) { true })
            assertEquals(if (failed == null) names else names.take(3), started)
        }
    }

    @Test fun aFailedRecognizerDoesNotStartSpeechOrReportReady() = runBlocking {
        var speechDownloads = 0
        val recognition = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
        val speech = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
        val ready = installVoiceParts(
            listOf(
                VoiceInstallPart("NEMOTRON", recognition) { recognition.value = recognition.value.copy(status = LocalVoiceModelStatus.FAILED) },
                VoiceInstallPart("POCKET_MULTILINGUAL", speech) { speechDownloads++ }
            )
        ) { true }
        assertFalse(ready)
        assertEquals(0, speechDownloads)
        assertEquals(LocalVoiceModelStatus.NOT_INSTALLED, speech.value.status)
    }

    @Test fun cancelledOrReplacedSelectionCannotStartTheSecondPack() = runBlocking {
        for (replace in listOf(false, true)) {
            var owns = true
            var speechDownloads = 0
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val recognition = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            val speech = MutableStateFlow(LocalVoiceModelState(LocalVoiceModelStatus.NOT_INSTALLED))
            val task = async {
                installVoiceParts(
                    listOf(
                        VoiceInstallPart("MOONSHINE", recognition) {
                            entered.complete(Unit)
                            release.await()
                            recognition.value = recognition.value.copy(status = LocalVoiceModelStatus.READY)
                        },
                        VoiceInstallPart("POCKET", speech) { speechDownloads++ }
                    )
                ) { owns }
            }
            entered.await()
            if (replace) {
                owns = false
                release.complete(Unit)
                assertFalse(task.await())
            } else {
                task.cancelAndJoin()
                assertTrue(task.isCancelled)
            }
            assertEquals(0, speechDownloads)
        }
    }

    @Test fun retryReusesVerifiedRecognizerAndCompletesOnlyAfterSpeechIsVerified() = runBlocking {
        val contents = "verified pair fixture".toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(contents).joinToString("") { "%02x".format(it) }
        val asset = LocalVoiceAsset("model.bin", contents.size.toLong(), digest, listOf("https://model.example/fixture"))
        var recognitionDownloads = 0
        var speechDownloads = 0
        var failSpeech = true
        fun source(open: () -> Unit) = object : LocalVoiceAssetSource {
            override fun open(url: String): LocalVoiceAssetStream {
                open()
                return LocalVoiceAssetStream(ByteArrayInputStream(contents), contents.size.toLong())
            }
            override fun cancel() = Unit
        }
        val recognition = LocalVoiceModelStore(files.newFolder(), listOf(asset)) { source { recognitionDownloads++ } }
        val speech = LocalVoiceModelStore(files.newFolder(), listOf(asset)) {
            source {
                speechDownloads++
                if (failSpeech) throw IOException("Temporary test failure")
            }
        }
        val parts = listOf(
            VoiceInstallPart("MOONSHINE", recognition.state) { recognition.install(waitForOwner = true) },
            VoiceInstallPart("POCKET", speech.state) { speech.install(waitForOwner = true) }
        )
        assertFalse(installVoiceParts(parts) { true })
        assertTrue(recognition.verifyInstalledFiles())
        assertFalse(speech.isInstalled())
        failSpeech = false
        assertTrue(installVoiceParts(parts) { true })
        assertEquals(1, recognitionDownloads)
        assertEquals(2, speechDownloads)
        assertTrue(recognition.verifyInstalledFiles())
        assertTrue(speech.verifyInstalledFiles())
    }

    @Test fun pairProgressUsesBothExactTotalsAndTheFailingSelectedPack() {
        val recognition = LocalVoiceModelState(LocalVoiceModelStatus.READY, 100, 100, transferStage = VoiceTransferStage.READY)
        val speech = LocalVoiceModelState(LocalVoiceModelStatus.DOWNLOADING, 50, 200, transferStage = VoiceTransferStage.TRANSFERRING)
        val progress = requireNotNull(voiceInstallTransfer(listOf("NEMOTRON" to recognition, "POCKET_MULTILINGUAL" to speech)))
        assertEquals("POCKET_MULTILINGUAL", progress.pack)
        assertEquals(150L, progress.downloadedBytes)
        assertEquals(300L, progress.totalBytes)
        val failed = speech.copy(status = LocalVoiceModelStatus.FAILED, transferStage = VoiceTransferStage.FAILED, failureKind = VoiceAssetFailureKind.INTEGRITY)
        assertEquals(VoiceAssetFailureKind.INTEGRITY, voiceInstallTransfer(listOf("NEMOTRON" to recognition, "POCKET_MULTILINGUAL" to failed))?.failureKind)
    }
}
