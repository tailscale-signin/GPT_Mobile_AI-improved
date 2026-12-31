package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlState
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayAddressEndpoint
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

internal fun gatewayDisplayAddress(raw: String): String =
    runCatching { gatewayAddressEndpoint(raw).authority }.getOrNull() ?: "Check PC address"

@Composable
internal fun GatewayConnectionNotice(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Text(message, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun GatewaySetupHeading(title: String, description: String) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(
            Brush.linearGradient(listOf(colors.primaryContainer, colors.primaryContainer.copy(alpha = .55f))),
            RoundedCornerShape(24.dp)
        ).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).background(colors.primary, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Computer, null, tint = colors.onPrimary)
            }
            Text(title, style = MaterialTheme.typography.headlineSmall, color = colors.onPrimaryContainer)
        }
        Text(description, style = MaterialTheme.typography.bodyMedium, color = colors.onPrimaryContainer)
    }
}

/** In-memory only. Keep a plain address available after a decline, never retain a submitted secret. */
internal class GatewayAddressInput {
    var expanded by mutableStateOf(false)
    var address by mutableStateOf("")
}

@Composable
internal fun GatewayManualAddress(busy: Boolean, input: GatewayAddressInput = remember { GatewayAddressInput() }, onConnect: (String, Boolean) -> Unit) {
    var expanded by input::expanded
    var address by input::address
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                expanded = !expanded
                address = ""
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gateway_manual")
        ) {
            Icon(Icons.Rounded.Link, null)
            Text(if (expanded) "Hide address" else "Enter PC address", Modifier.padding(start = 8.dp))
        }
        if (expanded) {
            val valid = remember(address) { runCatching { gatewayAddressEndpoint(address) }.isSuccess }
            val secret = '#' in address
            OutlinedTextField(
                value = address,
                onValueChange = { address = it.take(4096) },
                label = { Text("PC address") },
                placeholder = { Text("192.168.1.20") },
                supportingText = { Text(if (address.isBlank() || valid) "Enter an IP or Gateway URL. The default port is 8090." else "Enter a valid IP or Gateway URL.") },
                modifier = Modifier.fillMaxWidth().testTag("gateway_address"),
                enabled = !busy,
                singleLine = true,
                isError = address.isNotBlank() && !valid,
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri)
            )
            if (secret) {
                GatewayRequestActions(busy || !valid, privateLink = true) { useCode ->
                    val entered = address
                    address = ""
                    onConnect(entered, useCode)
                }
            } else {
                Button(onClick = { onConnect(address, false) }, enabled = !busy && valid, modifier = Modifier.fillMaxWidth()) {
                    Text("Connect")
                }
            }
        }
    }
}

@Composable
internal fun GatewayRequestActions(disabled: Boolean, privateLink: Boolean = false, request: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Button(onClick = { request(false) }, enabled = !disabled, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("gateway_request")) {
            Text(if (privateLink) "Connect to this PC" else "Send pairing request")
        }
        if (!privateLink) {
            TextButton(onClick = { request(true) }, enabled = !disabled, modifier = Modifier.testTag("gateway_use_code")) {
                Text("Use a pairing code instead")
            }
        }
    }
}

