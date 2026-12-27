package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

internal fun validHordeName(name: String) = name.length in 1..140 &&
    name.none { it.isISOControl() } &&
    name !in setOf("horde-account", "horde-image")

internal fun activeHordeNames(response: String): List<String> =
    (Json.parseToJsonElement(response) as JsonArray).filterIsInstance<JsonObject>()
        .filter { (it.intAt("count") ?: 0) > 0 && it.textAt("type") != "text" && !it.flagAt("nsfw") }
        .sortedByDescending { it.intAt("count") }
        .mapNotNull { it.textAt("name")?.takeIf(::validHordeName) }.distinct().take(40)

private fun catalogFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "studio-horde-models"))

/** Only an explicit refresh contacts the public catalog. Discovery never includes a key or prompt. */
internal suspend fun refreshHorde(context: Context): Int = withContext(Dispatchers.IO) {
    val http = FreeTransport(freeSource("horde"), FreeCredential("", "")) {
        check(StudioPreferences.read(context).freeProviders)
    }
    val names = activeHordeNames(http.call("https://aihorde.net/api/v2/status/models?type=image").decodeToString())
    val file = catalogFile(context)
    val out = file.startWrite()
    try {
        out.write(names.joinToString("\n").encodeToByteArray())
        file.finishWrite(out)
    } catch (e: Exception) {
        file.failWrite(out)
        throw e
    }
    names.size
}

internal suspend fun registeredHordeModels(context: Context): List<StudioModel> {
    if (!StudioPreferences.read(context).freeProviders) return emptyList()
    val revision = FreeProfiles.revision(context, "horde") ?: return emptyList()
    val names = runCatching {
        catalogFile(context).openRead().bufferedReader().useLines { lines -> lines.filter(::validHordeName).take(40).toList() }
    }.getOrDefault(emptyList())
    return (listOf("horde-account") + names).map { id ->
        StudioModel(
            StudioRoute.HORDE, id, if (id == "horde-account") "AI Horde · Registered" else "Horde · $id",
            provider = "horde", authority = revision, ratios = listOf("1:1"), resolutions = listOf("512", "768", "1K"),
            maxCount = 4, supportsSeed = true, price = "Community · uses kudos"
        )
    }
}
