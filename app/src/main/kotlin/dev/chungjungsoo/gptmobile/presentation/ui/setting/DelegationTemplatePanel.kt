package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.delegation.DelegationTemplate
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog

@Composable
private fun DelegationTemplate.Role.label() = stringResource(
    when (this) {
        DelegationTemplate.Role.RESEARCH -> R.string.v0950_role_research
        DelegationTemplate.Role.DOCUMENT_EXTRACTION -> R.string.v0950_role_extraction
        DelegationTemplate.Role.REPOSITORY_ANALYSIS -> R.string.v0950_role_repository
        DelegationTemplate.Role.STRUCTURED_COMPARISON -> R.string.v0950_role_comparison
    }
)

@Composable
internal fun DelegationTemplatePanel(
    config: ModelDelegationSettings,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit,
    enabled: Boolean = true
) {
    var candidate by rememberSaveable { mutableStateOf<String?>(null) }
    var transfer by rememberSaveable { mutableStateOf<String?>(null) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    SettingsPanel("Task templates") {
        Text(stringResource(R.string.v0950_templates_change_tuning_and_requested_review__a57aa))
        config.templateRole?.let { active ->
            Text("Active template · ${active.label()}", style = MaterialTheme.typography.titleSmall)
            TextButton(enabled = enabled, onClick = { onChange { it.copy(templateRole = null) } }) {
                Text("Clear template and keep limits")
            }
        }
        DelegationTemplate.Role.entries.forEach { role ->
            TextButton(enabled = enabled, onClick = { candidate = DelegationTemplate.encode(DelegationTemplate(role = role)) }) {
                Text(role.label())
            }
        }
        TextButton(enabled = enabled, onClick = {
            failure = null
            transfer = try {
                DelegationTemplate.encode(DelegationTemplate.from(config))
            } catch (_: IllegalArgumentException) {
                failure = "These limits cannot be exported. Check your settings or paste another template."
                ""
            }
        }) { Text(stringResource(R.string.v0950_export_import_template_json_71174)) }
    }
    transfer?.let { text ->
        FadingAlertDialog(
            onDismissRequest = { transfer = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(0.91f),
            title = { Text(stringResource(R.string.v0950_portable_template_56ab1)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.v0950_copy_this_json_or_paste_a_template_to_preview_d61d5))
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            transfer = it.take(8193)
                            failure = null
                        },
                        modifier = Modifier.fillMaxWidth().testTag("ultra_template_json"),
                        enabled = enabled,
                        maxLines = 8,
                        isError = failure != null,
                        label = { Text(stringResource(R.string.v0950_schema_v1_json_ca14d)) }
                    )
                    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = enabled && text.isNotBlank(), onClick = {
                    try {
                        candidate = DelegationTemplate.encode(DelegationTemplate.decode(text))
                        transfer = null
                    } catch (_: IllegalArgumentException) {
                        failure = "Check the template version, fields and limits. Only schema v1 JSON is supported."
                    }
                }) { Text(stringResource(R.string.v0950_validate_and_preview_921b2)) }
            },
            dismissButton = {
                TextButton(onClick = { transfer = null }) { Text(stringResource(R.string.v0950_close_7d9eb)) }
            }
        )
    }
    candidate?.let { encoded ->
        val template = remember(encoded) { DelegationTemplate.decode(encoded) }
        val preview = remember(template, config) { template.applyTo(config) }
        FadingAlertDialog(
            onDismissRequest = { candidate = null },
            title = { Text(stringResource(R.string.v0950_apply_template_tuning_11b26)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(template.role.label(), style = MaterialTheme.typography.titleSmall)
                    Text(template.description)
                    Text(templateChanges(config, preview), Modifier.testTag("ultra_template_changes"))
                    Text("Only authorized read-only tools are available to the helper.")
                }
            },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    onChange { template.applyTo(it) }
                    candidate = null
                }) { Text(stringResource(R.string.v0950_apply_31e39)) }
            },
            dismissButton = {
                TextButton(onClick = { candidate = null }) { Text(stringResource(R.string.v0950_cancel_19766)) }
            }
        )
    }
}

private fun templateChanges(current: ModelDelegationSettings, next: ModelDelegationSettings): String = buildString {
    appendLine("Input tokens ${current.maxInputTokensPerDelegate} → ${next.maxInputTokensPerDelegate}")
    if (current.chunkSizeTokens != next.chunkSizeTokens) appendLine("Chunk size ${current.chunkSizeTokens} → ${next.chunkSizeTokens}")
    if (current.retryChunkSizeTokens != next.retryChunkSizeTokens) appendLine("Retry size ${current.retryChunkSizeTokens} → ${next.retryChunkSizeTokens}")
    appendLine("Output tokens ${current.maxOutputTokens} → ${next.maxOutputTokens}")
    appendLine("Calls ${current.maxLocalModelCalls} → ${next.maxLocalModelCalls}")
    appendLine("Parallel specialists ${current.maxConcurrentDelegates} → ${next.maxConcurrentDelegates}")
    val review = when {
        !next.reviewerEnabled -> "Off"
        next.reviewMode == DelegationReviewMode.REQUIRED -> "Required"
        else -> "Best effort"
    }
    append("Review · $review")
}
