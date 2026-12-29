package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.studio.FreeProfiles
import dev.chungjungsoo.gptmobile.studio.FreeSource
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.availableIn
import dev.chungjungsoo.gptmobile.studio.description
import dev.chungjungsoo.gptmobile.studio.freeSource
import dev.chungjungsoo.gptmobile.studio.freeSources
import dev.chungjungsoo.gptmobile.studio.freeUnits
import dev.chungjungsoo.gptmobile.studio.refreshHorde
import dev.chungjungsoo.gptmobile.studio.studioFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun FreeImageSettings(onRefresh: () -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    val settings = StudioPreferences.observe()
    if (!settings.imageEnabled) return
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<FreeSource?>(null) }
    var active by remember { mutableStateOf(emptySet<String>()) }
    var message by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save(transform: (StudioDefaults) -> StudioDefaults) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                StudioPreferences.update(context, transform)
                message = ""
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message = "Could not save image settings."
            } finally {
                saving = false
            }
        }
    }
    TextButton(onClick = { open = true }, modifier = Modifier.testTag("studio.free.settings")) {
        Text(if (settings.freeOnly) "Free Image Providers · Free only" else "Free Image Providers")
    }
    if (!open) return
    LaunchedEffect(selected) {
        try {
            active = FreeProfiles.connected(context)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            message = "Could not load your image profiles."
        }
    }
    val close = {
        if (!saving) {
            open = false
            selected = null
            onRefresh()
        }
    }
    FadingDialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                Text("Free Image Providers", style = MaterialTheme.typography.titleLarge)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    FreeSwitch("Enable providers", settings.freeProviders, !saving) { save { old -> old.copy(freeProviders = it, freeOnly = it || old.freeOnly) } }
                    FreeSwitch("Free only", settings.freeOnly, !saving) { save { old -> old.copy(freeOnly = it) } }
                    FreeSwitch("Follow chat intelligence", settings.followChatQuality, !saving) { save { old -> old.copy(followChatQuality = it) } }
                    FinePrint("Free only blocks paid image routes and variable billing. Use accounts with billing disabled. Estimates count this device only. A provider can change limits or charge a funded account.")
                    FinePrint("Each provider shares one limit across its models on this device. Local limits reset at midnight UTC or on the first of the month. Failed submissions can count. Nexus never switches providers without review.")
                    if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
                    if (settings.freeProviders) {
                        freeSources.filter { it.availableIn(context) }.sortedByDescending { it.id in active }.forEach { source ->
                            HorizontalDivider()
                            val enabled = source.id in active
                            Column(Modifier.fillMaxWidth().clickable(enabled = !saving) { selected = source }.padding(vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(source.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    val label = when {
                                        enabled -> "Manage"
                                        source.onPc -> "Via PC"
                                        source.keyless -> "Enable"
                                        else -> "Add key"
                                    }
                                    Text(label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                                }
                                FinePrint(source.summary + if (source.metered && settings.freeOnly) " · Blocked by Free only" else "")
                                if (enabled) FreeBalance(source)
                            }
                        }
                    }
                }
                TextButton(onClick = close, enabled = !saving, modifier = Modifier.align(Alignment.End)) { Text("Done") }
            }
        }
        selected?.let { source ->
            FreeConnection(source, source.id in active) { status ->
                selected = null
                message = status
            }
        }
    }
}

