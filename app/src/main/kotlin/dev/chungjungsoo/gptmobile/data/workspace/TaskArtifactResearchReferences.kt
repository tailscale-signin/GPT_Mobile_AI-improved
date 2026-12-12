package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion
import dev.chungjungsoo.gptmobile.data.research.researchHash

/** Historical pages expose the retained manifest, whose original task owns all source details. */
fun researchArtifactReference(metadata: dev.chungjungsoo.gptmobile.data.research.ResearchArtifactMetadata): WorkspaceResearchArtifactRow =
    WorkspaceResearchArtifactRow(
        "research:${metadata.runId}", metadata.title.ifBlank { "Saved research" }, "Research findings", metadata.chatId,
        metadata.taskMessageId, metadata.runId, metadata.rootWorkId, researchHash(metadata.authority), metadata.sourceVersion,
        metadata.updatedAt
    )

/** Uses already retained session metadata; listing never fetches or rereads a source. */
fun researchArtifactReferences(sessions: Collection<ResearchSession>, chatId: Int): List<WorkspaceResearchArtifactRow> = buildList {
    val selected = sessions.filter { it.chatId == chatId && it.snapshot.taskChatId in setOf(0, chatId) }.sortedByDescending { it.snapshot.updatedAt }
    selected.take(24).forEach { session ->
        val snapshot = session.snapshot
        val taskId = snapshot.originatingUserMessageId.takeIf { it > 0 }
        val authority = researchHash(session.authority)
        add(
            WorkspaceResearchArtifactRow(
                "research:${session.runId}", snapshot.task.take(200), "Research findings", chatId, taskId,
                session.runId, snapshot.rootWorkId, authority,
                researchHash(listOf(snapshot.taskId, snapshot.rootWorkId, researchHash(snapshot.task), snapshot.updatedAt, snapshot.phase, snapshot.complete).joinToString("\u0000")),
                snapshot.updatedAt, selected.size <= 24 && snapshot.sources.size <= 128
            )
        )
        snapshot.sources.take(128).forEach { source ->
            add(
                WorkspaceResearchArtifactRow(
                    "research-source:${session.runId}:${source.id}", source.title.ifBlank { source.id }, "Research source", chatId,
                    taskId, session.runId, snapshot.rootWorkId, authority, capturedResearchVersion(source), source.retrievedAt
                )
            )
        }
    }
}
