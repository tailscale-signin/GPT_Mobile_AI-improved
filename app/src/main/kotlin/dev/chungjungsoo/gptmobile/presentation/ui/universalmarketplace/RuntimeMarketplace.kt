package dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.CompanionInstaller
import dev.chungjungsoo.gptmobile.CompanionUpdates
import dev.chungjungsoo.gptmobile.PlayPluginInstaller
import dev.chungjungsoo.gptmobile.PluginDownloads
import dev.chungjungsoo.gptmobile.PluginInstaller
import dev.chungjungsoo.gptmobile.PluginStorageReport
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.studio.Artwork
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun sizeLabel(bytes: Long): String = "%.1f MB".format(java.util.Locale.ROOT, bytes / 1_000_000.0)

@Composable
internal fun RuntimeMarketplace() {
    dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioEntry(home = false)
    if (BuildConfig.PLAY_FEATURE_DELIVERY) {
        Column {
            Text("Plugin Marketplace", style = MaterialTheme.typography.titleLarge)
            PlayPluginInstaller()
        }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var seed by rememberSaveable { mutableStateOf("Sunset") }
    var status by rememberSaveable { mutableStateOf("") }
    var active by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var installedSizes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(refresh) {
        installedSizes = withContext(Dispatchers.IO) {
            val info = context.applicationInfo
            info.splitNames.orEmpty().zip(info.splitSourceDirs.orEmpty()).associate { (name, path) -> name to File(path).length() }
        }
    }
    var cacheSizes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(refresh) {
        cacheSizes = withContext(Dispatchers.IO) {
            RuntimePlugin.entries.flatMap { PluginDownloads.required(it) + it.kind.slug }.distinct()
                .associateWith { PluginDownloads.cachedBytes(context, it) }
        }
    }
    val isModular = RuntimePlugin.modular
    var installedVersions by remember { mutableStateOf<Map<CompanionUpdates.Kind, String?>>(emptyMap()) }
    var installedPackages by remember { mutableStateOf<Map<CompanionUpdates.Kind, Long>>(emptyMap()) }
    var showSplits by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(refresh, isModular) {
        if (isModular) {
            val inventory = withContext(Dispatchers.IO) {
                CompanionUpdates.Kind.entries.associateWith { kind ->
                    CompanionUpdates.endpoint(context, kind)?.let { it.version to CompanionUpdates.apkBytes(context, kind) }
                }
            }
            installedVersions = inventory.mapValues { it.value?.first }
            installedPackages = inventory.mapValues { it.value?.second ?: 0L }
        }
    }
    var companionReleases by remember { mutableStateOf<Map<CompanionUpdates.Kind, CompanionUpdates.Release>>(emptyMap()) }
    LaunchedEffect(refresh, isModular, installedVersions) {
        companionReleases = emptyMap()
        if (isModular && installedVersions.isNotEmpty()) {
            companionReleases = try {
                withContext(Dispatchers.IO) { CompanionUpdates.latest(installedVersions) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyMap()
            }
        }
    }
    val busy = active != null
    val install = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) {
            active = scope.launch {
                try {
                    withContext(Dispatchers.IO) { PluginInstaller.install(context, files) }
                    status = "Confirm the installation on Android"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Installation failed. Check the release version and signing key."
                } finally {
                    active = null
                }
            }
        }
    }
    var companionKind by rememberSaveable { mutableStateOf(CompanionUpdates.Kind.IMAGE) }
    val installCompanion = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            active = scope.launch {
                try {
                    val kind = companionKind
                    withContext(Dispatchers.IO) { CompanionInstaller.install(context, uri, kind) }
                    status = "Confirm the companion installation on Android"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    status = failure.message ?: "Companion installation failed"
                } finally {
                    active = null
                    refresh++
                }
            }
        }
    }
    val exportStorage = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            active = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val report = PluginStorageReport.report(context)
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(report.toByteArray()) }
                    }
                    status = "Storage report saved"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Unable to export storage report"
                } finally {
                    active = null
                }
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) {
            val name = seed
            active = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        RuntimePlugin.IMAGES.requireInstalled()
                        val image = Artwork.landscape(name)
                        try {
                            checkNotNull(context.contentResolver.openOutputStream(uri)).use {
                                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                        } finally {
                            image.recycle()
                        }
                    }
                    status = "Landscape saved"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Unable to save the landscape"
                } finally {
                    active = null
                }
            }
        }
    }

    fun download(plugin: RuntimePlugin) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(PluginInstaller.permissionIntent(context))
            status = "Allow installation for this app, then try again."
            return
        }
        active = scope.launch {
            try {
                status = "Checking the matching release"
                val files = withContext(Dispatchers.IO) {
                    val catalog = PluginDownloads.catalog(context)
                    PluginDownloads.required(plugin).associateWith { module ->
                        PluginDownloads.download(context, catalog.getValue(module)) { received, total ->
                            progress = received to total
                        }
                    }
                }
                progress = null
                withContext(Dispatchers.IO) { PluginInstaller.installFiles(context, files) }
                status = "Confirm the installation on Android"
            } catch (cancelled: CancellationException) {
                status = "Download paused. Select the plugin again to resume."
                throw cancelled
            } catch (failure: Exception) {
                status = failure.message ?: "Download failed. Try again."
            } finally {
                progress = null
                active = null
                refresh++
            }
        }
    }

    fun updateCompanion(release: CompanionUpdates.Release) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(PluginInstaller.permissionIntent(context))
            status = "Allow installation for this app, then try again."
        } else {
            active = scope.launch {
                try {
                    status = "Downloading ${release.kind.title.lowercase()} companion"
                    val proposed = withContext(Dispatchers.IO) {
                        CompanionUpdates.install(context, release) { received, total ->
                            progress = received to total
                        }
                    }
                    status = if (proposed) "Confirm the companion installation on Android" else "Companion is up to date"
                } catch (cancelled: CancellationException) {
                    status = "Download paused. Choose the same version to resume."
                    throw cancelled
                } catch (failure: Exception) {
                    status = failure.message ?: "Companion download failed"
                } finally {
                    refresh++
                    progress = null
                    active = null
                }
            }
        }
    }

    val companionPreferences = remember(context) { context.getSharedPreferences("runtime-companion-updates", 0) }
    var automaticCompanionUpdates by remember(companionPreferences) {
        mutableStateOf(companionPreferences.getBoolean("automatic", false))
    }
    var automaticOfferStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(automaticCompanionUpdates, companionReleases, installedVersions, busy) {
        if (automaticCompanionUpdates && !automaticOfferStarted && !busy && context.packageManager.canRequestPackageInstalls()) {
            val release = companionReleases.values.firstOrNull {
                installedVersions[it.kind] != null && companionPreferences.getString(it.kind.slug, null) != it.version
            }
            if (release != null) {
                automaticOfferStarted = true
                companionPreferences.edit().putString(release.kind.slug, release.version).apply()
                updateCompanion(release)
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (isModular) "Companion apps" else "Included engines", style = MaterialTheme.typography.titleLarge)
        Text(
            if (isModular) "Install only the engines you use. Remote chat and Gateway work without them." else "These engines come with this edition.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        progress?.let { (received, total) ->
            LinearProgressIndicator(progress = { (received.toDouble() / total).toFloat().coerceIn(0f, 1f) })
            Text("${sizeLabel(received)} / ${sizeLabel(total)}")
            TextButton(onClick = { active?.cancel() }) { Text("Pause download") }
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium)
        if (RuntimePlugin.modular) {
            if (installedVersions.values.any { it != null }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Prepare updates automatically", Modifier.weight(1f))
                    Switch(
                        modifier = Modifier.semantics { contentDescription = "Prepare companion updates automatically" },
                        checked = automaticCompanionUpdates,
                        onCheckedChange = { enabled ->
                            companionPreferences.edit().putBoolean("automatic", enabled).apply {
                                CompanionUpdates.Kind.entries.forEach { remove(it.slug) }
                            }.apply()
                            automaticOfferStarted = false
                            automaticCompanionUpdates = enabled
                        },
                        enabled = !busy
                    )
                }
            }
            RuntimePlugin.entries.forEach { plugin ->
                val kind = plugin.kind
                val version = installedVersions[kind]
                val cached = cacheSizes[kind.slug] ?: 0L
                val summary = when {
                    plugin.bundled -> "Installed as a feature split"
                    version != null -> "Installed · $version · ${sizeLabel(installedPackages[kind] ?: 0L)}"
                    else -> "Optional"
                }
                EngineCard(plugin, summary) {
                    if (!plugin.bundled) {
                        companionReleases[kind]?.let { release ->
                            TextButton(enabled = !busy, onClick = { updateCompanion(release) }) {
                                val action = if (cached > 0) {
                                    "Resume"
                                } else if (version == null) {
                                    "Install"
                                } else {
                                    "Update"
                                }
                                Text("$action ${release.version} · ${sizeLabel(release.bytes)}")
                            }
                        }
                        TextButton(enabled = !busy, onClick = {
                            if (context.packageManager.canRequestPackageInstalls()) {
                                companionKind = kind
                                installCompanion.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
                            } else {
                                context.startActivity(PluginInstaller.permissionIntent(context))
                                status = "Allow installation for this app, then try again."
                            }
                        }) { Text(if (version == null) "Install signed APK" else "Repair or update from file") }
                    }
                    if (version != null) {
                        TextButton(enabled = !busy, onClick = {
                            val uri = android.net.Uri.fromParts("package", kind.packageName, null)
                            val intent = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
                            runCatching { context.startActivity(intent) }.onFailure { status = "Open Android app settings to manage this plugin." }
                        }) { Text("Manage storage or uninstall") }
                    }
                    if (cached > 0) {
                        TextButton(enabled = !busy, onClick = {
                            active = scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { PluginDownloads.clear(context, kind.slug) }
                                } finally {
                                    active = null
                                    refresh++
                                }
                            }
                        }) { Text("Clear download · ${sizeLabel(cached)}") }
                    }
                }
            }
            TextButton(onClick = { showSplits = !showSplits }) {
                Text(if (showSplits) "Hide feature splits" else "Advanced · matching feature splits")
            }
        }
        if (!isModular || showSplits) {
            RuntimePlugin.entries.forEach { plugin ->
                val bytes = PluginDownloads.required(plugin).sumOf { installedSizes[it] ?: 0L }
                val cached = PluginDownloads.required(plugin).sumOf { cacheSizes[it] ?: 0L }
                EngineCard(plugin, if (plugin.bundled) "Installed · ${sizeLabel(bytes)} including shared components" else "Optional") {
                    if (cached > 0) Text("Download cache · ${sizeLabel(cached)} including shared components")
                    if (RuntimePlugin.modular) {
                        Row {
                            TextButton(enabled = !busy, onClick = { download(plugin) }) {
                                Text(if (plugin.bundled) "Repair" else "Download and install")
                            }
                            if (plugin.bundled) {
                                TextButton(enabled = !busy, onClick = {
                                    active = scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { PluginInstaller.remove(context, plugin) }
                                            status = "Confirm removal on Android"
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            status = "Unable to remove plugin"
                                        } finally {
                                            active = null
                                        }
                                    }
                                }) { Text("Remove") }
                            }
                        }
                        if (cached > 0) {
                            TextButton(enabled = !busy, onClick = {
                                active = scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { PluginDownloads.required(plugin).forEach { PluginDownloads.clear(context, it) } }
                                        status = "Download cache cleared"
                                    } finally {
                                        refresh++
                                        active = null
                                    }
                                }
                            }) { Text("Clear download cache") }
                        }
                    }
                }
            }
            if (isModular) {
                Button(enabled = RuntimePlugin.modular && !busy, onClick = {
                    if (context.packageManager.canRequestPackageInstalls()) {
                        install.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
                    } else {
                        context.startActivity(PluginInstaller.permissionIntent(context))
                        status = "Allow installation for this app, then try again."
                    }
                }) { Text("Install from files") }
            }
        }
        TextButton(enabled = !busy, onClick = { exportStorage.launch("modular-storage.json") }) { Text("Export storage report") }
        if (isModular) {
            if (installedVersions[CompanionUpdates.Kind.IMAGE] != null || RuntimePlugin.IMAGES.available) ImageStudioPanel()
        }
        if (RuntimePlugin.IMAGES.available) {
            OutlinedTextField(seed, { seed = it.take(128) }, label = { Text("Landscape seed") })
            Button(enabled = !busy, onClick = { save.launch("landscape.png") }) { Text("Save offline landscape") }
        }
    }
}

@Composable
private fun EngineCard(plugin: RuntimePlugin, status: String, actions: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(plugin.title, style = MaterialTheme.typography.titleMedium)
            Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(
                when (plugin) {
                    RuntimePlugin.LOCAL -> "Run supported language models on this device."
                    RuntimePlugin.IMAGES -> "Create and save images on your phone."
                    RuntimePlugin.VOICE -> "Use local speech recognition and voices."
                    RuntimePlugin.MEMORY -> "Find saved memories using on-device processing."
                    RuntimePlugin.DOCUMENTS -> "Process documents on your phone."
                    RuntimePlugin.MAPS -> "View maps using the optional map engine."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            actions()
        }
    }
}
