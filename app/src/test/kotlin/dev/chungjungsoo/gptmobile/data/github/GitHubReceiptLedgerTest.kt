package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReceiptLedgerTest {
    @Test fun snapshotsRetainMapValueEqualityAcrossRestoreAndReceiptOrder() {
        val original = GitHubReceiptLedger()
        original["first"] = receipt("first")
        original["second"] = receipt("second")
        val before = original.snapshot()
        val ordinary = before.toMap()
        val restored = GitHubReceiptLedger()
        ordinary.entries.reversed().forEach { (id, value) -> restored[id] = value }
        val after = restored.snapshot()

        assertEquals(before, after)
        assertEquals(before, ordinary)
        assertEquals(ordinary, before)
        assertEquals(before.hashCode(), after.hashCode())
        assertEquals(ordinary.hashCode(), before.hashCode())
        assertTrue(hashSetOf<Map<String, JsonObject>>(before).contains(after))
        restored["first"] = receipt("first", "changed")
        assertNotEquals(before, restored.snapshot())
        assertEquals(ordinary, before)
    }

    private fun receipt(id: String, result: String = "observed") = JsonObject(mapOf("receipt_id" to JsonPrimitive(id), "trusted" to JsonPrimitive(true), "result" to JsonPrimitive(result)))

    @Test fun appendAndReplacementInvalidateTheSnapshotWithoutRehashingEarlierBodies() {
        val ledger = GitHubReceiptLedger()
        for (index in 1..114) {
            ledger["receipt-$index"] = receipt("receipt-$index", "x".repeat(16_384))
            val snapshot = ledger.snapshot()
            repeat(3) { assertSame(snapshot, ledger.snapshot()) }
            assertEquals(index.toLong(), ledger.hashedReceipts)
            assertEquals(index.toLong(), snapshot.revision)
        }
        val original = ledger.snapshot()
        val priorDigest = original.digest
        ledger["receipt-1"] = receipt("receipt-1", "changed")
        assertEquals(115L, ledger.hashedReceipts)
        assertNotSame(original, ledger.snapshot())
        assertNotEquals(priorDigest, ledger.snapshot().digest)
        assertEquals(priorDigest, original.digest)
        assertEquals(JsonPrimitive("x".repeat(16_384)), original.getValue("receipt-1")["result"])
        ledger["receipt-1"] = receipt("receipt-1", "changed")
        assertEquals(115L, ledger.hashedReceipts)
    }

    @Test fun callerOwnedNestedContainersCannotMutateRetainedEvidence() {
        val mutableArray = mutableListOf<JsonElement>(JsonPrimitive("original"))
        val nested = linkedMapOf<String, JsonElement>("items" to JsonArray(mutableArray))
        val input = linkedMapOf<String, JsonElement>("receipt_id" to JsonPrimitive("one"), "result" to JsonObject(nested))
        val ledger = GitHubReceiptLedger()
        ledger["one"] = JsonObject(input)
        val frozen = ledger.snapshot()
        val digest = frozen.digest
        mutableArray += JsonPrimitive("injected")
        nested["extra"] = JsonPrimitive(true)
        input["trusted"] = JsonPrimitive(true)
        assertEquals(digest, frozen.digest)
        assertFalse(frozen.getValue("one").containsKey("trusted"))
        assertEquals("""{"items":["original"]}""", frozen.getValue("one")["result"].toString())
        assertNotEquals(digest, GitHubReceiptLedger.digest(mapOf("one" to JsonObject(input))))
    }

    @Test fun restartAndInsertionOrderPreserveTheContentDigest() {
        val ledger = GitHubReceiptLedger()
        ledger["z"] = receipt("z", "quote\\\" and unicode é")
        ledger["a"] = receipt("a")
        val snapshot = ledger.snapshot()
        val restored = Json.parseToJsonElement(JsonObject(snapshot).toString()).jsonObject.mapValues { it.value.jsonObject }
        assertEquals(snapshot.digest, GitHubReceiptLedger.digest(restored.toSortedMap()))
        val reversed = GitHubReceiptLedger()
        restored.toSortedMap().forEach { (id, value) -> reversed[id] = value }
        assertEquals(snapshot.digest, reversed.snapshot().digest)
        assertNotEquals(snapshot.digest, GitHubReceiptLedger.digest(restored - "z"))
    }

    @Test fun anOldSnapshotAugmentsOnlyItsOwnLeavesAfterTheBookAdvances() {
        val ledger = GitHubReceiptLedger()
        ledger["first"] = receipt("first")
        val old = ledger.snapshot()
        ledger["later"] = receipt("later")
        val augmented = old.withAdditional(listOf(receipt("resolution"), receipt("first", "must not replace")))
        assertEquals(setOf("first", "resolution"), augmented.keys)
        assertEquals(receipt("first"), augmented["first"])
        assertEquals(GitHubReceiptLedger.digest(augmented.toMap()), augmented.digest)
        assertFalse(augmented.containsKey("later"))
        assertTrue(ledger.snapshot().containsKey("later"))
    }

    @Test fun sampleAndPendingPageCachesStayIndependentAcrossReceiptChanges() {
        val ledger = GitHubReceiptLedger()
        ledger["first"] = receipt("first")
        val initial = ledger.snapshot()
        val rows = mutableListOf(receipt("first"))
        assertEquals(rows, initial.remoteSamples { rows })
        rows.clear()
        assertTrue(initial.pendingPages { emptyList() }.isEmpty())
        assertEquals(1, initial.remoteSamples { error("recomputed") }.size)
        ledger["second"] = receipt("second")
        val updated = ledger.snapshot()
        assertEquals(2, updated.remoteSamples { updated.values.toList() }.size)
        assertEquals(1, initial.remoteSamples { error("mutated old snapshot") }.size)
    }

    @Test fun derivedPageProjectionIsComputedOncePerImmutableSnapshot() {
        val ledger = GitHubReceiptLedger()
        ledger["first"] = receipt("first")
        var calculations = 0
        fun pages(snapshot: GitHubReceiptSnapshot) = snapshot.pendingPages {
            calculations++
            snapshot.values.toList()
        }
        assertSame(pages(ledger.snapshot()), pages(ledger.snapshot()))
        assertEquals(1, calculations)
        ledger["second"] = receipt("second")
        assertEquals(2, pages(ledger.snapshot()).size)
        assertEquals(2, calculations)
    }
}
