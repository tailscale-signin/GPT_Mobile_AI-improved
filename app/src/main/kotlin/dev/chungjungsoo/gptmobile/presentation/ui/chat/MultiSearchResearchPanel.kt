package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog

@Composable
internal fun MultiSearchResearchPanel(
    selection: MultiSearchResearchSelection,
    defaults: ModelDelegationSettings,
    unlockReason: String?,
    gateways: Map<String, String>,
    onChange: (MultiSearchResearchSelection) -> Unit,
    onConsent: () -> Unit,
    onSaveDefault: () -> Unit,
    intelligence: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    profiles: List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2> = emptyList(),
    researchDefaults: dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings? = null
) {
    var consent by remember { mutableStateOf(false) }
    var providers by remember { mutableStateOf(false) }
    val effort = selection.effortPreset ?: intelligence ?: researchPresetForDepth(selection.depth.takeIf { it > 0 } ?: defaults.strategy)
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Deep Research", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(selection.researchToggle, { value ->
                    onChange(if (value) selection.withEffortPreset(effort) else selection.copy(researchToggle = false))
                })
            }
            if (!selection.researchToggle) return@Column
            ResearchRunOptions(selection.withEffortPreset(effort), researchDefaults, profiles, onChange)
            unlockReason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row {
                TextButton(onClick = { consent = true }) { Text("Research permissions") }
                if (intelligence == null) TextButton(onClick = onSaveDefault) { Text("Save profile default") }
            }
            TextButton(onClick = { providers = !providers }) { Text("Providers & gateway") }
            if (providers) {
                Text("Native: OpenAlex, Crossref, arXiv, Europe PMC (including PubMed), DataCite. No research-provider account is required. Anonymous quotas apply.", style = MaterialTheme.typography.bodySmall)
                FilterChip(selection.gatewayConnectionUid == null, { onChange(selection.copy(gatewayConnectionUid = null)) }, label = { Text("Native") })
                gateways.forEach { (uid, name) -> FilterChip(selection.gatewayConnectionUid == uid, { onChange(selection.copy(gatewayConnectionUid = uid)) }, label = { Text("Gateway MCP · $name") }) }
                if (gateways.isEmpty()) Text("For PDF reading, add Deep Research · Academic MCP Gateway in Plugins & Tools with your private endpoint and bearer token.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Allow native fallback if gateway fails", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(selection.allowNativeFallback, { onChange(selection.copy(allowNativeFallback = it)) })
                }
                Row {
                    TextButton(onClick = { onChange(selection.copy(enabledProviders = emptySet())) }) { Text("All eligible") }
                    TextButton(onClick = { onChange(selection.copy(enabledProviders = setOf("none"))) }) { Text("None") }
                }
                dev.chungjungsoo.gptmobile.data.research.engine.ResearchEngineRegistry.entries.filter { it.ready && it.id != "pmc_oa" }.forEach { manifest ->
                    val id = manifest.id
                    val enabled = selection.enabledProviders.isEmpty() || id in selection.enabledProviders
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(id, Modifier.weight(1f))
                        Switch(enabled, { checked ->
                            val current = selection.enabledProviders.ifEmpty { setOf("openalex", "crossref", "arxiv", "europepmc", "datacite", "opencitations") }
                            // Explicit none stays distinct from the default source mask.
                            onChange(selection.copy(enabledProviders = (if (checked) current + id else current - id).ifEmpty { setOf("none") }))
                        })
                    }
                }
                Text("Metadata is a discovery lead. Quotes are verified only against text actually read. Android cannot parse arbitrary PDFs. Moving controls never starts a request.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (consent) {
        AlertDialog(onDismissRequest = { consent = false }, title = { Text("Enable research for this profile?") }, text = { Text(if (selection.scope == ResearchContentScope.WEB_ONLY) "Enable Deep Research for this AI profile using its authorized web search and reading tools. Papers and studies access stays unchanged. Existing network restrictions still apply." else "Allow this AI profile to send research queries to selected public academic providers and the selected gateway. This enables Deep Research and Papers and studies. Existing network restrictions still apply. Sources impose quotas; paywalled text is unavailable. Your gateway needs its own private bearer token.") }, confirmButton = {
            TextButton(onClick = {
                onConsent()
                consent = false
            }) { Text("Enable for this profile") }
        }, dismissButton = { TextButton(onClick = { consent = false }) { Text("Cancel") } })
    }
}
