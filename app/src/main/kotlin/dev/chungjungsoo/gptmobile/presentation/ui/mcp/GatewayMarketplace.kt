package dev.chungjungsoo.gptmobile.presentation.ui.mcp

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayOfflinePlugins
import dev.chungjungsoo.gptmobile.data.network.gateway.offersInstallAndEnable
import dev.chungjungsoo.gptmobile.data.network.gateway.offersPlugins
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDownloadList
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayControlViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayMarketplaceCard
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayPluginBrowser
import dev.chungjungsoo.gptmobile.studio.GatewayImageFilter
import dev.chungjungsoo.gptmobile.studio.GatewayImageMarket
import dev.chungjungsoo.gptmobile.studio.GatewayImageOffer
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.filteredOffers
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.permits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

private enum class PcSection(val label: String) {
    TOOLS("Tools"),
    MESH("3D Studio"),
    IMAGE("Images"),
    WEB("Web & PDF")
}

@Composable
internal fun GatewayMarketplace(model: GatewayMarketplaceViewModel = hiltViewModel()) {
    val privacy by model.privacyState.collectAsStateWithLifecycle()
    if (privacy.enabled) {
        Text("Gateway downloads and tools are paused in privacy mode.", Modifier.padding(16.dp))
        return
    }
    val profiles by model.profiles.collectAsStateWithLifecycle()
    val choices = profiles
    if (choices == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (choices.isEmpty()) {
        Text("Connect a Windows PC in Settings → Gateway, then return here to install tools.", Modifier.padding(16.dp))
        return
    }
    var selected by rememberSaveable { mutableStateOf(choices.singleOrNull()?.uid) }
    val pc = choices.singleOrNull { it.uid == selected }
    var section by rememberSaveable { mutableStateOf(PcSection.TOOLS) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            if (choices.size > 1 || pc == null) {
                Text("Choose a Gateway PC", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { option ->
                        FilterChip(
                            selected = option == pc,
                            onClick = { selected = option.uid },
                            label = { Text(option.name + " · " + java.net.URI(option.apiUrl).host) },
                            modifier = Modifier.testTag("gateway.pc." + option.uid)
                        )
                    }
                }
            }
            if (pc != null) {
                Text("Installs and runs on " + pc.name + " only", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PcSection.entries.forEach { item ->
                        FilterChip(section == item, { section = item }, { Text(item.label) }, modifier = Modifier.testTag("gateway.section." + item.name))
                    }
                }
            }
        }
        if (pc != null) {
            key(pc, section) {
                val defaults = StudioPreferences.observe()
                when (section) {
                    PcSection.MESH -> if (defaults.meshEnabled) {
                        GatewayTarget({ model.meshTarget(pc) }) { engine: MeshEngine ->
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                                MeshDownloadList(engine, busy = false, downloads = { model.meshes(pc, engine, it) })
                            }
                        }
                    } else if (defaults.isLoaded) {
                        Text("Enable 3D Studio in Plugins & Tools.", Modifier.padding(16.dp))
                    }
                    PcSection.IMAGE -> if (defaults.imageEnabled) {
                        GatewayImageDownloads { market, offer -> model.images(pc, market, offer) }
                    } else if (defaults.isLoaded) {
                        Text("Enable Image Studio in Plugins & Tools.", Modifier.padding(16.dp))
                    }
                    PcSection.TOOLS, PcSection.WEB -> GatewayTarget({ model.owner(pc) }) { owner ->
                        GatewayTools(pc, owner, section == PcSection.WEB, model)
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> GatewayTarget(read: suspend () -> T, content: @Composable (T) -> Unit) {
    var attempt by remember { mutableStateOf(0) }
    var result by remember { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(attempt) {
        result = try {
            Result.success(read())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val response = result
    when {
        response == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        response.isSuccess -> content(response.getOrThrow())
        else -> Column(Modifier.padding(16.dp)) {
            Text("Check the PC connection and your Gateway access.")
            TextButton({
                result = null
                attempt++
            }) { Text("Reconnect") }
        }
    }
}

@Composable
private fun GatewayTools(pc: PlatformV2, owner: GatewayControlSnapshot?, web: Boolean, model: GatewayMarketplaceViewModel) {
    if (web) {
        if (owner != null && owner.capabilities["marketplace.v1"] == JsonPrimitive(true) && "update_mode" in owner.writableFields) {
            val control: GatewayControlViewModel = hiltViewModel()
            val live by control.states.collectAsStateWithLifecycle()
            val busy by control.busy.collectAsStateWithLifecycle()
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                GatewayMarketplaceCard(pc, owner, control, live[pc.uid]?.writable == true, busy, downloadsOnly = true)
            }
        } else {
            Text("Web and PDF workers require owner access in Gateway settings and Docker Desktop on the PC.", Modifier.padding(16.dp))
        }
        return
    }
    if (owner != null && !owner.offersPlugins) {
        Text("Update Windows Gateway or check plugin permissions on the PC.", Modifier.padding(16.dp))
        return
    }
    val offline = remember { GatewayOfflinePlugins() }
    GatewayPluginBrowser(pc.name, owner?.offersInstallAndEnable == true, live = true, dismiss = {}, embedded = true) {
        model.plugins(pc, owner, offline, it)
    }
}

@Composable
internal fun GatewayImageDownloads(exchange: suspend (GatewayImageMarket?, GatewayImageOffer?) -> GatewayImageMarket) {
    var market by remember { mutableStateOf<GatewayImageMarket?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(GatewayImageFilter.ALL) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    suspend fun update(offer: GatewayImageOffer? = null) {
        if (busy || offer != null && problem != null) return
        busy = true
        try {
            market = exchange(market, offer)
            problem = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            problem = "Couldn’t confirm progress. Check Image Studio on the PC and refresh."
        } finally {
            busy = false
        }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            update()
            var misses = 0
            while (isActive) {
                delay(3000)
                if (!busy && (problem != null && misses < 2 || problem == null && market?.active == true)) {
                    update()
                    misses = if (problem == null) 0 else misses + 1
                }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GatewayImageFilter.entries.forEach { option ->
                    FilterChip(filter == option, { filter = option }, { Text(option.title) })
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (market?.managed == false) Text("Enable the managed renderer in Image Studio on the PC.")
            TextButton({ scope.launch { update() } }, enabled = !busy) { Text("Refresh downloads") }
        }
        val current = market ?: return@LazyColumn
        val offers = current.filteredOffers("", filter)
        if (offers.isEmpty()) item { Text("No matching models on this PC.") }
        items(offers, key = { it.id }) { offer ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(offer.name, style = MaterialTheme.typography.titleMedium)
                    Text(listOf(offer.downloadLabel, offer.memory, offer.license).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    Text(offer.stateLabel)
                    if (offer.accessHelp.isNotEmpty()) Text(offer.accessHelp, style = MaterialTheme.typography.bodySmall)
                    if (offer.message.isNotEmpty()) Text(offer.message, style = MaterialTheme.typography.bodySmall)
                    offer.progress?.takeIf { offer.active }?.let { progress ->
                        Text(progress.label, style = MaterialTheme.typography.bodySmall)
                        progress.fraction?.let { fraction -> LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth()) }
                    }
                    if (offer.canInstall || offer.canVerify || offer.state == "installing") {
                        val action = if (offer.active) "pause" else "install"
                        Button(
                            onClick = { scope.launch { update(offer) } },
                            enabled = !busy && problem == null && current.permits(offer, action),
                            modifier = Modifier.testTag("gateway.image." + offer.id)
                        ) {
                            Text(
                                when {
                                    offer.active -> "Pause"
                                    offer.canVerify -> "Verify files"
                                    offer.state == "available" -> "Install"
                                    else -> "Resume"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
