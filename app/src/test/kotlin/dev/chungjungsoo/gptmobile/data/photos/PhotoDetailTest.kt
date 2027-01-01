package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.EditorialPhotoReview
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoDetailTest {
    @Test fun largerModesPreserveRealPixelsWithinBoundedDecodeBudgets() {
        val levels = IntelligenceEffort.orderedLevels.map { PhotoDetail.forEffort(it) }
        assertEquals(List(5) { PhotoDetail.STANDARD } + listOf(PhotoDetail.PRO, PhotoDetail.ULTRA), levels)
        assertEquals(listOf(1, 1, 1, 1, 1, 3, 4), levels.map { it.candidates(1) })
        assertEquals(PhotoDetail.STANDARD, PhotoDetail.forEffort(null))
        assertEquals(PhotoDetail.STANDARD, PhotoDetail.forEffort(IntelligenceEffort.ULTRA, conserve = true))
        assertEquals(4, PhotoDetail.STANDARD.sampleSize(1601, 1279))
        assertEquals(2, PhotoDetail.STANDARD.sampleSize(1440, 960))
        assertEquals(1, PhotoDetail.PRO.sampleSize(1440, 960))
        assertEquals(2, PhotoDetail.PRO.sampleSize(1920, 1080))
        assertEquals(1, PhotoDetail.ULTRA.sampleSize(1920, 1080))
        for (detail in PhotoDetail.entries) {
            assertEquals(1, detail.sampleSize(96, 96))
            for (width in 48..8192 step 73) {
                for (height in 48..minOf(8192, 12_000_000 / width) step 101) {
                    val sample = detail.sampleSize(width, height)
                    val w = (width + sample - 1) / sample
                    val h = (height + sample - 1) / sample
                    assertTrue(maxOf(w, h) <= detail.edge && w * h <= detail.pixels)
                }
            }
        }
        assertTrue(PhotoDetail.resolution(1920, 1080) > PhotoDetail.resolution(320, 240))
    }

    @Test fun preciseScalingUsesTheAvailableDetailWithoutUpscalingOrExceedingEitherCap() {
        assertNull(PhotoDetail.THUMBNAIL.targetSize(1920, 1080))
        assertNull(PhotoDetail.STANDARD.targetSize(1920, 1080))
        assertNull(PhotoDetail.PRO.targetSize(640, 480))
        assertNull(PhotoDetail.ULTRA.targetSize(1920, 1080))
        assertEquals(PreviewSize(1536, 864), PhotoDetail.PRO.targetSize(1920, 1080))
        assertEquals(PreviewSize(864, 1536), PhotoDetail.PRO.targetSize(1080, 1920))
        assertEquals(PreviewSize(1460, 1095), PhotoDetail.PRO.targetSize(1600, 1200))
        assertEquals(PreviewSize(1788, 1341), PhotoDetail.ULTRA.targetSize(2048, 1536))
        for (tier in listOf(PhotoDetail.PRO, PhotoDetail.ULTRA)) {
            for (width in 48..8192 step 73) {
                for (height in 48..minOf(8192, 12_000_000 / width) step 101) {
                    val sample = tier.sampleSize(width, height)
                    val fallback = PreviewSize((width + sample - 1) / sample, (height + sample - 1) / sample)
                    val output = tier.targetSize(width, height) ?: fallback
                    assertTrue(output.width in 1..minOf(width, tier.edge))
                    assertTrue(output.height in 1..minOf(height, tier.edge))
                    assertTrue(output.width * output.height <= tier.pixels)
                    assertTrue(kotlin.math.abs(output.width * height - output.height * width) <= maxOf(width, height))
                    assertTrue(output.width >= fallback.width && output.height >= fallback.height)
                }
            }
        }
    }

    @Test fun variantsStayOnTheSameCardAndApprovedHostAndAreNeverPersisted() {
        val host = "https://tse2.mm.bing.net"
        val html = """<a class="iusc" m='{"purl":"https://example.org/lake","murl":"$host/original","turl":"$host/base","t":"Lake"}'>
            <img srcset="$host/base 320w, $host/medium 1280w, $host/large 1920w, https://example.org/x 2000w,
            https://tse3.mm.bing.net/z 2010w, https://user@tse2.mm.bing.net/z 2020w, $host/original 2048w"></a>"""
        val hit = FreePhotoSources.parse(FreePhotoSource.BING, html).single()
        assertEquals(setOf(1280, 1920), hit.previewVariants.keys)
        assertNull(PhotoDetail.STANDARD.preferredPreview(hit))
        assertEquals("$host/medium", PhotoDetail.PRO.preferredPreview(hit)?.thumbnail)
        assertEquals("$host/large", PhotoDetail.ULTRA.preferredPreview(hit)?.thumbnail)
        val saved = Json.encodeToString(hit.copy(previewWidth = 800, previewHeight = 500))
        assertFalse("original" in saved || "medium" in saved || "large" in saved)
        val restored = Json.decodeFromString<PhotoHit>(saved)
        assertEquals(800, restored.previewWidth)
        assertEquals(500, restored.previewHeight)
        assertTrue(restored.previewVariants.isEmpty())
    }

    @Test fun cleanerCandidateWinsBeforeThePreviewLimitAndLargerFileLeadsGallery() = runBlocking {
        val stock = PhotoHit("Lake Louise portrait", "a", "https://www.gettyimages.com/detail/lake", "", "", "", "Archive")
        val small = stock.copy(thumbnail = "b", page = "https://example.org/small")
        val large = stock.copy(thumbnail = "c", page = "https://example.org/large")
        suspend fun lookup(detail: PhotoDetail, limit: Int): List<String> {
            val result = mutableListOf<String>()
            val collector = FreePhotoSearch(
                perSearch = limit, strict = true, maxResults = limit, parallelism = 1,
                allowed = { it == FreePhotoSource.BRAVE }, accepts = { true }, reserve = { true },
                search = { "fixture" },
                preview = {
                    val edge = if (it == small) 240 else 1200
                    it.copy(previewId = it.thumbnail, previewWidth = edge, previewHeight = edge)
                },
                parse = { _, _ -> listOf(stock, small, large) },
                detail = detail
            )
            collector.collect(listOf(PhotoTopic("Lake Louise", "Lake Louise"))) { group -> result.addAll(group.photos.map { it.thumbnail }) }
            return result
        }
        assertEquals(listOf("a"), lookup(PhotoDetail.STANDARD, 1))
        assertEquals(listOf("b"), lookup(PhotoDetail.PRO, 1))
        assertEquals(listOf("c", "b"), lookup(PhotoDetail.ULTRA, 2))
    }

    @Test fun tiedPhotosPreferUsablePixelsAfterTheModeSpecificDecodeLimit() {
        val first = PhotoHit("Eiffel Tower Paris", "a", "https://example.org/1", "", "", "", "Index", previewWidth = 500, previewHeight = 597)
        val taller = first.copy(thumbnail = "b", page = "https://example.org/2", previewWidth = 474, previewHeight = 669)
        val banner = first.copy(thumbnail = "c", page = "https://example.org/3", previewWidth = 8000, previewHeight = 500)
        val group = PhotoGroup("Eiffel Tower Paris", listOf(first, taller, banner))
        for (detail in listOf(PhotoDetail.PRO, PhotoDetail.ULTRA)) {
            assertEquals(317_106, detail.displayPixels(taller))
            assertTrue(detail.displayPixels(banner) < detail.displayPixels(first))
            assertEquals(0, detail.displayPixels(first.copy(previewHeight = Int.MAX_VALUE)))
            fun choose(quality: (PhotoHit) -> Int) = EditorialPhotoReview.select(listOf(group), 1, detail) { hit, _ -> quality(hit) }.single().photos.single()
            assertEquals(taller, choose { 8 })
            assertEquals(first, choose { if (it == first) 9 else 8 })
            val marked = group.copy(photos = listOf(first, taller.copy(markedPreview = true)))
            assertEquals(first, EditorialPhotoReview.select(listOf(marked), 1, detail) { _, _ -> 8 }.single().photos.single())
        }
        assertEquals(first, EditorialPhotoReview.select(listOf(group), 1).single().photos.single())
    }

    @Test fun highResolutionSpellingPreservesOnePhotoAndThePublicSubject() {
        for (modifier in listOf("high-res", "high resolution", "higher-resolution", "HD", "high quality", "high res", "clean, higher res", "clear full HD", "sharp 4K", "high-definition")) {
            val prompt = "Show me one $modifier photo of Lake Louise"
            val topic = FreePhotoPlan.topics(prompt, IntelligenceEffort.ULTRA).single()
            assertTrue(prompt, topic.single)
            assertEquals("Lake Louise", topic.query)
            assertEquals("Mount Rainier", FreePhotoPlan.topics(prompt, IntelligenceEffort.PRO, reviewedQuery = "Mount Rainier").single().query)
        }
        assertTrue(FreePhotoPlan.topics("Show me one HD photo of my house", IntelligenceEffort.PRO).isEmpty())
    }

    @Test fun proCanUseAnOversizedPreviewWhenItKeepsMorePixelsThanTheAlternatives() {
        val hit = PhotoHit("Lake", "small", "https://example.org/lake", "", "", "", "Index")
        fun choose(vararg widths: Int) = PhotoDetail.PRO.preferredWidth(hit.copy(previewVariants = widths.associateWith { "preview-$it" }))
        assertEquals(1920, choose(1920))
        assertEquals(1920, choose(640, 1920))
        assertEquals(960, choose(1920, 960))
        assertEquals(1280, choose(1280, 1920))
        assertNull(choose(4096, 320))
        val alreadySharp = hit.copy(previewWidth = 1200, previewVariants = mapOf(1920 to "large"))
        assertNull(PhotoDetail.PRO.preferredPreview(alreadySharp))
        assertEquals("large", PhotoDetail.ULTRA.preferredPreview(alreadySharp)?.thumbnail)
        assertNull(PhotoDetail.STANDARD.preferredWidth(hit.copy(previewVariants = mapOf(1920 to "large"))))
    }

    @Test fun previewHintsExcludeOriginalDimensionsEvenWithoutResponsiveMarkup() {
        val host = "https://encrypted-tbn0.gstatic.com"
        val data = """{"results":[
            {"title":"Lake", "originalContextUrl":"https://example.org/lake", "tbUrl":"$host/one", "tbWidth":320, "width":4000},
            {"title":"Lake", "originalContextUrl":"https://example.org/bay", "tbUrl":"$host/two", "width":4000},
            {"title":"Lake", "originalContextUrl":"https://example.org/island", "tbUrl":"$host/three", "tbWidth":9999999}
        ]}"""
        val hits = FreePhotoSources.parse(FreePhotoSource.GOOGLE_CSE, data)
        assertEquals(listOf(320, 0, 0), hits.map { it.previewWidth })
        assertTrue(hits.all { it.previewHeight == 0 && it.previewVariants.isEmpty() })
    }

    @Test fun densityVariantsRequireAKnownBaseWidthAndTheSameApprovedHost() {
        val host = "https://tse2.mm.bing.net"
        fun parse(width: String): PhotoHit {
            val html = """<a class="iusc" m='{"purl":"https://example.org/lake","turl":"$host/base","t":"Lake"}'>
                <img width="$width" data-srcset="$host/base 1x, $host/sharp 2x, $host/detail 3x,
                $host/oversize 4x, https://tse1.mm.bing.net/foreign 2.5x, $host/bad 0.5x"></a>"""
            return FreePhotoSources.parse(FreePhotoSource.BING, html).single()
        }
        val hit = parse("640")
        assertEquals(mapOf(1280 to "$host/sharp", 1920 to "$host/detail"), hit.previewVariants)
        assertEquals("$host/sharp", PhotoDetail.PRO.preferredPreview(hit)?.thumbnail)
        assertEquals("$host/detail", PhotoDetail.ULTRA.preferredPreview(hit)?.thumbnail)
        assertTrue(parse("100%").previewVariants.isEmpty())
        assertTrue(parse("999999999").previewVariants.isEmpty())
    }

    @Test fun onePreviewPrefersTheFullSubjectThenCleanAndThenDetailed() = runBlocking {
        fun photo(title: String, id: String) =
            PhotoHit(title, id, "https://example.org/$id", "", "", "", "Index")
        val agency = photo("Orion Example portrait", "agency").copy(original = "https://media.gettyimages.com/asset.jpg")
        val partial = photo("Orion portrait", "other")
        val clean = photo("Orion Example press photo", "event")
        val sharp = clean.copy(page = "https://example.org/HD", thumbnail = "clear", previewVariants = mapOf(1440 to "large"))
        suspend fun first(vararg hits: PhotoHit): String {
            val fetched = mutableListOf<String>()
            val search = FreePhotoSearch(
                perSearch = 4, strict = true, maxResults = 4, parallelism = 2,
                allowed = { it == FreePhotoSource.BRAVE }, accepts = { true }, reserve = { true },
                search = { "fixture" }, preview = {
                    fetched.add(it.thumbnail)
                    it.copy(previewId = it.thumbnail, original = "")
                },
                parse = { _, _ -> hits.toList() }, detail = PhotoDetail.ULTRA
            )
            val subject = PhotoTopic("Orion Example", "Orion Example portrait", single = true)
            assertEquals(1, search.collect(listOf(subject)) { assertEquals(1, it.photos.size) })
            return fetched.single()
        }
        assertEquals("agency", first(partial, agency))
        assertEquals("event", first(agency, partial, clean))
        assertEquals("clear", first(agency, partial, clean, sharp))
        val basic = clean.copy(previewVariants = mapOf(720 to "small"))
        assertEquals("clear", first(basic, sharp))
        assertEquals("clear", first(basic, sharp.copy(previewVariants = emptyMap(), previewWidth = 1280)))
    }
}
