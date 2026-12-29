package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.dto.anthropic.request.MessageRequest
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.google.request.GenerateContentRequest
import dev.chungjungsoo.gptmobile.data.dto.google.response.GenerateContentResponse
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponsesRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponsesStreamEvent
import dev.chungjungsoo.gptmobile.data.model.AttachmentProviderRef
import dev.chungjungsoo.gptmobile.data.model.AttachmentRemoteType
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.AnthropicAPI
import dev.chungjungsoo.gptmobile.data.network.GoogleAPI
import dev.chungjungsoo.gptmobile.data.network.OpenAIAPI
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.UploadedProviderFile
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AttachmentUploadCoordinatorTest {
    @Test
    fun `existing openai ref is reused without upload`() = runBlocking {
        val api = FakeOpenAIAPI(isAvailable = true)
        val coordinator = AttachmentUploadCoordinator(api, FakeAnthropicAPI(), FakeGoogleAPI())
        val profile = PlatformV2(uid = "openai-platform", name = "OpenAI", compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val photo = File.createTempFile("existing-photo", ".png")
        try {
            photo.writeBytes(byteArrayOf(1, 2, 3))
            val digest = dev.chungjungsoo.gptmobile.data.localmodel.PackageDigest.sha256(photo)
            val ref = AttachmentProviderRef(
                platformUid = profile.uid,
                remoteType = AttachmentRemoteType.OPENAI_FILE,
                remoteId = "file-existing",
                mimeType = "image/png",
                uploadedAt = 1L,
                contentSha256 = digest
            )
            val bound = ChatAttachment(photo.path, photo.path, photo.name, ref.mimeType, photo.length(), providerRefs = listOf(ref), preparedImageDigest = digest)
            val message = MessageV2(content = "hello", platformType = null, attachments = listOf(bound))
            val updated = coordinator.ensureMessageAttachmentsForPlatform(message, profile)
            assertEquals(0, api.uploadCount)
            assertEquals(1, api.lookups)
            assertEquals("file-existing", updated.attachments.single().providerRefs.single().remoteId)
        } finally {
            photo.delete()
        }
    }

    @Test fun missingLegacyPhotoStopsTheWholeSelectionBeforeAnyProviderContact() {
        val api = FakeOpenAIAPI(isAvailable = true)
        val coordinator = AttachmentUploadCoordinator(api, FakeAnthropicAPI(), FakeGoogleAPI())
        val profile = PlatformV2(uid = "openai-platform", name = "OpenAI", compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        val photo = File.createTempFile("ready-photo", ".png")
        try {
            photo.writeBytes(byteArrayOf(1, 2, 3))
            val ready = ChatAttachment(photo.path, photo.path, photo.name, "image/png", photo.length())
            val legacy = AttachmentProviderRef(profile.uid, AttachmentRemoteType.OPENAI_FILE, "file-stale", mimeType = "image/png", uploadedAt = 1L)
            val missing = ready.copy(localFilePath = photo.path + "-deleted", preparedFilePath = "", providerRefs = listOf(legacy))
            val changed = ready.copy(preparedImageDigest = "a".repeat(64))
            for (invalid in listOf(missing, changed)) {
                val message = MessageV2(content = "Compare", platformType = null, attachments = listOf(ready, invalid))
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { coordinator.ensureMessageAttachmentsForPlatform(message, profile) }
                }
                assertEquals(0, api.lookups)
                assertEquals(0, api.uploadCount)
            }
        } finally {
            photo.delete()
        }
    }

    @Test fun rebuiltPhotosAndOversizedMetadataCannotBypassTheInlineBudget() {
        val coordinator = AttachmentUploadCoordinator(FakeOpenAIAPI(), FakeAnthropicAPI(), FakeGoogleAPI())
        val file = File.createTempFile("partial-photo", ".png")
        try {
            file.writeBytes(byteArrayOf(1))
            val photo = ChatAttachment(file.path, file.path, file.name, "image/png", 9)
            for (size in listOf(9L, Long.MAX_VALUE)) {
                val message = MessageV2(content = "", platformType = null, attachments = listOf(photo, photo.copy(sizeBytes = size)))
                assertThrows(IllegalStateException::class.java) {
                    runBlocking { coordinator.validateInlineAttachmentBudget(listOf(ConversationTurn(message, null, true)), 17) }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `missing google ref uploads and stores remote uri`() = runBlocking {
        val googleAPI = FakeGoogleAPI()
        val coordinator = AttachmentUploadCoordinator(FakeOpenAIAPI(), FakeAnthropicAPI(), googleAPI)
        val tempFile = File.createTempFile("attachment", ".png").apply {
            writeBytes(ByteArray(32))
            deleteOnExit()
        }
        val message = MessageV2(
            content = "describe",
            platformType = null,
            attachments = listOf(
                ChatAttachment(
                    localFilePath = tempFile.absolutePath,
                    preparedFilePath = tempFile.absolutePath,
                    displayName = tempFile.name,
                    mimeType = "image/png",
                    sizeBytes = tempFile.length()
                )
            )
        )

        val updated = coordinator.ensureMessageAttachmentsForPlatform(
            message,
            PlatformV2(
                uid = "google-platform",
                name = "Google",
                compatibleType = ClientType.GOOGLE,
                apiUrl = "https://generativelanguage.googleapis.com",
                model = "gemini-2.0-flash"
            )
        )

        assertEquals(1, googleAPI.uploadCount)
        assertEquals("google-uri", updated.attachments.single().providerRefs.single().remoteId)
        assertEquals("files/google-file", updated.attachments.single().providerRefs.single().remoteName)
    }

    @Test(expected = IllegalStateException::class)
    fun `inline attachment budget rejects oversized payloads`() = runBlocking {
        val coordinator = AttachmentUploadCoordinator(FakeOpenAIAPI(), FakeAnthropicAPI(), FakeGoogleAPI())
        val first = File.createTempFile("inline-first", ".png").apply {
            writeBytes(ByteArray(7 * 1024 * 1024))
            deleteOnExit()
        }
        val second = File.createTempFile("inline-second", ".png").apply {
            writeBytes(ByteArray(7 * 1024 * 1024))
            deleteOnExit()
        }

        coordinator.validateInlineAttachmentBudget(
            contextTurns = listOf(
                ConversationTurn(
                    userMessage = MessageV2(
                        content = "hi",
                        platformType = null,
                        attachments = listOf(
                            ChatAttachment(
                                localFilePath = first.absolutePath,
                                preparedFilePath = first.absolutePath,
                                displayName = first.name,
                                mimeType = "image/png",
                                sizeBytes = first.length()
                            ),
                            ChatAttachment(
                                localFilePath = second.absolutePath,
                                preparedFilePath = second.absolutePath,
                                displayName = second.name,
                                mimeType = "image/png",
                                sizeBytes = second.length()
                            )
                        )
                    ),
                    assistantMessage = null,
                    isCurrentTurn = true
                )
            )
        )
    }

    @Test
    fun existingPhotoReferenceIsBoundToTheUploadedBytes() = runBlocking {
        val api = FakeOpenAIAPI(isAvailable = true)
        val coordinator = AttachmentUploadCoordinator(api, FakeAnthropicAPI(), FakeGoogleAPI())
        val image = File.createTempFile("photo-ref", ".png")
        val profile = PlatformV2(uid = "test", name = "OpenAI", compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com", model = "gpt-4.1")
        try {
            image.writeBytes(byteArrayOf(1, 2, 3))
            val attachment = ChatAttachment(image.path, image.path, image.name, "image/png", image.length())
            val original = MessageV2(content = "Describe", platformType = null, attachments = listOf(attachment))
            val sent = coordinator.ensureMessageAttachmentsForPlatform(original, profile)
            val reused = coordinator.ensureMessageAttachmentsForPlatform(sent, profile)
            assertEquals(1, api.uploadCount)
            assertEquals(sent, reused)
            image.writeBytes(byteArrayOf(3, 2, 1))
            val changed = coordinator.ensureMessageAttachmentsForPlatform(reused, profile)
            assertEquals(2, api.uploadCount)
            assertNotEquals(sent.attachments.single().providerRefs.single().contentSha256, changed.attachments.single().providerRefs.single().contentSha256)
            image.delete()
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { coordinator.ensureMessageAttachmentsForPlatform(changed, profile) }
            }
            assertEquals(2, api.uploadCount)
        } finally {
            image.delete()
        }
    }

    private class FakeOpenAIAPI(
        private val isAvailable: Boolean = false
    ) : OpenAIAPI {
        var uploadCount = 0
        var lookups = 0

        override fun streamChatCompletion(
            request: ChatCompletionRequest,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<ChatCompletionChunk> = emptyFlow()

        override fun streamResponses(
            request: ResponsesRequest,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<ResponsesStreamEvent> = emptyFlow()

        override suspend fun uploadFile(
            filePath: String,
            fileName: String,
            mimeType: String,
            config: ProviderRequestConfig
        ): UploadedProviderFile {
            uploadCount += 1
            return UploadedProviderFile(id = "file-uploaded", mimeType = mimeType)
        }

        override suspend fun isFileAvailable(fileId: String, config: ProviderRequestConfig): Boolean {
            lookups++
            return isAvailable
        }
    }

    private class FakeAnthropicAPI : AnthropicAPI {
        override fun streamChatMessage(
            messageRequest: MessageRequest,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<MessageResponseChunk> = emptyFlow()

        override suspend fun uploadFile(
            filePath: String,
            fileName: String,
            mimeType: String,
            config: ProviderRequestConfig
        ): UploadedProviderFile = UploadedProviderFile(id = "anthropic-file", mimeType = mimeType)

        override suspend fun isFileAvailable(fileId: String, config: ProviderRequestConfig): Boolean = false
    }

    private class FakeGoogleAPI : GoogleAPI {
        var uploadCount = 0

        override fun streamGenerateContent(
            request: GenerateContentRequest,
            model: String,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<GenerateContentResponse> = emptyFlow()

        override suspend fun uploadFile(
            filePath: String,
            fileName: String,
            mimeType: String,
            config: ProviderRequestConfig
        ): UploadedProviderFile {
            uploadCount += 1
            return UploadedProviderFile(
                id = "google-id",
                name = "files/google-file",
                uri = "google-uri",
                mimeType = mimeType
            )
        }

        override suspend fun isFileAvailable(fileName: String, config: ProviderRequestConfig): Boolean = false
    }
}
