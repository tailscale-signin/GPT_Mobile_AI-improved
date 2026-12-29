package dev.chungjungsoo.gptmobile.studio.mesh

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val LINK_ROUTE = "$MESH_PATH/unreal"
internal const val LINK_CHUNK = 256 * 1024
internal val linkJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
internal data class LinkEditor(
    val online: Boolean,
    val project: String,
    val level: String,
    val selection: String,
    val session: String,
    val engine: String
) {
    fun checked(): LinkEditor {
        require(online && project.isNotBlank() && level.isNotBlank())
        require(session.matches(Regex("[a-f0-9]{32}")))
        require(engine.matches(Regex("""5[.]9(?:[.]\d{1,3})?""")))
        require(
            listOf(project, level, selection, engine).all { s ->
                s.length <= 128 && s.none { it.isISOControl() || it == '/' || it == '\\' }
            }
        )
        return this
    }
}

@Serializable
internal data class LinkPlan(
    val name: String,
    val target: String = "desktop",
    val heightCm: Int,
    val collision: String = "hulls",
    val placement: String = "none",
    val yaw: Int = 0,
    val roughness: Int = -1,
    val slot: Int = -1,
    val shot: String = "none",
    val capture: Boolean = false
) {
    val geometry get() = when (target) {
        "mobile" -> "4 LODs · 1K cap"
        "vr" -> "3 LODs · 2K cap"
        else -> "Nanite if eligible + fallback"
    }
    val surface get() = if (roughness == -1) {
        "Preserve roughness"
    } else {
        (if (slot == -1) "All slots" else "Slot $slot") + " · $roughness% roughness"
    }

    fun warning(editor: LinkEditor): String? = when {
        !name.matches(Regex("[A-Za-z0-9_]{1,48}")) -> "Name the prop using 1–48 letters A–Z, digits or underscores."
        target !in listOf("desktop", "vr", "mobile") -> "Choose a supported target."
        heightCm !in 1..10000 -> "Enter a height between 1 and 10,000 cm."
        collision !in listOf("hulls", "box", "none") -> "Choose a collision shape."
        placement !in listOf("surface", "origin", "replace", "none") -> "Choose a placement."
        placement in listOf("surface", "replace") && editor.selection.isBlank() -> "Select one actor in Unreal and reconnect."
        yaw !in -180..180 -> "Yaw must be between −180° and 180°."
        roughness !in -1..100 || slot !in -1..255 || roughness == -1 && slot != -1 -> "Check the roughness and material slot."
        shot !in listOf("none", "turntable", "dolly") -> "Choose a supported camera shot."
        placement == "none" && (yaw != 0 || shot != "none") -> "Place the prop to set yaw or create a shot."
        else -> null
    }
}

/** Only a complete, unambiguous direction may change the draft. A chat reply never authorizes a send. */
internal fun LinkPlan.direct(text: String, editor: LinkEditor): LinkPlan? {
    if (text.length !in 1..500) return null
    val parts = text.trim().lowercase().removePrefix("/nexus ").removeSuffix(".")
        .split(Regex("\\s*(?:[,;]|\\band\\b)\\s*"))
    if (parts.size > 10) return null
    val seen = mutableSetOf<String>()
    var next = this
    for (part in parts) {
        val phrase = part.replace(Regex("\\s+"), " ").trim()
        val height = Regex("""(?:make (?:it |the prop )?|height )?(\d{1,5}) ?cm(?: tall)?""").matchEntire(phrase)
        val turn = Regex("""(?:rotate|turn|yaw) (?:it )?(-?\d{1,3})(?:°| degrees?)?""").matchEntire(phrase)
        val rough = Regex("""(?:set )?roughness (?:to )?(\d{1,3})%?(?: (?:on )?slot (\d{1,3}))?""").matchEntire(phrase)
        val field = when {
            height != null -> {
                next = next.copy(heightCm = height.groupValues[1].toInt())
                "height"
            }
            turn != null -> {
                next = next.copy(yaw = turn.groupValues[1].toInt())
                "yaw"
            }
            rough != null -> {
                next = next.copy(roughness = rough.groupValues[1].toInt(), slot = rough.groupValues[2].toIntOrNull() ?: -1)
                "material"
            }
            phrase in listOf("desktop", "mobile", "vr", "optimize for desktop", "optimize for mobile", "optimize for vr") -> {
                next = next.copy(target = phrase.substringAfterLast(' '))
                "target"
            }
            phrase in listOf("box collision", "hull collision", "no collision") -> {
                next = next.copy(
                    collision = when (phrase) {
                        "box collision" -> "box"
                        "hull collision" -> "hulls"
                        else -> "none"
                    }
                )
                "collision"
            }
            phrase in listOf("place on selection", "place at origin", "replace selection", "import only") -> {
                next = next.copy(
                    placement = when (phrase) {
                        "place on selection" -> "surface"
                        "place at origin" -> "origin"
                        "replace selection" -> "replace"
                        else -> "none"
                    }
                )
                "placement"
            }
            phrase in listOf("turntable", "dolly", "no shot") -> {
                next = next.copy(shot = if (phrase == "no shot") "none" else phrase)
                "shot"
            }
            phrase == "preserve roughness" -> {
                next = next.copy(roughness = -1, slot = -1)
                "material"
            }
            else -> return null
        }
        if (!seen.add(field)) return null
    }
    return next.takeIf { it.warning(editor) == null }
}

