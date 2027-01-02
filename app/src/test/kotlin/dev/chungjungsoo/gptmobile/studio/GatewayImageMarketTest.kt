package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayImageMarketTest {
    private val installed = GatewayImageOffer(
        "flux-small", "FLUX small", "Fast", "Varies with resolution", "Apache-2.0", "installed", "", "",
        family = "flux2", verified = true, modelIds = listOf("flux2/model.safetensors"), removable = true
    )
    private val available = installed.copy(id = "qwen", name = "Qwen Image", speed = "Quality", state = "available", family = "qwen", modelIds = emptyList())
    private val market = GatewayImageMarket("pc", "Studio PC", "http://pc.local:8090", true, "CUDA", listOf(installed, available))

    private fun parse(catalog: String, hardware: String = "{}") = parseGatewayImageMarket(
        Json.parseToJsonElement("""{"schemaVersion":1,"managed":true,"hardware":$hardware,"catalog":$catalog}""").jsonObject,
        market.profileUid,
        market.profileName,
        market.authority
    )

    @Test fun fluxFilterPrioritizesKleinAndKeepsTheExactGatewayBinding() {
        val pc = parse(
            """[{"id":"older","family":"flux2","state":"available"},
            {"id":"flux3-klein-int8","family":"flux3","name":"FLUX 3 Image Klein INT8","state":"available","downloadGB":20.8},
            {"id":"other","family":"checkpoint","state":"available"}]"""
        )
        val offers = pc.filteredOffers("", GatewayImageFilter.FLUX)
        assertEquals(listOf("flux3-klein-int8", "older"), offers.map { it.id })
        val klein = offers.first()
        assertEquals("About 20.8 GB", klein.downloadLabel)
        assertTrue(klein in pc.filteredOffers("flux3", GatewayImageFilter.EDITING))
        assertTrue(klein.accessHelp.contains("Windows"))
        assertTrue(pc.permits(klein, "install"))
        assertFalse(pc.copy(managed = false).permits(klein, "install"))
        assertFalse(klein.canSelect)
    }

    @Test fun oldGatewayCatalogKeepsBrowsingWithoutInventedSizesOrVerification() {
        val result = parse("""[{"id":"flux-small","name":"FLUX","state":"installed"}]""").offers.single()
        assertEquals("Download size unavailable", result.downloadLabel)
        assertEquals("Installed · files detected", result.stateLabel)
        assertEquals("unverified", result.compatibility)
        assertFalse(result.canSelect)
        assertFalse(result.removable)
        assertTrue(result.canVerify)
        assertNull(result.progress)
    }

    @Test fun aLocalVariantRemainsSelectableWithoutOfferingCatalogVerification() {
        val local = parse(
            """[{"id":"flux-small","state":"installed","verified":false,"verifiable":false,"modelIds":["flux2/imported/model.safetensors"]}]"""
        )
        val offer = local.offers.single()
        assertTrue(offer.canSelect)
        assertFalse(offer.canVerify)
        assertFalse(local.permits(offer, "install"))
    }

    @Test fun progressUsesOnlyValidCurrentFileTotalsAndNeverInventsAPercentage() {
        val known = parse(
            """[{"id":"flux-small","state":"installing","progress":{"downloadedBytes":500000000,"totalBytes":1000000000,"fileIndex":2,"fileCount":3,"phase":"verifying"}}]"""
        ).offers.single().progress!!
        assertEquals(0.5f, known.fraction!!, 0f)
        assertEquals("File 2 of 3 · 0.50 GB of 1.00 GB · Verifying files", known.label)
        val unknown = parse(
            """[{"id":"flux-small","progress":{"downloadedBytes":500000000,"fileIndex":4,"fileCount":3}}]"""
        ).offers.single().progress!!
        assertNull(unknown.fraction)
        assertNull(unknown.fileIndex)
        assertEquals("0.50 GB downloaded", unknown.label)
        val invalid = parse("""[{"id":"flux-small","progress":{"downloadedBytes":10,"totalBytes":1}}]""").offers.single().progress!!
        assertNull(invalid.fraction)
        assertEquals("0.00 GB downloaded", invalid.label)
        assertNull(parse("""[{"id":"flux-small","progress":{"downloadedBytes":-1}}]""").offers.single().progress)
    }

    @Test fun hardwareReportsMeasurementsAndOmitsInvalidOrUnknownValues() {
        val hardware = parse("[]", """{"device":"CUDA","totalVramMiB":16384,"freeVramMiB":12000,"freeGiB":42.5}""").hardware
        assertEquals("CUDA · 16384 MiB VRAM · 12000 MiB free VRAM · 42.5 GiB free storage", hardware)
        assertEquals("CUDA", parse("[]", """{"device":"CUDA","freeVramMiB":-1,"freeGiB":"NaN"}""").hardware)
        assertEquals("16384 MiB VRAM", parse("[]", """{"totalVramMiB":16384,"freeVramMiB":16385,"freeGiB":-1}""").hardware)
    }

    @Test fun malformedAndAmbiguousOffersCannotBecomeActionsOrRendererIds() {
        val result = parse(
            """[{"id":"duplicate"},{"id":"duplicate"},{"id":"../bad"},{"id":"safe","downloadGB":"NaN","modelIds":["flux2/a.safetensors","flux2/a.safetensors","../unsafe","flux2//empty","flux2/../traversal","/absolute"]}]"""
        )
        assertEquals(listOf("safe"), result.offers.map { it.id })
        assertEquals(listOf("flux2/a.safetensors"), result.offers.single().modelIds)
        assertEquals("", result.offers.single().downloadGB)
        assertEquals("About 4.2 GB", parse("""[{"id":"safe","downloadGB":4.2}]""").offers.single().downloadLabel)
        assertTrue(runCatching { parseGatewayImageMarket(Json.parseToJsonElement("""{"schemaVersion":2}""").jsonObject, "pc", "PC", "pc") }.isFailure)
    }

    @Test fun searchCombinesWithEachFilterAndKeepsInstalledUnverifiedModelsVisible() {
        assertEquals(listOf(installed), market.filteredOffers(" FLUX ", GatewayImageFilter.ALL))
        assertEquals(listOf(installed), market.filteredOffers("", GatewayImageFilter.INSTALLED))
        assertEquals(listOf(installed), market.filteredOffers("fast", GatewayImageFilter.FAST))
        assertEquals(listOf(available), market.filteredOffers("qwen", GatewayImageFilter.QUALITY))
        assertEquals(listOf(installed), market.filteredOffers("", GatewayImageFilter.EDITING))
        assertTrue(market.filteredOffers("qwen", GatewayImageFilter.INSTALLED).isEmpty())
        assertEquals(
            listOf(installed.copy(compatibility = "unsupported")),
            market.copy(offers = listOf(installed.copy(compatibility = "unsupported")))
                .filteredOffers("", GatewayImageFilter.INSTALLED)
        )
    }

    @Test fun aFailedReadPreservesOnlyThatGatewaysLastKnownRowsAndDisablesActions() {
        val other = market.copy(profileUid = "other", profileName = "Other PC", authority = "http://other.local:8090")
        val offline = market.copy(authority = "", offers = emptyList(), error = "Gateway unavailable")
        val updated = mergeGatewayImageMarkets(listOf(market, other), listOf(offline, other.copy(offers = emptyList())))
        assertEquals(market.offers, updated.first().offers)
        assertEquals(market.authority, updated.first().authority)
        assertFalse(updated.first().online)
        assertFalse(updated.first().permits(installed, "remove"))
        assertTrue(updated.last().online)
        assertTrue(updated.last().offers.isEmpty())
        assertTrue(mergeGatewayImageMarkets(updated, emptyList()).isEmpty())
        assertEquals(listOf(market), mergeGatewayImageMarkets(updated, listOf(market)))
    }

    @Test fun oneOfflineGatewayCannotStopAnotherGatewaysInstallProgress() {
        val polling = GatewayImagePolling()
        val offline = market.copy(error = "Offline")
        val installing = market.copy(profileUid = "other", offers = listOf(available.copy(state = "installing")))
        repeat(3) { assertTrue(polling.observed(listOf(offline, installing))) }
        assertEquals(setOf(market.profileUid), polling.exhaustedProfiles)
        assertFalse(polling.observed(listOf(offline, installing.copy(offers = listOf(installed)))))
        assertTrue(GatewayImagePolling().exhaustedProfiles.isEmpty())
        assertFalse(polling.observed(listOf(market)))
        assertTrue(polling.exhaustedProfiles.isEmpty())
    }

    @Test fun mutationRulesPreventDuplicateInstallsAndProtectUnverifiedOrImportedFiles() {
        assertTrue(market.permits(available, "install"))
        assertTrue(market.permits(installed, "remove"))
        assertFalse(market.permits(installed, "install"))
        assertFalse(market.permits(available, "remove"))
        val imported = installed.copy(removable = false)
        assertFalse(market.copy(offers = listOf(imported)).permits(imported, "remove"))
        val unverified = installed.copy(verified = false, removable = false)
        val verifyMarket = market.copy(offers = listOf(unverified))
        assertTrue(unverified.canVerify)
        assertTrue(unverified.canSelect)
        assertTrue(verifyMarket.permits(unverified, "install"))
        assertFalse(verifyMarket.copy(managed = false).permits(unverified, "install"))
        assertFalse(verifyMarket.copy(error = "Offline").permits(unverified, "install"))
        assertFalse(market.copy(managed = false).permits(available, "install"))
        assertFalse(market.permits(available, "unknown-action"))
        val installing = available.copy(state = "installing")
        val busy = market.copy(offers = listOf(installed, installing))
        assertFalse(busy.permits(installed, "remove"))
        assertFalse(busy.permits(available, "install"))
        assertTrue(busy.permits(installing, "pause"))
        val pausing = installing.copy(state = "pausing")
        assertFalse(busy.copy(offers = listOf(pausing)).permits(pausing, "pause"))
        listOf("paused", "failed").forEach { state ->
            val retry = available.copy(state = state)
            assertTrue(market.copy(offers = listOf(retry)).permits(retry, "install"))
        }
    }

    @Test fun selectionUsesOnlyFreshExactRenderIdsOnTheSameGatewayConnection() {
        val model = StudioModel(StudioRoute.GATEWAY, "flux2/model.safetensors", "FLUX", market.profileUid, authority = market.authority)
        val models = listOf(
            model,
            model.copy(id = installed.id),
            model.copy(profileUid = "other"),
            model.copy(authority = "http://changed.local:8090"),
            model.copy(route = StudioRoute.OPENROUTER),
            model.copy(unavailableReason = "Unsupported runtime"),
            model
        )
        assertEquals(listOf(model), market.modelsFor(installed, models))
        assertTrue(market.modelsFor(installed.copy(modelIds = listOf(installed.id)), models).isEmpty())
        assertTrue(market.copy(error = "Offline").modelsFor(installed, models).isEmpty())
        listOf("unsupported", "unavailable", "future-unknown-status").forEach { status ->
            val blocked = installed.copy(compatibility = status)
            assertTrue(market.copy(offers = listOf(blocked)).modelsFor(blocked, models).isEmpty())
        }
    }

    @Test fun rendererDiscoveryKeepsRuntimeIncompatibilityVisibleForNormalAndTransformModels() {
        val blocked = gatewayImageModels(
            Json.parseToJsonElement(
                """{"schemaVersion":1,"models":[{"id":"flux2/test.safetensors","family":"flux2","compatibility":"unsupported","compatibilityMessage":"Required loader missing"},{"id":"rembg/test.onnx","family":"rembg","compatibility":"unavailable"}]}"""
            ).jsonObject,
            "pc"
        )
        assertEquals("Required loader missing", blocked.first().unavailableReason)
        assertTrue(blocked.last().unavailableReason.isNotBlank())
        assertEquals(listOf(StudioOperation.REMOVE_BACKGROUND), blocked.last().operations)
        val legacy = gatewayImageModels(Json.parseToJsonElement("""{"schemaVersion":1,"models":[{"id":"checkpoint/test.safetensors","family":"checkpoint"}]}""").jsonObject, "pc")
        assertEquals("", legacy.single().unavailableReason)
    }
}
