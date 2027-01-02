package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraSearchEvidencePacketTest {
    @Test
    fun quantitativeRolesFollowTheQuestionAndReceiveMatchingPassagesFirst() {
        val entries = listOf("Orion design history", "Orion had 120 ms latency", "Orion had several limitations.")
        val state = AppSearchContext().apply {
            acquiredSources = entries.mapIndexed { index, text ->
                buildJsonObject {
                    put("url", "https://site$index.example/report")
                    put("pageText", text)
                }
            }
            preparedSources = entries.mapIndexed { index, text ->
                SearchEvidenceSource.capture("S" + (index + 1), "https://site$index.example/report", text, text, "PAGE_EXCERPT", true, text)
            }
        }
        val task = "Compare Orion latency with its alternatives"
        val duties = UltraSearchEvidence.assignments(task, state)
        assertTrue("quantities" in duties && "alternatives" in duties)
        assertFalse("quantities" in UltraSearchEvidence.assignments("Describe Orion", state))
        val packet = UltraSearchEvidence.specialistPacket(task, state, "quantities", 6_000)
        assertTrue(packet, packet.indexOf("[S2]") in 0 until packet.indexOf("[S1]"))
        assertTrue(UltraSearchEvidence.assignments("Briefly compare Orion latency", state).isEmpty())
    }

    @Test
    fun advisorPacketsKeepComplementarySpansAndDeduplicateRepeatedExcerpts() {
        val first = "Orion Example reported 120 participants."
        val second = "The Orion Example study lasted 30 days."
        val sameBody = "$first $second"
        val entries = listOf(
            Triple("https://one.example/report", sameBody, first),
            Triple("https://two.example/report", sameBody, second),
            Triple("https://three.example/report", "$first Additional background.", first)
        )
        val state = AppSearchContext().apply {
            acquiredSources = entries.map { (url, body, _) ->
                buildJsonObject {
                    put("url", url)
                    put("pageText", body)
                }
            }
            preparedSources = entries.mapIndexed { index, (url, body, excerpt) ->
                SearchEvidenceSource.capture("S${index + 1}", url, body, excerpt, "PAGE_EXCERPT", true, excerpt)
            }
        }
        val packet = UltraSearchEvidence.advisorPacket("Research the Orion Example study", state, false, 3000)
        assertTrue(packet, "[S1]" in packet && first in packet)
        assertTrue(packet, "[S2]" in packet && second in packet)
        assertFalse(packet, "[S3]" in packet)
        assertTrue(packet.length <= 3000)
    }

    @Test
    fun aPreviewCannotSuppressAnIdenticalReadPage() {
        val passage = "Orion Example reported 120 participants."
        val urls = listOf("https://preview.example/report", "https://read.example/report")
        val state = AppSearchContext().apply {
            acquiredSources = urls.mapIndexed { index, url ->
                buildJsonObject {
                    put("url", url)
                    put(if (index == 0) "snippet" else "pageText", passage)
                }
            }
            preparedSources = urls.mapIndexed { index, url ->
                SearchEvidenceSource.capture(
                    "S${index + 1}",
                    url,
                    passage,
                    passage,
                    if (index == 0) "SEARCH_PREVIEW" else "PAGE_EXCERPT",
                    true,
                    passage
                )
            }
        }
        val packet = UltraSearchEvidence.advisorPacket("Research Orion Example", state, false, 2000)
        assertTrue(packet, "[S1]" in packet && "Search preview:" in packet)
        assertTrue(packet, "[S2]" in packet && "Page excerpt:" in packet)
    }

    @Test
    fun optionalSpecialistsUseBoundedRoleRankedEvidenceWithoutChangingWriterRecords() {
        val texts = listOf(
            "Orion Example released an album.",
            "Orion Example police concluded the investigation.",
            "Orion Example announced a public event."
        )
        val state = AppSearchContext().apply {
            acquiredSources = texts.mapIndexed { index, body ->
                buildJsonObject {
                    put("url", "https://agency${index + 1}.example/report")
                    put("pageText", body)
                    if (index == 2) put("publishedDate", "2025-01-03")
                }
            }
            preparedSources = texts.mapIndexed { index, body ->
                SearchEvidenceSource.capture(
                    "S${index + 1}",
                    "https://agency${index + 1}.example/report",
                    body,
                    body,
                    "PAGE_EXCERPT",
                    true,
                    body
                )
            }
        }
        val original = state.preparedSources.toList()
        val investigation = UltraSearchEvidence.specialistPacket("Research Orion Example", state, "investigation", 18_000)
        val history = UltraSearchEvidence.specialistPacket("Research Orion Example", state, "history", 18_000)
        assertTrue(investigation, investigation.indexOf("[S2]") in 0 until investigation.indexOf("[S1]"))
        assertTrue(history, history.indexOf("[S3]") in 0 until history.indexOf("[S1]"))
        assertTrue(investigation.length <= 6000 && history.length <= 6000)
        assertTrue(UltraSearchEvidence.specialistPacket("Research Orion Example", state, "history-visual", 200).length <= 200)
        assertTrue(original == state.preparedSources)
    }

    @Test fun publicReactionSpecialistsUseActualExcerptsAndIgnorePreviews() {
        val task = "Is Orion Example dead?"
        val entries = listOf(
            "Orion Example died this week.",
            "A radio host warned listeners before his death.",
            "A former colleague paid tribute to Orion Example.",
            "Local fans gathered at a memorial for Orion Example."
        )
        val state = AppSearchContext().apply {
            eventReactions = true
            acquiredSources = entries.mapIndexed { index, text ->
                buildJsonObject {
                    put("url", "https://site$index.example/article")
                    put("pageText", text)
                }
            }
            preparedSources = entries.mapIndexed { index, text ->
                SearchEvidenceSource.capture("S" + (index + 1), "https://site$index.example/article", text, text, "PAGE_EXCERPT", true, text)
            }
        }
        assertTrue(UltraSearchEvidence.hasAccounts(state))
        val duties = UltraSearchEvidence.assignments(task, state)
        assertTrue(duties.keys.containsAll(setOf("warning", "peers", "impact")))
        val packet = UltraSearchEvidence.advisorPacket(task, state, false, 4800, communityOnly = true)
        assertTrue(packet, "[S1]" !in packet && "[S2]" in packet && "[S3]" in packet && "[S4]" in packet)
        val warning = UltraSearchEvidence.specialistPacket(task, state, "warning", 6000)
        assertTrue(warning, warning.indexOf("[S2]") in 0 until warning.indexOf("[S1]"))
        val text = entries.last()
        state.preparedSources = listOf(SearchEvidenceSource.capture("S4", "https://site3.example/article", text, text, "SEARCH_PREVIEW", false, text))
        assertFalse(UltraSearchEvidence.hasAccounts(state))
        assertTrue(UltraSearchEvidence.advisorPacket(task, state, false, 4800, communityOnly = true).isEmpty())
    }

    @Test fun reviewerKeepsTheAssignedAccountEvenWhenAnObituaryFillsItsContext() {
        val task = "Is Orion Example dead?"
        val testimonial = "On May 4, a former colleague spoke with his assistant, who told him plans were unchanged."
        val denial = "On May 5, a representative denied the warning."
        val impact = "Local fans gathered at a community vigil."
        val filler = (1..36).joinToString(" ") { "Orion Example died in April according to press report number $it." }
        val entries = listOf("$filler $testimonial $denial $impact", "Independent reporting confirmed the date of death.")
        val state = AppSearchContext().apply {
            eventReactions = true
            acquiredSources = entries.mapIndexed { index, text ->
                buildJsonObject {
                    put("url", "https://site$index.example/article")
                    put("pageText", text)
                }
            }
            preparedSources = entries.mapIndexed { index, text ->
                SearchEvidenceSource.capture("S" + (index + 1), "https://site$index.example/article", text, text, "PAGE_EXCERPT", true, text)
            }
        }
        for ((role, statement) in mapOf("peers" to testimonial, "warning" to denial, "impact" to impact)) {
            val packet = UltraSearchEvidence.specialistPacket(task, state, role, 1600)
            assertTrue("Lost $role during second excerpt fit", statement in packet)
            assertTrue(packet.length <= 1600)
        }
        assertTrue(UltraSearchEvidence.assignments(task, state).keys.containsAll(setOf("warning", "peers", "impact")))
        val combined = UltraSearchEvidence.specialistPacket(task, state, "peers-warning-impact", 1600)
        assertTrue(listOf(testimonial, denial, impact).all { it in combined })
        state.acquiredSources = state.acquiredSources.drop(1)
        assertTrue("Missing originals must not dispatch a reviewer", UltraSearchEvidence.specialistPacket(task, state, "peers", 1600).isEmpty())
    }
}
