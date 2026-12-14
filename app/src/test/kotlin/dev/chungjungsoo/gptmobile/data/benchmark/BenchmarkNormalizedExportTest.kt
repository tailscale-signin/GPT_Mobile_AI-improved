package dev.chungjungsoo.gptmobile.data.benchmark

import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkNormalizedExportTest {
    private fun sample(id: String, text: String = "retained answer") = buildJsonObject {
        put("testId", "case-$id")
        put("attemptId", id)
        put("canonicalAnswer", text)
        put(
            "rounds",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("round", 1)
                        put(
                            "providerTimingObservations",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("invocationIdHash", "physical-request")
                                        put("firstParsedPayloadMs", 10)
                                    }
                                )
                            )
                        )
                        put(
                            "cacheObservations",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("invocationIdHash", "physical-request")
                                        put("cachedPromptTokens", 0)
                                    }
                                )
                            )
                        )
                    }
                )
            )
        )
        put(
            "fixtureCallReceipts",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("round", 1)
                        put("ordinal", 1)
                        put("callIdHash", "call")
                    }
                )
            )
        )
    }

    private fun normalize(root: JsonObject): Pair<JsonObject, Int> {
        val bytes = ByteArrayOutputStream()
        val stream = BenchmarkStreamingExport(bytes)
        val normalized = BenchmarkNormalizedExportOutput(stream)
        normalized.put("format", "gptmobile.benchmarks.v3")
        root.forEach { (key, value) -> if (key != "format") normalized.put(key, value) }
        normalized.put("normalization", normalized.descriptor())
        stream.finish()
        return Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject to bytes.size()
    }

    /** Canonical references preserve arbitrary retained bytes before export privacy policy is applied. */
    private fun normalizeCanonicalRecords(root: JsonObject): Pair<JsonObject, Int> {
        val fields = linkedMapOf<String, JsonElement>()
        val output = object : BenchmarkExportOutput {
            override fun put(name: String, value: JsonElement) {
                fields[name] = value
            }
            override fun put(name: String, records: BenchmarkExportRecords) {
                val values = mutableListOf<JsonElement>()
                records.writeTo(values::add)
                fields[name] = JsonArray(values)
            }
        }
        val normalized = BenchmarkNormalizedExportOutput(output)
        normalized.put("format", "gptmobile.benchmarks.v3")
        root.forEach { (key, value) -> if (key != "format") normalized.put(key, value) }
        normalized.put("normalization", normalized.descriptor())
        val result = JsonObject(fields)
        return result to result.toString().toByteArray(Charsets.UTF_8).size
    }

    @Test fun repeatedAttemptAndReadinessBodiesResolveExactlyAndUseStableReceiptIdentities() {
        val measured = sample("measured", "retained redacted text ".repeat(4096))
        val readiness = sample("readiness")
        val root = buildJsonObject {
            put(
                "runs",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "run")
                            put("samples", JsonArray(listOf(measured)))
                            put(
                                "readiness",
                                buildJsonObject {
                                    put(
                                        "probes",
                                        JsonArray(
                                            listOf(
                                                buildJsonObject {
                                                    put("id", "probe")
                                                    put("sample", readiness)
                                                }
                                            )
                                        )
                                    )
                                    put(
                                        "checks",
                                        JsonArray(
                                            listOf(
                                                buildJsonObject {
                                                    put("id", "check")
                                                    put("sample", readiness)
                                                }
                                            )
                                        )
                                    )
                                }
                            )
                        }
                    )
                )
            )
            put(
                "attempts",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "attempt")
                            put("sample", measured)
                        }
                    )
                )
            )
        }
        val (normalized, size) = normalizeCanonicalRecords(root)
        val attempt = normalized.getValue("attempts").jsonArray.single().jsonObject
        assertEquals(JsonNull, attempt["sample"])
        assertTrue(attempt.containsKey("benchmarkSampleRef"))
        val restored = restoreBenchmarkNormalizedExport(normalized)
        assertEquals(root, JsonObject(restored - "format" - "normalization"))
        assertTrue(size < root.toString().toByteArray().size * 0.75)
        val round = normalized.getValue("runs").jsonArray.single().jsonObject.getValue("samples").jsonArray.single().jsonObject.getValue("rounds").jsonArray.single().jsonObject
        val timing = round.getValue("providerTimingObservations").jsonArray.single().jsonObject
        val cache = round.getValue("cacheObservations").jsonArray.single().jsonObject
        assertEquals(timing.getValue("benchmarkRequestId"), cache.getValue("benchmarkRequestId"))
        assertNotEquals(timing.getValue("benchmarkReceiptId"), cache.getValue("benchmarkReceiptId"))
        assertEquals("2", normalized.getValue("normalization").jsonObject.getValue("referencedSamples").jsonPrimitive.content)
    }

    @Test fun streamingPrivacyProjectionIsPreservedExactlyAcrossCanonicalReferences() {
        for (text in listOf("retained approved answer", "retained redacted text ".repeat(4096))) {
            val original = sample("observed", text)
            val root = buildJsonObject {
                put(
                    "runs",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("id", "run")
                                put("samples", JsonArray(listOf(original)))
                            }
                        )
                    )
                )
                put(
                    "attempts",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("id", "attempt")
                                put("sample", original)
                            }
                        )
                    )
                )
            }
            val expected = redactBenchmarkExport(root)
            val (normalized, _) = normalize(root)
            val restored = restoreBenchmarkNormalizedExport(normalized)
            assertEquals(expected, JsonObject(restored - "format" - "normalization"))
            val answer = restored.getValue("attempts").jsonArray.single().jsonObject.getValue("sample").jsonObject.getValue("canonicalAnswer")
            assertEquals(JsonPrimitive(if (text.length > 16 * 1024) "[oversized diagnostic message omitted]" else text), answer)
            assertEquals(JsonPrimitive(text), original.getValue("canonicalAnswer"))
            assertEquals(JsonNull, normalized.getValue("attempts").jsonArray.single().jsonObject["sample"])
        }
    }

    @Test fun missingReferenceAndReusedIdentityAreRejectedAndLegacyDocumentsRemainReadable() {
        val legacy = buildJsonObject {
            put("format", "gptmobile.benchmarks.v2")
            put("runs", JsonArray(emptyList()))
        }
        assertEquals(legacy, restoreBenchmarkNormalizedExport(legacy))
        val missing = buildJsonObject {
            put("format", "gptmobile.benchmarks.v3")
            put(
                "attempts",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("benchmarkSampleRef", "missing")
                            put("sample", JsonNull)
                        }
                    )
                )
            )
        }
        assertTrue(runCatching { restoreBenchmarkNormalizedExport(missing) }.isFailure)
        val first = buildJsonObject {
            put("id", "same")
            put("samples", JsonArray(listOf(sample("a"))))
        }
        val exact = buildJsonObject { put("runs", JsonArray(listOf(first, first))) }
        assertEquals(1, benchmarkDeduplicateBackupRecords(exact).getValue("runs").jsonArray.size)
        val conflict = buildJsonObject { put("runs", JsonArray(listOf(first, JsonObject(first + ("samples" to JsonArray(listOf(sample("different")))))))) }
        assertTrue(runCatching { benchmarkDeduplicateBackupRecords(conflict) }.isFailure)
    }

    @Test fun normalizedStreamingIndexHasABoundAndOverflowKeepsFullEvidence() {
        val sampleCount = 8194
        val samples = (0 until sampleCount).map { index ->
            buildJsonObject {
                put("testId", "$index")
                put("attemptId", "$index")
                put("canonicalAnswer", "answer-$index")
            }
        }
        val root = buildJsonObject {
            put(
                "runs",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "large")
                            put("samples", JsonArray(samples))
                        }
                    )
                )
            )
            put(
                "attempts",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "last")
                            put("sample", samples.last())
                        }
                    )
                )
            )
        }
        val normalized = normalize(root).first
        val descriptor = normalized.getValue("normalization").jsonObject
        assertEquals("8192", descriptor.getValue("maximumIndexedSamples").jsonPrimitive.content)
        assertEquals("3", descriptor.getValue("unindexedSamples").jsonPrimitive.content)
        assertFalse(normalized.getValue("attempts").jsonArray.single().jsonObject.containsKey("benchmarkSampleRef"))
        assertEquals(root, JsonObject(restoreBenchmarkNormalizedExport(normalized) - "format" - "normalization"))
    }

    @Test fun jsonPropertyOrderDoesNotDefeatDeduplication() {
        val sample = sample("same")
        val reordered = JsonObject(sample.entries.reversed().associate { it.toPair() })
        val fields = linkedMapOf<String, JsonElement>()
        val sink = object : BenchmarkExportOutput {
            override fun put(name: String, value: JsonElement) {
                fields[name] = value
            }
            override fun put(name: String, records: BenchmarkExportRecords) {
                val values = mutableListOf<JsonElement>()
                records.writeTo(values::add)
                fields[name] = JsonArray(values)
            }
        }
        val normalized = BenchmarkNormalizedExportOutput(sink)
        normalized.put(
            "runs",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("id", "run")
                        put("samples", JsonArray(listOf(sample)))
                    }
                )
            )
        )
        normalized.put(
            "attempts",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("id", "attempt")
                        put("sample", reordered)
                    }
                )
            )
        )
        assertEquals(JsonNull, fields.getValue("attempts").jsonArray.single().jsonObject["sample"])
    }

    private fun collisionFields() = buildJsonObject {
        put("benchmarkCanonicalId", "sample:provider-owned")
        put("benchmarkSampleRef", "provider-reference")
        put("benchmarkReceiptId", "provider-receipt")
        put("benchmarkRequestId", "provider-request")
        put("benchmarkOriginalFields", "provider-original")
    }

    @Test fun metadataCollisionsAtOwnedAndArbitraryNestedLocationsRoundTripExactly() {
        val collisions = collisionFields()
        val base = sample("same")
        val round = base.getValue("rounds").jsonArray.single().jsonObject
        val measured = JsonObject(
            base + collisions + mapOf(
                "adapterRequestSettings" to collisions,
                "extension" to JsonObject(mapOf("nested" to JsonArray(listOf(collisions)))),
                "rounds" to JsonArray(
                    listOf(
                        JsonObject(
                            round + collisions + mapOf(
                                "providerTimingObservations" to JsonArray(listOf(JsonObject(round.getValue("providerTimingObservations").jsonArray.single().jsonObject + collisions + ("extension" to collisions))))
                            )
                        )
                    )
                ),
                "fixtureCallReceipts" to JsonArray(listOf(JsonObject(base.getValue("fixtureCallReceipts").jsonArray.single().jsonObject + collisions + ("extension" to collisions))))
            )
        )
        val owner = JsonObject(collisions + mapOf("id" to JsonPrimitive("probe"), "sample" to measured))
        val root = buildJsonObject {
            put("extension", collisions)
            put(
                "runs",
                JsonArray(
                    listOf(
                        JsonObject(
                            collisions + mapOf(
                                "id" to JsonPrimitive("run"),
                                "samples" to JsonArray(listOf(measured)),
                                "readiness" to JsonObject(collisions + mapOf("probes" to JsonArray(listOf(owner)), "checks" to JsonArray(listOf(owner))))
                            )
                        )
                    )
                )
            )
            put("attempts", JsonArray(listOf(JsonObject(owner + ("id" to JsonPrimitive("attempt"))))))
        }
        val normalized = normalize(root).first
        assertEquals(JsonNull, normalized.getValue("attempts").jsonArray.single().jsonObject["sample"])
        val restored = benchmarkDeduplicateBackupRecords(restoreBenchmarkNormalizedExport(normalized))
        assertEquals(root, JsonObject(restored - "format" - "normalization"))
    }

    @Test fun v2AndEarlierV3ImportPreserveNestedProviderMetadataAndUnknownSampleFields() {
        val sample = JsonObject(sample("legacy") + mapOf("adapterRequestSettings" to collisionFields(), "benchmarkSampleRef" to JsonPrimitive("sample-domain-field"), "benchmarkReceiptId" to JsonPrimitive("sample-domain-receipt")))
        val root = buildJsonObject {
            put("format", "gptmobile.benchmarks.v2")
            put(
                "runs",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "legacy")
                            put("samples", JsonArray(listOf(sample)))
                        }
                    )
                )
            )
        }
        assertEquals(root, benchmarkDeduplicateBackupRecords(restoreBenchmarkNormalizedExport(root)))
        val encoded = normalize(root).first
        val legacyV3 = JsonObject(encoded + ("normalization" to JsonObject(encoded.getValue("normalization").jsonObject + ("policy" to JsonPrimitive("benchmark-canonical-records-v1")))))
        assertEquals(JsonObject(root - "format"), JsonObject(benchmarkDeduplicateBackupRecords(restoreBenchmarkNormalizedExport(legacyV3)) - "format" - "normalization"))
    }

    @Test fun unknownFieldsParticipateInExactEqualityAndCannotDefineReferenceTargets() {
        val first = JsonObject(sample("same") + ("benchmarkSampleRef" to JsonPrimitive("original-a")))
        val second = JsonObject(first + ("benchmarkSampleRef" to JsonPrimitive("original-b")))
        val root = buildJsonObject {
            put(
                "runs",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "run")
                            put("samples", JsonArray(listOf(first)))
                        }
                    )
                )
            )
            put(
                "attempts",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "attempt")
                            put("sample", second)
                        }
                    )
                )
            )
        }
        val normalized = normalize(root).first
        assertFalse(normalized.getValue("attempts").jsonArray.single().jsonObject.containsKey("benchmarkSampleRef"))
        assertEquals(root, JsonObject(restoreBenchmarkNormalizedExport(normalized) - "format" - "normalization"))

        val forged = buildJsonObject {
            put("format", "gptmobile.benchmarks.v3")
            put(
                "runs",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "run")
                            put("extension", collisionFields())
                        }
                    )
                )
            )
            put(
                "attempts",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "attempt")
                            put("sample", JsonNull)
                            put("benchmarkSampleRef", "sample:provider-owned")
                        }
                    )
                )
            )
        }
        assertTrue(runCatching { restoreBenchmarkNormalizedExport(forged) }.isFailure)
    }
}
