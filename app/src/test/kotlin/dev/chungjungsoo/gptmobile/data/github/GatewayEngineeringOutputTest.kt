package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GatewayEngineeringOutputTest {
    private val settings = mockk<SettingRepository>()
    private val client = mockk<GatewayEngineeringClient>()
    private val store = mockk<GatewayEngineeringStore>()
    private val conversations = mockk<GatewayConversationRepository>()
    private val history = mockk<GatewayJobClient>()
    private val vault = OutputVault()
    private val downloads = GatewayOutputDownloadStore(vault)
    private val bytes = "original verified result".encodeToByteArray()
    private val checksum = GatewayOutputDownload.sha256(bytes)
    private val artifact = "artifact_" + "a".repeat(40)
    private val jobId = "eng_" + "b".repeat(32)
    private val part = buildJsonObject {
        put("result_ref", artifact)
        put("job_id", jobId)
        put("byte_length", bytes.size)
        put("sha256", checksum)
    }
    private val output = buildJsonObject {
        put("path", "result.txt")
        put("state", "RETAINED")
        put("bytes", bytes.size)
        put("sha256", checksum)
        put("parts", JsonArray(listOf(part)))
    }
    private val page = buildJsonObject {
        put("reference", part)
        put("offset", 0)
        put("next_offset", bytes.size)
        put("page_sha256", checksum)
        put("content_base64", Base64.getEncoder().encodeToString(bytes))
    }
    private val profile = PlatformV2(uid = "original", name = "Gateway", compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.8:8080/v1", model = "selected")
    private val job = GatewayEngineeringJob(jobId, "owner/repo", "work", state = "COMPLETED", revision = 4, createdAt = 0.0, deadline = 100.0, message = "Done", workspaceOutputs = listOf(output))
    private val request = GatewayEngineeringRequest("owner/repo", "work", "main", "Accepted task", "selected", chatId = 8, requestId = "saved-request")
    private var saved = GatewayEngineeringBinding(profile.uid, profile.apiUrl, request, job, principalId = "owner", gatewayId = "gateway")
    private val repository get() = GatewayEngineeringRepository(mockk(), settings, client, mockk(), store, conversations, history, mockk(), outputDownloads = downloads)

    @Before fun setup() {
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        coEvery { conversations.requireUnprotectedConversation(8) } returns ConversationPrivacyContext(8, false)
        coEvery { store.permitsOutputRetention(8) } returns true
        coEvery { store.bindings(any(), any()) } answers { listOf(saved) }
        coEvery { store.bindingHeader(request.requestId) } answers { saved }
        coEvery { client.principal(any(), requireReady = false) } returns "owner"
        coEvery { client.requireReadHandoff(match { it.gatewayReadRoute == null }) } returns Unit
        coEvery { history.identity(any()) } returns GatewayScopeIdentity("gateway", "owner")
        coEvery { client.artifactPage(any(), jobId, artifact, 0, checksum) } returns page
    }

    @Test fun temporaryConversationCannotFetchOrRetainAnOutput() = runTest {
        coEvery { store.permitsOutputRetention(8) } returns false
        assertTrue(runCatching { repository.exportOutput(request.requestId, output, { error("No destination") }) }.isFailure)
        assertTrue(vault.values.isEmpty())
        coVerify(exactly = 0) { client.artifactPage(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { history.identity(any()) }
    }

    @Test fun readHandoffRefusalCannotFetchRetainOrExportAnOutput() = runTest {
        coEvery { client.requireReadHandoff(match { it.gatewayReadRoute == null }) } throws IllegalStateException("Original read route unavailable")
        var opened = false
        assertTrue(
            runCatching {
                repository.exportOutput(request.requestId, output, {
                    opened = true
                    ByteArrayOutputStream()
                })
            }.isFailure
        )
        assertFalse(opened)
        assertTrue(vault.values.isEmpty())
        coVerify(exactly = 0) { client.artifactPage(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { history.identity(any()) }
    }

    @Test fun temporaryModeDuringFetchRemovesProgressAndRejectsTheLatePage() = runTest {
        coEvery { client.artifactPage(any(), jobId, artifact, 0, checksum) } coAnswers {
            coEvery { store.permitsOutputRetention(8) } returns false
            page
        }
        var opened = false
        assertTrue(
            runCatching {
                repository.exportOutput(request.requestId, output, {
                    opened = true
                    ByteArrayOutputStream()
                })
            }.isFailure
        )
        assertFalse(opened)
        assertTrue(vault.values.isEmpty())
    }

    @Test fun temporaryModeDuringConfigurationReadCannotCreateAProgressReceipt() = runTest {
        var reads = 0
        coEvery { settings.fetchPlatformV2s() } coAnswers {
            if (++reads == 3) coEvery { store.permitsOutputRetention(8) } returns false
            listOf(profile)
        }
        assertTrue(runCatching { repository.exportOutput(request.requestId, output, { error("No destination") }) }.isFailure)
        assertTrue(vault.writes.isEmpty())
        coVerify(exactly = 0) { client.artifactPage(any(), any(), any(), any(), any()) }
    }

    @Test fun changedAccountBindingDuringFetchCannotRetainOrExportThePage() = runTest {
        coEvery { client.artifactPage(any(), jobId, artifact, 0, checksum) } coAnswers {
            saved = saved.copy(principalId = "another-owner")
            page
        }
        assertTrue(runCatching { repository.exportOutput(request.requestId, output, { error("No destination") }) }.isFailure)
        assertFalse(vault.values.keys.any { it.contains("-page-") })
        coVerify(exactly = 1) { client.artifactPage(any(), jobId, artifact, 0, checksum) }
    }

    @Test fun changedCredentialsDuringFetchCannotRetainOrExportThePage() = runTest {
        coEvery { client.artifactPage(any(), jobId, artifact, 0, checksum) } coAnswers {
            coEvery { settings.fetchPlatformV2s() } returns listOf(profile.copy(token = "changed"))
            page
        }
        assertTrue(runCatching { repository.exportOutput(request.requestId, output, { error("No destination") }) }.isFailure)
        assertFalse(vault.values.keys.any { it.contains("-page-") })
    }

    @Test fun providerFailureRetainsVerifiedBytesButRetryRechecksGatewayIdentity() = runTest {
        val repository = repository
        assertTrue(runCatching { repository.exportOutput(request.requestId, output, { throw IOException("document unavailable") }) }.isFailure)
        assertTrue(repository.retainedOutputDownloads(8).values.single().verified)
        coEvery { history.identity(any()) } returns GatewayScopeIdentity("other-gateway", "owner")
        assertTrue(runCatching { repository.exportOutput(request.requestId, output, { error("Changed Gateway cannot export") }) }.isFailure)
        coEvery { history.identity(any()) } returns GatewayScopeIdentity("gateway", "owner")
        val destination = ByteArrayOutputStream()
        repository.exportOutput(request.requestId, output, { destination })
        assertArrayEquals(bytes, destination.toByteArray())
        assertTrue(vault.values.isEmpty())
        coVerify(exactly = 1) { client.artifactPage(any(), jobId, artifact, 0, checksum) }
    }

    @Test fun gatewayChangeAfterDownloadIsDetectedBeforeOpeningTheDestination() = runTest {
        coEvery { history.identity(any()) } returnsMany listOf(GatewayScopeIdentity("gateway", "owner"), GatewayScopeIdentity("replacement", "owner"))
        var opened = false
        assertTrue(
            runCatching {
                repository.exportOutput(request.requestId, output, {
                    opened = true
                    ByteArrayOutputStream()
                })
            }.isFailure
        )
        assertFalse(opened)
        assertTrue(repository.retainedOutputDownloads(8).values.single().verified)
    }

    private class OutputVault : SecretVault {
        val values = linkedMapOf<String, ByteArray>()
        val writes = mutableListOf<String>()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            writes += secretRef
            values[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String): ByteArray? = values[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)
        }
        override suspend fun references(): Set<String> = values.keys.toSet()
    }
}
