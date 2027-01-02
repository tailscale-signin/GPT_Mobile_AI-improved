package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.studio.GatewayImageFilter
import dev.chungjungsoo.gptmobile.studio.GatewayImageMarket
import dev.chungjungsoo.gptmobile.studio.GatewayImageOffer
import dev.chungjungsoo.gptmobile.studio.GatewayImagePolling
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.filteredOffers
import dev.chungjungsoo.gptmobile.studio.mergeGatewayImageMarkets
import dev.chungjungsoo.gptmobile.studio.permits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private data class ImageMarketConfirmation(val market: GatewayImageMarket, val offer: GatewayImageOffer, val action: String)
private data class ImageMarketChoices(
    val market: GatewayImageMarket,
    val offerId: String,
    val models: List<StudioModel>,
    val makeDefault: Boolean
)

@Composable
internal fun GatewayImageMarketDialog(
    session: StudioSession,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    selectedKey: String?,
    onSelect: (StudioModel) -> Unit,
    onChooseModel: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val refreshModels by rememberUpdatedState(onRefresh)
    var markets by remember(session) { mutableStateOf<List<GatewayImageMarket>>(emptyList()) }
    var refreshing by remember { mutableStateOf(true) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    var actionErrors by remember { mutableStateOf(emptyMap<String, String>()) }
    var confirmation by remember { mutableStateOf<ImageMarketConfirmation?>(null) }
    var choices by remember { mutableStateOf<ImageMarketChoices?>(null) }
    var pending by remember { mutableStateOf(emptySet<String>()) }
    var revision by remember { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(GatewayImageFilter.ALL) }

    fun observed(updated: List<GatewayImageMarket>) {
        val installedChanged = updated.any { market ->
            val previous = markets.singleOrNull { it.profileUid == market.profileUid }
            market.online &&
                previous != null &&
                market.offers.filter { it.installed }.map { it.id to it.modelIds }.toSet() !=
                previous.offers.filter { it.installed }.map { it.id to it.modelIds }.toSet()
        }
        markets = mergeGatewayImageMarkets(markets, updated)
        if (installedChanged) refreshModels()
    }

    LaunchedEffect(session, lifecycle, revision) {
        val expected = revision
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (pending.isNotEmpty()) return@repeatOnLifecycle
            val polling = GatewayImagePolling()
            try {
                refreshing = true
                refreshError = null
                do {
                    val updated = session.imageMarkets(polling.exhaustedProfiles)
                    currentCoroutineContext().ensureActive()
                    if (revision != expected) return@repeatOnLifecycle
                    observed(updated)
                    refreshing = false
                    if (!polling.observed(updated)) break
                    delay(3000)
                } while (true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                refreshError = "Unable to refresh Gateway models. Check the connection and try Refresh."
            } finally {
                if (revision == expected) refreshing = false
            }
        }
    }

    fun change(market: GatewayImageMarket, offer: GatewayImageOffer, action: String) {
        if (market.profileUid in pending || !market.permits(offer, action)) return
        actionErrors = actionErrors - market.profileUid
        pending = pending + market.profileUid
        revision++
        scope.launch {
            try {
                val updated = session.changeImageMarket(market, action, offer.id)
                observed(markets.map { if (it.profileUid == updated.profileUid) updated else it })
                if (action == "remove") refreshModels()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                markets = markets.map {
                    if (it.profileUid == market.profileUid) {
                        it.copy(error = "Gateway could not confirm the action. Its status will be refreshed before retrying.")
                    } else {
                        it
                    }
                }
            } finally {
                pending = pending - market.profileUid
                revision++
            }
        }
    }

    fun select(choice: ImageMarketChoices, model: StudioModel) {
        if (model.profileUid in pending) return
        actionErrors = actionErrors - model.profileUid
        pending = pending + model.profileUid
        revision++
        scope.launch {
            try {
                val current = session.imageOfferModels(choice.market, choice.offerId)
                    .singleOrNull { it.key == model.key && it.authority == model.authority }
                    ?: error("The installed model changed.")
                if (choice.makeDefault) session.saveImageDefault(current)
                currentCoroutineContext().ensureActive()
                onSelect(current)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                actionErrors = actionErrors + (model.profileUid to "The renderer selection could not be saved. Refresh models and try again.")
            } finally {
                pending = pending - model.profileUid
                revision++
            }
        }
    }

    fun choose(market: GatewayImageMarket, offer: GatewayImageOffer, makeDefault: Boolean) {
        if (!market.online || !offer.canSelect || market.profileUid in pending) return
        actionErrors = actionErrors - market.profileUid
        pending = pending + market.profileUid
        revision++
        scope.launch {
            try {
                val models = session.imageOfferModels(market, offer.id).filter {
                    !makeDefault || StudioOperation.CREATE in it.operations && it.minReferences == 0
                }
                check(models.isNotEmpty())
                currentCoroutineContext().ensureActive()
                if (models.size == 1) {
                    if (makeDefault) session.saveImageDefault(models.single())
                    currentCoroutineContext().ensureActive()
                    onSelect(models.single())
                } else {
                    choices = ImageMarketChoices(market, offer.id, models, makeDefault)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                actionErrors = actionErrors +
                    (market.profileUid to "This model is not available for the selected action. Refresh models and check its setup on the PC.")
            } finally {
                pending = pending - market.profileUid
                revision++
            }
        }
    }

    FadingDialog(onDismissRequest = onDismiss) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(18.dp)) {
                Row {
                    Text("Gateway image models", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Text("Install and choose models on your Windows PC.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(160) },
                    modifier = Modifier.fillMaxWidth().testTag("studio.market.search"),
                    label = { Text("Search models") },
                    singleLine = true
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GatewayImageFilter.entries.forEach { option ->
                        FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option.title) })
                    }
                }
                if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                refreshError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!refreshing && markets.isEmpty()) Text("Connect a Gateway profile to browse its image models.")
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 520.dp)) {
                    markets.forEach { market ->
                        item(key = market.profileUid) {
                            Column(Modifier.padding(vertical = 8.dp)) {
                                Text(market.profileName, style = MaterialTheme.typography.titleMedium)
                                if (market.hardware.isNotBlank()) Text(market.hardware, style = MaterialTheme.typography.bodySmall)
                                if (market.error.isNotBlank()) {
                                    Text(market.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    if (market.offers.isNotEmpty()) Text("Last known model status", style = MaterialTheme.typography.labelSmall)
                                } else if (!market.managed) {
                                    Text("Enable the managed Image Studio renderer on this PC to install models.", style = MaterialTheme.typography.bodySmall)
                                }
                                actionErrors[market.profileUid]?.let {
                                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                                if (market.profileUid in pending) LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }
                        val matching = market.filteredOffers(query, filter)
                        if (market.online && matching.isEmpty()) {
                            item(key = market.profileUid + "/empty") { Text("No matching models.", style = MaterialTheme.typography.bodyMedium) }
                        }
                        items(matching, key = { market.profileUid + "/" + it.id }) { offer ->
                            val selected = session.models.any {
                                it.key == selectedKey &&
                                    it.profileUid == market.profileUid &&
                                    it.authority == market.authority &&
                                    it.id in offer.modelIds
                            }
                            GatewayImageOfferRow(
                                market, offer, market.profileUid in pending, selected,
                                onInstall = { confirmation = ImageMarketConfirmation(market, offer, "install") },
                                onPause = { change(market, offer, "pause") },
                                onRemove = { confirmation = ImageMarketConfirmation(market, offer, "remove") },
                                onSelect = { choose(market, offer, false) },
                                onDefault = { choose(market, offer, true) },
                                onChooseModel = onChooseModel
                            )
                        }
                    }
                }
                TextButton(enabled = pending.isEmpty() && !refreshing, onClick = {
                    actionErrors = emptyMap()
                    revision++
                }) { Text("Refresh") }
            }
        }
    }

    confirmation?.let { confirmed ->
        val remove = confirmed.action == "remove"
        val verify = confirmed.action == "install" && confirmed.offer.canVerify
        val actionLabel = if (remove) {
            "Remove"
        } else if (verify) {
            "Verify"
        } else {
            "Install"
        }
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text("$actionLabel ${confirmed.offer.name}?") },
            text = {
                Text(
                    if (remove) {
                        "Remove this model's verified weights from ${confirmed.market.profileName}. Reusable components are kept."
                    } else if (verify) {
                        "Check the files on ${confirmed.market.profileName} against Gateway's approved catalog. Missing or invalid files will be downloaded. ${confirmed.offer.downloadLabel}."
                    } else {
                        "${confirmed.offer.downloadLabel} on ${confirmed.market.profileName}, including required components. ${confirmed.offer.license.ifBlank { "Check the model's license" }}. Memory needs vary with resolution and offloading." +
                            confirmed.offer.accessHelp.takeIf(String::isNotBlank)?.let { "\n\n$it" }.orEmpty()
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    val current = markets.singleOrNull { it.profileUid == confirmed.market.profileUid }
                    val offer = current?.offers?.singleOrNull { it.id == confirmed.offer.id }
                    if (current != null && offer != null && current.authority == confirmed.market.authority && current.permits(offer, confirmed.action)) {
                        change(current, offer, confirmed.action)
                    } else {
                        actionErrors = actionErrors + (confirmed.market.profileUid to "This model's status changed. Refresh and try again.")
                    }
                }) { Text(actionLabel) }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } }
        )
    }
    choices?.let { choice ->
        AlertDialog(
            onDismissRequest = { choices = null },
            title = { Text(if (choice.makeDefault) "Choose the default model" else "Choose an installed variant") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(choice.models, key = { it.key }) { model ->
                        TextButton(enabled = model.profileUid !in pending, onClick = {
                            choices = null
                            select(choice, model)
                        }) { Text(model.label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choices = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun GatewayImageOfferRow(
    market: GatewayImageMarket,
    offer: GatewayImageOffer,
    busy: Boolean,
    selected: Boolean,
    onInstall: () -> Unit,
    onPause: () -> Unit,
    onRemove: () -> Unit,
    onSelect: () -> Unit,
    onDefault: () -> Unit,
    onChooseModel: () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(offer.name, style = MaterialTheme.typography.titleSmall)
        Text(
            listOfNotNull(offer.speed.takeIf(String::isNotBlank), offer.memory.takeIf(String::isNotBlank)?.let { "Memory estimate: $it" })
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall
        )
        Text(listOf(offer.downloadLabel, offer.license).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        if (offer.accessHelp.isNotBlank() && offer.state == "available") {
            Text(offer.accessHelp, style = MaterialTheme.typography.bodySmall)
        }
        Text(offer.stateLabel, style = MaterialTheme.typography.labelMedium)
        if (offer.compatibilityMessage.isNotBlank()) Text(offer.compatibilityMessage, style = MaterialTheme.typography.bodySmall)
        if (offer.message.isNotBlank()) Text(offer.message, style = MaterialTheme.typography.bodySmall)
        offer.progress?.takeIf { offer.active || offer.state == "paused" }?.let { progress ->
            Text(progress.label, style = MaterialTheme.typography.bodySmall)
            val fraction = progress.fraction
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            } else if (offer.active && market.online) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                offer.installed -> {
                    if (offer.canVerify) TextButton(enabled = !busy && market.permits(offer, "install"), onClick = onInstall) { Text("Verify files") }
                    if (offer.canSelect) {
                        TextButton(enabled = market.online && !busy, onClick = onSelect) { Text(if (selected) "Selected" else "Use model") }
                        if (offer.family !in setOf("qwen-edit", "rembg", "withoutbg", "realesrgan")) {
                            TextButton(enabled = market.online && !busy, onClick = onDefault) { Text("Use as default") }
                        }
                    } else if (offer.modelIds.isEmpty() && offer.compatibility in setOf("compatible", "unverified")) {
                        TextButton(enabled = market.online && !busy, onClick = onChooseModel) { Text("Choose model") }
                    }
                    if (offer.removable) TextButton(enabled = !busy && market.permits(offer, "remove"), onClick = onRemove) { Text("Remove") }
                }
                offer.state == "installing" -> TextButton(enabled = !busy && market.permits(offer, "pause"), onClick = onPause) { Text("Pause") }
                offer.canInstall -> TextButton(enabled = !busy && market.permits(offer, "install"), onClick = onInstall) {
                    Text(if (offer.state in setOf("paused", "failed")) "Resume or retry" else "Install")
                }
            }
        }
        HorizontalDivider()
    }
}
