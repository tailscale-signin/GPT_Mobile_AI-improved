package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchEvidencePagesTest {
    private class Pages(protectedStorage: Boolean = false) {
        val values = linkedMapOf<String, String>()
        var creations = 0
        val store = ResearchEvidencePages(
            read = { name, _ -> values[name] },
            write = { name, body ->
                val previous = values.putIfAbsent(name, body)
                check(previous == null || previous == body)
                if (previous == null) creations++
            },
            protectedStorage = protectedStorage
        )
    }

    private fun snapshot(claims: Int = 201) = ResearchSnapshot(
        "Compare captured findings",
        sources = listOf(ResearchSource("S1", "https://example.org/study", "Captured study", "Read", "A captured finding with substantial uncertainty.", versionId = "v1")),
        claims = (1..claims).map { ResearchClaim("Finding $it", "S1", "A captured finding", verdict = "Supported", exactQuoteVerified = true) },
        phase = "Analysis",
        updatedAt = 0
    ).json()

    @Test fun usesExactExistingJournalPageBytesAndRoundTripsEverySnapshotField() {
        val pages = Pages()
        val snapshot = snapshot()
        val (metadata, roots) = pages.store.retain(snapshot)
        assertFalse("sources" in metadata || "claims" in metadata)
        assertEquals(snapshot, pages.store.materialize(metadata, roots))
        snapshot.rows("sources").forEach { assertEquals(it.toString(), pages.values[researchHash(it.toString()) + ".source"]) }
        snapshot.rows("claims").forEach { assertEquals(it.toString(), pages.values[researchHash(it.toString()) + ".claim"]) }
        assertTrue(pages.values.filterKeys { it.endsWith(".index") }.values.all { (Json.parseToJsonElement(it) as JsonArray).size <= 100 })
    }

    @Test fun aStageChangeCreatesNoNewSourceClaimOrIndexPage() {
        val pages = Pages()
        val first = snapshot()
        val (_, roots) = pages.store.retain(first)
        val count = pages.creations
        val next = JsonObject(first + ("phase" to JsonPrimitive("Reviewing")))
        val (metadata, changed) = pages.store.retain(next)
        assertEquals(roots, changed)
        assertEquals(count, pages.creations)
        assertEquals(next, pages.store.materialize(metadata, changed))
    }

    @Test fun protectedRevisionNamesRemainOutsideThePriorCollectorsAndStillAppendIncrementally() {
        val pages = Pages(protectedStorage = true)
        val original = snapshot()
        val (metadata, roots) = pages.store.retain(original)
        assertEquals(2, roots.version)
        assertTrue(pages.values.keys.all { it.substringAfterLast('.') in setOf("evidence-source", "evidence-claim", "evidence-index") })
        assertEquals(original, pages.store.materialize(metadata, roots))
        val count = pages.creations
        pages.store.retain(snapshot(202))
        assertEquals(3, pages.creations - count)
        assertEquals(original, pages.store.materialize(metadata, roots))
    }

    @Test fun protectedWriterRetainsCompatibilityWithExistingOrdinaryPageGraphs() {
        val legacy = Pages()
        val original = snapshot()
        val (metadata, roots) = legacy.store.retain(original)
        val current = ResearchEvidencePages(read = { name, _ -> legacy.values[name] }, write = { _, _ -> error("Read compatibility must not rewrite history") }, protectedStorage = true)
        assertEquals(original, current.materialize(metadata, roots))
        assertEquals(legacy.values.keys, current.reachable(roots))
    }

    @Test fun appendingOneClaimCreatesOneClaimAndOnlyItsChangedIndexPath() {
        val pages = Pages()
        val first = snapshot()
        val (metadata, roots) = pages.store.retain(first)
        val count = pages.creations
        val next = snapshot(202)
        val (nextMetadata, changed) = pages.store.retain(next)
        assertEquals(3, pages.creations - count)
        assertEquals(roots.sources, changed.sources)
        assertNotEquals(roots.claims, changed.claims)
        assertEquals(first, pages.store.materialize(metadata, roots))
        assertEquals(next, pages.store.materialize(nextMetadata, changed))
    }

    @Test fun aChangedClaimDoesNotRewriteAnyOtherClaimOrSource() {
        val pages = Pages()
        val original = snapshot()
        val (_, first) = pages.store.retain(original)
        val count = pages.creations
        val changed = JsonObject(original + ("claims" to JsonArray(original.rows("claims").mapIndexed { index, row -> if (index == 150) JsonObject(row + ("verdict" to JsonPrimitive("Insufficient"))) else row })))
        val (metadata, next) = pages.store.retain(changed)
        assertEquals(3, pages.creations - count)
        assertEquals(first.sources, next.sources)
        assertEquals(changed, pages.store.materialize(metadata, next))
    }

    @Test fun missingOrCorruptPagesFailClosedAndRemainUnchanged() {
        val pages = Pages()
        val (metadata, roots) = pages.store.retain(snapshot())
        val source = pages.values.keys.single { it.endsWith(".source") }
        val original = pages.values.remove(source)!!
        assertTrue(runCatching { pages.store.materialize(metadata, roots) }.isFailure)
        pages.values[source] = original + " "
        assertTrue(runCatching { pages.store.materialize(metadata, roots) }.isFailure)
        assertEquals(original + " ", pages.values[source])
    }

    @Test fun collectorIncludesPriorIndexNodesAndEveryLeafButNoExternalPaths() {
        val pages = Pages()
        val (_, roots) = pages.store.retain(snapshot())
        val retained = pages.store.reachable(roots)
        assertEquals(pages.values.keys, retained)
        assertTrue(runCatching { pages.store.readReferences("../outside.index") }.isFailure)
        val bad = pages.store.writeReferences(listOf("../outside.source"))
        assertTrue(runCatching { pages.store.reachable(roots.copy(sources = bad)) }.isFailure)
    }

    @Test fun oversizedRecordsAndUnknownPageSchemasAreRejected() {
        val pages = Pages()
        val original = snapshot()
        val source = JsonObject(original.rows("sources").single() + ("passage" to JsonPrimitive("x".repeat(64 * 1024))))
        assertTrue(runCatching { pages.store.retain(JsonObject(original + ("sources" to JsonArray(listOf(source))))) }.isFailure)
        val (metadata, roots) = pages.store.retain(original)
        assertTrue(runCatching { pages.store.materialize(metadata, roots.copy(version = 3)) }.isFailure)
        assertTrue(runCatching { pages.store.materialize(JsonObject(metadata + ("claims" to JsonArray(emptyList()))), roots) }.isFailure)
    }
}
