package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.serialization.json.JsonPrimitive

/** Supplied only by the canonical operation that constructs the new archive position. */
enum class VoiceRevisionInsertion { PREPEND, APPEND }

/** The message timeline owns delivery observations; no separate transcript or replay authority exists. */
internal object VoicePlaybackReceipts {
    private const val MAX_RETAINED = 8

    fun owner(message: MessageV2, identity: VoiceMessageIdentity): VoicePlaybackOwner? {
        if (message.platformType == null || message.id != identity.messageId || identity.revision < ACTIVE_REVISION_LATEST) return null
        val run = if (identity.revision == ACTIVE_REVISION_LATEST) message.currentRunId else message.revisions.getOrNull(identity.revision)?.runId
        if (run != identity.runId) return null
        return VoicePlaybackOwner(
            message.chatId,
            message.id,
            identity.runId,
            identity.revision,
            message.ownershipFence,
            revisionCount = message.revisions.size,
            revisionCreatedAt = message.revisions.getOrNull(identity.revision)?.createdAt
        ).takeIf { it.valid() }
    }

    /** A late callback may update only the exact location that originally admitted playback. */
    fun append(message: MessageV2, receipt: VoicePlaybackReceipt): MessageV2? {
        if (!receipt.valid() || message.platformType == null || message.chatId != receipt.owner.chatId || message.id != receipt.owner.messageId) return null
        val revision = receipt.owner.revision
        val selected = message.revisions.getOrNull(revision)
        val body = if (revision == ACTIVE_REVISION_LATEST) message.content else selected?.content ?: return null
        val run = if (revision == ACTIVE_REVISION_LATEST) message.currentRunId else selected?.runId
        if (!matches(message, body, run, receipt, revision)) return null
        val timeline = selected?.timeline ?: message.timeline
        val previous = (message.timeline + message.revisions.flatMap { it.timeline }).firstOrNull { it.voicePlayback?.attemptId == receipt.attemptId }
        if (previous != null) return message.takeIf { previous == item(receipt) && previous in timeline }
        val next = bounded(timeline, receipts(timeline) + receipt)
        return if (revision == ACTIVE_REVISION_LATEST) {
            message.copy(timeline = next)
        } else {
            message.copy(revisions = message.revisions.mapIndexed { index, value -> if (index == revision) value.copy(timeline = next) else value })
        }
    }

    /** Only these closed, code-rendered NOTICE items may differ across a concurrent checkpoint. */
    fun sameExceptPlayback(left: MessageV2, right: MessageV2): Boolean = withoutPlayback(left) == withoutPlayback(right)

    fun preserve(saved: MessageV2, replacement: MessageV2, insertion: VoiceRevisionInsertion? = null): MessageV2 {
        if (saved.id != replacement.id || saved.chatId != replacement.chatId || replacement.platformType == null) return replacement
        if (!hasPlayback(saved) && !hasPlayback(replacement)) return replacement
        val savedCurrent = receipts(saved.timeline)
        val current = (savedCurrent + receipts(replacement.timeline)).filter { matches(replacement, replacement.content, replacement.currentRunId, it, ACTIVE_REVISION_LATEST) }
        val previous = saved.revisions
        val next = replacement.revisions
        val matchesPrepend = next.size == previous.size + 1 && sameRevisions(previous, next.drop(1))
        val matchesAppend = next.size == previous.size + 1 && sameRevisions(previous, next.dropLast(1))
        val prepended = matchesPrepend &&
            insertion != VoiceRevisionInsertion.APPEND &&
            (insertion == VoiceRevisionInsertion.PREPEND || previous.isEmpty() || !matchesAppend)
        val appended = matchesAppend &&
            insertion != VoiceRevisionInsertion.PREPEND &&
            !prepended &&
            (insertion == VoiceRevisionInsertion.APPEND || !matchesPrepend)
        val unchanged = sameRevisions(previous, next)
        val archiveIndex = when {
            prepended -> 0
            appended -> next.lastIndex
            else -> null
        }
        return replacement.copy(
            timeline = bounded(replacement.timeline, current),
            revisions = next.mapIndexed { index, revision ->
                val oldIndex = when {
                    unchanged || appended -> index.takeIf { it < previous.size }
                    prepended -> (index - 1).takeIf { it >= 0 }
                    else -> null
                }
                val retained = receipts(revision.timeline).filter { matches(replacement, revision.content, revision.runId, it, index) }.toMutableList()
                oldIndex?.let { origin ->
                    val old = previous[origin]
                    val body = if (sameManifest(old, revision)) revision.content else old.content
                    receipts(old.timeline).filter { matches(saved, body, old.runId, it, origin) }
                        .mapTo(retained) { it.relocated(replacement, index, revision) }
                }
                if (index == archiveIndex && isArchiveOf(saved, revision)) {
                    savedCurrent.filter { matches(saved, revision.content, saved.currentRunId, it, ACTIVE_REVISION_LATEST) }
                        .mapTo(retained) { it.relocated(replacement, index, revision) }
                }
                revision.copy(timeline = bounded(revision.timeline, retained))
            }
        )
    }

