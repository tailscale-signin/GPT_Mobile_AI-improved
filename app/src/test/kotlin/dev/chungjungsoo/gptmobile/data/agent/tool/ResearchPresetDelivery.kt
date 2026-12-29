package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ResearchReportDetail
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchProviderBudget
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryPacket
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliverySession
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** Continue the acquired snapshot through the real report validator and publication callback. */
internal suspend fun verifyPresetDelivery(
    snapshot: ResearchSnapshot,
    policy: ResearchIntelligencePolicy,
    selected: PlatformV2,
    profiles: List<PlatformV2>,
    detail: ResearchReportDetail
) {
    // Exercise the actual writer preflight even when the selected route has only
    // 4K total context. Include multibyte presentation guidance in its allowance.
    val limits = TokenBudgetSettings(contextTokens = 4096)
    val writerProfile = requireNotNull(policy.writer.currentProfile(profiles))
    val presentation = "\nCompare measured limits — résumé — 要約. Preserve citations. ".repeat(3)
    val packet = ResearchDeliveryPacket.forWriter(snapshot, detail, emptyMap(), snapshot.task, presentation, writerProfile, 2048, limits)
    val prompt = ResearchDeliveryPacket.reportPrompt(snapshot.task, packet.writerContext() + presentation)
    val envelope = ResearchProviderBudget.compileReport(writerProfile, prompt, 2048, limits)
    assertTrue(envelope.fits)
    assertEquals(2048, envelope.outputTokens)
    assertEquals(selected.uid, envelope.profileUid)
    envelope.validateDispatch(selected, ResearchProviderBudget.reportSystemPrompt(envelope.outputTokens), prompt, envelope.outputTokens)
    assertTrue(packet.claims.isNotEmpty())
    // Mixed discovery can find a complete set on each channel. Both channels
    // share one read target. Surplus metadata must never contribute a finding.
    val mixed = snapshot.sources.any { it.readable && it.paperId.isNotBlank() } &&
        snapshot.sources.any { it.readable && it.paperId.isBlank() }
    if (!mixed) assertTrue(packet.unread.isEmpty())
    assertTrue(packet.studies.all { it.readable })
    assertTrue(packet.unread.all { !it.readable && it in snapshot.sources })
    val readableIds = packet.studies.map { it.id }.toSet()
    assertTrue(packet.claims.all { it.sourceId in readableIds })
    assertTrue(packet.unread.none { it.id in readableIds })
    val writes = mutableListOf<String>()
    val publications = mutableListOf<Pair<String, ResearchDeliveryReceipt>>()
    val writer = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
            assertTrue(tools.isEmpty())
            val target = requireNotNull(policy.writer.currentProfile(profiles))
            assertTrue(policy.permitsCloudRoute(policy.writer, selected.uid, helpersAllowed = false))
            writes += target.uid
            val citations = packet.studies.joinToString(" ") { "[${it.id}]" }
            val report = buildString {
                append("## Executive findings\n\nTwo parallel page requests are supported. $citations\n\n")
                append("## Background\n\nThe device manuals describe ordinary page retrieval. $citations\n\n")
                append("## Key evidence\n\n")
                packet.claims.forEach { append("${it.text} [${it.sourceId}]\n\n") }
                append("## Recent developments\n\nNo change was documented. $citations\n\n")
                append("## Comparison of evidence\n\nThe manuals agree on the limit. $citations\n\n")
                append("## Limitations\n\nIndependent review is not available.\n\n")
                packet.unread.forEach { append("Unread lead only. [${it.id}]\n\n") }
                append("## Open questions\n\nOther operations remain outside this comparison.\n\n")
                append("## References\n\n")
                (packet.studies + packet.unread).forEach { append("[${it.id}] ${it.url}\n") }
            }
            emit(ProviderEvent.TextDelta(report))
            emit(ProviderEvent.Completed)
        }
    }
    val session = ResearchDeliverySession(
        writer,
        { packet },
        expectResearch = true,
        savePublication = { text, receipt -> publications += text to receipt }
    ) { instruction, textOnly ->
        assertTrue(textOnly)
        assertEquals(ResearchDeliveryPacket.reportPrompt(snapshot.task, instruction + presentation), envelope.prompt)
        assertTrue(instruction.contains(packet.studies.first().id))
        writer
    }
    val events = session.streamRound(emptyList(), emptyList()).toList()
    val (published, receipt) = publications.single()
    assertTrue(receipt.issueCodes.toString(), receipt.accepted)
    assertTrue(receipt.semanticCoverageVerified)
    assertTrue(receipt.coveredClaimCount > 0)
    assertEquals(receipt.eligibleClaimCount, receipt.coveredClaimCount)
    assertTrue(receipt.matchesPacket(packet))
    assertTrue(receipt.matchesRevision(published))
    packet.unread.forEach { source ->
        assertFalse(published.substringBefore("## Limitations").contains("[${source.id}]"))
        assertTrue(published.contains("Unread lead only. [${source.id}]"))
        assertTrue(published.substringAfter("## References").contains("[${source.id}] ${source.url}"))
    }
    assertEquals(listOf(selected.uid), writes)
    assertEquals(published, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
    assertEquals(1, events.count { it == ProviderEvent.Completed })
    assertFalse(events.any { it is ProviderEvent.Failed })
}
