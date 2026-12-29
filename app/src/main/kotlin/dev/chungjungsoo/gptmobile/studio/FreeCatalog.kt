package dev.chungjungsoo.gptmobile.studio

import java.time.Instant
import java.time.ZoneOffset

/** Each entry owns a destination allowlist and one shared budget across its model IDs. */
internal data class FreeSource(
    val id: String,
    val title: String,
    val host: String,
    val allowance: Int,
    val warning: String,
    val monthly: Boolean = false,
    val accountLabel: String = "",
    val keyless: Boolean = false,
    val daily: Int = 0,
    val extraHosts: Set<String> = emptySet(),
    val metered: Boolean = false
) {
    val unit get() = when (id) {
        "cloudflare" -> "0.01 neurons"
        "imagekit", "sikasio", "toshiv" -> "credits"
        "vercel" -> "mills USD"
        else -> "jobs"
    }
    fun amount(n: Int) = when (id) {
        "cloudflare" -> "${n / 100}.${(n % 100).toString().padStart(2, '0')} neurons"
        "vercel" -> "US$" + n / 1000 + "." + (n % 1000).toString().padStart(3, '0')
        else -> "$n $unit"
    }
    val summary get() = when (id) {
        "toshiv" -> "PC cap · 50 credits total"
        "pollinations" -> "1 per 45 seconds · shared IP"
        "space", "horde", "modelscope", "nvidia", "bigmodel", "ximilar", "cloudinary" ->
            "Local cap · " + amount(allowance) + if (monthly) " monthly" else " daily"
        else -> amount(allowance) + (if (monthly) " monthly" else " daily") + if (daily > 0) " · $daily daily" else ""
    }
    val promptLimit get() = when (id) {
        "placeholdr" -> 119
        "lightcanvas" -> 600
        "imageapi", "nvidia", "toshiv" -> 2000
        "cloudflare" -> 2048
        "sikasio" -> 4000
        else -> 8000
    }
    val intervalMs get() = when (id) {
        "pollinations" -> 45_000L
        "sikasio" -> 60_000L
        "azurevision" -> 3000L
        "poof" -> 15_000L
        "fapihub", "cutoutlabs" -> 6_000L
        "toshiv", "removalai" -> 7000L
        else -> 0L
    }
    val onPc get() = id == "toshiv" || id == "removalai"
    val analysis get() = id in setOf("ocrspace", "googlevision", "azurevision")

    fun permits(hostname: String, account: String = ""): Boolean {
        if (onPc) return false
        if (id == "space") return spaceEndpoint.matches(account) && hostname == account.substringBefore('/') + ".hf.space"
        if (id == "azurevision") {
            return account.matches(Regex("[a-z0-9-]{2,63}")) && hostname == "$account.$host"
        }
        return hostname == host || hostname in extraHosts
    }
}

