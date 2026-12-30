package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.util.AtomicFile
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import java.io.File
import java.io.FileNotFoundException
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun FreeSource.availableIn(context: Context) =
    id != "photoroom" || (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

internal class FreeCredential(val account: String, val key: String)

internal fun StudioDefaults.permitImage(model: StudioModel) {
    check(imageEnabled) { "Enable Image Studio in Plugins & Tools." }
    check(model.unavailableReason.isBlank()) { "Choose an available image model." }
    if (model.route == StudioRoute.FREE) {
        check(freeProviders) { "Enable Free Image Providers in Plugins & Tools." }
        check(!freeOnly || !freeSource(model.provider).metered) { "Free only blocks this metered profile." }
    }
    val eligibleForFreeOnly = model.route != StudioRoute.GEMINI &&
        (model.route != StudioRoute.OPENROUTER || model.verifiedFreeRouterImage)
    check(!freeOnly || eligibleForFreeOnly) {
        "Free only blocks paid image profiles. Select a different renderer."
    }
}

/** Dedicated encrypted records. Keys, account IDs and balances never enter chat history, job records or backups. */
internal object FreeProfiles {
    private val lock = Any()
    private var vault: AndroidSecretVault? = null

    private fun vault(context: Context): AndroidSecretVault = synchronized(lock) {
        vault ?: AndroidSecretVault(context.applicationContext, "nexus_studio_profiles_v1", "studio-image-profiles").also { vault = it }
    }

    suspend fun connect(context: Context, source: FreeSource, account: String, key: String) {
        require(source in freeSources && source.availableIn(context))
        require(
            when {
                source.id == "space" -> spaceEndpoint.matches(account)
                source.id == "erasebg" -> pixelbinZone.matches(account)
                source.accountLabel.isEmpty() -> account.isEmpty()
                else -> account.matches(Regex("[A-Za-z0-9_-]{1,100}"))
            }
        ) { "Check the account identifier." }
        if (source.id == "azurevision") require(account.matches(Regex("[a-z0-9-]{2,63}"))) { "Enter only the lowercase Azure resource name." }
        if (source.id == "cloudflare") require(account.matches(Regex("[0-9a-fA-F]{32}"))) { "Use the 32-character Cloudflare account ID." }
        if (source.id == "cloudinary") require(key.substringBefore(':').isNotBlank() && key.substringAfter(':', "").isNotBlank()) { "Enter both the API key and secret." }
        require(if (source.keyless) key.isEmpty() else key.length in 1..4096 && key.all { it.code in 33..126 }) {
            "Check the API key for spaces or missing characters."
        }
        val record = "$account\n$key".encodeToByteArray()
        try {
            vault(context).put(source.id, record)
        } finally {
            record.fill(0)
        }
    }

    suspend fun forget(context: Context, id: String) = vault(context).delete(freeSource(id).id)

    suspend fun revision(context: Context, id: String) = vault(context).recordRevision(freeSource(id).id)

    suspend fun connected(context: Context) = vault(context).references()

    suspend fun credential(context: Context, id: String, expected: String): FreeCredential {
        check(revision(context, id) == expected) { "The image key changed. Refresh models." }
        val bytes = checkNotNull(vault(context).read(id)) { "Reconnect the image profile." }
        try {
            val record = bytes.decodeToString()
            check(revision(context, id) == expected && '\n' in record) { "Reconnect the image profile." }
            return FreeCredential(record.substringBefore('\n'), record.substringAfter('\n'))
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun models(context: Context, settings: StudioDefaults): List<StudioModel> {
        if (!settings.freeProviders) return emptyList()
        val active = connected(context)
        return freeSources.filter { it.availableIn(context) && !it.analysis && it.id in active && (!settings.freeOnly || !it.metered) }.flatMap { source ->
            val identity = revision(context, source.id) ?: return@flatMap emptyList()
            val endpoint = if (source.id == "space") credential(context, source.id, identity).account else null
            freeModels(source).map { model ->
                val label = when {
                    endpoint != null -> "Public Space · " + endpoint.replace("/", ".hf.space/")
                    model.label.startsWith(source.title) -> model.label
                    else -> "${source.title} · ${model.label}"
                }
                model.copy(authority = identity, label = label)
            }
        }
    }

    /** A conservative per-install count. Never refund ambiguous submissions or reset it when reconnecting a key. */
    suspend fun usage(context: Context, source: FreeSource, reserve: Int = 0): FreeUsage = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val file = AtomicFile(File(context.noBackupFilesDir, "studio-limit-${source.id}"))
            val now = System.currentTimeMillis()
            val current = try {
                val fields = file.openRead().bufferedReader().use { it.readLine() }.split(',')
                FreeUsage(fields[0].toInt(), fields[1].toInt(), fields[2].toInt(), fields[3].toLong()).also {
                    require(it.spent >= 0 && it.today >= 0 && it.hour >= 0 && it.last > 0)
                }
            } catch (_: FileNotFoundException) {
                FreeUsage()
            } catch (_: Exception) {
                error("Could not verify the local image balance.")
            }
            if (reserve == 0) return@synchronized current.refreshed(source, now)
            val next = current.reserve(source, reserve, now)
            val stream = file.startWrite()
            try {
                stream.write("${next.spent},${next.today},${next.hour},${next.last}".encodeToByteArray())
                file.finishWrite(stream)
            } catch (error: Throwable) {
                file.failWrite(stream)
                throw error
            }
            next
        }
    }
}

internal fun FreeUsage.description(source: FreeSource, now: Long = System.currentTimeMillis()): String {
    val utc = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC)
    val end = if (source.monthly) utc.toLocalDate().withDayOfMonth(1).plusMonths(1) else utc.toLocalDate().plusDays(1)
    val minutes = ((end.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - now + 59999) / 60000).coerceAtLeast(0)
    val amount = source.amount((source.allowance - spent).coerceAtLeast(0))
    if (source.id == "toshiv") return "$amount left on this device · no automatic reset"
    val daily = if (source.daily > 0) " · ${source.daily - today} left today" else ""
    val hourly = if (source.id == "sikasio") " · ${3 - hour} left this hour" else ""
    val cooldown = ((last + source.intervalMs - now + 999) / 1000).coerceAtLeast(0)
    val wait = if (cooldown > 0) " · wait ${cooldown}s" else ""
    return "$amount left$daily$hourly · local reset in ${minutes / 60}h ${minutes % 60}m$wait"
}