internal fun sceneBrief(direction: String): String =
    "Suggest a Nexus Link scene edit for one static prop. Reply only with /nexus followed by a comma-separated selection from these commands. " +
        "Choose at most one per category and omit unspecified changes. " +
        "Target (desktop, vr, mobile), height (120 cm, integer 1–10000), collision (box collision, hull collision, no collision), " +
        "placement (place on selection, place at origin, replace selection, import only), yaw (rotate 30 degrees, −180 to 180), " +
        "material (roughness 35% on slot 0, roughness 35%, preserve roughness), camera (turntable, dolly, no shot). " +
        "Do not use tools. Direction — " + direction.trim().take(500)

internal fun sceneReply(answer: String): String? = answer.trim()
    .takeIf { it.length in 8..500 && it.startsWith("/nexus ", ignoreCase = true) && '\n' !in it }

@Serializable
internal data class LinkReceipt(
    val id: String,
    val state: String,
    val offset: Int,
    val message: String,
    val before: Boolean,
    val after: Boolean,
    val report: String,
    val saved: Boolean
) {
    val waiting get() = state == "pending" || state == "importing"
    val canCancel get() = state in listOf("uploading", "pending", "unknown")
    val complete get() = state == "review" || state == "saved"
    val canRestart get() = complete || state in listOf("undone", "declined", "cancelled", "failed")
}

@Serializable
internal data class LinkGateway(val uid: String, val label: String, val authority: String)

internal data class LinkSource(val sha256: String, val bytes: Int, val info: GlbInfo)

/** No room, prompt, paths, reference pictures, profile or approval are ever included in wire(). */
@Serializable
internal data class LinkTransfer(
    val sourceId: String,
    val created: Long,
    val gateway: LinkGateway,
    val editor: LinkEditor,
    val plan: LinkPlan,
    val sha256: String,
    val bytes: Int,
    val id: String = UUID.randomUUID().toString(),
    val receipt: LinkReceipt? = null
) {
    val path get() = "$LINK_ROUTE/jobs/${safeRemote(id, false)}"

    fun wire(): JsonObject {
        require(UUID.fromString(safeRemote(id, false)).version() == 4)
        require(plan.warning(editor.checked()) == null)
        require(sha256.matches(Regex("[a-f0-9]{64}")) && bytes in 32..GLB_LIMIT)
        return buildJsonObject {
            put("id", id)
            put("session", editor.session)
            put("sha256", sha256)
            put("bytes", bytes)
            put("name", plan.name)
            put("target", plan.target)
            put("heightCm", plan.heightCm)
            put("collision", plan.collision)
            put("placement", plan.placement)
            put("yaw", plan.yaw)
            put("roughness", plan.roughness)
            put("slot", plan.slot)
            put("shot", plan.shot)
            put("capture", plan.capture)
        }
    }

    fun receive(doc: JsonObject): LinkTransfer = receive(linkJson.decodeFromJsonElement(LinkReceipt.serializer(), doc))

    private fun receive(next: LinkReceipt): LinkTransfer {
        require(next.id == id && next.offset in (receipt?.offset ?: 0)..bytes)
        require(next.state in listOf("uploading", "pending", "importing", "review", "saved", "undone", "declined", "cancelled", "failed", "unknown"))
        require(next.message.length <= 256 && next.report.length <= 4096)
        require(next.saved == (next.state == "saved"))
        require(!next.before && !next.after || plan.capture && next.complete)
        // Never revive an old upload or reopen an already-saved/declined job from a stale response.
        if (next.state == "uploading") require(receipt == null || receipt.state == "uploading")
        when (receipt?.state) {
            "saved", "cancelled", "declined", "undone" -> require(next.state == receipt.state)
            "failed" -> require(next.state == "failed" || next.state == "undone")
            "review" -> require(next.complete || next.state == "undone")
            "importing" -> require(next.state != "pending")
        }
        if (next.waiting || next.complete) require(next.offset == bytes)
        return copy(receipt = next)
    }

    fun checkedCheckpoint(row: MeshRecord): LinkTransfer {
        require(sourceId == row.id && created == row.created)
        wire()
        if (receipt != null) copy(receipt = null).receive(receipt)
        return this
    }
}
