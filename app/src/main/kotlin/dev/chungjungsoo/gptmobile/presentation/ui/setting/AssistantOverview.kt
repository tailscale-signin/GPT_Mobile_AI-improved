package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.MemoryDepth
import dev.chungjungsoo.gptmobile.data.workspace.AssistDestination
import dev.chungjungsoo.gptmobile.data.workspace.AssistMemoryAccess
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreview
import dev.chungjungsoo.gptmobile.data.workspace.AssistProfileResolver
import dev.chungjungsoo.gptmobile.data.workspace.AssistPublicBriefing
import dev.chungjungsoo.gptmobile.presentation.common.LocalMemoryNavigation
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSlider
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSliderLabels
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalUltraEnabled

private fun accessFor(vault: FactVaultSnapshot, profile: PlatformV2?, p: AssistPreferences, settings: AppFeatureSettings) =
    AssistMemoryAccess.resolve(
        vault,
        selected = profile != null,
        phone = profile?.compatibleType == ClientType.LITERT_LM,
        permitted = profile != null && AssistProfileResolver.permitsMemory(profile, p, settings)
    )

@Composable
internal fun AssistMemoryHeader(vm: VirtualAssistViewModel, p: AssistPreferences) {
    val vault by vm.vault.collectAsStateWithLifecycle()
    val profiles by vm.savedProfiles.collectAsStateWithLifecycle(emptyList())
    val settings by vm.features.collectAsStateWithLifecycle(AppFeatureSettings())
    val profile = AssistProfileResolver.resolve(profiles, p, settings)
    val access = accessFor(vault, profile, p, settings)
    val nav = LocalMemoryNavigation.current
    val now = System.currentTimeMillis()
    val saved = vault.facts.count {
        it.enabled &&
            it.supersededBy == null &&
            !it.awaitingReview &&
            (it.validFromMillis ?: 0L) <= now &&
            now < (it.validUntilMillis ?: Long.MAX_VALUE)
    }
    val review = vault.facts.count { it.awaitingReview && it.supersededBy == null }
    Row(
        Modifier.fillMaxWidth().testTag("assistant_memory").background(
            Brush.linearGradient(listOf(Color(0xFF242046), Color(0xFF43317F), Color(0xFF2F3664))),
            RoundedCornerShape(24.dp)
        ).clickable(role = Role.Button) { nav.library() }.padding(start = 20.dp, end = 10.dp, top = 18.dp, bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("NEXUS MEMORY", style = MaterialTheme.typography.labelSmall, color = Color(0xFFDED5FF))
            Text(access.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
            Text(if (access.canPreview) "$saved saved · $review to review" else access.detail, color = Color(0xFFE1DDF9), style = MaterialTheme.typography.bodySmall)
            Text(if (access == AssistMemoryAccess.DISCONNECTED) "Connect memory  →" else "Manage memory  →", Modifier.padding(top = 8.dp), color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
        Canvas(Modifier.size(106.dp)) {
            val r = size.minDimension * .45f
            drawCircle(Brush.radialGradient(listOf(Color(0x886D58FD), Color.Transparent)), r)
            repeat(40) { i ->
                val half = r * (.24f + .56f * i / 40f)
                rotate(i * 4.1f - 42f) {
                    drawOval(
                        Brush.linearGradient(listOf(Color(0xBE9EEFFF), Color(0x27CCAEFF), Color(0xDBE0CEFF))),
                        Offset(center.x - r, center.y - half),
                        Size(r * 2, half * 2),
                        style = Stroke(.78.dp.toPx())
                    )
                }
            }
            val star = center + Offset(r * .67f, -r * .63f)
            repeat(4) { i -> rotate(i * 90f, star) { drawLine(Color.White, star, star + Offset(0f, r * .17f), 1.4.dp.toPx()) } }
        }
    }
}

@Composable
private fun ProfileIdentity(profile: PlatformV2, detail: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(profile.name.ifBlank { profile.model }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
        Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun AssistDestination.icon() = when (this) {
    AssistDestination.PHONE -> Icons.Rounded.Smartphone
    AssistDestination.GATEWAY -> Icons.Rounded.Computer
    AssistDestination.REMOTE -> Icons.Rounded.Cloud
}

@Composable
internal fun AssistProfileDropdown(vm: VirtualAssistViewModel, p: AssistPreferences) {
    val profiles by vm.savedProfiles.collectAsStateWithLifecycle(emptyList())
    val settings by vm.features.collectAsStateWithLifecycle(AppFeatureSettings())
    val statuses by vm.connections.collectAsStateWithLifecycle(emptyMap())
    val nav = LocalMemoryNavigation.current
    val selected = AssistProfileResolver.resolve(profiles, p, settings)
    var expanded by remember { mutableStateOf(false) }
    val observations = remember(profiles, settings) {
        profiles.mapNotNull { profile ->
            AssistProfileResolver.gatewayProbeKey(profile, profiles, settings)?.let { profile.uid to it }
        }.toMap()
    }
    fun observation(profile: PlatformV2) = observations[profile.uid]?.let { statuses[it] }
    fun statusOf(profile: PlatformV2) = observation(profile)?.status
    fun sleeping(profile: PlatformV2) = observation(profile)?.let {
        it.isConnected && it.failureCode == "SELECTED_MODEL_NOT_LOADED"
    } == true
    fun problem(profile: PlatformV2) = AssistProfileResolver.issue(profile, profiles) ?: if (sleeping(profile)) {
        null
    } else {
        when (statusOf(profile)) {
            GatewayAvailabilityStatus.OFFLINE -> "Offline"
            GatewayAvailabilityStatus.ACCESS_DENIED -> "Access denied"
            GatewayAvailabilityStatus.MODEL_UNAVAILABLE -> "Model unavailable"
            GatewayAvailabilityStatus.INCOMPATIBLE -> "Incompatible"
            GatewayAvailabilityStatus.NOT_GATEWAY -> "Gateway unavailable"
            GatewayAvailabilityStatus.CONFIGURATION_REQUIRED -> "Setup required"
            GatewayAvailabilityStatus.NOT_READY -> "Not ready"
            GatewayAvailabilityStatus.DRAINING -> "Shutting down"
            else -> null
        }
    }
    fun subtitle(profile: PlatformV2): String {
        val status = if (sleeping(profile)) {
            "Sleeping or unloaded"
        } else {
            problem(profile) ?: when (statusOf(profile)) {
                GatewayAvailabilityStatus.BUSY_QUEUE -> "Queued"
                GatewayAvailabilityStatus.MODEL_LOADING -> "Loading model"
                GatewayAvailabilityStatus.CHECKING -> "Checking"
                else -> null
            }
        }
        return listOfNotNull(
            profile.model.takeIf { it.isNotBlank() },
            AssistProfileResolver.destination(profile, settings).title,
            status,
            "Search off".takeUnless { AssistProfileResolver.canSearch(profile, settings) }
        ).joinToString(" · ")
    }
    Text("AI profile & model", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelLarge)
    Box(Modifier.fillMaxWidth()) {
        Surface(
            onClick = { if (profiles.isEmpty()) nav.profiles() else expanded = true },
            modifier = Modifier.fillMaxWidth().testTag("assistant_profile_dropdown"),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(20.dp)
        ) {
            Row(
                Modifier.heightIn(min = 70.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selected != null) {
                    Icon(AssistProfileResolver.destination(selected, settings).icon(), null, tint = MaterialTheme.colorScheme.primary)
                    ProfileIdentity(selected, subtitle(selected), Modifier.weight(1f))
                } else {
                    Text(
                        when {
                            profiles.isEmpty() -> "Set up profile"
                            p.profile.isNotBlank() -> "Profile or model changed · Choose again"
                            else -> "Choose a profile"
                        },
                        Modifier.weight(1f)
                    )
                }
                Icon(Icons.Rounded.KeyboardArrowDown, null)
            }
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.widthIn(min = 260.dp, max = 380.dp).heightIn(max = 440.dp)) {
            profiles.forEach { profile ->
                DropdownMenuItem(
                    modifier = Modifier.testTag("assistant_profile_option_" + profile.uid),
                    text = { ProfileIdentity(profile, subtitle(profile)) },
                    leadingIcon = { Icon(AssistProfileResolver.destination(profile, settings).icon(), null) },
                    trailingIcon = { if (profile == selected) Icon(Icons.Rounded.Check, "Selected") },
                    enabled = problem(profile) == null,
                    onClick = {
                        expanded = false
                        vm.selectProfile(profile)
                    }
                )
            }
            DropdownMenuItem(text = { Text("Manage AI profiles") }, onClick = {
                expanded = false
                nav.profiles()
            })
        }
    }
    if (selected != null) {
        AssistSharing(vm, p, selected, settings)
        if (!AssistProfileResolver.canSearch(selected, settings)) {
            TextButton(onClick = { nav.profiles() }) { Text("Public checks paused · Review search access") }
        }
    }
    if ((p.cloudMemory || p.gatewayMemory) && (selected == null || !AssistProfileResolver.permitsMemory(selected, p, settings))) {
        TextButton(onClick = { vm.preferences { it.copy(gatewayMemory = false, cloudMemory = false) } }) {
            Text("Revoke saved memory access")
        }
    }
}

@Composable
private fun AssistSharing(vm: VirtualAssistViewModel, p: AssistPreferences, profile: PlatformV2, settings: AppFeatureSettings) {
    val vault by vm.vault.collectAsStateWithLifecycle()
    val destination = AssistProfileResolver.destination(profile, settings)
    if (destination == AssistDestination.PHONE) {
        AssistNote("Replies run on this phone")
        return
    }
    val nav = LocalMemoryNavigation.current
    val gateway = destination == AssistDestination.GATEWAY
    val allowed = vault.enabled && vault.settings.useInAssistant && vault.settings.allowCloudRecall && vault.settings.recallEnabled
    val permitted = AssistProfileResolver.permitsMemory(profile, p, settings)
    val canGrant = allowed && AssistProfileResolver.permitsMemory(profile, AssistProfileResolver.select(p, profile).copy(gatewayMemory = gateway, cloudMemory = !gateway), settings)
    val approved = if (gateway) p.gatewayMemory else p.cloudMemory
    var dialog by remember(profile, p.profile, destination, allowed, permitted, approved) { mutableStateOf(false) }
    TextButton(onClick = { dialog = true }, modifier = Modifier.testTag("assistant_sharing")) {
        Text(
            when {
                permitted && allowed -> "Memory sharing on"
                approved -> "Memory sharing paused"
                else -> "Memory sharing off"
            }
        )
    }
    if (dialog) {
        AlertDialog(
            onDismissRequest = { dialog = false },
            title = { Text("Model sharing") },
            text = {
                Text(
                    when {
                        approved -> "Stop sharing saved details with ${profile.name}?"
                        canGrant -> "Allow eligible memories in replies from ${profile.name} · ${profile.model} via ${destination.title}? Phone-only details always stay on this device."
                        !allowed -> "Review Memory, recall and off-device access first."
                        else -> "This profile does not have access to Memory. Check the profile’s tool settings."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = false
                    if (approved || canGrant) {
                        vm.setSharing(profile, p, destination, !approved)
                    } else if (!allowed) {
                        nav.library()
                    } else {
                        nav.profiles()
                    }
                }) {
                    Text(
                        if (approved) {
                            "Stop sharing"
                        } else if (canGrant) {
                            "Allow sharing"
                        } else {
                            "Review settings"
                        }
                    )
                }
            },
            dismissButton = { TextButton(onClick = { dialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
internal fun AssistIntelligence(vm: VirtualAssistViewModel, p: AssistPreferences) {
    val settings by vm.features.collectAsStateWithLifecycle(AppFeatureSettings())
    val vault by vm.vault.collectAsStateWithLifecycle()
    val effort = p.intelligence.availableWhen(settings.ultraIntelligenceEnabled)
    val select: (IntelligenceEffort) -> Unit = { level -> vm.preferences { it.copy(intelligence = level) } }
    val depth = MemoryDepth.forEffort(effort)
    val limit = depth.constrain(vault.settings.normalized())
    AssistGroup("Intelligence · ${effort.title}") {
        CompositionLocalProvider(LocalUltraEnabled provides settings.ultraIntelligenceEnabled) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                IntelligenceSlider(effort, select, Modifier.fillMaxWidth())
                IntelligenceSliderLabels(effort, MaterialTheme.colorScheme.surfaceContainer, true, true, "assistant_effort", select, compact = true)
                AssistNote("${depth.description} Up to ${limit.maxRecall} memories · ${limit.recallTokens} tokens.")
                AssistRequestPreview(vm, p, settings, effort)
            }
        }
    }
}

@Composable
internal fun AssistBriefingControls(vm: VirtualAssistViewModel, p: AssistPreferences) {
    val profiles by vm.savedProfiles.collectAsStateWithLifecycle(emptyList())
    val settings by vm.features.collectAsStateWithLifecycle(AppFeatureSettings())
    val current = AssistProfileResolver.resolve(profiles, p, settings, search = true)
    val enabled = current != null && AssistPublicBriefing.enabled(current, p)
    val destination = current?.let { AssistProfileResolver.destination(it, settings) }
    val blocked = settings.spendBudget.enforced
    val output = dev.chungjungsoo.gptmobile.data.workspace.AssistRefreshLimit.forEffort(p.intelligence.availableWhen(settings.ultraIntelligenceEnabled)).outputTokens
    var confirm by remember(current, destination, blocked, output) { mutableStateOf(false) }
    AssistToggle(
        "AI-written briefings",
        if (blocked) "Paused by spending limits" else "Optional · one public excerpt per refresh",
        enabled,
        enabled || (!blocked && current != null && current.compatibleType != ClientType.FREE)
    ) {
        if (it) confirm = true else vm.stopBriefing()
    }
    if (!enabled && p.aiBriefingRoute.isNotBlank()) {
        TextButton(onClick = { vm.stopBriefing() }) { Text("Revoke saved briefing access") }
    }
    if (confirm && current != null && destination != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Allow AI-written briefings?") },
            text = { Text("Send one public headline and excerpt per refresh to ${current.name} · ${current.model}. Up to $output output tokens. Provider charges may apply. Chats and memories stay out of these requests.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    vm.approveBriefing(current, p, destination)
                }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun AssistRequestPreview(vm: VirtualAssistViewModel, p: AssistPreferences, settings: AppFeatureSettings, effort: IntelligenceEffort) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.testTag("assistant_try_it")) { Text("Try it · Preview a request") }
    if (!open) return
    val vault by vm.vault.collectAsStateWithLifecycle()
    val profiles by vm.savedProfiles.collectAsStateWithLifecycle(emptyList())
    val profile = AssistProfileResolver.resolve(profiles, p, settings)
    val access = accessFor(vault, profile, p, settings)
    var question by remember { mutableStateOf("Compare granite versus marble for a material demo.") }
    val prompt = question.trim()
    val nav = LocalMemoryNavigation.current
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Request preview") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("On this phone · Nothing sent or saved", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it.take(600) },
                    label = { Text("Try a question") },
                    maxLines = 4
                )
                TextButton(onClick = {
                    question = if (prompt.endsWith("in one sentence.")) {
                        prompt.removeSuffix(" in one sentence.") + "."
                    } else {
                        prompt.trimEnd('.', '?') + " in one sentence."
                    }
                }) { Text(if (prompt.endsWith("in one sentence.")) "Remove override" else "Ask for one sentence") }
                if (profile != null) {
                    Text("${profile.name} · ${profile.model} · ${AssistProfileResolver.destination(profile, settings).title} · ${effort.title}", style = MaterialTheme.typography.titleSmall)
                }
                AssistNote("Shows personal matches for a new chat. Project history and meaning-based search are excluded from this preview.")
                when {
                    !access.canPreview -> Text(access.detail)
                    prompt.isEmpty() -> Text("Enter a question to see which memories apply.")
                    else -> androidx.compose.runtime.key(prompt, profile, vault, effort, access) {
                        val result by produceState<AssistPreview?>(null) {
                            kotlinx.coroutines.delay(200)
                            while (true) {
                                val preview = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                    access.preview(vault, prompt, effort, System.currentTimeMillis())
                                }
                                val refresh = preview.refreshAt
                                if (refresh != null && refresh <= System.currentTimeMillis()) continue
                                value = preview
                                if (refresh == null) break
                                kotlinx.coroutines.delay((refresh - System.currentTimeMillis()).coerceAtLeast(1L))
                                value = null
                            }
                        }
                        val preview = result
                        if (preview == null) {
                            Text("Checking…")
                        } else if (preview.matches.isEmpty()) {
                            Text("No relevant memories. Your question stands on its own.")
                        } else {
                            Text(
                                "${preview.matches.size} of ${MemoryDepth.forEffort(effort).constrain(vault.settings.normalized()).maxRecall} memories · ~${preview.estimatedTokens} tokens",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.testTag("assistant_preview_count")
                            )
                            preview.matches.forEach { fact ->
                                Text(fact.fact.target.name, style = MaterialTheme.typography.bodyMedium)
                                val reason = when {
                                    fact.memoryType == "QUESTION_STYLE" -> "Matches this type of question"
                                    fact.pinned -> "Relevant pinned detail"
                                    fact.source == "manual" -> "Saved by you"
                                    else -> fact.memoryType.lowercase().replace('_', ' ')
                                }
                                AssistNote(if (fact.localOnly) "$reason · Phone only" else "$reason · v${fact.revision}")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = {
                open = false
                nav.library()
            }) { Text("Manage memory") }
        }
    )
}