internal val freeSources = listOf(
    FreeSource("cloudflare", "Cloudflare Workers AI", "api.cloudflare.com", 1_000_000, "Use a Workers Free account. Shared with other Workers AI calls. Paid plans can bill overages.", accountLabel = "Cloudflare account ID"),
    FreeSource("lightcanvas", "LightCanvas AI", "lightcanvasai.com", 10, "Standard only. Photo edits are square. Transparent variants export a PNG."),
    FreeSource("pollinations", "Pollinations Classic", "image.pollinations.ai", 1920, "Public prompt URL. Watermarked Sana previews. One per 45 seconds per IP. Daily number is a theoretical ceiling.", keyless = true),
    FreeSource("imagekit", "ImageKit", "ik.imagekit.io", 650, "Prompts appear in URLs. Edits upload temporary photos. Results can be cached.", true, "ImageKit ID", extraHosts = setOf("upload.imagekit.io", "api.imagekit.io")),
    FreeSource("cloudinary", "Cloudinary", "api.cloudinary.com", 10, "Use API key:secret. Temporary uploads. Local estimates only. Check billing first.", true, "Cloud name", metered = true),
    FreeSource("vercel", "Vercel AI Gateway", "ai-gateway.vercel.sh", 5000, "Hobby is personal or noncommercial. Buying Gateway credit ends the free grant. Confirm current eligibility.", true, metered = true),
    FreeSource("clod", "CLōD", "api.clod.io", 5, "Verify the model is free. Media is stored. Excess use can be billed.", metered = true),
    FreeSource("clipcloud", "ClipCloud", "clipcloud.cliplabs.top", 25, "Spends paid balance first. Only attach a key with zero paid balance. Free jobs have lower priority.", metered = true),
    FreeSource("anoman", "Anoman AI", "api.anoman.io", 50, "Verified email required. Shared Fast pool may be exhausted.", true, daily = 5),
    FreeSource("sikasio", "Sikasio", "img-gen-api.sikasio.com", 25, "Public cached result links. One request per minute and three credits per hour.", true, daily = 6),
    FreeSource("imageapi", "ImageAPI.org", "imageapi.org", 300, "Watermarked results. Gallery storage can be enabled on the provider account.", true, daily = 10),
    FreeSource("imagerouter", "ImageRouter", "api.imagerouter.io", 3, "Free model availability varies. Verify access without adding funds.", metered = true),
    FreeSource("toshiv", "Toshiv", "toshiv.com", 50, "Personal testing only. Your paired PC forwards the prompt to Toshiv. A funded account may be charged.", keyless = true, metered = true),
    FreeSource("removalai", "Removal.AI", "api.removal.ai", 10, "Your paired PC forwards one photo to Removal.AI. Preview access only. A funded account may be charged.", monthly = true, keyless = true, metered = true),
    FreeSource("grex", "GrexLabs", "www.grexlabs.in", 100, "Experimental. Requests can pass through multiple third parties. Never send sensitive photos.", keyless = true),
    FreeSource("placeholdr", "Placeholdr", "placeholdr.dev", 30, "Public prompt URL. Use only for non-sensitive mockups.", keyless = true),
    FreeSource("erasebg", "Erase.bg via Pixelbin", "cdn.pixelbin.io", 3, "Existing hosted images only. Enter a Pixelbin file path as the description. The transformed URL is public. Confirm the credit balance for your zone.", accountLabel = "Pixelbin cloud/zone", keyless = true, metered = true),
    FreeSource("space", "Hugging Face Spaces", "hf.space", 2, "Anonymous public Gradio Space. Use an authorized single-prompt image endpoint only. Two jobs is a local cap. ZeroGPU time and queue limits vary. Never send sensitive prompts.", accountLabel = "Space subdomain/endpoint", keyless = true),
    FreeSource("photoroom", "Photoroom sandbox", "image-api.photoroom.com", 1000, "Development builds only. The sandbox watermark is permanent. Use only for testing.", true, daily = 100),
    FreeSource("cutoutlabs", "Cutout Labs", "api.cutoutlabs.com", 150, "Background cutouts. No resale of raw API access.", true),
    FreeSource("ximilar", "Ximilar", "api.ximilar.com", 10, "Uses shared credits. Ten jobs is a local cap. Results may be stored for 24 hours.", true, metered = true),
    FreeSource("poof", "Poof", "api.poof.bg", 100, "Four requests per minute. Shared with video. No white-label resale.", true),
    FreeSource("useknockout", "useknockout", "useknockout--api.modal.run", 30, "Transparent cutouts. Free access covers a subset of tools.", true),
    FreeSource("fapihub", "FAPIhub", "fapihub.com", 100, "Upload up to 10 MB. Ten images per minute.", true),
    FreeSource("modelscope", "ModelScope Global", "api-inference.modelscope.ai", 3, "Development only. Confirm free Magic Grains before use. Three jobs is a local cap.", metered = true),
    FreeSource("bigmodel", "BigModel China", "open.bigmodel.cn", 3, "Personal, noncommercial testing only. Three jobs is a local cap. Check access to CogView-3-Flash.", metered = true),
    FreeSource("nvidia", "NVIDIA NIM", "ai.api.nvidia.com", 3, "Developer preview only. Three jobs is a local cap. Check your development account.", metered = true),
    FreeSource("ocrspace", "OCR.space", "api.ocr.space", 25000, "Text recognition. A shared IP limit also applies. The free service accepts up to 1 MB.", true, daily = 500),
    FreeSource("googlevision", "Google Cloud Vision", "vision.googleapis.com", 1000, "Text detection only. A billing account is required and excess requests can be billed.", true, metered = true),
    FreeSource("azurevision", "Azure Vision F0", "cognitiveservices.azure.com", 5000, "Text recognition on an existing F0 resource. Enter only the resource name. The API retires on 25 Sep 2028.", true, "Azure resource name"),
    FreeSource("horde", "AI Horde account", "aihorde.net", 100, "Optional registered key. Volunteer workers see your prompts. 100 is a local cap, community capacity varies.")
)

