package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.studio.GatewayImageMarket
import dev.chungjungsoo.gptmobile.studio.GatewayImageOffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun GatewayImageMarketDialog(session: StudioSession, onDismiss: () -> Unit, onRefresh: () -> Unit) {
    val scope = rememberCoroutineScope()
    var markets by remember { mutableStateOf<List<GatewayImageMarket>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<GatewayImageMarket, GatewayImageOffer>?>(null) }
    var revision by remember { mutableStateOf(0) }
    LaunchedEffect(revision) {
        try {
            loading = true
            error = null
            markets = session.imageMarkets()
            loading = false
            while (markets.any { market -> market.offers.any { it.state == "installing" } }) {
                delay(3000)
                markets = session.imageMarkets()
            }
            if (revision > 0) onRefresh()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to reach Gateway. Check the connection and refresh."
        } finally {
            loading = false
        }
    }
    fun change(market: GatewayImageMarket, offer: GatewayImageOffer, action: String) {
        scope.launch {
            loading = true
            try {
                val updated = session.changeImageMarket(market, action, offer.id)
                markets = markets.map { if (it.profileUid == updated.profileUid) updated else it }
                revision++
                onRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Gateway could not confirm the action. Refresh before retrying."
            } finally {
                loading = false
            }
        }
    }
    FadingDialog(onDismissRequest = onDismiss) {
        Surface(modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(18.dp)) {
                Row {
                    Text("Gateway model marketplace", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Text("Models run on your Windows PC. Downloads can use many gigabytes.")
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!loading && markets.isEmpty()) Text("No compatible Gateway found. Update or connect your Gateway.")
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    markets.forEach { market ->
                        item(key = market.profileUid) {
                            Text(market.profileName, style = MaterialTheme.typography.titleMedium)
                            if (market.hardware.isNotBlank()) Text(market.hardware, style = MaterialTheme.typography.bodySmall)
                            if (!market.managed) Text("Enable the managed Image Studio renderer on this PC to install models.")
                        }
                        items(market.offers, key = { market.profileUid + "/" + it.id }) { offer ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Text(offer.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${offer.speed} · Memory: ${offer.memory} · ~${offer.downloadGB} GB · ${offer.license}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (offer.message.isNotBlank()) Text(offer.message, style = MaterialTheme.typography.bodySmall)
                                when (offer.state) {
                                    "installed" -> Text("Installed")
                                    "installing" -> TextButton(enabled = !loading, onClick = { change(market, offer, "pause") }) { Text("Pause") }
                                    else -> TextButton(enabled = market.managed && !loading, onClick = { confirm = market to offer }) {
                                        Text(if (offer.state in setOf("paused", "failed")) "Resume or retry" else "Install")
                                    }
                                }
                            }
                        }
                    }
                }
                TextButton(enabled = !loading, onClick = { revision++ }) { Text("Refresh") }
            }
        }
    }
    confirm?.let { (market, offer) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Install ${offer.name}?") },
            text = { Text("Download the model and its components to ${market.profileName}. Review the ${offer.license} license before installing.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    change(market, offer, "install")
                }) { Text("Install") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}
