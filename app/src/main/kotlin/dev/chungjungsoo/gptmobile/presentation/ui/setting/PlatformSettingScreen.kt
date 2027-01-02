/*
 * Copyright (C) 2024-2026 Melo
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.AllInbox
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.localruntime.LocalAccelerators
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.model.SamplingCreativity
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.parseProfileLabels
import dev.chungjungsoo.gptmobile.data.readiness.configuredInferenceRoute
import dev.chungjungsoo.gptmobile.presentation.common.BeveledProfileLabel
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.FreeProviderPicker
import dev.chungjungsoo.gptmobile.presentation.common.LocalSettingSearchFocus
import dev.chungjungsoo.gptmobile.presentation.common.ProfileLabelEditorDialog
import dev.chungjungsoo.gptmobile.presentation.common.SettingItem
import dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.settingSearchFocus
import dev.chungjungsoo.gptmobile.util.PERMISSION_ACCESS_LOCAL_NETWORK
import dev.chungjungsoo.gptmobile.util.formatPlatformTimeout
import dev.chungjungsoo.gptmobile.util.pinnedExitUntilCollapsedScrollBehavior
import dev.chungjungsoo.gptmobile.util.requiresLocalNetworkAccess

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PlatformSettingScreen(
    modifier: Modifier = Modifier,
    settingViewModel: PlatformSettingViewModel = hiltViewModel(),
    onNavigationClick: () -> Unit = {},
    onNavigateToBenchmarks: () -> Unit = {},
    onNavigateToUsage: () -> Unit = {},
    onNavigateToLocalModels: () -> Unit = {},
    initialTab: Int = 0,
    initialFocus: String = "",
    onNavigateToUltra: () -> Unit = {},
    onNavigateToMcpTools: () -> Unit = {}
) {
    val activationRequest by settingViewModel.pendingProviderActivation.collectAsStateWithLifecycle()
    activationRequest?.let { ProviderActivationDialog(it, settingViewModel::confirmProviderActivation, settingViewModel::dismissProviderActivation) }
    val features by settingViewModel.featureSettings.collectAsStateWithLifecycle()
    val behavior = features.profileBehavior[settingViewModel.platformUid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()
    var profileTab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(initialTab.coerceIn(0, 4)) }
    val scrollState = rememberScrollState()
    val scrollBehavior = pinnedExitUntilCollapsedScrollBehavior(
        canScroll = { scrollState.canScrollForward || scrollState.canScrollBackward }
    )
    val platform by settingViewModel.platformState.collectAsStateWithLifecycle()
    val reasoningCapability by settingViewModel.reasoningCapability.collectAsStateWithLifecycle()
    LaunchedEffect(platform, features.llamaReasoningModes[settingViewModel.platformUid]) {
        settingViewModel.checkReasoningCapability()
    }
    val debugMode by settingViewModel.debugMode.collectAsStateWithLifecycle()
    val providerConnection by settingViewModel.providerConnectionState.collectAsStateWithLifecycle()
    val reusableLabels by settingViewModel.reusableLabels.collectAsStateWithLifecycle()
    val dialogState by settingViewModel.dialogState.collectAsStateWithLifecycle()
    val isDeleted by settingViewModel.isDeleted.collectAsStateWithLifecycle()
    val toolBindingState by settingViewModel.toolBindingState.collectAsStateWithLifecycle()
    val downloadedLocalModels by settingViewModel.downloadedLocalModels.collectAsStateWithLifecycle()
    val acceleratorOptions by settingViewModel.acceleratorOptions.collectAsStateWithLifecycle()
    val userMessage by settingViewModel.userMessage.collectAsStateWithLifecycle()
    val ollamaServerState by settingViewModel.ollamaServerState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingServiceEnable by remember { mutableStateOf<Pair<String, Set<String>>?>(null) }
    var openMcpToolsAfterPermission by remember { mutableStateOf(false) }
    var showBatchUrlDialog by remember { mutableStateOf(false) }
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingServiceEnable?.let { (id, connections) -> settingViewModel.setProfileServiceEnabled(id, true, connections) }
            if (openMcpToolsAfterPermission) onNavigateToMcpTools()
        } else if (!granted) {
            Toast.makeText(context, R.string.local_network_permission_required, Toast.LENGTH_SHORT).show()
        }
        openMcpToolsAfterPermission = false
        pendingServiceEnable = null
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            settingViewModel.toggleDeviceLocation(true)
            settingViewModel.setProfileServiceEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEVICE_LOCATION, true)
        } else {
            Toast.makeText(context, "Location permission is required for the device location tool.", Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(isDeleted) {
        if (isDeleted) {
            onNavigationClick()
        }
    }

    LaunchedEffect(userMessage) {
        userMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            settingViewModel.consumeUserMessage()
        }
    }

    platform?.let { platformData ->
        val profileLabels = remember(platformData.labels) { parseProfileLabels(platformData.labels) }
        CompositionLocalProvider(LocalSettingSearchFocus provides initialFocus) {
            Scaffold(
                modifier = modifier
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                topBar = {
                    PlatformTopAppBar(
                        title = platformData.name,
                        onNavigationClick = onNavigationClick,
                        onDeleteClick = settingViewModel::openDeleteDialog,
                        scrollBehavior = scrollBehavior
                    )
                }
            ) { innerPadding ->
                Column(
                    Modifier
                        .padding(innerPadding)
                        .verticalScroll(scrollState)
                ) {
                    val isLocalPlatform = platformData.compatibleType == ClientType.LITERT_LM
                    val isFreePlatform = platformData.compatibleType == ClientType.FREE
                    val supportsTools = !isFreePlatform || FreeAiProvider.fromApiUrl(platformData.apiUrl)?.isRetired == false
                    val isOllamaPlatform = platformData.compatibleType == ClientType.OLLAMA
                    ProfileIdentityCard(platformData)
                    if (platformData.compatibleType == ClientType.NVIDIA) {
                        val capabilities = dev.chungjungsoo.gptmobile.data.nvidia.NvidiaModelCapabilities.forModel(platformData.model)
                        val reasoningDescription = when (capabilities.reasoningControl) {
                            dev.chungjungsoo.gptmobile.data.nvidia.NvidiaReasoningControl.EFFORT -> "Low/medium reasoning effort; fully off is unavailable"
                            dev.chungjungsoo.gptmobile.data.nvidia.NvidiaReasoningControl.TEMPLATE -> "Reasoning on/off through model template"
                            dev.chungjungsoo.gptmobile.data.nvidia.NvidiaReasoningControl.UNKNOWN -> "Reasoning controls unverified for this model"
                        }
                        Text(
                            text = "NVIDIA · $reasoningDescription. Model listings do not verify chat or tool access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        SettingsTabs(listOf("Profile", "Tools", "Advanced", "Statistics", stringResource(R.string.ultra_tab)), profileTab) { profileTab = it }
                    }
                    if (profileTab == 0) {
                        val route = configuredInferenceRoute(platformData.compatibleType, platformData.apiUrl)
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(route.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                SettingsHelpIcon(route.detail + " Saving a profile does not test a reply. A completed request and a measured benchmark are separate evidence.")
                            }
                            TextButton(onClick = onNavigateToBenchmarks) { Text("Check response and performance") }
                        }
                        PreferenceSwitchWithContainer(
                            title = stringResource(if (isLocalPlatform) R.string.enable_platform else R.string.enable),
                            isChecked = platformData.enabled
                        ) { settingViewModel.toggleEnabled() }
                        if (isFreePlatform) {
                            FreeProviderPicker(
                                apiUrl = platformData.apiUrl,
                                token = platformData.token,
                                onTokenSaved = settingViewModel::updateApiToken,
                                onProviderSelected = settingViewModel::selectFreeProvider,
                                model = platformData.model,
                                onModelSelected = { settingViewModel.updatePlatform(platformData.copy(model = it)) },
                                modifier = Modifier.padding(16.dp),
                                enabled = true
                            )
                        }
                        if (debugMode) {
                            ProfileSectionTitle(title = "Debug & performance")
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                FilledTonalButton(onClick = onNavigateToUsage, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.BarChart, null)
                                    Text(stringResource(R.string.ui_v2_usage), Modifier.padding(start = 8.dp))
                                }
                                FilledTonalButton(onClick = onNavigateToBenchmarks, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.Speed, null)
                                    Text(stringResource(R.string.ui_v2_benchmarks), Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                        ProfileSectionTitle(
                            title = stringResource(
                                if (isLocalPlatform) R.string.profile_settings else R.string.connection_settings
                            )
                        )
                        if (!isLocalPlatform && providerConnection != null) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.provider_connection),
                                description = providerConnection?.name ?: stringResource(R.string.not_set),
                                enabled = false,
                                onItemClick = {},
                                showTrailingIcon = false,
                                showLeadingIcon = false
                            )
                        }
                        SettingItem(
                            modifier = Modifier.heightIn(min = 64.dp),
                            title = stringResource(R.string.ai_profile_name),
                            description = platformData.name,
                            enabled = platformData.enabled,
                            onItemClick = settingViewModel::openPlatformNameDialog,
                            showTrailingIcon = false,
                            showLeadingIcon = true,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Label,
                                    contentDescription = stringResource(R.string.platform_name)
                                )
                            }
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    enabled = platformData.enabled,
                                    onClick = settingViewModel::openLabelsDialog
                                )
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Labels",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = if (profileLabels.isEmpty()) "Add" else "Manage",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Text(
                                text = "Reusable colored labels organize profiles and filter the model picker.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                            if (profileLabels.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(top = 8.dp),
                                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
                                ) {
                                    profileLabels.forEach { label ->
                                        BeveledProfileLabel(label = label)
                                    }
                                }
                            }
                        }
                        // Endpoint and credentials belong to the parent provider connection.
                        // Standalone/legacy profiles keep their own connection fields for compatibility.
                        if (!isLocalPlatform && !isFreePlatform && providerConnection == null) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.api_url),
                                description = platformData.apiUrl,
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openApiUrlDialog,
                                showTrailingIcon = false,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        ImageVector.vectorResource(id = R.drawable.ic_link),
                                        contentDescription = stringResource(R.string.api_url)
                                    )
                                }
                            )
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.api_key),
                                description = if (platformData.token.isNullOrEmpty()) {
                                    stringResource(R.string.not_set)
                                } else {
                                    "••••••••"
                                },
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openApiTokenDialog,
                                showTrailingIcon = false,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        ImageVector.vectorResource(id = R.drawable.ic_key),
                                        contentDescription = stringResource(R.string.api_key)
                                    )
                                }
                            )
                        }

                        if (isOllamaPlatform) {
                            OllamaServerCard(
                                serverUrl = platformData.apiUrl.orEmpty(),
                                uiState = ollamaServerState,
                                currentModel = platformData.model,
                                onTestConnection = settingViewModel::checkOllamaServer,
                                onSelectModel = settingViewModel::updateApiModel
                            )
                        }

                        ProfileSectionTitle(title = stringResource(R.string.model_behavior))
                        val modelDescription = downloadedLocalModels
                            .firstOrNull { it.catalogEntryId == platformData.model }
                            ?.displayName ?: platformData.model
                        SettingItem(
                            modifier = Modifier.heightIn(min = 64.dp),
                            title = stringResource(R.string.api_model),
                            description = modelDescription,
                            enabled = platformData.enabled && !isFreePlatform,
                            onItemClick = settingViewModel::openApiModelDialog,
                            showTrailingIcon = false,
                            showLeadingIcon = true,
                            leadingIcon = {
                                Icon(
                                    ImageVector.vectorResource(id = R.drawable.ic_model),
                                    contentDescription = stringResource(R.string.api_model)
                                )
                            }
                        )
                        SettingItem(
                            title = stringResource(R.string.ultra_profile_title),
                            description = stringResource(R.string.ultra_slider_summary),
                            enabled = platformData.enabled && !isFreePlatform,
                            onItemClick = { profileTab = 4 },
                            showTrailingIcon = true,
                            showLeadingIcon = true,
                            leadingIcon = { Icon(Icons.Rounded.Build, null) }
                        )
                    }
                    if (profileTab == 4) {
                        var advanced by rememberSaveable(platformData.uid) { mutableStateOf(false) }
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            UltraIntelligencePreference(features.ultraIntelligenceEnabled, settingViewModel::setUltraIntelligenceEnabled)
                            TextButton(onClick = { advanced = !advanced }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.ultra_slider_advanced))
                            }
                        }
                        if (advanced) {
                            val profiles by settingViewModel.ultraProfiles.collectAsStateWithLifecycle()
                            UltraProfilePanel(platformData, profiles, features, behavior, onNavigateToUltra, settingViewModel::updateProfileBehavior)
                        }
                    }
                    if (profileTab == 2) {
                        ProfileSectionTitle(title = stringResource(R.string.advanced_settings))
                        val isReasoningDisabled = platformData.compatibleType == ClientType.OPENAI && platformData.reasoning
                        val usesNpuSampling = isLocalPlatform && !LocalAccelerators.shouldApplySampler(platformData.accelerator.orEmpty())
                        if (usesNpuSampling) {
                            Text(
                                "NPU uses the model’s built-in sampling defaults.",
                                Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val notSetText = stringResource(R.string.not_set)
                        var creativityDraft by remember(
                            platformData.uid,
                            platformData.temperature,
                            platformData.topP
                        ) {
                            mutableFloatStateOf(
                                SamplingCreativity.fromSampling(
                                    platformData.temperature,
                                    platformData.topP
                                )
                            )
                        }
                        CreativitySlider(
                            value = creativityDraft,
                            onValueChange = { creativityDraft = it },
                            onValueChangeFinished = {
                                settingViewModel.updateCreativity(creativityDraft)
                            },
                            enabled = platformData.enabled && !isReasoningDisabled && !usesNpuSampling
                        )
                        if (isLocalPlatform) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.top_k),
                                description = platformData.topK?.toString() ?: notSetText,
                                enabled = platformData.enabled && !usesNpuSampling,
                                onItemClick = settingViewModel::openTopKDialog,
                                showTrailingIcon = false,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        ImageVector.vectorResource(id = R.drawable.ic_chart),
                                        contentDescription = stringResource(R.string.top_k)
                                    )
                                }
                            )
                            if (platformData.compatibleType == ClientType.LITERT_LM) {
                                val contextPreference = features.localContextPreferences[platformData.uid]
                                Text("Context", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp))
                                androidx.compose.foundation.layout.FlowRow(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    listOf<Int?>(null, 1024, 2048, 4096, 8192).forEach { tokens ->
                                        androidx.compose.material3.FilterChip(
                                            selected = if (tokens == null) contextPreference?.policy != "MANUAL" else contextPreference?.policy == "MANUAL" && contextPreference.tokens == tokens,
                                            onClick = { settingViewModel.updateLocalContext(tokens) },
                                            label = { Text(tokens?.toString() ?: "Auto") }
                                        )
                                    }
                                }
                                Text("Auto selects context for available memory. Required instructions and tools must still fit. Fixed-context exports retain their compiled size.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
                            }
                            val maxTokensDescription = platformData.maxTokens?.toString()
                                ?: if (platformData.compatibleType == ClientType.LITERT_LM) "Automatic" else stringResource(R.string.output_tokens_unlimited)
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.max_tokens),
                                description = maxTokensDescription,
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openMaxTokensDialog,
                                showTrailingIcon = false,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Numbers,
                                        contentDescription = stringResource(R.string.max_tokens)
                                    )
                                }
                            )
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.accelerator),
                                description = acceleratorLabel(platformData.accelerator, acceleratorOptions.any { it.accelerator == LocalAccelerators.AUTO }),
                                enabled = platformData.enabled && acceleratorOptions.isNotEmpty(),
                                onItemClick = settingViewModel::openAcceleratorDialog,
                                showTrailingIcon = false,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Speed,
                                        contentDescription = stringResource(R.string.accelerator)
                                    )
                                }
                            )
                        }
                        SettingItem(
                            modifier = Modifier.heightIn(min = 64.dp),
                            title = stringResource(R.string.system_prompt),
                            description = platformData.systemPrompt,
                            enabled = platformData.enabled,
                            onItemClick = settingViewModel::openSystemPromptDialog,
                            showTrailingIcon = false,
                            showLeadingIcon = true,
                            leadingIcon = {
                                Icon(
                                    ImageVector.vectorResource(id = R.drawable.ic_instructions),
                                    contentDescription = stringResource(R.string.system_prompt)
                                )
                            }
                        )
                        SettingItem(
                            modifier = Modifier.heightIn(min = 64.dp),
                            title = "Engineering budget: " + (features.engineeringProfiles[platformData.uid]?.mode?.name ?: "OFF").lowercase().replace('_', ' '),
                            description = "Tap to cycle Off, Quick, Standard, Deep, Engineering Max and Adaptive. GitHub context and output targets respect existing limits. Provider thinking controls remain separate.",
                            enabled = platformData.enabled,
                            onItemClick = settingViewModel::cycleEngineeringMode,
                            showLeadingIcon = false,
                            showTrailingIcon = true
                        )
                        if (!isLocalPlatform && !isFreePlatform) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.timeout),
                                description = formatPlatformTimeout(platformData.timeout, stringResource(R.string.not_set)),
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openTimeoutDialog,
                                showTrailingIcon = false,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        ImageVector.vectorResource(id = R.drawable.ic_info),
                                        contentDescription = stringResource(R.string.timeout)
                                    )
                                }
                            )
                        }
                        if (platformData.compatibleType == ClientType.GOOGLE) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.gemini_safety_settings),
                                description = stringResource(R.string.gemini_safety_settings),
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openGeminiSafetyDialog,
                                showTrailingIcon = false,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        ImageVector.vectorResource(id = R.drawable.ic_info),
                                        contentDescription = stringResource(R.string.gemini_safety_settings)
                                    )
                                }
                            )
                        }
                        if (platformData.compatibleType == ClientType.OPENROUTER) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.openrouter_advanced_settings),
                                description = if (platformData.openRouterRouting.isNullOrBlank()) {
                                    stringResource(R.string.default_label)
                                } else {
                                    stringResource(R.string.custom)
                                },
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openOpenRouterSettingsDialog,
                                showTrailingIcon = true,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        ImageVector.vectorResource(id = R.drawable.ic_instructions),
                                        contentDescription = stringResource(R.string.openrouter_advanced_settings)
                                    )
                                }
                            )
                        }
                        if (platformData.compatibleType == ClientType.OLLAMA) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.ollama_advanced_options),
                                description = if (platformData.ollamaOptions.isNullOrBlank()) {
                                    stringResource(R.string.default_label)
                                } else {
                                    stringResource(R.string.custom)
                                },
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openOllamaAdvancedDialog,
                                showTrailingIcon = true,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Tune,
                                        contentDescription = stringResource(R.string.ollama_advanced_options)
                                    )
                                }
                            )
                        }
                        if (platformData.compatibleType == ClientType.LLAMA) {
                            SettingItem(
                                modifier = Modifier.heightIn(min = 64.dp),
                                title = stringResource(R.string.llama_advanced_settings),
                                description = stringResource(R.string.llama_advanced_settings_description),
                                enabled = platformData.enabled,
                                onItemClick = settingViewModel::openLlamaAdvancedDialog,
                                showTrailingIcon = true,
                                showLeadingIcon = true,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Tune,
                                        contentDescription = stringResource(R.string.llama_advanced_settings)
                                    )
                                }
                            )
                        }
                        val reasoningPreference = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(
                            platformData.reasoning,
                            features.profileReasoningPreferences[platformData.uid],
                            features.llamaReasoningModes[platformData.uid].takeIf { platformData.compatibleType == ClientType.LLAMA }
                        )
                        ProfileReasoningPreferenceControl(
                            reasoningPreference,
                            platformData.enabled,
                            settingViewModel::setProfileReasoningMode,
                            llama = platformData.compatibleType == ClientType.LLAMA
                        )
                        if (platformData.compatibleType == ClientType.LLAMA) {
                            LlamaReasoningSettings(
                                preference = reasoningPreference,
                                enabled = platformData.enabled,
                                onSave = settingViewModel::setLlamaReasoningOptions
                            )
                        }
                        EffectiveProfileSettingsPanel(
                            effectiveProfileSettings(platformData, reasoningPreference),
                            platformData.enabled,
                            (settingViewModel::openOpenRouterSettingsDialog).takeIf { platformData.compatibleType == ClientType.OPENROUTER }
                        )
                        if (platformData.compatibleType == ClientType.OPENROUTER) {
                            OpenRouterDeliveryControls(platformData, settingViewModel::updateOpenRouterRouting)
                        }
                        if (platformData.compatibleType == ClientType.LLAMA) {
                            ReasoningCapabilityContent(
                                reasoningPreference.mode,
                                reasoningCapability,
                                onRecheck = { settingViewModel.checkReasoningCapability(forceRefresh = true) },
                                onSwitchToAuto = settingViewModel::switchLlamaReasoningToAuto,
                                enabled = platformData.enabled
                            )
                        }

                        if (!isLocalPlatform && !isFreePlatform) {
                            // Provider-specific OpenRouter batching lives exclusively in
                            // OpenRouter Provider Settings. Keep these legacy per-profile controls
                            // only for providers whose batch configuration is still profile-scoped.
                            if (platformData.compatibleType == ClientType.OPENAI ||
                                platformData.compatibleType == ClientType.ANTHROPIC
                            ) {
                                PreferenceListSwitch(
                                    modifier = Modifier.heightIn(min = 64.dp),
                                    title = stringResource(R.string.batch_mode),
                                    description = stringResource(R.string.batch_mode_description),
                                    icon = Icons.Rounded.AllInbox,
                                    enabled = platformData.enabled,
                                    isChecked = platformData.batchMode,
                                    onCheckedChange = {
                                        settingViewModel.updatePlatform(platformData.copy(batchMode = it))
                                    }
                                )
                                if (platformData.batchMode) {
                                    SettingItem(
                                        modifier = Modifier.heightIn(min = 64.dp),
                                        title = stringResource(R.string.batch_api_url),
                                        description = platformData.batchApiUrl ?: stringResource(R.string.not_set),
                                        enabled = platformData.enabled,
                                        onItemClick = { showBatchUrlDialog = true },
                                        showTrailingIcon = false,
                                        showLeadingIcon = true,
                                        leadingIcon = {
                                            Icon(
                                                ImageVector.vectorResource(id = R.drawable.ic_link),
                                                contentDescription = stringResource(R.string.batch_api_url)
                                            )
                                        }
                                    )
                                }
                            }
                        }

                        if (supportsTools) PlatformMaxToolCallsSettingHost(settingViewModel)
                    }
                    if (profileTab == 1) {
                        EffectiveSearchInventoryPanel(settingViewModel)
                        ProfileToolsPanel(
                            viewModel = settingViewModel,
                            platform = platformData,
                            supportsTools = supportsTools,
                            onLocationChange = { enabled ->
                                if (!enabled) {
                                    settingViewModel.toggleDeviceLocation(false)
                                    settingViewModel.setProfileServiceEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEVICE_LOCATION, false)
                                } else {
                                    val fineGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                                    val coarseGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                                    if (fineGranted || coarseGranted) {
                                        settingViewModel.toggleDeviceLocation(true)
                                        settingViewModel.setProfileServiceEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEVICE_LOCATION, true)
                                    } else {
                                        locationPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                                    }
                                }
                            },
                            onServiceChange = { id, enabled, connectionUids ->
                                val needsPermission = enabled && toolBindingState.mcpConnections.any { it.connectionUid in connectionUids && it.endpointUrl?.let(::requiresLocalNetworkAccess) == true }
                                if (needsPermission && Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
                                    pendingServiceEnable = id to connectionUids
                                    localNetworkPermissionLauncher.launch(PERMISSION_ACCESS_LOCAL_NETWORK)
                                } else {
                                    settingViewModel.setProfileServiceEnabled(id, enabled, connectionUids)
                                }
                            },
                            onMcpClick = {
                                val needsPermission = toolBindingState.mcpConnections.any { connection -> connection.endpointUrl?.let(::requiresLocalNetworkAccess) == true }
                                if (needsPermission && Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
                                    openMcpToolsAfterPermission = true
                                    localNetworkPermissionLauncher.launch(PERMISSION_ACCESS_LOCAL_NETWORK)
                                } else {
                                    onNavigateToMcpTools()
                                }
                            }
                        )
                        if (isFreePlatform) {
                            SettingItem(
                                title = "Reset MCP data-sharing permissions",
                                description = "Require the slider acknowledgement again for this free profile.",
                                enabled = true,
                                onItemClick = settingViewModel::resetFreeToolPermissions,
                                showTrailingIcon = true,
                                showLeadingIcon = false
                            )
                        }
                    }
                    if (profileTab == 3) {
                        ProfileStatisticsTab(
                            profileUid = platformData.uid,
                            profileName = platformData.name,
                            onQuickBenchmark = onNavigateToBenchmarks,
                            onViewAllStatistics = onNavigateToUsage
                        )
                    }

                    PlatformNameDialog(dialogState, platformData.name, settingViewModel)
                    if (dialogState.isLabelsDialogOpen) {
                        ProfileLabelEditorDialog(
                            currentLabels = profileLabels,
                            reusableLabels = reusableLabels,
                            onDismiss = settingViewModel::closeLabelsDialog,
                            onSave = settingViewModel::saveProfileLabels
                        )
                    }
                    if (!isLocalPlatform && !isFreePlatform) {
                        APIUrlDialog(dialogState, platformData.apiUrl, settingViewModel)
                        APIKeyDialog(dialogState, platformData.token, settingViewModel)
                        if (platformData.compatibleType == ClientType.NVIDIA && dialogState.isApiModelDialogOpen) {
                            NvidiaModelPickerDialog(
                                apiUrl = platformData.apiUrl,
                                apiKey = platformData.token.orEmpty(),
                                connectionUid = platformData.providerConnectionUid,
                                currentModel = platformData.model,
                                onDismiss = settingViewModel::closeApiModelDialog,
                                onModelSelected = settingViewModel::updateApiModel
                            )
                        } else if (platformData.compatibleType == ClientType.OPENROUTER && dialogState.isApiModelDialogOpen) {
                            OpenRouterModelPickerDialog(
                                currentModel = platformData.model,
                                connectionUid = platformData.providerConnectionUid,
                                onDismiss = settingViewModel::closeApiModelDialog,
                                onModelSelected = settingViewModel::updateApiModel
                            )
                        } else if (platformData.compatibleType == ClientType.LLAMA && dialogState.isApiModelDialogOpen) {
                            LlamaModelPickerDialog(
                                baseUrl = platformData.apiUrl,
                                currentModel = platformData.model,
                                onDismiss = settingViewModel::closeApiModelDialog,
                                onModelSelected = settingViewModel::updateApiModel
                            )
                        } else {
                            ModelDialog(dialogState, platformData.model, settingViewModel)
                        }
                        TimeoutDialog(dialogState, platformData.timeout, settingViewModel)
                    } else if (isLocalPlatform) {
                        LocalModelDialog(
                            dialogState = dialogState,
                            selectedCatalogEntryId = platformData.model,
                            models = downloadedLocalModels,
                            onNavigateToLocalModels = onNavigateToLocalModels,
                            settingViewModel = settingViewModel
                        )
                        TopKDialog(dialogState, platformData.topK, settingViewModel)
                        MaxTokensDialog(dialogState, platformData.maxTokens, settingViewModel)
                        AcceleratorDialog(dialogState, platformData.accelerator, acceleratorOptions, settingViewModel)
                    }
                    SystemPromptDialog(dialogState, platformData.systemPrompt ?: "", settingViewModel)
                    GeminiSafetySettingsDialog(dialogState, platformData, settingViewModel)
                    OpenRouterAdvancedSettingsDialog(dialogState, platformData.openRouterRouting, settingViewModel)
                    OllamaAdvancedSettingsDialog(dialogState, platformData.ollamaOptions, settingViewModel)
                    LlamaAdvancedSettingsDialog(dialogState, settingViewModel)
                    DeletePlatformDialog(dialogState, settingViewModel)
                    SearchBackendDialog(toolBindingState, settingViewModel)
                    LegacyMcpToolsDialog(toolBindingState, settingViewModel)

                    if (showBatchUrlDialog) {
                        var batchUrlInput by remember { mutableStateOf(platformData.batchApiUrl.orEmpty()) }
                        AlertDialog(
                            onDismissRequest = { showBatchUrlDialog = false },
                            title = { Text(stringResource(R.string.batch_api_url)) },
                            text = {
                                OutlinedTextField(
                                    value = batchUrlInput,
                                    onValueChange = { batchUrlInput = it },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    val url = batchUrlInput.trim().takeIf { it.isNotBlank() }
                                    settingViewModel.updatePlatform(platformData.copy(batchApiUrl = url))
                                    showBatchUrlDialog = false
                                }) {
                                    Text(stringResource(R.string.confirm))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showBatchUrlDialog = false }) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }
                        )
                    }

                    toolBindingState.errorMessage?.let { message ->
                        AlertDialog(
                            title = { Text(stringResource(R.string.error)) },
                            text = { Text(message) },
                            onDismissRequest = settingViewModel::clearToolError,
                            confirmButton = {
                                TextButton(onClick = settingViewModel::clearToolError) {
                                    Text(stringResource(R.string.close))
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileSectionTitle(title: String) {
    val displayTitle = title.split(Regex("\\s+")).joinToString(" ") { word ->
        word.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
    }
    Text(
        text = displayTitle,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp)
    )
}

@Composable
internal fun SearchBackendDialog(
    toolBindingState: PlatformSettingViewModel.ToolBindingState,
    settingViewModel: PlatformSettingViewModel
) {
    if (toolBindingState.isSearchBackendDialogOpen) {
        var selected by remember(toolBindingState.selectedSearchConnectionUids) { mutableStateOf(toolBindingState.selectedSearchConnectionUids) }
        var selectedTools by remember(toolBindingState.selectedMcpTools) { mutableStateOf(toolBindingState.selectedMcpTools) }
        val features by settingViewModel.featureSettings.collectAsStateWithLifecycle()
        val behavior = features.profileBehavior[settingViewModel.platformUid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()
        val platform by settingViewModel.platformState.collectAsStateWithLifecycle()
        val builtInAllowed = features.savedToolPluginState(ToolPluginId.WEB_ACCESS)
        val onlineAllowed = platform?.let { !it.disableAllTools && !it.disableRemoteTools } == true
        val canSelectBuiltIn = builtInAllowed && onlineAllowed
        val savedBuiltIn = features.isToolPluginSelected(settingViewModel.platformUid, ToolPluginId.WEB_SEARCH)
        var builtIn by remember(settingViewModel.platformUid, savedBuiltIn, canSelectBuiltIn) { mutableStateOf(savedBuiltIn) }
        var crawlerEnabled by remember(behavior.crawlersEnabled) { mutableStateOf(behavior.crawlersEnabled) }
        var crawlPages by remember(behavior.maxCrawlPages) { mutableStateOf(behavior.maxCrawlPages.toFloat()) }
        var crawlerIds by remember(behavior.crawlerToolIds) { mutableStateOf(behavior.crawlerToolIds) }
        var crawlerSelectionInitialized by remember(behavior.crawlerSelectionInitialized) { mutableStateOf(behavior.crawlerSelectionInitialized) }
        var crawlerIntelligence by remember(behavior.crawlerIntelligence) { mutableStateOf(behavior.crawlerIntelligence) }
        var validCrawlerBudget by remember { mutableStateOf(true) }
        val crawlerService = features.pluginExecution[dev.chungjungsoo.gptmobile.data.model.ToolPluginId.CRAWLERS] ?: dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings()
        val crawlerDefaults = crawlerService.crawlerIntelligence.copy(maxPages = minOf(crawlerService.crawlerMaxPages, crawlerService.crawlerIntelligence.maxPages)).normalized()

        val discoveredSearchTools = toolBindingState.mcpToolOptions.filter {
            dev.chungjungsoo.gptmobile.data.agent.tool.isNamedWebSearch(it.toolName, it.description.orEmpty())
        }
        val discoveredSearchSelections = discoveredSearchTools.map {
            dev.chungjungsoo.gptmobile.data.repository.ToolBindingSelection(it.connectionUid, it.toolName)
        }.toSet()
        val unavailableSearchSelections = selectedTools.filter { selection ->
            selection !in discoveredSearchSelections &&
                dev.chungjungsoo.gptmobile.data.agent.tool.isNamedWebSearch(selection.toolName, "")
        }.toSet()
        val discoveredConnectionUids = discoveredSearchTools.map { it.connectionUid }.toSet()
        val unavailableSelectedConnectionUids = unavailableSearchSelections.map { it.connectionUid }.toSet()
        val unavailableSearchConnections = toolBindingState.mcpConnections.filter { connection ->
            connection.connectionUid !in discoveredConnectionUids &&
                connection.connectionUid !in unavailableSelectedConnectionUids &&
                listOf(connection.name, connection.alias, connection.approvedReadTools)
                    .joinToString(" ")
                    .contains(Regex("""(?i)\b(brave|search|exa|perplexity|firecrawl)\b"""))
        }

        AlertDialog(
            icon = { Icon(dev.chungjungsoo.gptmobile.presentation.ui.chat.toolActivityIcon("web_search"), null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(stringResource(R.string.ui_v2_search_engines)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PreferenceListSwitch(
                        title = "Built-In DuckDuckGo",
                        icon = dev.chungjungsoo.gptmobile.presentation.ui.chat.toolActivityIcon("web_search"),
                        description = when {
                            !builtInAllowed -> "Paused in Plugins & Tools. Your saved choice is shown."
                            !onlineAllowed -> "Online tools are paused for this profile. Saved choice shown."
                            else -> "Shared across profiles. Each profile must allow online tools."
                        },
                        enabled = canSelectBuiltIn,
                        isChecked = builtIn,
                        onCheckedChange = { builtIn = it }
                    )

                    if (toolBindingState.searchConnections.isNotEmpty() || discoveredSearchTools.isNotEmpty() || unavailableSearchSelections.isNotEmpty()) {
                        Text(stringResource(R.string.ui_v2_additional_search_engines), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }

                    toolBindingState.searchConnections.forEach { connection ->
                        PreferenceListSwitch(
                            title = connection.name,
                            icon = dev.chungjungsoo.gptmobile.presentation.ui.chat.toolActivityIcon("web_search"),
                            description = "Connected Search Engine",
                            isChecked = connection.connectionUid in selected,
                            onCheckedChange = { enabled ->
                                selected = if (enabled) selected + connection.connectionUid else selected - connection.connectionUid
                            }
                        )
                    }

                    discoveredSearchTools.forEach { tool ->
                        val selection = dev.chungjungsoo.gptmobile.data.repository.ToolBindingSelection(tool.connectionUid, tool.toolName)
                        PreferenceListSwitch(
                            title = tool.connectionName,
                            icon = dev.chungjungsoo.gptmobile.presentation.ui.chat.toolActivityIcon("web_search"),
                            description = "MCP · ${tool.toolName}",
                            isChecked = selection in selectedTools,
                            onCheckedChange = { enabled ->
                                selectedTools = if (enabled) selectedTools + selection else selectedTools - selection
                            }
                        )
                    }

                    unavailableSearchSelections.forEach { selection ->
                        val connectionName = toolBindingState.mcpConnections.firstOrNull { it.connectionUid == selection.connectionUid }?.name ?: "MCP Search"
                        PreferenceListSwitch(
                            title = connectionName,
                            icon = dev.chungjungsoo.gptmobile.presentation.ui.chat.toolActivityIcon("web_search"),
                            description = "MCP · ${selection.toolName} · Currently Unavailable",
                            isChecked = true,
                            onCheckedChange = { enabled ->
                                if (!enabled) selectedTools = selectedTools - selection
                            }
                        )
                    }

                    unavailableSearchConnections.forEach { connection ->
                        PreferenceListSwitch(
                            title = connection.name,
                            icon = dev.chungjungsoo.gptmobile.presentation.ui.chat.toolActivityIcon("web_search"),
                            description = "MCP Search Engine · Currently Unavailable",
                            enabled = false,
                            isChecked = false,
                            onCheckedChange = {}
                        )
                    }

                    androidx.compose.material3.HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.ui_v2_crawlers), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Switch(crawlerEnabled, { enabled ->
                            val allowed = crawlerService.crawlerNative && features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.CRAWLERS) && features.isToolPluginEnabledForProfile(settingViewModel.platformUid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.READ_URL)
                            val changed = behavior.copy(crawlerToolIds = crawlerIds, crawlerSelectionInitialized = crawlerSelectionInitialized).withCrawlersEnabled(enabled, allowed)
                            crawlerEnabled = changed.crawlersEnabled
                            crawlerIds = changed.crawlerToolIds
                            crawlerSelectionInitialized = changed.crawlerSelectionInitialized
                        })
                    }
                    if (crawlerEnabled) {
                        val retrievalPageLimit = if (crawlerService.retrievalIntelligence.enabled) crawlerService.crawlerRetrievalIntelligence().maxPages else crawlerService.crawlerMaxPages
                        val crawlerPolicy = dev.chungjungsoo.gptmobile.data.model.effectiveCrawlerIntelligence(crawlerDefaults, crawlerIntelligence)
                        val effectivePageLimit = minOf(crawlPages.toInt(), if (crawlerPolicy.enabled) crawlerPolicy.maxPages else retrievalPageLimit)
                        Text("Maximum pages for this profile · ${crawlPages.toInt()}", style = MaterialTheme.typography.labelLarge)
                        androidx.compose.material3.Slider(crawlPages.coerceIn(1f, 100f), { crawlPages = it }, valueRange = 1f..100f, steps = 98)
                        Text("Current managed-crawl ceiling · $effectivePageLimit pages. The service settings, research depth and remaining task budgets can reduce this limit.", style = MaterialTheme.typography.bodySmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Customize crawler AI for this profile", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Switch(crawlerIntelligence != null, { custom ->
                                crawlerIntelligence = if (custom) crawlerDefaults.copy(maxPages = minOf(crawlerDefaults.maxPages, crawlPages.toInt())) else null
                            })
                        }
                        crawlerIntelligence?.let { custom ->
                            CrawlerIntelligenceSettingsPanel(
                                settings = custom,
                                features = features,
                                onChange = { crawlerIntelligence = it },
                                primaryUid = settingViewModel.platformUid,
                                limits = crawlerDefaults.copy(maxPages = minOf(crawlerDefaults.maxPages, crawlPages.toInt())),
                                onValidityChanged = { validCrawlerBudget = it }
                            )
                        } ?: Text("Uses the Crawler Intelligence profile and strategy from Plugins & Tools. Your page permission above still applies.", style = MaterialTheme.typography.bodySmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.ui_v2_built_in_page_reader), Modifier.weight(1f))
                            Switch(":read_url" in crawlerIds, { checked ->
                                crawlerIds = if (checked) crawlerIds + ":read_url" else crawlerIds - ":read_url"
                                crawlerSelectionInitialized = true
                            })
                        }
                        Text("Native reading is tried first when selected. Other readers require their own selection and permissions. Existing empty selections stay unchanged.", style = MaterialTheme.typography.bodySmall)
                        if (crawlerIds.isEmpty()) Text("Choose a reader to acquire pages. Search snippets can still be returned without page reading.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        if (features.pluginExecution[dev.chungjungsoo.gptmobile.data.model.ToolPluginId.CRAWLERS]?.crawlerJina == true) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Jina Reader · shares selected public URLs", Modifier.weight(1f))
                                Switch(":jina_crawler_fetch" in crawlerIds, { checked -> crawlerIds = if (checked) crawlerIds + ":jina_crawler_fetch" else crawlerIds - ":jina_crawler_fetch" })
                            }
                        }
                        toolBindingState.mcpToolOptions.filter {
                            dev.chungjungsoo.gptmobile.data.agent.tool.isCrawlerTool(it.toolName, it.description.orEmpty()) &&
                                !dev.chungjungsoo.gptmobile.data.agent.tool.isNamedWebSearch(it.toolName, it.description.orEmpty())
                        }.forEach { tool ->
                            val id = "${tool.connectionUid}:${tool.toolName}"
                            val selection = dev.chungjungsoo.gptmobile.data.repository.ToolBindingSelection(tool.connectionUid, tool.toolName)
                            PreferenceListSwitch(
                                title = tool.connectionName,
                                icon = dev.chungjungsoo.gptmobile.presentation.ui.chat.toolActivityIcon("read_url"),
                                description = "MCP · ${tool.toolName}",
                                isChecked = id in crawlerIds,
                                onCheckedChange = { checked ->
                                    crawlerIds = if (checked) crawlerIds + id else crawlerIds - id
                                    selectedTools = if (checked) selectedTools + selection else selectedTools - selection
                                }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            if (canSelectBuiltIn) builtIn = true
                            selected = toolBindingState.searchConnections.map { it.connectionUid }.toSet()
                            selectedTools = selectedTools + discoveredSearchSelections
                        }) { Text(stringResource(R.string.ui_v2_select_all)) }
                        TextButton(enabled = canSelectBuiltIn, onClick = {
                            builtIn = true
                            selected = emptySet()
                            selectedTools = selectedTools - discoveredSearchSelections - unavailableSearchSelections
                        }) { Text(stringResource(R.string.ui_v2_built_in_only)) }
                    }
                    toolBindingState.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            onDismissRequest = settingViewModel::closeSearchBackendDialog,
            confirmButton = {
                TextButton(enabled = crawlerIntelligence == null || validCrawlerBudget, onClick = {
                    settingViewModel.updateProfileBehavior { it.copy(crawlersEnabled = crawlerEnabled, crawlerToolIds = crawlerIds, crawlerSelectionInitialized = crawlerSelectionInitialized, maxCrawlPages = crawlPages.toInt(), crawlerSettingsVersion = 1, crawlerIntelligence = crawlerIntelligence) }
                    if (":read_url" in crawlerIds && crawlerEnabled) settingViewModel.toggleReadUrl(true)
                    settingViewModel.selectSearchBackends(selected, selectedTools, builtIn.takeIf { canSelectBuiltIn && it != savedBuiltIn })
                }) { Text(stringResource(R.string.ui_v2_save_engines)) }
            },
            dismissButton = { TextButton(onClick = settingViewModel::closeSearchBackendDialog) { Text(stringResource(R.string.fact_vault_screen_label_19)) } }
        )
    }
}

@Composable
private fun LegacyMcpToolsDialog(
    toolBindingState: PlatformSettingViewModel.ToolBindingState,
    settingViewModel: PlatformSettingViewModel
) {
    if (!toolBindingState.isMcpToolsDialogOpen) return
    AlertDialog(
        title = { Text(stringResource(R.string.mcp_server)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    toolBindingState.mcpConnections.isEmpty() -> Text(stringResource(R.string.no_tool_connections))

                    toolBindingState.isMcpToolsLoading -> CircularProgressIndicator(
                        modifier = Modifier
                            .padding(16.dp)
                            .semantics { contentDescription = "Discovering MCP tools" }
                    )

                    toolBindingState.mcpToolOptions.isEmpty() -> Text(stringResource(R.string.no_tool_connections))

                    else -> toolBindingState.mcpToolOptions.forEach { option ->
                        val selected = toolBindingState.pendingMcpTools.any {
                            it.connectionUid == option.connectionUid && it.toolName == option.toolName
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = selected,
                                    onValueChange = { settingViewModel.toggleMcpTool(option.connectionUid, option.toolName) }
                                )
                                .semantics { contentDescription = "${option.connectionName} ${option.toolName}" }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = selected, onCheckedChange = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(
                                    text = option.toolName,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = "${option.connectionName} • ${option.modelToolName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                option.description?.takeIf(String::isNotBlank)?.let { description ->
                                    Text(
                                        text = description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        onDismissRequest = settingViewModel::closeMcpToolsDialog,
        confirmButton = {
            TextButton(
                onClick = settingViewModel::saveMcpTools,
                enabled = !toolBindingState.isMcpToolsLoading
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = settingViewModel::closeMcpToolsDialog) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PlatformTopAppBar(
    title: String,
    onNavigationClick: () -> Unit,
    onDeleteClick: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior
) {
    var expanded by remember { mutableStateOf(false) }

    LargeTopAppBar(
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        navigationIcon = {
            IconButton(onClick = onNavigationClick) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.arrow_icon)
                )
            }
        },
        actions = {
            IconButton(onClick = { expanded = true }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.options)
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.delete)) },
                    onClick = {
                        expanded = false
                        onDeleteClick()
                    }
                )
            }
        },
        scrollBehavior = scrollBehavior
    )
}

@Composable
fun PreferenceSwitchWithContainer(
    title: String,
    isChecked: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }

    ListItem(
        modifier = Modifier
            .settingSearchFocus(title)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .toggleable(
                value = isChecked,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Switch,
                onValueChange = { onClick() }
            ),
        headlineContent = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        },
        trailingContent = {
            Switch(
                checked = isChecked,
                onCheckedChange = null,
                thumbContent = {
                    if (isChecked) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(SwitchDefaults.IconSize)
                        )
                    }
                }
            )
        },
        colors = ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    )
}

@Composable
fun PreferenceListSwitch(
    modifier: Modifier = Modifier,
    title: String,
    description: String? = null,
    icon: ImageVector,
    enabled: Boolean = true,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val displayTitle = title.split(Regex("\\s+")).joinToString(" ") { word ->
        word.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
    }
    val compactDescription = description?.takeIf { it.length <= 72 }

    ListItem(
        modifier = modifier.settingSearchFocus(title)
            .fillMaxWidth()
            .toggleable(
                value = isChecked,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            ),
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    modifier = Modifier.weight(1f)
                )
                if (description != null && compactDescription == null) SettingsHelpIcon(description)
            }
        },
        supportingContent = compactDescription?.let {
            {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                )
            }
        },
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
            )
        },
        trailingContent = {
            Switch(
                checked = isChecked,
                onCheckedChange = null,
                enabled = enabled,
                thumbContent = {
                    if (isChecked) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(SwitchDefaults.IconSize)
                        )
                    }
                }
            )
        }
    )
}

@Composable
fun ExtendedThinkingSwitch(
    modifier: Modifier = Modifier,
    enabled: Boolean,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    PreferenceListSwitch(
        modifier = modifier,
        title = stringResource(R.string.extended_thinking),
        description = stringResource(R.string.extended_thinking_description),
        icon = ImageVector.vectorResource(id = R.drawable.ic_extended_thinking),
        enabled = enabled,
        isChecked = isChecked,
        onCheckedChange = onCheckedChange
    )
}

@Composable
private fun acceleratorLabel(accelerator: String?, gguf: Boolean): String = when (LocalAccelerators.normalize(accelerator)) {
    LocalAccelerators.GPU -> if (gguf) "Vulkan GPU" else stringResource(R.string.accelerator_gpu)
    LocalAccelerators.OPENCL -> "OpenCL GPU"
    LocalAccelerators.AUTO -> "Auto (tested configuration)"
    LocalAccelerators.NPU -> stringResource(R.string.accelerator_npu)
    else -> stringResource(R.string.accelerator_cpu)
}

/** Availability mirrors the owning form: provider credentials are never duplicated into a linked profile. */
@Composable
internal fun profileControlSearchEntries(profile: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2, hasConnection: Boolean): List<SettingsSearchEntry> {
    val local = profile.compatibleType == ClientType.LITERT_LM
    val free = profile.compatibleType == ClientType.FREE
    val controls = mutableListOf(0 to R.string.ai_profile_name, 0 to R.string.api_model, 2 to R.string.system_prompt)
    controls += 0 to if (local) R.string.enable_platform else R.string.enable
    if (!local && !free && !hasConnection) controls += listOf(0 to R.string.api_url, 0 to R.string.api_key)
    if (hasConnection && !local) controls += 0 to R.string.provider_connection
    if (local) controls += listOf(2 to R.string.top_k, 2 to R.string.max_tokens, 2 to R.string.accelerator)
    if (!local && !free) controls += listOf(2 to R.string.timeout, 2 to R.string.extended_thinking)
    when (profile.compatibleType) {
        ClientType.GOOGLE -> controls += 2 to R.string.gemini_safety_settings
        ClientType.OPENROUTER -> controls += 2 to R.string.openrouter_advanced_settings
        ClientType.OLLAMA -> controls += 2 to R.string.ollama_advanced_options
        ClientType.LLAMA -> controls += 2 to R.string.llama_advanced_settings
        else -> Unit
    }
    if (profile.compatibleType in setOf(ClientType.OPENAI, ClientType.ANTHROPIC)) {
        controls += 2 to R.string.batch_mode
        if (profile.batchMode) controls += 2 to R.string.batch_api_url
    }
    val entries = controls.map { (tab, resource) ->
        val title = stringResource(resource)
        val keywords = if (resource == R.string.llama_advanced_settings) "Windows Gateway startup GPU layers reserve fit target parallel slots KV context" else ""
        SettingsSearchEntry("profile.${profile.uid}.$resource", title, "AI › ${profile.name} › ${if (tab == 0) "Profile" else "Advanced"}", SettingsSearchDestination.PROFILES, "${profile.uid}|$tab|$title", "${profile.name} ${profile.model} $keywords")
    }.toMutableList()
    if (profile.compatibleType == ClientType.LLAMA) {
        entries += SettingsSearchEntry(
            "profile.${profile.uid}.llama_reasoning",
            LLAMA_REASONING_TITLE,
            "AI › ${profile.name} › Advanced",
            SettingsSearchDestination.PROFILES,
            "${profile.uid}|2|$LLAMA_REASONING_TITLE",
            "${profile.name} ${profile.model} thinking effort budget tokens message preserve history"
        )
    }
    entries += SettingsSearchEntry("profile.${profile.uid}.tools", "Tools", "AI › ${profile.name} › Tools", SettingsSearchDestination.PROFILES, "${profile.uid}|1|", "${profile.name} permissions services")
    return entries
}
