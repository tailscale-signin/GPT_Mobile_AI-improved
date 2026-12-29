package dev.chungjungsoo.gptmobile.data.chat.search

import dev.chungjungsoo.gptmobile.data.agent.CombinedPayload
import dev.chungjungsoo.gptmobile.data.agent.CombinedPayloadReference
import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import dev.chungjungsoo.gptmobile.data.database.dao.CombinedDocumentDao
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection

internal object ConversationSearchContent {
    suspend fun read(dao: CombinedDocumentDao, message: MessageV2, emit: suspend (ConversationSearchChunk) -> Unit) {
        val currentKey = conversationMessageKey(message)
        body(dao, message.content, message.combinedManifest, message.id, -1, currentKey, emit)
        message.revisions.forEachIndexed { index, revision ->
            val key = conversationRevisionKey(revision)
            body(dao, revision.content, revision.combinedManifest, message.id, index, key, emit)
            for (source in revision.combinedSources) source(dao, source, index, key, emit)
        }
        for (source in message.combinedSources) source(dao, source, -1, currentKey, emit)
        for (attachment in message.attachments) {
            text(attachment.resolvedDisplayName, "attachment", revisionKey = currentKey, emit = emit)
            attachment.extractedText?.let { text(it, "attachment", revisionKey = currentKey, emit = emit) }
        }
    }

    private suspend fun body(dao: CombinedDocumentDao, inline: String, reference: CombinedManifestReference?, ownerMessage: Int, revision: Int, revisionKey: String, emit: suspend (ConversationSearchChunk) -> Unit) {
        if (reference == null) {
            text(UiDemoProjection.readable(inline), if (revision < 0) "reply" else "revision", revision, revisionKey = revisionKey, emit = emit)
            return
        }
        val manifest = requireNotNull(dao.combinedFinalManifest(reference.id))
        require(manifest.committedAt > 0 && manifest.finalMessageId == ownerMessage && manifest.bodyLength == reference.bodyLength && manifest.blockCount == reference.blockCount && manifest.runId == reference.runId && manifest.revisionId == reference.revisionId && manifest.bodyDigest == reference.bodyDigest) { "SEARCH_DOCUMENT_CHANGED" }
        val body = CombinedPayload.reference(manifest.bodyPayload)
        require(body.length == reference.bodyLength && body.count == reference.blockCount && body.digest == reference.bodyDigest) { "SEARCH_DOCUMENT_IDENTITY" }
        payload(dao, manifest.runId, body, "document", revision, revisionKey, reference.id, "", emit)
    }

    private suspend fun source(dao: CombinedDocumentDao, source: CombinedModelResponse, revision: Int, revisionKey: String, emit: suspend (ConversationSearchChunk) -> Unit) {
        val reference = source.originalDocument
        if (reference == null) {
            text(UiDemoProjection.readable(source.content), "contribution", revision, revisionKey = revisionKey, sourceUid = source.platformUid, emit = emit)
        } else {
            payload(dao, reference.runId, CombinedPayloadReference(reference.payloadId, reference.blockCount, reference.length, reference.digest, reference.storageVersion, reference.blocks), "contribution", revision, revisionKey, reference.payloadId, source.platformUid, emit)
        }
    }

    private suspend fun payload(dao: CombinedDocumentDao, runId: String, payload: CombinedPayloadReference, kind: String, revision: Int, revisionKey: String, documentId: String, sourceUid: String, emit: suspend (ConversationSearchChunk) -> Unit) {
        require(payload.id == "payload:${payload.digest}" && payload.storageVersion in 1..2 && payload.count >= 0 && payload.length >= 0) { "SEARCH_PAYLOAD_IDENTITY" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var length = 0L
        var first = 0
        while (first < payload.count) {
            val blocks = CombinedPayload.page(dao, runId, payload, first, minOf(4, payload.count - first))
            check(blocks.isNotEmpty()) { "SEARCH_DOCUMENT_INCOMPLETE" }
            for (block in blocks) {
                digest.update(block.text.toByteArray(Charsets.UTF_8))
                length += block.text.length
                text(block.text, kind, revision, block.sequence, revisionKey, documentId, sourceUid, emit)
            }
            first += blocks.size
        }
        require(length == payload.length.toLong() && digest.digest().joinToString("") { "%02x".format(it) } == payload.digest) { "SEARCH_PAYLOAD_INTEGRITY" }
    }

    private suspend fun text(value: String, kind: String, revision: Int = -1, block: Int = 0, revisionKey: String = "", documentId: String = "", sourceUid: String = "", emit: suspend (ConversationSearchChunk) -> Unit) {
        ArchivedTextCodec.readSearchChunks(value, ConversationSearchText.CHUNK_CHARACTERS) { chunk ->
            if (chunk.isNotBlank()) emit(ConversationSearchChunk(chunk, kind, revision, block, revisionKey, documentId, sourceUid))
        }
    }
}
