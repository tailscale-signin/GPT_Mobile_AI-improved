package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog

@Composable
internal fun ProviderActivationDialog(profile: PlatformV2, onAccept: () -> Unit, onDismiss: () -> Unit) {
    val policy = ProviderPrivacyPolicy.forProfile(profile) ?: return
    val catalog = !policy.provider.isRetired && ProviderPrivacyPolicy.catalogProfile(profile)
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (catalog) {
                    "Enable free models?"
                } else if (policy.provider.isRetired) {
                    "Provider removed"
                } else {
                    "Enable ${policy.provider.displayName}?"
                }
            )
        },
        text = {
            if (catalog) {
                Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                    Text("Accept once for these free providers. Choose models individually. Personal tools still need separate permission.")
                    ProviderPrivacyPolicy.catalogPolicies().forEach { entry ->
                        Text(entry.provider.displayName, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                        Text(entry.disclosure)
                        TextButton(onClick = { uri.openUri(entry.policyUrl) }) { Text("Privacy policy") }
                    }
                }
            } else {
                Column {
                    Text(if (policy.provider.isRetired) policy.provider.unavailableReason.orEmpty() else policy.disclosure)
                    Text(profile.model)
                    if (!policy.provider.isRetired) {
                        Text("Personal tools need separate permission.")
                        TextButton(onClick = { uri.openUri(policy.policyUrl) }) { Text("Privacy policy") }
                    }
                }
            }
        },
        confirmButton = { if (!policy.provider.isRetired) TextButton(onClick = onAccept) { Text("Accept and enable") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
