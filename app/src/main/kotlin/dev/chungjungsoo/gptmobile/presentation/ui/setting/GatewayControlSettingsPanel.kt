package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlField
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlPhase
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlState
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairingLink
import dev.chungjungsoo.gptmobile.data.network.gateway.offersPlugins
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.util.PERMISSION_ACCESS_LOCAL_NETWORK
import dev.chungjungsoo.gptmobile.util.requiresLocalNetworkAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Gateway setup and owner controls stay in Settings; engineering runs automatically when ready. */
@Composable
internal fun GatewayControlSettingsDialog(onDismiss: () -> Unit, initialProfileUid: String? = null, initialPairingLink: String? = null, model: GatewayControlViewModel = hiltViewModel()) {
    val profiles by model.profiles.collectAsStateWithLifecycle()
    val states by model.states.collectAsStateWithLifecycle()
    val automatic by model.automatic.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingConnect by remember { mutableStateOf<(() -> Unit)?>(null) }
    var permissionDenied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val operation = pendingConnect
        pendingConnect = null
        permissionDenied = !allowed
        if (allowed) operation?.invoke()
    }
    fun manualConnect(address: String, operation: () -> Unit) {
        model.clearError()
        if (Build.VERSION.SDK_INT >= 37 &&
            requiresLocalNetworkAccess(address) &&
            ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingConnect = operation
            permission.launch(PERMISSION_ACCESS_LOCAL_NETWORK)
        } else {
            permissionDenied = false
            operation()
        }
    }
    val exclusiveConnections by model.exclusiveConnections.collectAsStateWithLifecycle()
    val sharedConnections by model.sharedConnections.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val codePrompt by model.codePrompt.collectAsStateWithLifecycle()
    var selected by rememberSaveable(initialProfileUid, initialPairingLink) { mutableStateOf(initialProfileUid) }
    var addConnection by rememberSaveable { mutableStateOf(false) }
    val manualInput = remember(initialProfileUid, initialPairingLink, addConnection) { GatewayAddressInput() }
    var menu by remember { mutableStateOf(false) }
    val linkedAddress = remember(initialPairingLink) {
        initialPairingLink?.let { runCatching { GatewayPairingLink.parse(it, System.currentTimeMillis() / 1000).profileEndpoint }.getOrNull() }
    }
    val pending by model.pendingPc.collectAsStateWithLifecycle()
    val connected by model.connectedUid.collectAsStateWithLifecycle()
    LaunchedEffect(connected, profiles) {
        val uid = connected ?: return@LaunchedEffect
        if (profiles.any { it.uid == uid }) {
            selected = uid
            addConnection = false
            manualInput.address = ""
            manualInput.expanded = false
            model.consumeConnection(uid)
        }
    }
    val profile = pending ?: when {
        addConnection -> null
        selected != null -> profiles.singleOrNull { it.uid == selected }
        linkedAddress != null -> profiles.singleOrNull { it.apiUrl.trimEnd('/') == linkedAddress }
        else -> profiles.singleOrNull()
    }
    val state = profile?.let { states[it.uid] }
    val waiting = pending != null || state?.phase == GatewayControlPhase.PAIRING
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val readingFirstSettings = state?.awaitingFirstSettings == true
    LaunchedEffect(profile, lifecycle, waiting, codePrompt, readingFirstSettings) {
        if (profile == null || codePrompt != null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                model.refresh(profile)
                delay(
                    when {
                        readingFirstSettings -> 5_000L
                        waiting -> 2_000L
                        model.states.value[profile.uid]?.phase == GatewayControlPhase.RECONCILING -> 5_000L
                        else -> 30_000L
                    }
                )
            }
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(profile?.uid, addConnection) { if (scroll.value != 0) scroll.animateScrollTo(0) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight(0.96f).imePadding(),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Gateway", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            when {
                                waiting -> "Pairing…"
                                busy -> "Checking connection…"
                                profile != null && connected == profile.uid -> "Connected · ${profile.name}"
                                profile != null -> profile.name
                                else -> "Add a PC"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (!waiting && initialPairingLink == null && profiles.isNotEmpty()) {
                        TextButton(onClick = {
                            addConnection = !addConnection
                            model.clearError()
                            permissionDenied = false
                        }, enabled = !busy, modifier = Modifier.testTag("gateway_add_pc")) {
                            Text(if (addConnection) "My PCs" else "Add PC")
                        }
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close Gateway settings") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider()
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) content@{
                    val notice = when {
                        permissionDenied -> "Local network access is off. Choose Find my PC, or allow local network access in Android settings."
                        codePrompt == null -> error
                        else -> null
                    }
                    if (notice != null) GatewayConnectionNotice(notice)
                    if (pending != null && profile != null && readingFirstSettings) {
                        GatewayApprovedOfflinePanel(profile, busy, retry = { model.refresh(profile, forceNetwork = true) }, leave = { model.leaveApprovedPc(profile) })
                        return@content
                    }
                    if (waiting && profile != null && state != null) {
                        GatewayApprovalPanel(profile, state, busy) { model.cancelPairing(profile, state.deviceFingerprint) }
                        return@content
                    }
                    if (profiles.isNotEmpty() && !addConnection && initialPairingLink == null && profile == null) {
                        GatewaySavedConnections(profiles, busy) { pc ->
                            selected = pc.uid
                            permissionDenied = false
                            model.clearError()
                        }
                        GatewayAutomaticModeRow(automatic, busy, model::setAutomatic)
                        return@content
                    }
                    if (profiles.isNotEmpty() && !addConnection && linkedAddress == null && (profiles.size > 1 || profile == null)) {
                        Box {
                            OutlinedButton(onClick = { menu = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                Text(if (profile != null) "Switch PC" else "Choose a saved PC")
                            }
                            DropdownMenu(menu, { menu = false }) {
                                profiles.forEach { candidate ->
                                    DropdownMenuItem(text = {
                                        Column {
                                            Text(candidate.name.take(120))
                                            Text(gatewayDisplayAddress(candidate.apiUrl), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }, onClick = {
                                        selected = candidate.uid
                                        model.clearError()
                                        permissionDenied = false
                                        menu = false
                                    })
                                }
                            }
                        }
                    }
                    if (linkedAddress != null && profile == null) {
                        GatewaySetupHeading("PC invitation", gatewayDisplayAddress(linkedAddress))
                        Button(onClick = {
                            manualConnect(linkedAddress) { model.connectAddress(linkedAddress, initialPairingLink) }
                        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Connect to this PC") }
                        return@content
                    }
                    if (profile == null) {
                        if (initialPairingLink == null) {
                            GatewaySetupHeading("Connect your PC", "Open Windows Gateway in Open Network mode on your trusted network. Select your PC or enter its address.")
                            if (automatic != null) {
                                NearbyGatewayPicker(automatic == true, busy) { pc, useCode ->
                                    permissionDenied = false
                                    model.connectNearby(pc, useCode)
                                }
                            }
                            GatewayManualAddress(busy, manualInput) { address, useCode ->
                                manualConnect(address) { model.connectAddress(address, useCode = useCode) }
                            }
                            GatewayAutomaticModeRow(automatic, busy, model::setAutomatic)
                            GatewayWindowsInstaller()
                        } else if (profiles.isEmpty()) {
                            Text("This invitation needs a saved PC. Add its address in Gateway settings first.")
                        }
                        return@content
                    }
                    val direct by model.direct.collectAsStateWithLifecycle()
                    val overviews by model.networkOverview.collectAsStateWithLifecycle()
                    val profileKey = profile.uid to profile.apiUrl
                    val unpaired = state?.phase == GatewayControlPhase.UNPAIRED && initialPairingLink == null
                    val admission = direct[profileKey]?.takeIf { unpaired }
                    val overview = overviews[profileKey]?.takeIf { unpaired }
                    val shared = profileKey in sharedConnections
                    GatewayPcSummary(profile, state, admission != null, shared = shared)
                    if (shared && initialPairingLink == null) {
                        Text("Connected through the trusted network. Chat and Image Studio can use this PC without a key or pairing.")
                        GatewayAutomaticModeRow(automatic, busy, model::setAutomatic)
                        TextButton(onClick = { model.refresh(profile, forceNetwork = true) }, enabled = !busy) { Text("Refresh connection") }
                        return@content
                    }
                    if (state == null && initialPairingLink == null) {
                        TextButton(onClick = { model.refresh(profile, forceNetwork = true) }, enabled = !busy) { Text("Check connection") }
                        return@content
                    }
                    if (initialPairingLink == null && state?.phase in setOf(GatewayControlPhase.UNPAIRED, GatewayControlPhase.REVOKED) && admission == null) {
                        GatewayRequestActions(busy) { useCode ->
                            manualConnect(profile.apiUrl) { model.connectAddress(profile.apiUrl, useCode = useCode, savedUid = profile.uid) }
                        }
                    }
                    if (initialPairingLink == null) {
                        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                                GatewayAutomaticModeRow(automatic, busy, model::setAutomatic)
                                // A revoked or disconnected PC must never trap an existing exclusive route.
                                val required = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl) in exclusiveConnections
                                if (required || (!unpaired || admission != null) && state?.phase != GatewayControlPhase.REVOKED) {
                                    HorizontalDivider()
                                    GatewayExclusiveModeRow(profile, exclusiveConnections, busy, model::setExclusive)
                                }
                            }
                        }
                    }
                    if (admission != null) {
                        Text("Gateway engineering", style = MaterialTheme.typography.titleMedium)
                        Text(if (admission.enabled) "Ready for engineering jobs" else "Gateway setup needed")
                        if (!admission.enabled) Text("Complete setup on the PC, then refresh readiness.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { model.refresh(profile, forceNetwork = true) }, enabled = !busy) { Text("Refresh readiness") }
                    } else {
                        if (state?.phase == GatewayControlPhase.LIVE && profile.model.isBlank()) {
                            val choices by model.modelChoices.collectAsStateWithLifecycle()
                            val options = choices[profileKey]
                            val title = when {
                                options == null -> "Checking available models…"
                                options.isEmpty() -> "No models found on this PC"
                                else -> "Choose a Gateway model"
                            }
                            Text(title, style = MaterialTheme.typography.titleMedium)
                            options.orEmpty().forEach { id ->
                                OutlinedButton(onClick = { model.chooseModel(profile, id) }, enabled = !busy) { Text(id) }
                            }
                            if (options.isNullOrEmpty()) TextButton(onClick = { model.refresh(profile, forceNetwork = true) }, enabled = !busy) { Text("Refresh models") }
                        }
                        GatewayControlSettingsContent(profile, state ?: GatewayControlState(targetName = profile.name), busy, model, initialPairingLink)
                        if (overview != null) GatewayNetworkOverview(overview)
                    }
                }
            }
        }
    }
    codePrompt?.let { prompt ->
        GatewayPairingCodeDialog(prompt, busy, error, model::dismissPairingCode) { code -> model.submitPairingCode(prompt, code) }
    }
}

private val sharedSettingLabels = listOf(
    "listen_port" to "Gateway port",
    "workers" to "Workers",
    "active_chats" to "Active chat limit",
    "batch_mode" to "Batch mode",
    "local_validation_workers" to "Validation workers",
    "public_repository_maps" to "Public repository maps",
    "mcp_configured" to "MCP configuration file selected",
    "shutdown_seconds" to "Shutdown grace (seconds)",
    "start_at_login" to "Start at sign-in",
    "update_mode" to "Update policy",
    "update_interval_hours" to "Update interval (hours)",
    "debug_mode" to "Diagnostic logging"
)

@Composable
private fun GatewayNetworkOverview(overview: JsonObject) {
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.Computer, null)
                Text("Server settings · view only", style = MaterialTheme.typography.titleMedium)
            }
            sharedSettingLabels.forEach { (key, label) ->
                val value = overview[key] as? JsonPrimitive ?: return@forEach
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(value.booleanOrNull?.let { if (it) "On" else "Off" } ?: value.content.take(40), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun GatewayControlSettingsContent(profile: PlatformV2, state: GatewayControlState, busy: Boolean, model: GatewayControlViewModel, initialPairingLink: String? = null) {
    var pairLink by remember(profile.uid, initialPairingLink) { mutableStateOf(initialPairingLink.orEmpty()) }
    var showPairing by remember(profile.uid, initialPairingLink) { mutableStateOf(initialPairingLink != null && !state.writable) }
    var engineeringConfirmation by remember(profile.uid) { mutableStateOf(false) }
    var revokeConfirmation by remember(profile.uid) { mutableStateOf(false) }
    val snapshot = state.snapshot
    val target = Triple(profile.uid, snapshot?.installationId, snapshot?.principalId)
    var draft by remember(target, profile.apiUrl) { mutableStateOf<Map<String, JsonElement>>(emptyMap()) }
    var draftRevision by remember(target, profile.apiUrl) { mutableStateOf<Long?>(null) }
    LaunchedEffect(snapshot?.revision, state.phase) {
        if (state.phase == GatewayControlPhase.LIVE && draft.isNotEmpty() && draft.all { (field, value) -> snapshot?.desired?.get(field) == value }) {
            draft = emptyMap()
            draftRevision = null
        }
    }
    LaunchedEffect(state.writable) {
        if (state.writable) {
            showPairing = false
            pairLink = ""
        }
    }
    val live = state.writable && !busy
    if (!showPairing && state.phase in setOf(GatewayControlPhase.UNPAIRED, GatewayControlPhase.REVOKED)) {
        TextButton(onClick = { showPairing = true }, enabled = !busy) { Text("Use an invitation link") }
    }
    if (showPairing) {
        Text("Paste the invitation from the PC’s device access settings.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            pairLink,
            { if (it.length <= 4096) pairLink = it },
            label = { Text("Connection link") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().testTag("gateway_pairing_link"),
            enabled = !busy
        )
        val preview = remember(pairLink) { runCatching { GatewayPairingLink.parse(pairLink, System.currentTimeMillis() / 1000) }.getOrNull() }
        preview?.let {
            Text(it.endpoint, style = MaterialTheme.typography.bodySmall)
        }
        Row {
            OutlinedButton(onClick = {
                val submitted = pairLink
                pairLink = ""
                showPairing = false
                model.pair(profile, submitted)
            }, enabled = preview != null && !busy) { Text("Connect") }
        }
    }
    if (state.phase == GatewayControlPhase.STALE && !showPairing) {
        TextButton(onClick = { model.refresh(profile) }) { Text("Reconnect") }
    }
    if (snapshot != null && state.phase !in setOf(GatewayControlPhase.UNPAIRED, GatewayControlPhase.PAIRING)) {
        val desiredEngineering = snapshot.desired["engineering_enabled"] == JsonPrimitive(true)
        val effectiveEngineering = snapshot.effective["engineering_enabled"] == JsonPrimitive(true)
        OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Gateway engineering", style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        state.phase == GatewayControlPhase.REVOKED || state.revocationPending || snapshot.role != "owner" -> "Owner access required"
                        state.phase != GatewayControlPhase.LIVE -> "Readiness awaiting confirmation"
                        !state.engineeringBindingConfirmed -> "Confirm this phone’s owner access"
                        effectiveEngineering -> "Ready for engineering jobs"
                        else -> "Gateway setup needed"
                    },
                    modifier = Modifier.testTag("gateway_engineering_readiness")
                )
                Text(
                    when {
                        state.phase != GatewayControlPhase.LIVE || state.revocationPending -> "Refresh this connection to check the PC’s current readiness and access."
                        snapshot.role != "owner" -> "Connect this phone to the PC’s owner account in Gateway settings."
                        !desiredEngineering -> "Update Gateway on the PC, then refresh readiness. Engineering is available automatically after setup."
                        !state.engineeringBindingConfirmed -> "Review the selected PC before this phone submits new jobs."
                        !effectiveEngineering -> "Complete the PC prerequisites below, then refresh confirmed state."
                        else -> "Engineering runs automatically for connected repositories. You can stop individual jobs from their task controls."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (!state.engineeringBindingConfirmed && state.writable && "engineering_enabled" in snapshot.writableFields) {
                    TextButton(onClick = { engineeringConfirmation = true }, enabled = !busy) { Text("Confirm this phone") }
                }
            }
        }
        if (snapshot.role == "owner" && snapshot.capabilities["marketplace.v1"] == JsonPrimitive(true) && "update_mode" in snapshot.writableFields) {
            key(target, profile.apiUrl) {
                GatewayMarketplaceCard(profile, snapshot, model, state.writable, busy)
            }
        }
        if (state.readRouteRegistrationAllowed) {
            var readAddress by remember(profile.uid) { mutableStateOf("") }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Other addresses for saved-task reads", style = MaterialTheme.typography.titleMedium)
                    Text("Verify another HTTPS address for this paired PC. You can then choose it from a saved task. The task keeps its original account and execution owner.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(readAddress, { if (it.length <= 2048) readAddress = it }, label = { Text("Alternate HTTPS address") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("gateway_read_route_address"))
                    OutlinedButton(onClick = { model.qualifyReadRoute(profile, readAddress) }, enabled = !busy && readAddress.isNotBlank()) { Text("Verify address") }
                    state.qualifiedReadRoutes.forEach { route ->
                        Text(route.endpoint, style = MaterialTheme.typography.bodySmall)
                        Text("Verified until ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(route.expiresAtMillis))}", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { model.removeReadRoute(profile, route.id) }, enabled = !busy) { Text("Remove address") }
                    }
                }
            }
        }
        snapshot.updates?.let { update ->
            OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Gateway updates", style = MaterialTheme.typography.titleMedium)
                    Text("Installed ${update.installed} · ${update.state.replace('-', ' ')}")
                    if (update.state == "retrying") {
                        val target = update.available?.let { "version $it" } ?: "the selected version"
                        Text(
                            if (live) {
                                "The transfer was interrupted. Gateway will retry $target automatically and wait for active jobs to finish before installing."
                            } else {
                                "Gateway scheduled a retry for $target. Reconnect to check its progress."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        update.available?.let { Text("Available $it", style = MaterialTheme.typography.bodySmall) }
                    }
                    if ("update_mode" in snapshot.writableFields) {
                        val ready = live && update.state !in setOf("checking", "downloading", "waiting-for-idle", "validating", "retrying")
                        OutlinedButton(onClick = { model.updateGateway(profile) }, enabled = ready) { Text("Check for updates") }
                        if (update.available != null && update.state == "available") {
                            OutlinedButton(onClick = { model.updateGateway(profile, update.available) }, enabled = ready) { Text("Install ${update.available} when idle") }
                        }
                    }
                }
            }
        }
        var advanced by rememberSaveable(profile.uid) { mutableStateOf(false) }
        val groups = listOf(
            Triple("Models and capacity", Icons.Rounded.Storage, listOf(GatewayControlField.BACKEND, GatewayControlField.MODEL, GatewayControlField.WORKERS, GatewayControlField.ACTIVE_CHATS, GatewayControlField.LLAMA_STARTUP)),
            Triple("Execution and diagnostics", Icons.Rounded.Tune, listOf(GatewayControlField.BATCH, GatewayControlField.VALIDATION_WORKERS, GatewayControlField.VALIDATION_PROFILE, GatewayControlField.MAPS, GatewayControlField.DIAGNOSTICS)),
            Triple("Startup and updates", Icons.Rounded.Refresh, listOf(GatewayControlField.STARTUP, GatewayControlField.UPDATE_MODE, GatewayControlField.UPDATE_INTERVAL))
        )
        for ((title, icon, fields) in groups) {
            var expanded by rememberSaveable(profile.uid, title) { mutableStateOf(false) }
            val available = fields.filter {
                it.wire in snapshot.desired && (it != GatewayControlField.LLAMA_STARTUP || snapshot.offersLlamaStartup())
            }
            if (available.isEmpty()) continue
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                        Icon(icon, null)
                        Text(title, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
                        Text(if (expanded) "Hide" else "Show")
                    }
                    if (expanded) {
                        available.forEach { field ->
                            val value = draft[field.wire] ?: snapshot.desired.getValue(field.wire)
                            if (field == GatewayControlField.LLAMA_STARTUP) {
                                val confirmed = snapshot.desired[field.wire] as? JsonObject ?: return@forEach
                                val proposed = value as? JsonObject ?: return@forEach
                                // A newer revision or different PC must invalidate the open, unreviewed editor.
                                key(target, profile.apiUrl, snapshot.revision) {
                                    GatewayLlamaLaunchEditor(
                                        confirmed = confirmed,
                                        requested = proposed,
                                        enabled = live && (draftRevision == null || draftRevision == snapshot.revision)
                                    ) { next ->
                                        draft = if (next == confirmed) draft - field.wire else draft + (field.wire to next)
                                        draftRevision = if (draft.isEmpty()) null else draftRevision ?: snapshot.revision
                                    }
                                }
                                return@forEach
                            }
                            val choices = when (field) {
                                GatewayControlField.VALIDATION_PROFILE -> snapshot.validationProfiles
                                GatewayControlField.BACKEND -> snapshot.approvedBackends.associateWith { it }
                                else -> field.choices.associateWith { it.replaceFirstChar(Char::uppercase) }
                            }
                            GatewayControlFieldEditor(field, value, snapshot.effective[field.wire], live && field.wire in snapshot.writableFields, choices) { newValue ->
                                draft = if (newValue == snapshot.desired[field.wire]) draft - field.wire else draft + (field.wire to newValue)
                                draftRevision = if (draft.isEmpty()) null else draftRevision ?: snapshot.revision
                            }
                        }
                    }
                }
            }
        }
        if (snapshot.capabilities["connectionSettings.v1"] == JsonPrimitive(true)) {
            GatewayHostConnectionEditor(profile, live, busy, model)
        }
        if ("host_request" in snapshot.writableFields || snapshot.principalId.startsWith("paired:")) {
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide device access" else "Device access") }
        }
        val serverModel = (snapshot.desired["model"] as? JsonPrimitive)?.content.orEmpty().ifBlank { profile.model }
        if (serverModel.isNotBlank() && profile.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) {
            val automatic by model.modelStatus.collectAsStateWithLifecycle()
            var preparationMessage by remember(profile.uid, profile.apiUrl, serverModel, snapshot.effective["backend"]) { mutableStateOf("") }
            OutlinedButton(
                onClick = { model.prepareModel(profile, serverModel) { preparationMessage = it } },
                enabled = live && snapshot.desired["backend"] == snapshot.effective["backend"] && draft.isEmpty()
            ) { Text("Prepare model · $serverModel") }
            val observed = preparationMessage.ifBlank { automatic[profile.uid].orEmpty() }
            if (observed.isNotBlank()) Text(observed, style = MaterialTheme.typography.bodyMedium)
        }
        snapshot.pending.forEach { pending ->
            OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(GatewayControlField.fromWire(pending.field)?.label ?: "Gateway prerequisite", style = MaterialTheme.typography.titleSmall)
                    Text(pending.reason, style = MaterialTheme.typography.bodySmall)
                    if (pending.blockingJobs.isNotEmpty()) Text("Waiting for jobs: ${pending.blockingJobs.joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (draft.isNotEmpty()) {
            Text(if (draft.size == 1) "1 unsaved change" else "${draft.size} unsaved changes", style = MaterialTheme.typography.titleSmall)
            if (draftRevision != snapshot.revision || state.phase == GatewayControlPhase.CONFLICT) {
                Text("The PC has a newer revision. Compare requested and effective values before applying your draft.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    draftRevision = snapshot.revision
                    model.refresh(profile)
                }, enabled = !busy) { Text("Keep draft for this revision") }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = {
                    val changes = JsonObject(draft)
                    val revision = requireNotNull(draftRevision)
                    model.apply(profile, revision, changes)
                }, enabled = live && draftRevision == snapshot.revision && runCatching { snapshot.validateChanges(JsonObject(draft)) }.isSuccess) { Text("Apply settings") }
                TextButton(onClick = {
                    draft = emptyMap()
                    draftRevision = null
                }, enabled = !busy) { Text("Discard draft") }
            }
        }
        if (advanced && "host_request" in snapshot.writableFields) {
            var requestMenu by remember(profile.uid) { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { requestMenu = true }, enabled = live && snapshot.hostRequests.none { it.status == "waiting_pc" }) { Text("Request PC review") }
                DropdownMenu(requestMenu, { requestMenu = false }) {
                    GatewayControlField.HOST_REQUEST.choices.forEach { request ->
                        DropdownMenuItem(text = { Text(request) }, onClick = {
                            requestMenu = false
                            model.apply(profile, snapshot.revision, JsonObject(mapOf("host_request" to JsonPrimitive(request))))
                        })
                    }
                }
            }
            Text("Sends a review note to the PC. Network access, setup and restart decisions are made there.", style = MaterialTheme.typography.bodySmall)
        }
        snapshot.hostRequests.forEach { request ->
            OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(request.request, style = MaterialTheme.typography.titleSmall)
                    Text(if (request.status == "waiting_pc") "Waiting for local PC review" else "Marked reviewed on the PC", style = MaterialTheme.typography.bodySmall)
                    Text("Requested ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date((request.createdAt * 1000).toLong()))}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (advanced && snapshot.principalId.startsWith("paired:") && snapshot.role == "owner") TextButton(onClick = { revokeConfirmation = true }, enabled = !busy && state.phase !in setOf(GatewayControlPhase.REVOKED, GatewayControlPhase.RECONCILING)) { Text("Revoke this phone") }
    }
    state.pendingCommand?.let { pending ->
        OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Original change awaiting confirmation", style = MaterialTheme.typography.titleSmall)
                Text("PC: ${state.targetEndpoint ?: profile.name} · installation ${pending.installationId.takeLast(12)}", style = MaterialTheme.typography.bodySmall)
                pending.changes.forEach { (field, value) ->
                    val summary = if (field == GatewayControlField.LLAMA_STARTUP.wire) launchSettingsSummary(value) else (value as? JsonPrimitive)?.content.orEmpty()
                    Text("${GatewayControlField.fromWire(field)?.label ?: field} · $summary", style = MaterialTheme.typography.bodySmall)
                }
                Text("Checks whether this change already reached the PC before retrying it. Refresh alone never resends it.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { model.retryPending(profile, state) }, enabled = !busy && state.phase == GatewayControlPhase.RECONCILING && snapshot != null && state.targetEndpoint != null) { Text("Retry original change") }
            }
        }
    }
    if (state.phase !in setOf(GatewayControlPhase.UNPAIRED, GatewayControlPhase.STALE)) {
        OutlinedButton(onClick = { model.refresh(profile) }, enabled = !busy) { Text(if (busy) "Checking…" else "Refresh confirmed state") }
    }
    if (engineeringConfirmation && snapshot != null) {
        AlertDialog(
            onDismissRequest = { engineeringConfirmation = false },
            title = { Text("Confirm owner for ${profile.name.take(80)}?") },
            text = { Text("This links new engineering work to your paired owner on ${state.targetEndpoint ?: profile.name} (installation ${snapshot.installationId.takeLast(12)}). Your inference model stays selected. Repository permissions, host prerequisites and job approvals still apply. Other unpaired devices receive no grant.") },
            confirmButton = {
                TextButton(onClick = {
                    engineeringConfirmation = false
                    model.apply(profile, snapshot.revision, JsonObject(mapOf("engineering_enabled" to JsonPrimitive(true))), confirmEngineering = true)
                }, enabled = live) { Text("Confirm owner") }
            },
            dismissButton = { TextButton(onClick = { engineeringConfirmation = false }) { Text("Cancel") } }
        )
    }
    if (revokeConfirmation) {
        AlertDialog(
            onDismissRequest = { revokeConfirmation = false },
            title = { Text("Revoke control access on this phone?") },
            text = { Text("${profile.name.take(120)} will revoke this phone’s access. You can reconnect from Connect phone on the PC.") },
            confirmButton = {
                TextButton(onClick = {
                    revokeConfirmation = false
                    model.revoke(profile)
                }) { Text("Revoke access") }
            },
            dismissButton = { TextButton(onClick = { revokeConfirmation = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun GatewayControlFieldEditor(field: GatewayControlField, requested: JsonElement, effective: JsonElement?, enabled: Boolean, choices: Map<String, String>, onChange: (JsonElement) -> Unit) {
    val value = (requested as? JsonPrimitive)?.content.orEmpty()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            field.boolean -> Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(field.label, Modifier.weight(1f))
                Switch((requested as? JsonPrimitive)?.booleanOrNull == true, { onChange(JsonPrimitive(it)) }, enabled = enabled)
            }
            field.choices.isNotEmpty() || field in setOf(GatewayControlField.VALIDATION_PROFILE, GatewayControlField.BACKEND) -> {
                var expanded by remember(field) { mutableStateOf(false) }
                Text(field.label, style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled && choices.isNotEmpty()) { Text(choices[value] ?: if (field == GatewayControlField.BACKEND) value else value.replaceFirstChar(Char::uppercase)) }
                    DropdownMenu(expanded, { expanded = false }) {
                        choices.forEach { (choice, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                expanded = false
                                onChange(JsonPrimitive(choice))
                            })
                        }
                    }
                }
                if (field == GatewayControlField.VALIDATION_PROFILE) {
                    Text(if (choices.isEmpty()) "Approve a repository validation profile on the PC first." else "Only profiles approved on this PC for your repositories are available.", style = MaterialTheme.typography.bodySmall)
                    if (value.length == 64) Text("Profile hash: $value", style = MaterialTheme.typography.bodySmall)
                }
                if (field == GatewayControlField.BACKEND) Text("Choose a backend approved on the PC. The PC checks its connection before activating it.", style = MaterialTheme.typography.bodySmall)
            }
            else -> OutlinedTextField(
                value,
                { text ->
                    if (field.minimum != null) {
                        if (text.isEmpty()) {
                            onChange(JsonPrimitive(""))
                        } else {
                            text.toIntOrNull()?.let { onChange(JsonPrimitive(it)) }
                        }
                    } else if (text.length <= 512) {
                        onChange(JsonPrimitive(text))
                    }
                },
                label = { Text(field.label) },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                supportingText = { if (field.minimum != null) Text("${field.minimum}–${field.maximum}") else Text("Only a backend or model already approved on this PC can activate.") }
            )
        }
        val effectiveValue = (effective as? JsonPrimitive)?.content
        Text("Effective: ${effectiveValue?.let { choices[it] } ?: effectiveValue ?: "Not confirmed"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun GatewayHostConnectionEditor(profile: PlatformV2, live: Boolean, busy: Boolean, model: GatewayControlViewModel) {
    var expanded by rememberSaveable(profile.uid) { mutableStateOf(false) }
    var original by remember(profile.uid, profile.apiUrl) { mutableStateOf<JsonObject?>(null) }
    var edits by remember(profile.uid, profile.apiUrl) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var revision by remember { mutableStateOf(0) }
    var notice by remember(profile.uid) { mutableStateOf("") }
    LaunchedEffect(profile.uid, profile.apiUrl, expanded, revision) {
        if (expanded) {
            try {
                original = model.readConnectionSettings(profile)
                edits = emptyMap()
                notice = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                original = null
                notice = "Could not read the PC’s connection settings."
            }
        }
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Computer, null)
                Text("Network, tools and shutdown", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
                Text(if (expanded) "Hide" else "Show")
            }
            if (expanded) {
                original?.let { saved ->
                    val labels = mapOf("bind_host" to "Listen interface IP", "port" to "Gateway port", "network_hostnames" to "Allowed hostnames", "shutdown_seconds" to "Shutdown grace (seconds)")
                    labels.forEach { (key, label) ->
                        val value = (saved[key] as? JsonPrimitive)?.content.orEmpty()
                        OutlinedTextField(
                            edits[key] ?: value,
                            { if (it.length <= 2048) edits = if (it == value) edits - key else edits + (key to it) },
                            label = { Text(label) },
                            singleLine = true,
                            enabled = live,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    val mcp = (saved["mcp_config"] as? JsonPrimitive)?.content.orEmpty()
                    val choices = (saved["mcp_choices"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
                    if (choices == null) {
                        Text("MCP configuration · ${mcp.ifBlank { "Gateway default" }}")
                    } else {
                        var chooseFile by remember { mutableStateOf(false) }
                        Text("MCP configuration", style = MaterialTheme.typography.titleSmall)
                        Box {
                            OutlinedButton(onClick = { chooseFile = true }, enabled = live, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text((edits["mcp_config"] ?: mcp).ifBlank { "Gateway default" })
                            }
                            DropdownMenu(chooseFile, { chooseFile = false }) {
                                choices.forEach { path ->
                                    DropdownMenuItem(text = { Text(path.ifBlank { "Gateway default" }) }, onClick = {
                                        edits = if (path == mcp) edits - "mcp_config" else edits + ("mcp_config" to path)
                                        chooseFile = false
                                    })
                                }
                            }
                        }
                    }
                    Text("Restart the Gateway on the PC to activate a new listener. Use the new IP or port to reconnect.", style = MaterialTheme.typography.bodySmall)
                    val changes = edits.mapValues { (key, value) ->
                        if (key in setOf("port", "shutdown_seconds")) value.toIntOrNull()?.let(::JsonPrimitive) else JsonPrimitive(value)
                    }
                    OutlinedButton(onClick = {
                        val command = JsonObject(mapOf("original" to saved, "changes" to JsonObject(changes.mapValues { requireNotNull(it.value) })))
                        model.saveConnectionSettings(profile, command) { confirmed ->
                            original = confirmed
                            edits = emptyMap()
                            notice = "Connection settings saved on the PC."
                        }
                    }, enabled = live && changes.isNotEmpty() && changes.values.none { it == null }) { Text("Save connection settings") }
                }
                if (notice.isNotBlank()) Text(notice)
                TextButton(onClick = { revision++ }, enabled = !busy) { Text("Reload connection settings") }
            }
        }
    }
}

/** The execution policy is local to this phone and bound to the profile endpoint. */
@Composable
private fun GatewayAutomaticModeRow(enabled: Boolean?, busy: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Automatic connection", style = MaterialTheme.typography.titleMedium)
            Text(
                if (enabled == false) {
                    "Choose your Gateway manually. Existing jobs keep their original PC."
                } else {
                    "Reconnect to verified PCs and use their tools when available."
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
        Switch(
            checked = enabled != false,
            onCheckedChange = change,
            enabled = !busy && enabled != null,
            modifier = Modifier.testTag("gateway_automatic")
        )
    }
}

@Composable
private fun GatewayExclusiveModeRow(
    profile: PlatformV2,
    connections: Set<String>,
    busy: Boolean,
    onChange: (PlatformV2, Boolean) -> Unit
) {
    val key = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
    val configured = dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.configured(profile)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Require this PC", style = MaterialTheme.typography.titleMedium)
            Text(
                if (configured) {
                    if (key in connections) {
                        "New messages wait for this PC when it’s offline."
                    } else {
                        "Run this profile’s chats and tools only on this PC."
                    }
                } else {
                    "Choose a Gateway model for this profile first."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = key in connections,
            onCheckedChange = { onChange(profile, it) },
            enabled = !busy && (configured || key in connections),
            modifier = Modifier.testTag("gateway_exclusive_${profile.uid}")
        )
    }
}

private val downloadTools = mapOf("core" to "Page reader", "browser" to "Offline browser", "documents" to "PDF and OCR")

internal fun gatewayDownloadNotice(report: JsonObject, packageId: String, testOnly: Boolean): String? {
    val tool = downloadTools.getValue(packageId)
    val operation = if (testOnly) "test" else "installation"
    val outcome = (report["outcome"] as? JsonPrimitive)?.content
    val active = (report["active"] as? JsonPrimitive)?.content
    val occupied = report["busy"] == JsonPrimitive(true)
    return when {
        // Older PCs may return only the currently running package, even for a different request.
        outcome == "busy" || occupied && active != null && active != packageId ->
            "PC busy. $tool $operation did not start. Try again when the PC is free."
        outcome == "already_running" -> "$tool $operation was already running. No duplicate was started."
        occupied && active == null && outcome == null -> "PC busy. Check the status of $tool before trying again."
        else -> null
    }
}

@Composable
private fun GatewayMarketplaceCard(
    profile: PlatformV2,
    snapshot: GatewayControlSnapshot,
    model: GatewayControlViewModel,
    writable: Boolean,
    busy: Boolean
) {
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var browsing by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<JsonObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var reconcile by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val installing = catalog?.get("busy") == JsonPrimitive(true)
    val canTest = snapshot.capabilities["marketplace.verify.v1"] == JsonPrimitive(true)
    val live = writable && !busy

    suspend fun refresh(packageId: String? = null, testOnly: Boolean = false) {
        if (loading || !writable) return
        loading = true
        if (packageId != null) notice = null
        try {
            val report = model.marketplace(profile, snapshot, packageId, testOnly)
            catalog = report
            if (packageId != null) notice = gatewayDownloadNotice(report, packageId, testOnly)
            reconcile = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An interrupted POST may have started a build. Only GET is retried.
            if (packageId != null) notice = "Couldn’t confirm the action. Check the tool’s status before trying again."
            reconcile = true
        } finally {
            loading = false
        }
    }

    LaunchedEffect(lifecycle, expanded, writable) {
        if (!expanded || !writable) return@LaunchedEffect
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            refresh()
            var idleTicks = 0
            while (isActive) {
                delay(4_000L)
                // A second client can start a job or change an installed image while this list is open.
                if (reconcile || catalog?.get("busy") == JsonPrimitive(true) || ++idleTicks >= 5) {
                    idleTicks = 0
                    refresh()
                }
            }
        }
    }
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Gateway Marketplace", style = MaterialTheme.typography.titleLarge)
            Text("Install on ${profile.name}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            if (snapshot.offersPlugins) {
                Text("Choose a starter pack or try an individual tool. These plugins are already bundled with Gateway.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton({ browsing = true }, enabled = live, modifier = Modifier.testTag("gateway_browse_plugins")) { Text("Browse plugins and packs") }
                if (browsing) GatewayPluginMarket(profile, snapshot, model, writable) { browsing = false }
                HorizontalDivider()
            }
            Text("Web & PDF", style = MaterialTheme.typography.titleMedium)
            Text("Docker Desktop downloads and tests each selection on the PC. Sizes are approximate.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { expanded = !expanded }, enabled = live || expanded) { Text(if (expanded) "Hide downloads" else "Browse downloads") }
            if (expanded) {
                if (installing || loading && catalog == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (writable) notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                when {
                    !writable -> Text("Offline · Last known status", style = MaterialTheme.typography.bodySmall)
                    reconcile -> Text("Refreshing status only. No new install will be sent.", style = MaterialTheme.typography.bodySmall)
                    installing && notice == null -> Text("Setup continues on the PC. You can close this screen.", style = MaterialTheme.typography.bodySmall)
                }
                val states = catalog?.get("packages") as? JsonObject
                downloadTools.forEach { (id, name) ->
                    val size = when (id) {
                        "core" -> 400
                        "browser" -> 600
                        else -> 250
                    }
                    val title = "$name · $size MB"
                    val status = (states?.get(id) as? JsonPrimitive)?.content
                    val check = status == "ready" || status == "installed"
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleSmall)
                            Text(
                                when (status) {
                                    "ready" -> "Ready"
                                    "installed" -> if (canTest) "Installed" else "Installed · Check on PC"
                                    "installing" -> "Downloading and installing…"
                                    "testing" -> "Testing on your PC…"
                                    "not_prepared" -> "Available"
                                    "build_failed" -> "Check Docker, storage and internet access"
                                    "verification_failed" -> "Test failed. This version was not activated."
                                    "interrupted" -> "Setup stopped before completion"
                                    "access_revoked" -> "Check device permissions on your PC"
                                    null -> "Waiting for PC"
                                    else -> "Start Docker Desktop and retry"
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (check && canTest || !check && status !in listOf("testing", "installing", null)) {
                            OutlinedButton(
                                onClick = { scope.launch { refresh(id, check) } },
                                enabled = live && !loading && !installing && !reconcile,
                                modifier = Modifier.testTag("gateway_package_$id")
                            ) {
                                val action = when {
                                    check -> "Test"
                                    status == "not_prepared" -> "Install"
                                    else -> "Retry"
                                }
                                Text(action)
                            }
                        }
                    }
                }
                TextButton(onClick = { scope.launch { refresh() } }, enabled = live && !loading) { Text("Refresh status") }
            }
        }
    }
}
