package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProviderVerifier
import dev.chungjungsoo.gptmobile.data.privacy.ProviderApprovalSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun ProviderVerificationSetup(
    source: ProviderApprovalSource,
    verifier: PrivacyProviderVerifier,
    profiles: List<PlatformV2>
) {
    var expanded by remember { mutableStateOf(false) }
    var selectedUid by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val profile = profiles.firstOrNull { it.uid == selectedUid } ?: profiles.firstOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Your regular OpenRouter key checks the model automatically. The check sends no messages and changes no account settings.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("privacy_automatic_check")
        )
        Text(
            "Your device can still hide details if a check fails. The provider may keep the text it receives.",
            style = MaterialTheme.typography.bodySmall
        )
        // A settings visit alone must never send a request for an unrelated profile.
        if (profile == null) {
            Text("Add an OpenRouter profile to check a model here.", style = MaterialTheme.typography.bodySmall)
        } else {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("privacy_setup_check")) {
                Text(if (expanded) "Hide check" else "Check a model now")
            }
            if (expanded) {
                Column(Modifier.selectableGroup()) {
                    profiles.forEach { candidate ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                selected = candidate.uid == profile.uid,
                                role = Role.RadioButton,
                                onClick = { selectedUid = candidate.uid }
                            ).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = candidate.uid == profile.uid, onClick = null)
                            Text(listOf(candidate.name, candidate.model).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
                // Bind to all profile fields, including a changed key or model under the same UID.
                var result by remember(verifier, profile, refresh) { mutableStateOf<PrivacyProfileEligibility.Decision?>(null) }
                LaunchedEffect(verifier, profile, refresh) {
                    val checked = try {
                        withTimeoutOrNull(20_000L) { verifier.verify(profile).decision }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    ensureActive()
                    result = checked ?: PrivacyProfileEligibility.Reason.VERIFICATION_UNAVAILABLE.decision()
                }
                val decision = result
                if (decision == null) {
                    Text("Checking model…", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("privacy_setup_loading"))
                } else {
                    Text(
                        if (decision.eligible) "Private route available" else "Unverified",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.testTag("privacy_setup_status")
                    )
                    Text(
                        if (decision.eligible) {
                            "This model lists a route with zero data retention. The check can’t confirm what the provider actually keeps."
                        } else {
                            "We couldn’t confirm that this model avoids saving your text. Privacy Mode stays available."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    var details by remember(profile, refresh) { mutableStateOf(false) }
                    TextButton(onClick = { details = !details }, modifier = Modifier.testTag("privacy_setup_explanation")) {
                        Text(if (details) "Hide details" else "Show details")
                    }
                    if (details) Text(decision.explanation, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { refresh++ }, modifier = Modifier.testTag("privacy_setup_recheck")) {
                        Text("Check again")
                    }
                }
            }
        }
        AdvancedProviderVerificationSetup(source) { refresh++ }
    }
}

@Composable
private fun AdvancedProviderVerificationSetup(source: ProviderApprovalSource, onChanged: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var issuer by remember { mutableStateOf("") }
    var document by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save(success: String, failure: String = "Could not save these settings. Check the issuer, signature and file format.", task: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) { task() }
                status = success
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = failure
            } finally {
                busy = false
                onChanged()
            }
        }
    }
    TextButton(enabled = !busy, onClick = { expanded = !expanded }, modifier = Modifier.testTag("privacy_setup_advanced")) {
        Text(if (expanded) "Close advanced options" else "Advanced settings")
    }
    if (!expanded) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Clear old approvals and access saved by earlier versions. This leaves your profile keys and account settings unchanged.", style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = !busy, modifier = Modifier.testTag("privacy_remove_legacy_access"), onClick = {
            save("Old OpenRouter access removed from this device.", "Could not remove old OpenRouter access. Check device storage and retry.") { source.setManagementKey("") }
        }) { Text("Remove old OpenRouter access") }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("privacy_advanced_status"))
        Text("Optional organization approvals", style = MaterialTheme.typography.titleSmall)
        Text("Import signed verification for other cloud providers. Managed device configuration takes priority.", style = MaterialTheme.typography.bodySmall)
        Text("Obtain the administrator’s P-256 public key through a trusted channel. Trusting a new issuer revokes the previous file.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(value = issuer, onValueChange = { issuer = it.take(2048) }, enabled = !busy, label = { Text("Administrator public key (base64 DER)") }, modifier = Modifier.fillMaxWidth())
        TextButton(enabled = !busy && issuer.isNotBlank(), onClick = {
            val value = issuer
            save("Issuer saved. Import its signed account verification.") { source.trustIssuer(value) }
        }) { Text("Trust administrator key") }
        OutlinedTextField(value = document, onValueChange = { document = it.take(131072) }, enabled = !busy, label = { Text("Signed verification JSON") }, modifier = Modifier.fillMaxWidth())
        TextButton(enabled = !busy && document.isNotBlank(), onClick = {
            val value = document
            save("Signature verified. Your profile will be checked when you send.") { source.install(value) }
        }) { Text("Verify and import") }
        TextButton(enabled = !busy, onClick = {
            save("Local verification settings removed.", "Could not remove verification settings. Check device storage and retry.") {
                source.forget()
                source.setManagementKey("")
            }
        }) { Text("Remove all local verification settings") }
    }
}