@Composable
internal fun GatewayApprovedOfflinePanel(profile: PlatformV2, busy: Boolean, retry: () -> Unit, leave: () -> Unit) {
    GatewaySetupHeading("Approved on Windows", profile.name.take(100) + " · " + gatewayDisplayAddress(profile.apiUrl))
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Waiting for PC settings", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
            Text("Check Wi-Fi and keep Gateway running. We’ll retry automatically using the approval you already gave.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = retry, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("gateway_retry_settings")) { Text("Retry now") }
            TextButton(onClick = leave, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("gateway_leave_approved")) { Text("Back to connections") }
            Text("You can return to this PC later. To remove access, open Devices on Windows.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun GatewaySavedConnections(profiles: List<PlatformV2>, busy: Boolean, select: (PlatformV2) -> Unit) {
    Text("Saved connections", style = MaterialTheme.typography.titleLarge)
    for (pc in profiles) {
        Surface(
            onClick = { select(pc) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("gateway_saved_${pc.uid}"),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Rounded.Computer, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(pc.name.take(100), style = MaterialTheme.typography.titleMedium)
                    Text(gatewayDisplayAddress(pc.apiUrl), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun GatewayApprovalPanel(profile: PlatformV2, state: GatewayControlState, busy: Boolean, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val waiting = state.phase == GatewayControlPhase.PAIRING
    GatewaySetupHeading(if (waiting) "Check your PC" else "Finishing pairing", profile.name.take(100) + " · " + gatewayDisplayAddress(profile.apiUrl))
    if (!waiting) return
    Surface(shape = RoundedCornerShape(22.dp), color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(state.message ?: "Waiting for approval", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
            state.deviceFingerprint?.let { fingerprint ->
                val short = fingerprint.length == 14
                Text(
                    if (short) fingerprint else fingerprint.chunked(8).joinToString(" "),
                    modifier = Modifier.testTag("gateway_phone_key_fingerprint"),
                    color = colors.primary,
                    style = if (short) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
                Text(
                    if (short) "Compare these three groups with the Windows popup. Choose “Approve and remember” only if they match." else "Compare this phone’s key fingerprint in Devices before approving.",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            state.pairingExpiresAt?.let { GatewayExpiry(it) }
        }
    }
    Text("Missed the popup? Open Devices in Windows Gateway. Keep this screen open to finish automatically.", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    OutlinedButton(onClick = onCancel, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gateway_cancel_pairing")) {
        Text("Cancel request")
    }
}

@Composable
private fun GatewayExpiry(expiresAt: Long) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun remaining() = (expiresAt - System.currentTimeMillis() / 1000).coerceAtLeast(0)
    var seconds by remember(expiresAt) { mutableLongStateOf(remaining()) }
    LaunchedEffect(lifecycle, expiresAt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                seconds = remaining()
                if (seconds > 0) delay(1_000)
            } while (seconds > 0)
        }
    }
    Text(
        if (seconds > 0) "Expires in ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else "Request expired",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun GatewayPcSummary(profile: PlatformV2, state: GatewayControlState?, account: Boolean, shared: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val snapshot = state?.snapshot
    val status = if (shared) {
        "Connected · Key-free network"
    } else {
        when (state?.phase) {
            null -> "Checking connection…"
            GatewayControlPhase.UNPAIRED -> if (account) "Account connected" else "Pairing needed"
            GatewayControlPhase.PAIRING -> "Waiting for approval"
            GatewayControlPhase.LIVE -> when {
                state.revocationPending -> "Checking access"
                snapshot?.pending?.isNotEmpty() == true -> "Settings need attention"
                snapshot?.hostRequests?.any { it.status == "waiting_pc" } == true -> "Waiting for PC review"
                snapshot?.role == "viewer" -> "Connected · View only"
                else -> "Connected"
            }
            GatewayControlPhase.SAVING -> "Applying settings…"
            GatewayControlPhase.RECONCILING -> "Checking the original change"
            GatewayControlPhase.STALE -> if (state.awaitingFirstSettings) "Approved · Waiting for PC settings" else "Offline · Last known settings"
            GatewayControlPhase.CONFLICT -> "Settings changed on the PC"
            GatewayControlPhase.REVOKED -> "Access revoked"
        }
    }
    Surface(shape = RoundedCornerShape(22.dp), color = colors.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.Computer, null, Modifier.size(32.dp), tint = colors.primary)
                Column(Modifier.weight(1f)) {
                    Text(status, Modifier.testTag("gateway_pc_status").semantics { liveRegion = LiveRegionMode.Polite }, color = colors.primary, style = MaterialTheme.typography.labelLarge)
                    Text(profile.name.take(120), style = MaterialTheme.typography.titleLarge)
                    Text(gatewayDisplayAddress(profile.apiUrl), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (profile.model.isNotBlank()) Text("Model · ${profile.model}", style = MaterialTheme.typography.bodyMedium)
            if (!shared) state?.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (snapshot != null) {
                var details by remember(profile.uid, profile.apiUrl) { mutableStateOf(false) }
                TextButton(onClick = { details = !details }) { Text(if (details) "Hide details" else "Connection details") }
                if (details) {
                    Text("${snapshot.role} · Revision ${snapshot.revision} · ${snapshot.installationId.takeLast(12)}", style = MaterialTheme.typography.bodySmall)
                    state.targetEndpoint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    state.receivedAtMillis?.let { Text("Last confirmed ${DateFormat.getDateTimeInstance().format(Date(it))}", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
