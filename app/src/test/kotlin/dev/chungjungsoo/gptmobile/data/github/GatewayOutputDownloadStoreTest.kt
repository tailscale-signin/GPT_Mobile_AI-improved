package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayOutputDownloadStoreTest {
    private val vault = MemoryVault()
    private val body = ByteArray(140_000) { (it % 251).toByte() }

    @Test fun restartRehashesTheRetainedPrefixAndFetchesOnlyMissingPages() = runBlocking {
        val download = download()
        val calls = mutableListOf<Int>()
        var opened = false
        assertTrue(
            runCatching {
                GatewayOutputDownloadStore(vault).export(download, {}, { part, offset ->
                    calls += offset
                    if (offset > 0) throw IOException("connection lost")
                    page(part, offset)
                }, {
                    opened = true
                    ByteArrayOutputStream()
                })
            }.isFailure
        )
        assertFalse(opened)
        assertEquals(65536, GatewayOutputDownloadStore(vault).status(download)?.bytes)
        calls.clear()
        val saved = ByteArrayOutputStream()
        GatewayOutputDownloadStore(vault).export(download, {}, { part, offset ->
            calls += offset
            page(part, offset)
        }, { saved })
        assertEquals(listOf(65536, 131072), calls)
        assertArrayEquals(body, saved.toByteArray())
        assertTrue(vault.values.isEmpty())
        assertTrue(vault.largestWrite <= 65536)
    }

    @Test fun providerWriteFailureRetainsVerifiedPagesForARequestFreeRetry() = runBlocking {
        val download = download()
        val store = GatewayOutputDownloadStore(vault)
        assertTrue(
            runCatching {
                store.export(download, {}, ::page, {
                    object : OutputStream() {
                        override fun write(value: Int) = throw IOException("document provider failed")
                    }
                })
            }.isFailure
        )
        assertTrue(store.status(download)?.verified == true)
        val saved = ByteArrayOutputStream()
        GatewayOutputDownloadStore(vault).export(download, {}, { _, _ -> error("A verified download must not fetch again") }, { saved })
        assertArrayEquals(body, saved.toByteArray())
        assertNull(store.status(download))
    }

    @Test fun destinationOpenAndCloseFailuresBothRetainTheVerifiedDownload() = runBlocking {
        for (failOpen in listOf(true, false)) {
            val download = download(request = "request-$failOpen")
            val store = GatewayOutputDownloadStore(vault)
            assertTrue(
                runCatching {
                    store.export(download, {}, ::page, {
                        if (failOpen) throw IOException("cannot open")
                        object : ByteArrayOutputStream() {
                            override fun close() = throw IOException("provider did not commit")
                        }
                    })
                }.isFailure
            )
            assertTrue(store.status(download)?.verified == true)
            store.discard(download)
        }
        assertTrue(vault.values.isEmpty())
    }

    @Test fun corruptRetainedPrefixFailsBeforeMoreNetworkOrDestinationWrites() = runBlocking {
        val download = download()
        interruptAfterFirstPage(download)
        vault.values.getValue("${download.key}-page-0")[1] = 0
        var fetched = false
        var opened = false
        assertTrue(
            runCatching {
                GatewayOutputDownloadStore(vault).export(download, {}, { part, offset ->
                    fetched = true
                    page(part, offset)
                }, {
                    opened = true
                    ByteArrayOutputStream()
                })
            }.isFailure
        )
        assertFalse(fetched)
        assertFalse(opened)
        GatewayOutputDownloadStore(vault).discard(download)
        assertTrue(vault.values.isEmpty())
    }

    @Test fun aReceiptFromAnotherAccountOrManifestCannotResumeThisOutput() = runBlocking {
        val original = download()
        interruptAfterFirstPage(original)
        val different = original.copy(principalId = "another-owner")
        vault.values["${different.key}-receipt"] = vault.values.getValue("${original.key}-receipt").copyOf()
        val store = GatewayOutputDownloadStore(vault)
        assertTrue(store.status(different)?.damaged == true)
        assertTrue(runCatching { store.export(different, {}, { _, _ -> error("foreign receipt cannot fetch") }, { error("foreign receipt cannot export") }) }.isFailure)
        assertEquals(65536, store.status(original)?.bytes)
        assertTrue(original.key != original.copy(output = JsonObject(original.output + ("sha256" to JsonPrimitive("f".repeat(64))))).key)
        assertTrue(original.key != original.copy(chatId = 80).key)
        assertTrue(original.key != original.copy(endpoint = "https://other.example/v1").key)
    }

    @Test fun anUncommittedTailIsDiscardedAndFetchedAgainAfterRestart() = runBlocking {
        val download = download()
        var receipts = 0
        vault.beforePut = { reference ->
            if (reference.endsWith("-receipt") && ++receipts == 2) throw IOException("process lost before progress commit")
        }
        assertTrue(runCatching { GatewayOutputDownloadStore(vault).export(download, {}, ::page, { error("Incomplete output") }) }.isFailure)
        assertTrue(vault.values.containsKey("${download.key}-page-0"))
        vault.beforePut = null
        val offsets = mutableListOf<Int>()
        val saved = ByteArrayOutputStream()
        GatewayOutputDownloadStore(vault).export(download, {}, { part, offset ->
            offsets += offset
            page(part, offset)
        }, { saved })
        assertEquals(listOf(0, 65536, 131072), offsets)
        assertArrayEquals(body, saved.toByteArray())
    }

    @Test fun badPageAndWholeOutputDigestsNeverOpenTheDestination() = runBlocking {
        val normal = download()
        val changed = normal.copy(output = JsonObject(normal.output + ("sha256" to JsonPrimitive("f".repeat(64)))))
        for (download in listOf(normal, changed)) {
            var opened = false
            assertTrue(
                runCatching {
                    GatewayOutputDownloadStore(vault).export(download, {}, { part, offset ->
                        val page = page(part, offset)
                        if (download == normal) JsonObject(page + ("page_sha256" to JsonPrimitive("f".repeat(64)))) else page
                    }, {
                        opened = true
                        ByteArrayOutputStream()
                    })
                }.isFailure
            )
            assertFalse(opened)
            GatewayOutputDownloadStore(vault).discard(download)
        }
    }

    @Test fun deletingAConversationFencesItsInFlightPageAndPreservesOtherChats() = runBlocking {
        val download = download()
        val other = download(chat = 80)
        interruptAfterFirstPage(other)
        val store = GatewayOutputDownloadStore(vault)
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val transfer = async {
            runCatching {
                store.export(download, {}, { part, offset ->
                    entered.complete(Unit)
                    released.await()
                    page(part, offset)
                }, { error("Deleted chat cannot export") })
            }
        }
        entered.await()
        store.deleteChat(download.chatId)
        released.complete(Unit)
        assertTrue(transfer.await().isFailure)
        assertFalse(vault.values.keys.any { it.startsWith("gateway-download-8-") })
        assertEquals(65536, store.status(other)?.bytes)
    }

    @Test fun discardFencesLatePagesAndASecondActiveTransferCannotReplaceTheLease() = runBlocking {
        val download = download()
        val store = GatewayOutputDownloadStore(vault)
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val transfer = async {
            runCatching {
                store.export(download, {}, { part, offset ->
                    entered.complete(Unit)
                    released.await()
                    page(part, offset)
                }, { error("Discarded transfer") })
            }
        }
        entered.await()
        assertTrue(runCatching { store.export(download, {}, ::page, { error("Duplicate transfer") }) }.isFailure)
        store.discard(download)
        released.complete(Unit)
        assertTrue(transfer.await().isFailure)
        assertTrue(vault.values.isEmpty())
        val saved = ByteArrayOutputStream()
        store.export(download, {}, ::page, { saved })
        assertArrayEquals(body, saved.toByteArray())
    }

    @Test fun reconciliationRecoversInterruptedCleanupUsingOnlyExactStagingOwners() = runBlocking {
        val retained = listOf(
            download(chat = 8, request = "missing"),
            download(chat = 80, request = "eligible"),
            download(chat = 81, request = "deleted"),
            download(chat = 82, request = "temporary"),
            download(chat = 83, request = "private")
        )
        retained.forEach { interruptAfterFirstPage(it) }
        val unrelated = listOf("gateway-download-8-api-key", "${retained.first().key}-page-9999", "${retained.first().key}-other")
        unrelated.forEach { vault.values[it] = "unrelated".encodeToByteArray() }
        val checked = mutableListOf<Int>()
        val recovered = GatewayOutputDownloadStore(vault)
        recovered.reconcileOwners { chat ->
            checked += chat
            chat == 80
        }
        assertEquals(setOf(8, 80, 81, 82, 83), checked.toSet())
        retained.filter { it.chatId != 80 }.forEach { assertNull(recovered.status(it)) }
        assertEquals(65536, recovered.status(retained.single { it.chatId == 80 })?.bytes)
        unrelated.forEach { assertArrayEquals("unrelated".encodeToByteArray(), vault.values[it]) }
    }

    @Test fun cancelledOrFailedOwnerReadsAreNotTreatedAsRetentionDenial() = runBlocking {
        val download = download()
        interruptAfterFirstPage(download)
        val before = vault.values.keys.toSet()
        val recovered = GatewayOutputDownloadStore(vault)
        for (failure in listOf(CancellationException("cancelled owner read"), IOException("owner unavailable"))) {
            val observed = runCatching { recovered.reconcileOwners { throw failure } }.exceptionOrNull()
            assertTrue(observed === failure)
            assertEquals(before, vault.values.keys.toSet())
            assertEquals(65536, recovered.status(download)?.bytes)
        }
    }

    @Test fun ownerRecoveryBoundsCanonicalReadsAndRotatesThroughUnexpectedExtraOwners() = runBlocking {
        // Even an older or interrupted import cannot turn a status read into an unlimited owner scan.
        for (chat in 1..10) vault.values["gateway-download-$chat-${chat.toString(16).padStart(64, '0')}-receipt"] = byteArrayOf(0)
        val recovered = GatewayOutputDownloadStore(vault)
        val first = mutableListOf<Int>()
        val second = mutableListOf<Int>()
        recovered.reconcileOwners {
            first += it
            true
        }
        recovered.reconcileOwners {
            second += it
            true
        }
        assertEquals(8, first.size)
        assertEquals(8, second.size)
        assertEquals((1..10).toSet(), (first + second).toSet())
        assertEquals(10, vault.values.size)
    }

    @Test fun aTemporaryOrDeletedOwnerCannotCreateEvenAProgressReceipt() = runBlocking {
        assertTrue(
            runCatching {
                GatewayOutputDownloadStore(vault).export(download(), { error("Owner cannot retain data") }, { _, _ -> error("No request") }, { error("No export") })
            }.isFailure
        )
        assertTrue(vault.values.isEmpty())
    }

    @Test fun cancellationRetainsCommittedProgressAndReleasesTheTransferLease() = runBlocking {
        val download = download()
        val store = GatewayOutputDownloadStore(vault)
        val waiting = CompletableDeferred<Unit>()
        val transfer = launch {
            store.export(download, {}, { part, offset ->
                if (offset > 0) {
                    waiting.complete(Unit)
                    CompletableDeferred<Unit>().await()
                }
                page(part, offset)
            }, { error("Incomplete output") })
        }
        waiting.await()
        transfer.cancelAndJoin()
        assertEquals(65536, store.status(download)?.bytes)
        val saved = ByteArrayOutputStream()
        store.export(download, {}, ::page, { saved })
        assertArrayEquals(body, saved.toByteArray())
    }

    @Test fun authorityChangesDuringFetchAreRejectedBeforeThePageIsRetained() = runBlocking {
        val download = download()
        var allowed = true
        val store = GatewayOutputDownloadStore(vault)
        assertTrue(
            runCatching {
                store.export(download, { check(allowed) }, { part, offset ->
                    allowed = false
                    page(part, offset)
                }, { error("Changed authority") })
            }.isFailure
        )
        assertEquals(0, store.status(download)?.bytes)
        assertFalse(vault.values.keys.any { it.contains("-page-") })
        store.deleteChat(download.chatId)
        assertTrue(vault.values.isEmpty())
    }

    @Test fun revocationDuringTheFinalVaultReadPreventsThePageFromReachingTheDestination() = runBlocking {
        val download = download()
        val store = GatewayOutputDownloadStore(vault)
        var allowed = true
        var opened = false
        val destination = ByteArrayOutputStream()
        vault.beforeRead = { reference ->
            if (opened && reference == "${download.key}-page-0") {
                yield()
                allowed = false
            }
        }
        assertTrue(
            runCatching {
                store.export(download, { check(allowed) }, ::page, {
                    opened = true
                    destination
                })
            }.isFailure
        )
        assertEquals(0, destination.size())
        assertTrue(store.status(download)?.verified == true)
        store.deleteChat(download.chatId)
        assertTrue(vault.values.isEmpty())
    }

    @Test fun multipartResumeVerifiesEachPartAndTheCombinedOutput() = runBlocking {
        val parts = listOf(body.copyOfRange(0, 123), body.copyOfRange(123, body.size))
        val download = download(parts = parts)
        val store = GatewayOutputDownloadStore(vault)
        assertTrue(
            runCatching {
                store.export(download, {}, { part, offset ->
                    if (part == download.parts[1]) throw IOException("interrupted between parts")
                    page(part, offset, parts[download.parts.indexOf(part)])
                }, { error("Incomplete output") })
            }.isFailure
        )
        val calls = mutableListOf<Pair<Int, Int>>()
        val saved = ByteArrayOutputStream()
        GatewayOutputDownloadStore(vault).export(download, {}, { part, offset ->
            val index = download.parts.indexOf(part)
            calls += index to offset
            page(part, offset, parts[index])
        }, { saved })
        assertTrue(calls.all { it.first == 1 })
        assertArrayEquals(body, saved.toByteArray())
    }

    @Test fun retainedDownloadCountIsBoundedAndDiscardReleasesCapacity() = runBlocking {
        val store = GatewayOutputDownloadStore(vault)
        for (index in 0 until 8) {
            assertTrue(runCatching { store.export(download(request = "request-$index"), {}, { _, _ -> throw IOException("offline") }, { error("No destination") }) }.isFailure)
        }
        var fetched = false
        val ninth = download(request = "request-8")
        assertTrue(
            runCatching {
                store.export(ninth, {}, { _, _ ->
                    fetched = true
                    error("offline")
                }, { error("No destination") })
            }.isFailure
        )
        assertFalse(fetched)
        assertNull(store.status(ninth))
        store.discard(download(request = "request-0"))
        val saved = ByteArrayOutputStream()
        store.export(ninth, {}, ::page, { saved })
        assertArrayEquals(body, saved.toByteArray())
    }

    @Test fun declaredByteReservationsPreventSeveralLargeIncompleteDownloadsFromExceedingTheBudget() = runBlocking {
        val base = download()
        val huge = base.copy(
            output = JsonObject(
                base.output + mapOf(
                    "bytes" to JsonPrimitive(192 * 1024 * 1024),
                    "parts" to JsonArray(
                        (0 until 12).map { index ->
                            JsonObject(
                                base.parts.single() + mapOf(
                                    "result_ref" to JsonPrimitive("artifact_" + (index + 1).toString(16).padStart(40, '0')),
                                    "byte_length" to JsonPrimitive(16 * 1024 * 1024)
                                )
                            )
                        }
                    )
                )
            )
        )
        val store = GatewayOutputDownloadStore(vault)
        for (index in 0 until 2) {
            assertTrue(runCatching { store.export(huge.copy(requestId = "large-$index"), {}, { _, _ -> throw IOException("offline") }, { error("No export") }) }.isFailure)
        }
        val third = huge.copy(requestId = "large-2")
        var fetched = false
        assertTrue(
            runCatching {
                store.export(third, {}, { _, _ ->
                    fetched = true
                    error("Storage is already reserved")
                }, { error("No export") })
            }.isFailure
        )
        assertFalse(fetched)
        assertNull(store.status(third))
    }

    private suspend fun interruptAfterFirstPage(download: GatewayOutputDownload) {
        assertTrue(
            runCatching {
                GatewayOutputDownloadStore(vault).export(download, {}, { part, offset ->
                    if (offset > 0) throw IOException("offline")
                    page(part, offset)
                }, { error("Incomplete output") })
            }.isFailure
        )
    }

    private fun download(chat: Int = 8, request: String = "request", parts: List<ByteArray> = listOf(body)): GatewayOutputDownload {
        val job = "eng_" + "a".repeat(32)
        val full = MessageDigest.getInstance("SHA-256")
        parts.forEach { full.update(it) }
        val output = buildJsonObject {
            put("path", "result.bin")
            put("state", "RETAINED")
            put("bytes", parts.sumOf { it.size })
            put("sha256", full.digest().joinToString("") { "%02x".format(it) })
            put(
                "parts",
                JsonArray(
                    parts.mapIndexed { index, bytes ->
                        buildJsonObject {
                            put("result_ref", "artifact_" + (index + 1).toString(16).padStart(40, '0'))
                            put("job_id", job)
                            put("byte_length", bytes.size)
                            put("sha256", GatewayOutputDownload.sha256(bytes))
                        }
                    }
                )
            )
        }
        return GatewayOutputDownload(chat, request, "profile", "https://gateway.example/v1", "gateway", "owner", job, output)
    }

    private fun page(part: JsonObject, offset: Int): JsonObject = page(part, offset, body)

    private fun page(part: JsonObject, offset: Int, source: ByteArray): JsonObject {
        val bytes = source.copyOfRange(offset, minOf(source.size, offset + 65536))
        return buildJsonObject {
            put("reference", part)
            put("offset", offset)
            put("next_offset", offset + bytes.size)
            put("content_base64", Base64.getEncoder().encodeToString(bytes))
            put("page_sha256", GatewayOutputDownload.sha256(bytes))
        }
    }

    private class MemoryVault : SecretVault {
        val values = linkedMapOf<String, ByteArray>()
        var beforePut: ((String) -> Unit)? = null
        var beforeRead: (suspend (String) -> Unit)? = null
        var largestWrite = 0
        override suspend fun put(secretRef: String, secret: ByteArray) {
            check(secret.size <= 65536)
            largestWrite = maxOf(largestWrite, secret.size)
            beforePut?.invoke(secretRef)
            values[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String): ByteArray? {
            beforeRead?.invoke(secretRef)
            return values[secretRef]?.copyOf()
        }
        override suspend fun delete(secretRef: String) {
            values.remove(secretRef)?.fill(0)
        }
        override suspend fun references(): Set<String> = values.keys.toSet()
    }
}