internal val spaceEndpoint = Regex("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]/[a-zA-Z][A-Za-z0-9_-]{0,63}")
internal val pixelbinZone = Regex("[A-Za-z0-9_-]{1,80}/[A-Za-z0-9_-]{1,80}")
internal val pixelbinAsset = Regex("(?:[A-Za-z0-9_-]{1,100}/){0,10}[A-Za-z0-9_-]{1,150}[.](?:jpg|jpeg|png|webp)", RegexOption.IGNORE_CASE)
internal val StudioModel.hostedCutout get() = route == StudioRoute.FREE && provider == "erasebg"

internal fun freeSource(id: String): FreeSource = freeSources.single { it.id == id }

internal fun freeModels(source: FreeSource): List<StudioModel> {
    fun model(
        id: String,
        name: String,
        refs: Int = 0,
        ratios: List<String> = listOf("1:1"),
        sizes: List<String> = emptyList(),
        seed: Boolean = false,
        count: Int = 1
    ) = StudioModel(
        StudioRoute.FREE, id, name, provider = source.id, price = source.summary,
        operations = if (refs == 0) listOf(StudioOperation.CREATE) else studioActions(0, refs) - StudioOperation.REMOVE_BACKGROUND,
        maxReferences = refs, ratios = ratios, resolutions = sizes, supportsSeed = seed, maxCount = count
    )
    return when (source.id) {
        "cloudflare" -> listOf(
            model("flux-2-klein-4b", "FLUX.2 Klein 4B", 4, studioRatios, listOf("512", "768", "1K"), true, 4).copy(family = "flux2", supportsGuidance = true),
            model("flux-1-schnell", "FLUX.1 Schnell", count = 4),
            model("flux-2-klein-9b", "FLUX.2 Klein 9B", 4, studioRatios, listOf("512", "768", "1K"), true, 4).copy(family = "flux2", supportsGuidance = true)
        )
        "vercel" -> listOf(
            model("recraft/recraft-v4.1-flash", "Recraft V4.1 Flash", count = 4),
            model("bytedance/seedream-4.5", "Seedream 4.5", count = 4),
            model("bfl/flux-2-klein-4b", "FLUX.2 Klein 4B", count = 4)
        )
        "pollinations" -> listOf(model("sana", "Sana · watermarked", ratios = studioRatios, sizes = listOf("512", "768")))
        "clod" -> listOf(model("clod/flux-1-schnell", "FLUX.1 Schnell"))
        "clipcloud" -> listOf(model("HD-HQ", "HD-HQ"))
        "anoman" -> listOf(model("flux-schnell", "FLUX Schnell · Fast"))
        "sikasio" -> listOf("flash", "studio", "vivid").map { model(it, it.replaceFirstChar(Char::uppercase)) }
        "imageapi" -> listOf(model("flux-schnell", "FLUX Schnell · watermarked", sizes = listOf("512")))
        "imagerouter" -> listOf(model("qwen/qwen-image:free", "Qwen Image"), model("google/nano-banana-2:free", "Nano Banana 2", sizes = listOf("512")))
        "space" -> listOf(model("gradio", "Public image endpoint"))
        "erasebg" -> listOf(model("hosted-cutout", "Cutout from hosted file"))
        "toshiv" -> listOf(model("toshiv-v1", "Toshiv v1", seed = true, sizes = listOf("512", "768", "1K")))
        "removalai" -> listOf(
            model("removebg", "Cutout preview").copy(
                minReferences = 1,
                maxReferences = 1,
                operations = listOf(StudioOperation.REMOVE_BACKGROUND)
            )
        )
        "grex" -> listOf(model("auto", "Experimental provider pool", 1, studioRatios, listOf("512", "768", "1K"), count = 4))
        "placeholdr" -> listOf(model("placeholder", "Mockup preview", ratios = studioRatios, sizes = listOf("512", "768", "1K")))
        "horde" -> emptyList()
        else -> vendorModels(source.id)
    }
}

