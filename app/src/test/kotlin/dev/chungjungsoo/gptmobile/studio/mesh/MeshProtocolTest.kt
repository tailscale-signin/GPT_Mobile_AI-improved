package dev.chungjungsoo.gptmobile.studio.mesh

import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPolicy
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshChoice
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.matches
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.tests
import dev.chungjungsoo.gptmobile.studio.StudioHttpFailure
import dev.chungjungsoo.gptmobile.studio.StudioRouterPolicy
import io.ktor.utils.io.ByteReadChannel
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeshProtocolTest {
    private fun doc(value: String) = Json.parseToJsonElement(value).jsonObject

    private val global = discoverMesh(
        doc(
            """{"data":[{"id":"tencent/hy-3d-3.6","pricing":{"request":"1.4","image_request":"1.3"},
               "supported_parameters":{"output_format":{"values":["glb"]},"enable_pbr":{},"images":{},
               "face_count":{"min":3000,"max":1500000}}}]}"""
        ),
        "global",
        "pinned",
        "OpenRouter",
        true
    )
    private val local = MeshEngine("pc", "pairing", "Gateway", false, meshOps.keys.toList())
    private val row = MeshRecord(title = "A brass compass", engine = global, operation = "generate")

    @Test
    fun hintsAndCommandsDoNotStealQuestionsOrImageRequests() {
        assertTrue(meshHint("What's a GLB?"))
        assertFalse(meshCommand("What's a GLB?"))
        assertFalse(meshCommand("Create a photo of a 3D printed vase"))
        assertFalse(meshCommand("Make a 3D mesh?"))
        assertFalse(meshCommand("Build a model for forecasting"))
        assertTrue(meshCommand("/3D a guitar"))
        assertTrue(meshCommand("Please create a low-poly lantern"))
        assertTrue(meshCommand("Make a 3D model of this image"))
    }

    @Test
    fun explicitSlashCommandAcceptsWhitespaceButNeverConsumesLongerNamesOrNaturalLanguage() {
        listOf("/3D", "  /3d\nbronze pot", "\t/3D\tlantern", "/3d\r\nnear a lake?", "/3d\u2003boat").forEach {
            assertTrue(explicitMeshCommand(it))
            assertTrue(meshCommand(it))
        }
        listOf("/3dfoo", "/3d-camera", "/3d?", "/3", "Discuss /3d").forEach {
            assertFalse(explicitMeshCommand(it))
            assertFalse(meshCommand(it))
        }
        assertFalse(explicitMeshCommand("Create a 3D prop"))
    }

    @Test
    fun globalTextAndViewsUseSeparateBillingAndMutuallyExclusiveFields() {
        assertEquals("1.4", global.price(0))
        assertEquals("1.3", global.price(4))
        assertEquals(200000, global.maxFaces)
        val policy = doc("""{"allow_fallbacks":false}""")
        val text = row.payload(emptyList(), policy)
        assertEquals(policy, text.obj("provider"))
        assertEquals("glb", text.str("output_format"))
        assertEquals("true", text.str("enable_pbr"))
        assertEquals(row.title, text.str("prompt"))
        assertFalse("image_url" in text)
        val photo = row.copy(refs = 4).payload(listOf("F", "B", "L", "R"))
        assertFalse("prompt" in photo)
        assertEquals("data:image/png;base64,F", photo.str("image_url"))
        assertEquals(listOf("back_view", "left_view", "right_view"), photo.arr("images").map { it.jsonObject.str("role") })
        assertEquals("data:image/png;base64,R", photo.arr("images").last().jsonObject.str("url"))
    }

    private fun router(
        account: OpenRouterProviderRouting? = null,
        profile: OpenRouterProviderRouting? = null,
        noRemoteStorage: Boolean = false
    ) = StudioRouterPolicy(
        OpenRouterPolicy.resolve(account, profile),
        OpenRouterSettings(apiKey = "", noRemoteResponseStorage = noRemoteStorage, routing = account)
    )

    @Test
    fun denyCollectionIsPreservedOnEvery3dPayloadWithoutAddingAnImageOnlyZdrFlag() {
        val deny = OpenRouterProviderRouting(dataCollection = "deny", allowFallbacks = false, only = listOf("approved"))
        val relaxed = OpenRouterProviderRouting(dataCollection = "allow", allowFallbacks = true, zdr = false)
        val expected = doc("""{"data_collection":"deny","only":["approved"],"allow_fallbacks":false}""")
        for (policy in listOf(router(deny, relaxed), router(profile = deny))) {
            assertTrue(policy.noStorage)
            val params = meshCloudRouting("https://openrouter.ai/api/v1/", policy)
            assertEquals(expected, params)
            assertEquals(expected, row.payload(emptyList(), params).obj("provider"))
            assertEquals(expected, row.copy(refs = 1).payload(listOf("image"), params).obj("provider"))
        }
        assertTrue(meshCloudRouting("", router()).isEmpty())
        assertTrue(meshCloudRouting("", router(profile = OpenRouterProviderRouting(zdr = false, dataCollection = "allow"))).isEmpty())
    }

    @Test
    fun explicitAccountAndProfileRestrictionsCannotBeRelaxedOrConfusedWithEachOther() {
        fun blocked(policy: StudioRouterPolicy, url: String = "") =
            assertThrows(MeshCloudBlocked::class.java) { meshCloudRouting(url, policy) }
        val strict = OpenRouterProviderRouting(zdr = true, dataCollection = "deny")
        val other = OpenRouterProviderRouting(zdr = false, dataCollection = "allow")
        for (policy in listOf(router(strict, other), router(other, strict))) {
            val error = blocked(policy)
            assertEquals(setOf(MeshCloudRestriction.ZERO_RETENTION), error.reasons)
            assertTrue(meshError(error).contains("zero data retention"))
        }
        val storage = blocked(router(profile = strict.copy(zdr = null), noRemoteStorage = true))
        assertEquals(setOf(MeshCloudRestriction.REMOTE_STORAGE), storage.reasons)
        assertTrue(meshError(storage).contains("remote response storage"))
        assertFalse(meshError(storage).contains("zero data retention"))
        val regional = blocked(router(), "https://eu.openrouter.ai/api/v1")
        assertEquals(setOf(MeshCloudRestriction.REGION), regional.reasons)
        assertEquals(setOf(MeshCloudRestriction.ROUTING), blocked(router(profile = other.copy(requireParameters = true))).reasons)
        assertEquals(
            setOf(MeshCloudRestriction.ZERO_RETENTION, MeshCloudRestriction.REMOTE_STORAGE),
            blocked(router(strict, other, noRemoteStorage = true)).reasons
        )
    }

    @Test
    fun discoverySkipsBlockedProfilesAndReportsAllReasonsWhenNoneAreAvailable() {
        val attempts = mutableListOf<String>()
        fun discover(vararg keys: String) = runBlocking {
            meshCandidates(keys.toList()) { key ->
                if (key == "cancel") throw CancellationException("cancelled")
                val policy = router(profile = OpenRouterProviderRouting(zdr = key == "zdr"), noRemoteStorage = key == "storage")
                meshCloudRouting("", policy)
                attempts += key
                if (key == "offline") error("provider detail")
                global.copy(uid = key)
            }
        }
        assertEquals(listOf("a", "b"), discover("zdr", "a", "storage", "b").map { it.uid })
        assertEquals(listOf("a", "b"), attempts)
        val reasons = assertThrows(MeshCloudBlocked::class.java) { discover("zdr", "storage") }
        assertEquals(setOf(MeshCloudRestriction.ZERO_RETENTION, MeshCloudRestriction.REMOTE_STORAGE), reasons.reasons)
        for (order in listOf(arrayOf("zdr", "offline"), arrayOf("offline", "zdr"))) {
            val mixed = assertThrows(MeshCloudBlocked::class.java) { discover(*order) }
            assertTrue(mixed.anotherProfileFailed)
            assertFalse(meshError(mixed).contains("provider detail"))
        }
        assertThrows(CancellationException::class.java) { discover("zdr", "cancel", "next") }
        assertFalse("next" in attempts)
    }

    @Test
    fun changedRulesCannotDispatchAStagedRequestUnderThePreviousPolicy() {
        val deny = OpenRouterProviderRouting(dataCollection = "deny")
        val approved = meshCloudRouting("", router(deny))
        confirmMeshRouting(approved, meshCloudRouting("", router(deny, deny.copy(dataCollection = "allow"))))
        for (policy in listOf(router(), router(deny.copy(only = listOf("approved"))))) {
            val changed = assertThrows(MeshCloudBlocked::class.java) {
                confirmMeshRouting(approved, meshCloudRouting("", policy))
            }
            assertEquals(setOf(MeshCloudRestriction.CHANGED), changed.reasons)
            assertTrue("Gateway" in meshError(changed))
        }
        val strict = assertThrows(MeshCloudBlocked::class.java) {
            confirmMeshRouting(approved, meshCloudRouting("", router(deny.copy(zdr = true), deny.copy(zdr = false))))
        }
        assertEquals(setOf(MeshCloudRestriction.ZERO_RETENTION), strict.reasons)
    }

    @Test
    fun forbiddenKeyOffersGatewayOnlyForCloudAndNeverMasqueradesAsZeroRetention() {
        fun discover(vararg profiles: String) = runBlocking {
            meshCandidates(profiles.toList()) { uid ->
                meshModels(true) { path ->
                    assertEquals("/alpha/3d/models", path)
                    if (uid == "denied") throw StudioHttpFailure(403)
                    doc("{}")
                }
                global.copy(uid = uid)
            }
        }
        val denied = assertThrows(MeshCloudBlocked::class.java) { discover("denied") }
        assertEquals(setOf(MeshCloudRestriction.ACCESS), denied.reasons)
        assertTrue("Gateway" in meshError(denied))
        assertFalse("retention" in meshError(denied))
        assertEquals(listOf(global), discover("denied", global.uid))
        val lost = assertThrows(MeshCloudBlocked::class.java) {
            runBlocking { row.uploadBody(folder.root, doc("{}")) { throw StudioHttpFailure(403) } }
        }
        assertEquals(denied.reasons, lost.reasons)
        for ((cloud, code) in listOf(false to 403, true to 401, true to 402, true to 429)) {
            val error = assertThrows(StudioHttpFailure::class.java) {
                runBlocking { meshModels(cloud) { throw StudioHttpFailure(code) } }
            }
            assertEquals(code, error.code)
        }
    }

    @Test
    fun rejectInvalidSubmissionsBeforeTransport() {
        listOf(
            row.copy(title = " "),
            row.copy(title = "x".repeat(1025)),
            row.copy(options = MeshOptions(faces = 2999)),
            row.copy(engine = global.copy(textPrice = "")),
            row.copy(engine = global.copy(multi = false), refs = 2),
            row.copy(engine = local, refs = 2),
            row.copy(engine = global, operation = "render")
        ).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { invalid.payload(List(invalid.refs) { "photo" }) }
        }
    }

    @Test
    fun localCapabilitiesNeverFallThroughToCloud() {
        val pc = discoverMesh(doc("""{"schemaVersion":1,"blender":true,"operations":["render","unknown"],"max_input_bytes":5000}"""), "pc", "device", "PC", false)
        assertEquals(listOf("render"), pc.operations)
        assertEquals(5000, pc.limit)
        assertThrows(IllegalArgumentException::class.java) { row.copy(engine = pc, refs = 1).payload(listOf("png")) }
        assertThrows(IllegalArgumentException::class.java) { safeRemote("../id", true) }
        assertThrows(IllegalArgumentException::class.java) { safeRemote("3d-../x", true) }
        assertThrows(IllegalArgumentException::class.java) { safeRemote("3d-123", false) }
    }

    @Test
    fun inconsistentEngineDiscoveryCannotEnableUnqualifiedUploads() {
        fun gateway(flags: String, schema: Int = 1) = discoverMesh(
            JsonObject(doc("""{"schemaVersion":$schema,"operations":["generate","smoke","render","render"]}""") + doc(flags)),
            "pc",
            "pair",
            "PC",
            false
        )
        assertThrows(IllegalStateException::class.java) { gateway("""{"qualified":true}""", 2) }
        assertEquals(listOf("render"), gateway("""{"blender":true,"qualified":true}""").operations)
        assertEquals(listOf("smoke"), gateway("""{"comfyui":true,"qualified":"true"}""").operations)
        assertEquals(listOf("smoke", "render"), gateway("""{"blender":true,"comfyui":true,"qualified":false}""").operations)
        assertEquals(listOf("generate", "smoke"), gateway("""{"comfyui":true,"qualified":true}""").operations)
    }

    @Test
    fun priceDoesNotOverrideUnavailableInputModality() {
        val current = discoverMesh(
            doc(
                """{"data":[{"id":"$HY_MODEL","pricing":{"request":"1.4","image_request":"1.3"},
                   "input_modalities":[{"type":"text"}],"supported_parameters":{"output_format":{"values":["glb"]},
                   "enable_pbr":{},"images":{},"face_count":{"min":3000,"max":1500000}}}]}"""
            ),
            global.uid,
            global.authority,
            global.name,
            true
        )
        row.confirmCurrentOffer(current)
        assertTrue(current.price(1).isBlank())
        assertThrows(IllegalStateException::class.java) { row.copy(refs = 1).confirmCurrentOffer(current) }
    }

    @Test
    fun everyLocalOperationHasAnArtifactAndOnlySendsItsOwnOptions() {
        assertEquals(meshOps.keys, meshExtensions.keys)
        val opts = MeshOptions(texture = 2048, device = "gpu", frames = 8, samples = 4)
        meshOps.keys.filterNot { it == "smoke" }.forEach { operation ->
            val request = row.copy(engine = local, operation = operation, refs = 1, options = opts).payload(listOf("bytes"))
            assertEquals(row.id, request.str("id"))
            assertEquals(operation, request.str("operation"))
            assertEquals("bytes", request.str("input"))
            assertFalse("prompt" in request)
            val options = request.obj("options")
            when (operation) {
                "generate" -> assertEquals("2048", request.str("texture_size"))
                "turntable" -> assertEquals(doc("""{"size":1024,"device":"gpu","frames":8,"samples":4}"""), options)
                "render" -> assertEquals(doc("""{"size":2048,"device":"gpu","samples":4}"""), options)
                "lod", "remesh" -> assertEquals(doc("""{"targetTriangles":20000}"""), options)
                "bake" -> assertEquals(doc("""{"size":2048}"""), options)
                else -> assertTrue(options.isEmpty())
            }
        }
    }

    @Test
    fun gpuQualificationNeverSendsTheUserInput() {
        val caps = discoverMesh(doc("""{"schemaVersion":1,"comfyui":true,"blender":true,"operations":["smoke","render"],"models":[{"id":"trellis.2-int8","message":"Test GPU"}]}"""), "pc", "pair", "Gateway", false)
        assertEquals("Test GPU", caps.setup)
        val sample = row.copy(engine = caps, operation = "smoke")
        assertEquals(setOf("id", "operation"), sample.payload(emptyList()).keys)
        assertThrows(IllegalArgumentException::class.java) { sample.copy(refs = 1).payload(listOf("user input")) }
        assertThrows(IllegalArgumentException::class.java) { row.copy(engine = caps, refs = 1).payload(listOf("user input")) }
        assertThrows(IllegalArgumentException::class.java) { sample.copy(engine = global).payload(emptyList()) }
    }

    @Test
    fun onlyThePersistedJobCanAdvanceAndCompletionStillNeedsBytes() {
        val pending = row.copy(remote = "3d-123", phase = "running")
        fun state(status: String) = pending.reconcile(doc("""{"id":"3d-123","status":"$status","progress":120}"""))
        assertThrows(IllegalArgumentException::class.java) { pending.reconcile(doc("""{"id":"3d-wrong","status":"completed"}""")) }
        assertEquals(100, state("running").percent)
        assertTrue(state("in_progress").active)
        assertEquals("downloading", state("completed").phase)
        assertFalse(state("failed").active)
        assertFalse(state("expired").active)
        assertFalse(state("cancelled").active)
        assertTrue(pending.copy(phase = "paused").canResume)
        assertFalse(pending.copy(phase = "paused", remote = "").canResume)
        // Exercise the journal's encoder. A default Json instance can elide a
        // creation timestamp that happens to equal the clock at encode time.
        val store = MeshLibrary(folder.root)
        runBlocking {
            store.load()
            store.insert(pending)
        }
        val encoded = File(store.directory(pending.id), "asset.json").readText()
        assertEquals(pending.created.toString(), doc(encoded)["created"].toString())
        assertEquals(pending, Json.decodeFromString<MeshRecord>(encoded))
    }

    @Test
    fun progressFollowsTheAuthenticatedJobAndItsOperation() {
        val pc = row.copy(engine = local, remote = row.id, phase = "running")
        val progress = pc.reconcile(doc("""{"id":"${row.id}","operation":"generate","status":"running","progress":75,"message":"Baking textures"}"""))
        assertEquals("Baking textures", progress.status)
        assertEquals(75, progress.percent)
        assertThrows(IllegalArgumentException::class.java) {
            pc.reconcile(doc("""{"id":"${row.id}","operation":"render","status":"completed"}"""))
        }
        val cloud = row.copy(remote = "3d-123", phase = "running")
        assertEquals("Queued at provider", cloud.reconcile(doc("""{"id":"3d-123","status":"queued","status_detail":"queued_at_provider"}""")).status)
        assertThrows(IllegalArgumentException::class.java) {
            cloud.reconcile(doc("""{"id":"3d-123","model":"other","status":"completed"}"""))
        }
    }

    @Test
    fun rejectedSubmissionNeverResumesAGhostJobOrRepeatsAPaidRequest() {
        val pc = row.copy(engine = local, remote = row.id, phase = "sending")
        for (code in listOf(400, 401, 403, 409, 413, 422, 429)) {
            val rejected = pc.afterFailure(code, false, 0, "Rejected")
            assertFalse(rejected.active)
            assertFalse(rejected.canResume)
            assertEquals("", rejected.remote)
        }
        val unknown = pc.afterFailure(null, true, 0, "Offline")
        assertTrue(unknown.active)
        assertEquals(row.id, unknown.remote)
        assertEquals("sending", unknown.phase)
        val polling = pc.copy(phase = "running")
        assertTrue(polling.afterFailure(503, false, 0, "Unreachable").active)
        assertTrue(polling.afterFailure(503, false, 5, "Unreachable").canResume)
        assertFalse(polling.afterFailure(404, false, 0, "Gone").canResume)
        assertTrue(row.afterFailure(null, true, 0, "Offline").active)
        for (code in listOf(null, 408, 500)) {
            val uncertain = row.copy(phase = "sending").afterFailure(code, code == null, 0, "Problem")
            assertFalse(uncertain.active)
            assertTrue(uncertain.status.contains("uncertain"))
        }
    }

    @Test
    fun localReceiptsShowActualDeviceAndReducedExportLimitations() {
        val receipt = meshReceipt("turntable", doc("""{"device":"CPU","deviceName":"Threadripper","renderer":"Cycles","requestedDevice":"auto","fallbackReason":"GPU unavailable","samples":16,"frames":24,"size":1024}"""))
        listOf("CPU", "Threadripper", "Cycles", "GPU unavailable", "16 samples", "24 frames", "1024 px").forEach { assertTrue(it in receipt) }
        assertTrue("Geometry only" in meshReceipt("usdz", doc("""{"geometryOnly":true}""")))
        assertFalse("null" in meshReceipt("render", doc("""{"fallbackReason":null}""")))
    }

    @Test
    fun staleDiscoveryCannotAuthorizeSendingToADifferentOrMoreExpensiveEngine() {
        row.confirmCurrentOffer(global.copy(textPrice = "1.40"))
        assertThrows(IllegalStateException::class.java) { row.confirmCurrentOffer(global.copy(textPrice = "1.5")) }
        assertThrows(IllegalStateException::class.java) { row.confirmCurrentOffer(global.copy(uid = "another")) }
        assertThrows(IllegalStateException::class.java) { row.copy(refs = 4).confirmCurrentOffer(global.copy(multi = false)) }
        assertThrows(IllegalStateException::class.java) { row.copy(refs = 1).confirmCurrentOffer(global.copy(imagePrice = "1.8")) }
        val pc = row.copy(engine = local, refs = 1)
        pc.confirmCurrentOffer(local)
        assertThrows(IllegalStateException::class.java) { pc.confirmCurrentOffer(local.copy(operations = listOf("smoke"))) }
    }

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun toolUploadsRequireTheActualSourceAndDestinationChatsBeforeDispatch() {
        val source = MeshRecord(title = "Source", phase = "done", file = "model.glb", roomId = 2, roomCreated = 20)
        val tool = row.copy(roomId = 1, roomCreated = 10, engine = local, operation = "render", parent = source.id, refs = 1)
        val rooms = mapOf(1 to ChatRoomV2(id = 1, title = "Chat", createdAt = 10), 2 to ChatRoomV2(id = 2, title = "Library", createdAt = 20))
        fun verify(job: MeshRecord = tool, original: MeshRecord? = source, privateMode: Boolean = false, available: Map<Int, ChatRoomV2> = rooms) =
            runBlocking { job.checkMeshAccess(privateMode, listOfNotNull(original)) { available[it] } }

        assertEquals(source, verify())
        assertThrows(IllegalStateException::class.java) { verify(privateMode = true) }
        assertThrows(IllegalStateException::class.java) { verify(original = null) }
        assertThrows(IllegalStateException::class.java) { verify(original = source.copy(phase = "failed")) }
        assertThrows(IllegalStateException::class.java) { verify(original = source.copy(file = "model.png")) }
        assertThrows(IllegalStateException::class.java) { verify(job = tool.copy(roomId = 0)) }
        for ((id, room) in rooms) {
            assertThrows(IllegalStateException::class.java) { verify(available = rooms - id) }
            listOf(
                room.copy(createdAt = 999),
                room.copy(isTemporary = true),
                room.copy(privacyModeLocked = true),
                room.copy(privacyModeEnabled = true)
            ).forEach { changed ->
                assertThrows(IllegalStateException::class.java) { verify(available = rooms + (id to changed)) }
            }
        }
        val accepted = tool.copy(phase = "running", remote = tool.id)
        assertEquals(null, verify(job = accepted, original = null, available = rooms - 2))
        assertThrows(IllegalStateException::class.java) { verify(job = accepted, available = rooms - 1) }
    }

    @Test
    fun queuedToolsRefreshGatewayAndNeverSendWhenRendererOrCapacityWasLost() {
        File(folder.root, "ref-0").writeText("data")
        val renderer = row.copy(engine = local, operation = "render", refs = 1)
        fun upload(job: MeshRecord, enabled: Boolean = true, limit: Int = 4) = runBlocking {
            job.uploadBody(folder.root, doc("{}")) { path ->
                assertEquals("/gateway/3d/models", path)
                doc("""{"schemaVersion":1,"operations":["render","smoke"],"blender":$enabled,"comfyui":true,"max_input_bytes":$limit}""")
            }
        }
        val body = upload(renderer)
        assertEquals("ZGF0YQ==", body.str("input"))
        assertEquals(renderer.id, body.str("id"))
        assertEquals("render", body.str("operation"))
        assertThrows(IllegalStateException::class.java) { upload(renderer, enabled = false) }
        assertThrows(IllegalStateException::class.java) { upload(renderer, limit = 3) }
        assertThrows(IllegalStateException::class.java) { upload(renderer.copy(phase = "running", remote = renderer.id)) }
        assertThrows(IllegalStateException::class.java) { upload(renderer.copy(remote = renderer.id)) }
        val smoke = upload(renderer.copy(operation = "smoke", refs = 0))
        assertEquals(setOf("operation", "id"), smoke.keys)
        val capabilities = doc(
            """{"schemaVersion":1,"operations":["render","smoke"],"blender":true,"comfyui":true,"supportsIdleModelSwitch":true}"""
        )
        val switched = runBlocking { renderer.copy(operation = "smoke", refs = 0).uploadBody(folder.root, doc("{}")) { capabilities } }
        assertEquals("true", switched.str("unloadIdle"))
        assertEquals(body, runBlocking { renderer.uploadBody(folder.root, doc("{}")) { capabilities } })
    }

    @Test
    fun queuedCloudRequestPreservesRoutingAndWillNotReplayAfterSubmission() {
        val policy = doc("""{"order":["approved"],"allow_fallbacks":false}""")
        var discoveries = 0
        fun upload(job: MeshRecord) = runBlocking {
            job.uploadBody(folder.root, policy) { path ->
                discoveries++
                assertEquals("/alpha/3d/models", path)
                doc(
                    """{"data":[{"id":"$HY_MODEL","pricing":{"request":"1.4"},
                       "supported_parameters":{"output_format":{"values":["glb"]},"enable_pbr":{},
                       "face_count":{"min":3000,"max":1500000}}}]}"""
                )
            }
        }
        val body = upload(row)
        assertEquals(policy, body.obj("provider"))
        assertEquals(row.title, body.str("prompt"))
        for (phase in listOf("sending", "running", "paused", "downloading", "done")) {
            assertThrows(IllegalStateException::class.java) { upload(row.copy(phase = phase)) }
        }
        assertEquals(1, discoveries)
    }

    @Test
    fun gatewayDownloadsRequireAnExactReceiptBeforePublishing() {
        val file = folder.newFile("receiving.glb")
        val receipt = doc("""{"bytes":3,"sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}""")
        fun save(bytes: String) = runBlocking { streamMeshArtifact(ByteReadChannel(bytes.toByteArray()), file, receipt) }
        save("abc")
        assertEquals("abc", file.readText())
        assertThrows(IllegalArgumentException::class.java) { save("abd") }
        assertThrows(IllegalArgumentException::class.java) { save("ab") }
        assertThrows(IllegalArgumentException::class.java) { save("") }
    }

    @Test
    fun queueRejectionCannotReplayUnsentWorkOrRewindAnAcceptedJob() {
        val store = MeshLibrary(folder.root, ephemeral = true)
        val queued = row.copy(engine = null, refs = 1)
        val input = File(store.directory(row.id).also { it.mkdirs() }, "ref-0").apply { writeText("reference") }
        runBlocking {
            store.load()
            store.insert(queued)
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.confirmQueue(queued) { error("queue unavailable") } } }
        assertFalse(store.records.value.single().active)
        assertFalse(input.exists())
        val resuming = runBlocking { store.change(row.id) { queued.copy(phase = "running", remote = "3d-accepted") } }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.confirmQueue(resuming) { error("queue unavailable") } } }
        assertTrue(store.records.value.single().canResume)
        assertEquals("3d-accepted", store.records.value.single().remote)

        runBlocking {
            store.change(row.id) { queued }
            store.confirmQueue(queued) {
                store.change(row.id) { resuming }
                error("acknowledgement lost")
            }
        }
        assertEquals(resuming, store.records.value.single())
    }

    @Test
    fun stoppingOrRecoveringAJobPurgesTemporaryPhotosWithoutDeletingOutput() {
        val library = MeshLibrary(folder.root)
        val dir = library.directory(row.id).also { it.mkdirs() }
        val refs = (0..3).map { File(dir, "ref-$it").apply { writeText("photo") } }
        val result = File(dir, "model.glb").apply { writeText("art") }
        library.purgeInputs(row)
        assertTrue(refs.all(File::exists))
        library.purgeInputs(row.copy(phase = "stopped"))
        assertFalse(refs.any(File::exists))
        assertTrue(result.exists())
    }

    @Test
    fun restartKeepsQueuedInputsOnlyWhenCompleteAndRecoversMissingOutputById() {
        val store = MeshLibrary(folder.root)
        val dir = store.directory(row.id).also { it.mkdirs() }
        val first = File(dir, "ref-0").apply { writeText("front") }
        assertEquals("queued", store.recover(row.copy(refs = 1)).phase)
        assertTrue(first.isFile)
        assertEquals("failed", store.recover(row.copy(refs = 2)).phase)
        assertFalse(first.exists())
        val saved = row.copy(phase = "done", remote = "3d-123", file = "model.glb")
        val missing = store.recover(saved)
        assertTrue(missing.canResume)
        assertEquals(saved.remote, missing.remote)
        assertEquals("", missing.file)
        assertFalse(store.recover(saved.copy(engine = null, remote = "")).canResume)
        store.artifact(saved).writeText("art")
        assertEquals(saved, store.recover(saved))
    }

    private fun archive(count: Int = 8, alternate: String? = null, side: Int = 512): File {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            repeat(count) { index ->
                val pixels = ByteBuffer.allocate(64).apply {
                    putLong(-8552249625308161526L)
                    putInt(13)
                    putInt(0x49484452)
                    putInt(side)
                    putInt(side)
                    putInt(index)
                }.array()
                val name = if (index == 0 && alternate != null) alternate else "frame-" + index.toString().padStart(3, '0') + ".png"
                zip.putNextEntry(
                    ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = pixels.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(pixels) }.value
                    }
                )
                zip.write(pixels)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun turntableAcceptsOnlyNumberedFramesWithExpectedHeadersAndBoundedMemory() {
        val frames = MeshFrames(archive(), 8, 512)
        frames.validate()
        assertEquals(7, ByteBuffer.wrap(frames.read(7)).getInt(24))
        assertEquals(4, MeshFrames(archive(), 48, 1024).sample)
        assertThrows(IllegalArgumentException::class.java) { frames.read(8) }
        for (bad in listOf(archive(7), archive(9), archive(alternate = "../other.png"), archive(side = 2048))) {
            assertThrows(IllegalArgumentException::class.java) { MeshFrames(bad, 8, 512).validate() }
        }
    }

    @Test
    fun nestedGatewaySelectionBindsTestsPayloadsAndReceipts() {
        val caps = doc(
            """{"schemaVersion":1,"comfyui":true,"qualified":true,"operations":["generate","smoke"],
                "models":[{"id":"a\\TRELLIS.2\\FP8 [new].safetensors","ready":true},
                {"id":"b/TRELLIS.2/FP8 [new].safetensors","ready":false}]}"""
        )
        val (first, second) = discoverLocalMeshes(caps, "pc", "authority", "Gateway")
        assertEquals("a/TRELLIS.2/FP8 [new]", first.modelName)
        assertEquals("b/TRELLIS.2/FP8 [new]", second.modelName)
        assertFalse(validLocalMeshModelId("""..\trellis_2.safetensors"""))
        assertFalse(validLocalMeshModelId("""C:\TRELLIS.2\weights.safetensors"""))
        val sample = MeshRecord(title = "Test", operation = "smoke", engine = first)
        assertTrue(sample.tests(first))
        assertFalse(sample.tests(second))
        assertFalse(sample.tests(first.copy(authority = "different")))
        assertTrue(MeshChoice("pc").matches(first.copy(modelId = DEFAULT_LOCAL_MESH_MODEL)))
        assertFalse(MeshChoice("pc").matches(second))
        assertEquals(first.modelId, sample.payload(emptyList()).str("model"))
        assertEquals(first.modelId, row.copy(engine = first, refs = 1).payload(listOf("photo")).str("model"))
        assertThrows(IllegalArgumentException::class.java) {
            sample.copy(remote = sample.id).reconcile(
                doc("""{"id":"${sample.id}","operation":"smoke","model":"${second.modelId}","status":"completed"}""")
            )
        }
        assertThrows(IllegalStateException::class.java) {
            discoverMesh(caps, "pc", "authority", "Gateway", false, "removed/trellis2.safetensors")
        }
    }

    @Test
    fun gatewayModelsAreIndividuallySelectable() {
        val doc = Json.parseToJsonElement("""{"schemaVersion":1,"comfyui":true,"qualified":true,"operations":["generate","smoke"],"models":[{"id":"trellis_2_a.safetensors","ready":true},{"id":"trellis_2_b.safetensors","ready":false}]}""").jsonObject
        val models = discoverLocalMeshes(doc, "pc", "authority", "Gateway")
        assertEquals(2, models.size)
        assertTrue("generate" in models[0].operations)
        assertFalse("generate" in models[1].operations)
        assertEquals("trellis_2_b.safetensors", discoverMesh(doc, "pc", "authority", "Gateway", false, models[1].modelId).modelId)
        assertFalse(validLocalMeshModelId("../trellis_2.safetensors"))
        assertFalse(validLocalMeshModelId("other.safetensors"))
    }
}