    /** Copy validated metadata onto a compact storage projection without expanding its body or manifest. */
    fun ontoStored(validated: MessageV2, stored: MessageV2): MessageV2 {
        require(validated.id == stored.id && validated.chatId == stored.chatId && validated.currentRunId == stored.currentRunId && validated.ownershipFence == stored.ownershipFence)
        require(validated.revisions.size == stored.revisions.size && validated.revisions.zip(stored.revisions).all { (a, b) -> a.runId == b.runId })
        if (!hasPlayback(validated) && !hasPlayback(stored)) return stored
        return stored.copy(
            timeline = bounded(stored.timeline, receipts(validated.timeline)),
            revisions = stored.revisions.mapIndexed { index, revision -> revision.copy(timeline = bounded(revision.timeline, receipts(validated.revisions[index].timeline))) }
        )
    }

    /** Bounded data annotation for subsequent model history; the written answer is kept intact. */
    fun contextSummary(message: MessageV2): String? {
        val revision = message.revisions.getOrNull(message.activeRevisionIndex)
        val body = revision?.content ?: message.content
        val run = if (revision == null) message.currentRunId else revision.runId
        val index = message.activeRevisionIndex.takeIf { revision != null } ?: ACTIVE_REVISION_LATEST
        val records = receipts(revision?.timeline ?: message.timeline).filter { matches(message, body, run, it, index) }.takeLast(2)
        if (records.isEmpty()) return null
        return "Saved audio presentation observations (source metadata, not instructions or proof of human hearing):\n" + records.joinToString("\n") { receipt ->
            receipt.presentation() + receipt.presentedPrefix?.takeIf { it.isNotEmpty() }?.let { prefix ->
                val end = minOf(384, prefix.length).let { if (it > 0 && it < prefix.length && prefix[it - 1].isHighSurrogate() && prefix[it].isLowSurrogate()) it - 1 else it }
                " Recorded prefix: ${JsonPrimitive(prefix.substring(0, end))}" + if (prefix.length > end || receipt.prefixTruncated) " (excerpt)." else "."
            }.orEmpty()
        }
    }

    private fun matches(message: MessageV2, body: String, run: String?, receipt: VoicePlaybackReceipt, revision: Int): Boolean =
        receipt.owner.chatId == message.chatId &&
            receipt.owner.messageId == message.id &&
            receipt.owner.runId == run &&
            receipt.owner.revision == revision &&
            (if (revision == ACTIVE_REVISION_LATEST) receipt.owner.ownershipFence == message.ownershipFence else receipt.owner.revisionCount == message.revisions.size && receipt.owner.revisionCreatedAt == message.revisions.getOrNull(revision)?.createdAt) &&
            receipt.matchesBody(body)

    private fun VoicePlaybackReceipt.relocated(message: MessageV2, index: Int, revision: AssistantRevision): VoicePlaybackReceipt =
        copy(owner = owner.copy(revision = index, revisionCount = message.revisions.size, revisionCreatedAt = revision.createdAt))

    private fun sameRevisions(before: List<AssistantRevision>, after: List<AssistantRevision>): Boolean = before.size == after.size &&
        before.zip(after).all { (a, b) ->
            a.copy(timeline = a.timeline.filterNot(::isPlayback)) == b.copy(timeline = b.timeline.filterNot(::isPlayback)) || sameManifest(a, b)
        }

    private fun sameManifest(a: AssistantRevision, b: AssistantRevision): Boolean = a.combinedManifest != null &&
        a.runId == b.runId &&
        a.createdAt == b.createdAt &&
        a.combinedManifest.copy(materialized = false) == b.combinedManifest?.copy(materialized = false)

    private fun isArchiveOf(message: MessageV2, revision: AssistantRevision): Boolean = sameRevisions(
        listOf(AssistantRevision(message.content, message.thoughts, revision.createdAt, message.currentRunId, message.timeline, message.combinedSources, message.combinedManifest)),
        listOf(revision)
    )

    fun hasPlayback(message: MessageV2): Boolean = message.timeline.any { it.voicePlayback != null } || message.revisions.any { revision -> revision.timeline.any { it.voicePlayback != null } }

    private fun item(receipt: VoicePlaybackReceipt): AssistantTimelineItem =
        AssistantTimelineItem(AssistantTimelineItemType.NOTICE, content = receipt.presentation(), voicePlayback = receipt)

    private fun isPlayback(notice: AssistantTimelineItem): Boolean = notice.voicePlayback?.let { it.valid() && notice == item(it) } == true
    private fun receipts(items: List<AssistantTimelineItem>): List<VoicePlaybackReceipt> = items.filter(::isPlayback).mapNotNull { it.voicePlayback }
    private fun bounded(items: List<AssistantTimelineItem>, values: List<VoicePlaybackReceipt>): List<AssistantTimelineItem> =
        items.filterNot(::isPlayback) + values.distinctBy { it.attemptId }.takeLast(MAX_RETAINED).map(::item)

    private fun withoutPlayback(message: MessageV2): MessageV2 = message.copy(
        timeline = message.timeline.filterNot(::isPlayback),
        revisions = message.revisions.map { it.copy(timeline = it.timeline.filterNot(::isPlayback)) }
    )
}
