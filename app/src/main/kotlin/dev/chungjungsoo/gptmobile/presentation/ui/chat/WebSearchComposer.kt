package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.github.automaticChatCandidate
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon
import dev.chungjungsoo.gptmobile.presentation.ui.setting.WebSearchEditor

internal fun ChatViewModel.refineWebSources(linksOnly: Boolean, widerDates: Boolean, avoid: List<String>) {
    val uid = chatToolConfig.value.github?.mainProfileUid ?: nextMessageProfileUid.value ?: activePlatformUids.value.singleOrNull()
    val original = composerWebSearch.value ?: featureSettings.value.profileBehavior[uid]?.webSearch ?: WebSearchOptions()
    setComposerWebSearch(
        original.copy(
            mode = if (linksOnly) WebSearchMode.LINKS_ONLY else WebSearchMode.SEARCH,
            query = "",
            startDate = if (widerDates) "" else original.startDate,
            endDate = if (widerDates) "" else original.endDate,
            includeUndated = widerDates || original.includeUndated,
            avoidEngines = avoid
        )
    )
}

@Composable
internal fun WebSearchComposer(
    model: ChatViewModel,
    chatId: Int,
    profiles: List<PlatformV2>,
    config: ChatMcpToolConfig,
    features: AppFeatureSettings,
    enabled: Boolean,
    privateChat: Boolean
) {
    val once by model.composerWebSearch.collectAsStateWithLifecycle()
    val ids = profiles.map { it.uid }
    var open by remember(chatId, ids) { mutableStateOf(false) }
    val behaviors = ids.mapNotNull { features.profileBehavior[it] }
    val base = profiles.singleOrNull()?.let { features.profileBehavior[it.uid]?.webSearch } ?: WebSearchOptions()
    val options = once ?: base
    val colors = rememberComposerColors()
    IconButton(
        enabled = enabled && profiles.isNotEmpty(),
        onClick = { open = true },
        modifier = Modifier.size(48.dp).testTag("chat_web_search")
    ) {
        ThemeIcon(
            Icons.Rounded.Language,
            contentDescription = "Web for this message, ${options.mode.title}",
            modifier = Modifier.size(22.dp),
            tint = when {
                !enabled || options.mode == WebSearchMode.OFF -> colors.placeholder
                once != null -> MaterialTheme.colorScheme.tertiary
                else -> colors.accent
            }
        )
    }
    if (!open || !enabled) return
    val level = config.intelligenceEffort?.availableWhen(features.ultraIntelligenceEnabled) ?: IntelligenceEffort.BALANCED
    val room by model.chatRoom.collectAsStateWithLifecycle()
    val routes = profiles.joinToString("\n") { profile ->
        val route = when {
            privateChat -> "Private chat · online tools disabled"
            !features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) -> "Web sources paused"
            config.allToolsDisabled || profile.disableAllTools || profile.disableRemoteTools -> "Online tools disabled"
            features.conversationGateway[chatId]?.profileUid == profile.uid ||
                room.conversationMode == ConversationMode.GATEWAY ||
                GatewayChatProfilePolicy.requiresGatewayOwnership(profile, features.gatewayExclusiveConnections) -> "Windows Gateway"
            profiles.size == 1 &&
                room.conversationMode == ConversationMode.STANDARD &&
                !room.isTemporary &&
                config.github == null &&
                config.research?.researchToggle != true &&
                features.automaticChatCandidate(profile) -> "Automatic · Windows Gateway if admitted, otherwise Android"
            else -> "Android · approved search engines"
        }
        "${profile.name} · $route"
    }
    val destination = buildString {
        append(level.title)
        append(" · ").append(routes)
        if (profiles.size > 1) append("\nOne override applies to all recipients. Each retains its own permissions.")
    }
    WebSearchEditor(
        initial = options,
        saved = behaviors.flatMap { it.webSearchPresets }.distinct(),
        destination = destination,
        draft = model.question.text.toString(),
        previewLevel = level.takeIf {
            !privateChat &&
                !config.allToolsDisabled &&
                features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) &&
                profiles.any { !it.disableAllTools && !it.disableRemoteTools }
        },
        mergedResults = features.pluginExecution[ToolPluginId.WEB_SEARCH]?.searchTotalResults ?: 100,
        dismiss = { open = false },
        reset = {
            model.setComposerWebSearch(null)
            open = false
        }
    ) { value, _ ->
        model.setComposerWebSearch(value)
        open = false
    }
}
