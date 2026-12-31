package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearch
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEvidenceDispatchTest {
    private val claim = "Orion Example did not win the election on July 24, 2026."
    private val url = "https://publisher.example/report"
    private fun source(body: String = claim, address: String = url) = buildJsonObject {
        put("url", address)
        put("title", "Election report")
        put("pageText", body)
    }
    private fun packet(body: String = claim) = AppAssistedSearch.compactEvidencePacket("Did Orion Example win?", listOf(source(body)), 4000)
    private fun message(text: String): JsonObject = buildJsonObject {
        put("role", "user")
        put("content", text)
    }
    private fun request(text: String): String = buildJsonObject {
        put("model", "selected-model")
        put("messages", JsonArray(listOf(message(text))))
    }.toString()

    @Test fun exactFinalWireRetainsClaimSourceAndContentIdentityWithoutSourceBytesInReceipt() {
        val prepared = packet()
        val wire = request(prepared.text)
        val receipt = SearchEvidenceDispatch(prepared.records).compare(wire)
        assertEquals(JsonPrimitive(1), receipt["matched_sources"])
        assertEquals(JsonPrimitive(true), receipt["serialized_evidence_complete"])
        assertEquals(JsonPrimitive(researchHash(wire)), receipt["request_sha256"])
        assertEquals(claim, prepared.records.single().spans.single().let { claim.substring(it.start, it.end) })
        assertFalse(receipt.toString().contains(url))
        assertFalse(receipt.toString().contains("Orion"))
        assertEquals(JsonPrimitive("NOT_ESTABLISHED_BY_SERIALIZATION"), receipt["factual_verification"])
    }

    @Test fun fastQualificationMatchesDiagnosticReceiptAcrossDecodedProviderShapes() {
        val prepared = packet("Orion Example did not win. The report quoted: \"Results are final.\"")
        val trace = SearchEvidenceDispatch(prepared.records)
        val valid = request(prepared.text)
        val mutated = request(prepared.text.replace("did not win", "won"))
        val metadataOnly = buildJsonObject {
            put("messages", JsonArray(listOf(message("No evidence"))))
            put("metadata", buildJsonObject { put("text", prepared.text) })
        }.toString()
        val native = buildJsonObject {
            put(
                "systemInstruction",
                buildJsonObject {
                    put("parts", JsonArray(listOf(buildJsonObject { put("text", prepared.text) })))
                }
            )
        }.toString()
        for ((payload, expected) in listOf(valid to true, mutated to false, metadataOnly to false, native to true, "not JSON" to false)) {
            val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
            assertEquals(expected, trace.includesEveryRecord(root))
            assertEquals(JsonPrimitive(expected), trace.compare(payload, root)["serialized_evidence_complete"])
            assertEquals(trace.compare(payload), trace.compare(payload, root))
        }
        assertFalse(SearchEvidenceDispatch(emptyList()).includesEveryRecord(kotlinx.serialization.json.Json.parseToJsonElement(valid) as JsonObject))
    }

    @Test fun deletedNegationOrDateNeverCountsAsDeliveredSource() {
        val prepared = packet()
        val trace = SearchEvidenceDispatch(prepared.records)
        for (changed in listOf(prepared.text.replace("did not win", "won"), prepared.text.replace("July 24, 2026", "July 2026"))) {
            val receipt = trace.compare(request(changed))
            assertEquals(JsonPrimitive(0), receipt["matched_sources"])
            assertEquals(JsonPrimitive(false), receipt["serialized_evidence_complete"])
        }
    }

    @Test fun sourceInMetadataOrSchemaCannotProvePromptDelivery() {
        val prepared = packet()
        val wire = buildJsonObject {
            put("messages", JsonArray(listOf(message("No source here."))))
            put("metadata", buildJsonObject { put("text", prepared.text) })
            put("tools", JsonArray(listOf(buildJsonObject { put("description", prepared.text) })))
        }.toString()
        assertEquals(JsonPrimitive(0), SearchEvidenceDispatch(prepared.records).compare(wire)["matched_sources"])
    }

    @Test fun nativeProviderTextShapesAreInspectedAfterJsonDecoding() {
        val prepared = packet("Orion Example did not win. The report quoted: \"Results are final.\"")
        val bodies = listOf(
            buildJsonObject { put("input", JsonArray(listOf(message(prepared.text)))) },
            buildJsonObject {
                put(
                    "contents",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("role", "user")
                                put("parts", JsonArray(listOf(buildJsonObject { put("text", prepared.text) })))
                            }
                        )
                    )
                )
            },
            buildJsonObject {
                put(
                    "messages",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("role", "user")
                                put(
                                    "content",
                                    JsonArray(
                                        listOf(
                                            buildJsonObject {
                                                put("type", "text")
                                                put("text", prepared.text)
                                            }
                                        )
                                    )
                                )
                            }
                        )
                    )
                )
            },
            buildJsonObject { put("prompt", prepared.text) }
        )
        for (body in bodies) {
            assertEquals(JsonPrimitive(1), SearchEvidenceDispatch(prepared.records).compare(body.toString())["matched_sources"])
        }
    }

    @Test fun urlAndClaimInDifferentMessagesCannotBeJoinedIntoSourceRecord() {
        val prepared = packet()
        val record = prepared.records.single().renderedRecord
        val split = record.indexOf(claim)
        assertTrue(split > 0)
        val wire = buildJsonObject { put("messages", JsonArray(listOf(message(record.substring(0, split)), message(record.substring(split))))) }.toString()
        assertEquals(JsonPrimitive(0), SearchEvidenceDispatch(prepared.records).compare(wire)["matched_sources"])
    }

    @Test fun retriesKeepImmutableManifestAndCompareEachDifferentRequest() {
        val prepared = packet()
        val mutable = prepared.records.toMutableList()
        val trace = SearchEvidenceDispatch(mutable)
        mutable.clear()
        val complete = trace.compare(request(prepared.text))
        val omitted = trace.compare(request("No evidence."))
        assertEquals(complete["manifest_sha256"], omitted["manifest_sha256"])
        assertNotEquals(complete["request_sha256"], omitted["request_sha256"])
        assertEquals(JsonPrimitive(1), omitted["prepared_sources"])
        assertEquals(JsonPrimitive(0), omitted["matched_sources"])
    }

    @Test fun discoveryIdentityCannotClaimReadPassageAndChangedBodiesKeepSeparateHashes() {
        val discovery = AppAssistedSearch.compactEvidencePacket(
            "Orion",
            listOf(
                buildJsonObject {
                    put("url", url)
                    put("title", "Orion")
                }
            ),
            1000
        )
        assertEquals("DISCOVERY_ONLY", discovery.records.single().kind)
        assertTrue(discovery.records.single().spans.isEmpty())
        assertFalse(discovery.records.single().complete)
        val original = packet().records.single()
        val updated = packet(claim.replace("did not win", "won")).records.single()
        assertEquals(original.sourceId, updated.sourceId)
        assertNotEquals(original.contentSha256, updated.contentSha256)
    }

    @Test fun missingSecondSourceAndMalformedPayloadDoNotProduceCompleteReceipt() {
        val prepared = AppAssistedSearch.compactEvidencePacket("Orion", listOf(source(), source("Orion results were contested in court.", "https://second.example/report")), 4000)
        assertEquals(2, prepared.records.size)
        val receipt = SearchEvidenceDispatch(prepared.records).compare(request(prepared.records.first().renderedRecord))
        assertEquals(JsonPrimitive(1), receipt["matched_sources"])
        assertEquals(JsonPrimitive(false), receipt["serialized_evidence_complete"])
        assertEquals(JsonPrimitive(0), SearchEvidenceDispatch(prepared.records).compare("not JSON")["matched_sources"])
        assertEquals(JsonPrimitive(false), SearchEvidenceDispatch(emptyList()).compare(request("none"))["serialized_evidence_complete"])
    }

    @Test fun previewFetchAndSelectionCoverageRemainIndependent() {
        val captured = buildJsonObject {
            put("url", url)
            put("title", "Election report")
            put("pageText", claim)
            put("readStatus", "READ")
            put("previewPartial", true)
            put("pagePartial", false)
            put("excerptPartial", false)
            put("partial", false)
        }
        val prepared = AppAssistedSearch.compactEvidencePacket("Orion", listOf(captured), 4000)
        val record = prepared.records.single()
        assertEquals(false, record.previewComplete)
        assertEquals(true, record.fetchedBodyComplete)
        assertTrue(record.selectionCoversRetainedText)
        assertTrue(record.spanIdentityComplete)
        val receipt = record.receipt(true)
        assertEquals(JsonPrimitive(true), receipt["supporting_passages_delivered"])
        assertEquals(JsonPrimitive("RETAINED_SOURCE_TEXT"), receipt["content_scope"])
        val selected = SearchEvidenceSource.capture("S1", url, "$claim More context.", claim, "PAGE_EXCERPT", false, claim, true, true)
        assertEquals(true, selected.fetchedBodyComplete)
        assertFalse(selected.selectionCoversRetainedText)
        assertTrue(selected.spanIdentityComplete)
    }

    @Test fun unmatchedSelectedSpanCannotClaimSupportingPassageIdentity() {
        val wrong = claim.replace("did not win", "won")
        val record = SearchEvidenceSource.capture("S1", url, claim, wrong, "PAGE_EXCERPT", false, wrong)
        val receipt = SearchEvidenceDispatch(listOf(record)).compare(request(wrong))
        assertEquals(JsonPrimitive(1), receipt["matched_sources"])
        assertEquals(JsonPrimitive(0), receipt["matched_supporting_sources"])
        assertFalse(record.spanIdentityComplete)
        assertEquals(JsonPrimitive(false), record.receipt(true)["supporting_passages_delivered"])
        assertEquals(null, record.fetchedBodyComplete)
    }
}
