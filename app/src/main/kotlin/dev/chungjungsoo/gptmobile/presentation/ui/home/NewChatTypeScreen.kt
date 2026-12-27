package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.presentation.common.FeatureMaturityBadge
import dev.chungjungsoo.gptmobile.presentation.common.NewChatPrivacyControl
import dev.chungjungsoo.gptmobile.presentation.common.NewChatPrivacyOptions
import dev.chungjungsoo.gptmobile.presentation.common.PrivateConversationScreenProtection
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewChatTypeScreen(
    privacySelected: Boolean,
    onPrivacyChanged: (Boolean) -> Unit,
    features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings = dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings(),
    revealOrigin: androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset.Unspecified,
    onBack: () -> Unit,
    onOpenBatch: (() -> Unit)? = null,
    onChoose: (NewChatType) -> Unit
) {
    var privacyOptionsOpen by rememberSaveable { mutableStateOf(false) }
    PrivateConversationScreenProtection(privacySelected)
    NewChatRevealPanel(revealOrigin) {
        Scaffold(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            topBar = {
                CenterAlignedTopAppBar(
                    title = { Text("New Chat", style = MaterialTheme.typography.titleLarge) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                        }
                    },
                    actions = {
                        NewChatPrivacyControl(
                            selected = privacySelected,
                            enabled = true,
                            onChanged = onPrivacyChanged,
                            tag = "new_chat_privacy",
                            compact = true,
                            onSettings = { privacyOptionsOpen = true }
                        )
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent, titleContentColor = MaterialTheme.colorScheme.primary, navigationIconContentColor = MaterialTheme.colorScheme.primary)
                )
            }
        ) { insets ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(insets).testTag("new_chat_type_screen"),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                val options = dev.chungjungsoo.gptmobile.data.model.availableNewChatTypes(features)
                items(options, key = { it.name }) { option ->
                    if (option == options.firstOrNull { it.requiredPluginId != null }) {
                        PluginChoicesHeading()
                    }
                    val icon = conversationTypeIcon(option)
                    val available = !privacySelected || dev.chungjungsoo.gptmobile.data.privacy.PrivateWorkflowPolicy.available(option)
                    Surface(
                        modifier = Modifier.fillMaxWidth().alpha(if (available) 1f else 0.5f)
                            .clickable(enabled = available) { onChoose(option) }.testTag("new_chat_type_" + option.name),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                        tonalElevation = 1.dp
                    ) {
                        Row(
                            Modifier.padding(20.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    modifier = Modifier.padding(14.dp).size(28.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    androidx.compose.ui.res.stringResource(
                                        when (option) {
                                            NewChatType.SINGLE -> dev.chungjungsoo.gptmobile.R.string.audit_single
                                            NewChatType.MULTI_CHAT -> dev.chungjungsoo.gptmobile.R.string.audit_multi
                                            NewChatType.COMBINED -> dev.chungjungsoo.gptmobile.R.string.audit_combined
                                            NewChatType.GITHUB -> dev.chungjungsoo.gptmobile.R.string.github_chat_title
                                            NewChatType.RESEARCH -> dev.chungjungsoo.gptmobile.R.string.audit_research
                                        }
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                FeatureMaturityBadge(option.maturity)
                                val description = androidx.compose.ui.res.stringResource(
                                    when (option) {
                                        NewChatType.SINGLE -> dev.chungjungsoo.gptmobile.R.string.audit_single_description
                                        NewChatType.MULTI_CHAT -> dev.chungjungsoo.gptmobile.R.string.audit_multi_description
                                        NewChatType.COMBINED -> dev.chungjungsoo.gptmobile.R.string.audit_combined_description
                                        NewChatType.GITHUB -> dev.chungjungsoo.gptmobile.R.string.github_chat_description
                                        NewChatType.RESEARCH -> dev.chungjungsoo.gptmobile.R.string.audit_research_description
                                    }
                                )
                                Text(
                                    if (available) description else "Not available in Privacy Mode. Turn it off to choose this.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                                )
                            }
                        }
                    }
                }
                if (features.openRouterBatchProcessing && onOpenBatch != null) {
                    item(key = "BATCH") {
                        if (options.none { it.requiredPluginId != null }) {
                            PluginChoicesHeading()
                        }
                        OutlinedButton(
                            onClick = onOpenBatch,
                            enabled = !privacySelected,
                            modifier = Modifier.fillMaxWidth().testTag("new_chat_type_BATCH"),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(20.dp)
                        ) {
                            Icon(Icons.Rounded.Layers, null, Modifier.padding(14.dp).size(28.dp))
                            Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Batch Mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    if (privacySelected) "Not available in Privacy Mode." else "Send a group of prompts to OpenRouter.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (privacyOptionsOpen) NewChatPrivacyOptions { privacyOptionsOpen = false }
}

@Composable
private fun PluginChoicesHeading() {
    Text("Plugins", Modifier.padding(top = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
}