@Composable
private fun FinePrint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun FreeSwitch(title: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun FreeConnection(source: FreeSource, connected: Boolean, done: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var key by remember(source) { mutableStateOf("") }
    var account by remember(source) { mutableStateOf("") }
    var confirmed by remember(source) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }
    fun run(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                done(block())
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                info = studioFailure(e)
            } finally {
                busy = false
            }
        }
    }
    FadingAlertDialog(
        onDismissRequest = { if (!busy) done("") },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(source.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(source.summary, color = MaterialTheme.colorScheme.primary)
                Text(source.warning)
                if (source.id == "space") FinePrint("For owner-demo.hf.space and /predict enter owner-demo/predict. The Space operator receives prompts. No token is sent.")
                if (source.onPc) FinePrint("Set up the key on Windows. Enable the service on the paired Gateway, then refresh Free providers. The PC and the external provider both process this request.")
                val models = remember(source) { dev.chungjungsoo.gptmobile.studio.freeModels(source) }
                if (models.isNotEmpty()) {
                    val actions = models.flatMap { it.operations }.distinct().joinToString(" · ") { it.title }
                    val references = models.maxOf { it.maxReferences }
                    FinePrint(actions)
                    if (references > 0) FinePrint("Up to $references reference photos depending on the model.")
                }
                FinePrint((setOf(source.host) + source.extraHosts).joinToString(" · "))
                if (source.accountLabel.isNotEmpty()) {
                    OutlinedTextField(account, { account = it.trim() }, label = { Text(source.accountLabel) }, singleLine = true)
                }
                if (!source.keyless) {
                    OutlinedTextField(
                        key,
                        { key = it.trim() },
                        singleLine = true,
                        label = { Text(if (source.id == "cloudinary") "API key:secret" else "Your API key") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                    FinePrint("Stored in Android’s encrypted vault on this device. Saving does not test the key.")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(confirmed, { confirmed = it })
                    FinePrint(
                        when {
                            source.id == "erasebg" -> "I control this Pixelbin zone and accept its billing and public URL settings."
                            source.onPc -> "I authorize the paired PC to use this cloud service and accept its billing terms."
                            source.keyless -> "I understand prompts are public or processed by third parties."
                            source.metered -> "I checked API permissions and accept that this profile may use paid credit."
                            source.id == "photoroom" -> "I will only use these watermarked images for development tests."
                            else -> "I checked API permissions and verified this account has no paid billing or automatic top-ups."
                        }
                    )
                }
                if (connected) {
                    TextButton(onClick = {
                        run {
                            FreeProfiles.forget(context, source.id)
                            "Profile removed"
                        }
                    }, enabled = !busy) { Text("Disconnect") }
                    if (source.id == "horde") {
                        TextButton(onClick = { run { "${refreshHorde(context)} active models found. Select AI Horde in Image Studio." } }, enabled = !busy) { Text("Refresh community models") }
                    }
                }
                if (info.isNotBlank()) Text(info, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    run {
                        FreeProfiles.connect(context, source, account, key)
                        when {
                            source.analysis -> "Profile saved. Open text recognition in the photo editor."
                            source.id == "horde" -> "Profile saved. Choose AI Horde in Image Studio."
                            else -> "Profile saved. Choose Free providers in Image Studio."
                        }
                    }
                },
                enabled = confirmed && !busy && (key.isNotBlank() || source.keyless) && (account.isNotBlank() || source.accountLabel.isEmpty())
            ) { Text(if (connected) "Replace" else "Enable") }
        },
        dismissButton = { TextButton(onClick = { done("") }, enabled = !busy) { Text("Cancel") } }
    )
}

@Composable
private fun FreeBalance(source: FreeSource, units: Int? = null) {
    val context = LocalContext.current.applicationContext
    var label by remember(source, units) { mutableStateOf("") }
    LaunchedEffect(source, units) {
        while (true) {
            label = try {
                val usage = FreeProfiles.usage(context, source)
                val remaining = usage.remaining(source)
                val estimate = if (units == null) "" else " · ${remaining / units} similar batches left"
                usage.description(source) + estimate
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                "Usage estimate unavailable"
            }
            delay(if (units != null && source.intervalMs > 0) 1000 else 60_000)
        }
    }
    if (label.isNotBlank()) FinePrint(label)
}

@Composable
internal fun FreeEstimate(model: StudioModel?, form: StudioForm) {
    if (model == null || model.route != StudioRoute.FREE && !(model.route == StudioRoute.HORDE && model.provider == "horde")) return
    val source = freeSource(model.provider)
    val units = if (form.problem(model) == null) freeUnits(form.request(model)) else null
    if (units != null) {
        Text("Estimated use · ${source.amount(units)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    FreeBalance(source, units)
    FinePrint(source.warning)
}

internal fun StudioRequest.freeNotice(): String {
    val source = freeSource(model.provider)
    return "${source.title} · estimated ${source.amount(freeUnits(this))}. ${source.warning}"
}