internal fun freeUnits(request: StudioRequest): Int = with(request) {
    val each = when (model.provider) {
        "cloudflare" -> when (model.id) {
            "flux-1-schnell" -> 5760
            // Reserve a full input MP per photo even though the upload is reduced.
            "flux-2-klein-4b" -> 10420 + 2148 * references.size
            "flux-2-klein-9b" -> 136364 + 18182 * references.size
            else -> error("Unknown Cloudflare model.")
        }
        "vercel" -> when (model.id) {
            "recraft/recraft-v4.1-flash" -> 7
            "bytedance/seedream-4.5" -> 40
            "bfl/flux-2-klein-4b" -> 15
            else -> error("Unknown Gateway model.")
        }
        "imagekit" -> when (operation) {
            StudioOperation.CREATE -> 65
            StudioOperation.EDIT, StudioOperation.STYLE -> 50
            StudioOperation.VARIATION -> 25
            StudioOperation.EXPAND -> 90
            StudioOperation.REMOVE_BACKGROUND -> 10
            StudioOperation.ENHANCE, StudioOperation.UPSCALE -> 5
            else -> error("Unsupported ImageKit transformation.")
        }
        "sikasio" -> if (model.id == "flash") 1 else 2
        else -> 1
    }
    require(count in 1..4)
    each * count
}

internal data class FreeUsage(val spent: Int = 0, val today: Int = 0, val hour: Int = 0, val last: Long = 0L) {
    fun refreshed(source: FreeSource, now: Long): FreeUsage {
        check(now >= last) { "Check device time before using this image profile." }
        val old = Instant.ofEpochMilli(last).atZone(ZoneOffset.UTC)
        val time = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC)
        if (old.toLocalDate() != time.toLocalDate()) {
            return FreeUsage(spent = if (source.id == "toshiv" || source.monthly && old.year == time.year && old.month == time.month) spent else 0, last = last)
        }
        return if (time.hour != old.hour) copy(hour = 0) else this
    }

    fun remaining(source: FreeSource): Int =
        minOf(source.allowance - spent, if (source.daily > 0) source.daily - today else Int.MAX_VALUE, if (source.id == "sikasio") 3 - hour else Int.MAX_VALUE)

    fun reserve(source: FreeSource, units: Int, now: Long): FreeUsage {
        val current = refreshed(source, now)
        check(units in 1..current.remaining(source)) { "Image allowance reached. Wait for reset or choose another provider." }
        val interval = source.intervalMs
        check(last == 0L || now - last >= interval) { "Wait ${(interval - now + last + 999) / 1000} seconds before rendering again." }
        return FreeUsage(current.spent + units, current.today + units, current.hour + units, now)
    }
}
