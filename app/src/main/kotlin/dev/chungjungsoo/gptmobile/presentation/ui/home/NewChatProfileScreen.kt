package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.aiProfileDisplayName
import dev.chungjungsoo.gptmobile.data.model.collectReusableProfileLabels
import dev.chungjungsoo.gptmobile.data.model.parseProfileLabels
import dev.chungjungsoo.gptmobile.data.model.researchStartBlockReason
import dev.chungjungsoo.gptmobile.data.pricing.decimalRate
import dev.chungjungsoo.gptmobile.data.pricing.priceContextKey
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility
import dev.chungjungsoo.gptmobile.data.readiness.ConfiguredInferenceRoute
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.ProfileLabelChip
import dev.chungjungsoo.gptmobile.presentation.common.ProfileSearchField
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.profileMatchesQuery
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayModelPreparationContent
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PrivacyModePanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf

private enum class ProfileFilter(val title: String) {
    ALL("All"),
    FAVORITES("Favorites"),
    LOCAL("Local"),
    REMOTE("Remote"),
    RESEARCH("Research-ready")
}
private enum class ProfileSort(val title: String) {
    FAVORITES("Favorites first"),
    NAME("Name A–Z"),
    PROVIDER("Provider"),
    MODEL("Model"),
    BENCHMARK("Benchmark score"),
    PRICE("Listed input price · USD")
}

private fun isLocalOrSelfHosted(profile: PlatformV2): Boolean =
    profile.compatibleType.name in setOf("LITERT_LM", "LLAMA", "OLLAMA")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewChatProfileScreen(
    viewModel: NewChatViewModel,
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
    onManageProfiles: () -> Unit,
    onManageTools: () -> Unit,
    insightViewModel: NewChatInsightsViewModel = hiltViewModel()
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val features by viewModel.features.collectAsStateWithLifecycle()
    val privacy by viewModel.privacyState.collectAsStateWithLifecycle()
    val privacySelected by viewModel.privacySelected.collectAsStateWithLifecycle()
    dev.chungjungsoo.gptmobile.presentation.common.PrivateConversationScreenProtection(privacySelected)
    val privacyUpdates by viewModel.privacyUpdates.collectAsStateWithLifecycle()
    val privacyChecking by viewModel.privacyChecking.collectAsStateWithLifecycle()
    val selected by viewModel.selectedUids.collectAsStateWithLifecycle()
    val modelPreparation by viewModel.gatewayModelPreparation.collectAsStateWithLifecycle()
    val primary by viewModel.primaryUid.collectAsStateWithLifecycle()
    val researchDepth by viewModel.researchDepth.collectAsStateWithLifecycle()
    val creating by viewModel.creating.collectAsStateWithLifecycle()
    val firstMessage by viewModel.firstMessage.collectAsStateWithLifecycle()
    val suggestedMode = remember(firstMessage) { routeForFirstMessage(firstMessage) }
    var showFirstMessage by rememberSaveable { mutableStateOf(false) }
    var proposedProfile by remember { mutableStateOf<PlatformV2?>(null) }
    var proposedChoice by remember { mutableStateOf<ChatRouteChoice?>(null) }
    var proposedResearch by remember { mutableStateOf(false) }
    val approvingResearch by viewModel.approvingResearch.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val insights by insightViewModel.insights.collectAsStateWithLifecycle()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val gatewayObservations = remember(viewModel, windowFocused) { if (windowFocused) viewModel.gatewayAvailability else flowOf(emptyMap()) }
    val gatewayAvailability by gatewayObservations.collectAsStateWithLifecycle(initialValue = emptyMap(), minActiveState = Lifecycle.State.RESUMED)
    val listState = rememberLazyListState()
    val visibleKeys by remember(listState) { derivedStateOf { listState.layoutInfo.visibleItemsInfo.mapTo(mutableSetOf()) { it.key } } }
    val accessibilityInteracting by rememberGatewayAccessibilityInteraction()
    var pointerDown by remember { mutableStateOf(false) }
    var focusedUid by remember { mutableStateOf<String?>(null) }
    var waitingForIdle by remember { mutableStateOf(false) }
    val interactionActive = pointerDown || listState.isScrollInProgress || focusedUid != null
    LaunchedEffect(interactionActive) {
        if (interactionActive) {
            waitingForIdle = true
        } else {
            delay(250)
            waitingForIdle = false
        }
    }
    val kind = viewModel.type ?: NewChatType.SINGLE
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(ProfileFilter.ALL.name) }
    var sortName by rememberSaveable { mutableStateOf(ProfileSort.FAVORITES.name) }
    var labelKey by rememberSaveable { mutableStateOf<String?>(null) }
    var sortOpen by rememberSaveable { mutableStateOf(false) }
    var primaryOpen by rememberSaveable { mutableStateOf(false) }
    var researchExpanded by rememberSaveable { mutableStateOf(false) }
    var detailsUid by rememberSaveable { mutableStateOf<String?>(null) }
    var detailsRoute by rememberSaveable { mutableStateOf<ConfiguredInferenceRoute?>(null) }
    var detailsContext by rememberSaveable { mutableStateOf<String?>(null) }
    var privacySettingsOpen by rememberSaveable { mutableStateOf(false) }
    var privacyRefresh by remember { mutableIntStateOf(0) }
    val filter = ProfileFilter.entries.firstOrNull { it.name == filterName } ?: ProfileFilter.ALL
    val sort = ProfileSort.entries.firstOrNull { it.name == sortName } ?: ProfileSort.FAVORITES
    val labels = remember(profiles) { collectReusableProfileLabels(profiles.map { it.labels }) }
    val checkedProfiles by viewModel.checkedProfiles.collectAsStateWithLifecycle()
    LaunchedEffect(profiles, privacy, privacySelected, windowFocused, privacyRefresh, privacySettingsOpen) {
        if (windowFocused && !privacySettingsOpen) {
            do {
                viewModel.checkPrivacyProfiles(profiles)
                if (privacySelected) delay(60_000)
            } while (privacySelected)
        }
    }
    val privacyDecisions = remember(profiles, privacySelected, checkedProfiles) {
        profiles.filter { it.enabled }.associate { it.uid to viewModel.privacyDecision(it) }
    }
    val availableUids = remember(profiles) {
        profiles.filter { it.enabled }.mapTo(mutableSetOf()) { it.uid }
    }
    val currentSelection = remember(selected, availableUids) { selected.filter { it in availableUids } }
    val researchPolicy = remember(researchDepth) {
        MultiSearchResearchSelection(researchToggle = true, depth = researchDepth, scope = ResearchContentScope.WEB_ONLY)
    }
    val baseOrder = remember(profiles, sort, insights) {
        when (sort) {
            ProfileSort.FAVORITES -> orderedChatProfiles(profiles).map { it.second }
            ProfileSort.NAME -> profiles.filter { it.enabled }.sortedBy { it.name.lowercase() }
            ProfileSort.PROVIDER -> profiles.filter { it.enabled }.sortedWith(compareBy({ it.compatibleType.name }, { it.name.lowercase() }))
            ProfileSort.MODEL -> profiles.filter { it.enabled }.sortedWith(compareBy({ it.model.lowercase() }, { it.name.lowercase() }))
            ProfileSort.BENCHMARK -> profiles.filter { it.enabled }.sortedWith(
                compareBy<PlatformV2> { insights[it.uid]?.score == null }
                    .thenByDescending { insights[it.uid]?.score?.score?.toDouble() ?: -1.0 }
                    .thenBy { it.name.lowercase() }
            )
            ProfileSort.PRICE -> profiles.filter { it.enabled }.sortedWith(
                compareBy<PlatformV2> { insights[it.uid]?.price?.takeIf { price -> price.currency == "USD" } == null }
                    .thenBy { decimalRate(insights[it.uid]?.price?.takeIf { price -> price.currency == "USD" }?.inputPerMillion) }
                    .thenBy { it.name.lowercase() }
            )
        }
    }
    val matching = remember(baseOrder, query, labelKey, filter, features, researchPolicy) {
        baseOrder.filter { profile ->
            val matchingType = when (filter) {
                ProfileFilter.ALL -> true
                ProfileFilter.FAVORITES -> profile.isFavorite
                ProfileFilter.LOCAL -> isLocalOrSelfHosted(profile)
                ProfileFilter.REMOTE -> !isLocalOrSelfHosted(profile)
                ProfileFilter.RESEARCH -> researchStartBlockReason(
                    researchPolicy,
                    features,
                    profile.uid,
                    !profile.disableAllTools && !profile.disableRemoteTools
                ) == null
            }
            matchingType &&
                profileMatchesQuery(profile, query) &&
                (labelKey == null || parseProfileLabels(profile.labels).any { it.key == labelKey })
        }
    }
    val onlineUids = remember(gatewayAvailability) { gatewayAvailability.filterValues { it.isOnline }.keys }
    val desiredOrder = remember(matching, onlineUids) { onlineFirstChatProfiles(matching, onlineUids) }
    var displayedUids by remember(query, labelKey, filter, sort) { mutableStateOf(emptyList<String>()) }
    val visible = deferredChatProfileOrder(desiredOrder, displayedUids, interactionActive || waitingForIdle || accessibilityInteracting)
    SideEffect {
        val next = visible.map { it.uid }
        if (next != displayedUids) displayedUids = next
        if (focusedUid != null && matching.none { it.uid == focusedUid }) focusedUid = null
    }
    val blockers = viewModel.researchBlockers()
    val combined = kind.executionMode(currentSelection.size) == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.COMBINED
    val canStart = kind.isCountValid(currentSelection.size) && !creating && (kind != NewChatType.RESEARCH || blockers.isEmpty())
    val selectedNames = currentSelection.mapNotNull { uid -> profiles.firstOrNull { it.uid == uid }?.name?.let(::aiProfileDisplayName) }
    val selectedModeLabel = when {
        combined -> "Combined"
        kind == NewChatType.MULTI_CHAT -> "Independent"
        else -> "Single"
    }
    val hiddenCount = currentSelection.count { uid -> visible.none { it.uid == uid } }
    val details = remember(detailsUid, detailsContext, profiles, insights) {
        detailsUid?.let { uid ->
            val profile = profiles.firstOrNull { it.uid == uid }
            insights[uid]?.takeIf { profile != null && it.matches(profile) && researchHash(priceContextKey(profile)) == detailsContext }
        }
    }
    LaunchedEffect(insightViewModel) { insightViewModel.refreshWhileVisible() }
    LaunchedEffect(labels) {
        if (labelKey != null && labels.none { it.key == labelKey }) labelKey = null
    }

    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                CenterAlignedTopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(conversationTypeIcon(kind), null, tint = MaterialTheme.colorScheme.primary)
                            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_choose_ai))
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    },
                    actions = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Private chat", style = MaterialTheme.typography.labelSmall)
                            Checkbox(
                                checked = privacySelected,
                                onCheckedChange = viewModel::setPrivacyMode,
                                enabled = !creating && (privacy.enabled || privacySelected),
                                modifier = Modifier.testTag("new_chat_privacy_mode")
                            )
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text(
                        if (privacySelected) {
                            "Privacy will be permanent for this conversation and every selected AI profile, including after restart. Turning it off in Options will not unlock saved private chats."
                        } else {
                            "Select Private chat to protect this conversation permanently. New conversations start with this choice off."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("new_chat_privacy_scope")
                    )
                    if (!privacy.enabled) {
                        Text(
                            if (privacySelected) {
                                "Enable Privacy Mode in Options again to create this private conversation, or explicitly clear Private chat."
                            } else {
                                "Enable Privacy Mode in Options to make Private chat available."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (privacySelected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { privacySettingsOpen = true }, modifier = Modifier.testTag("privacy_profile_settings")) { Text("Privacy options") }
                    if (privacyUpdates.saving) Text("Saving privacy options…", style = MaterialTheme.typography.bodySmall)
                    if (privacyUpdates.failed) {
                        Text("Privacy options could not be saved. Review availability and retry.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { viewModel.retryPrivacySave() }, enabled = !privacyUpdates.saving, modifier = Modifier.testTag("new_chat_privacy_retry")) {
                            Text("Retry saving")
                        }
                    }
                    if (privacySelected) {
                        Text("Profile privacy checks", style = MaterialTheme.typography.titleSmall)
                        val counts = privacyDecisions.values.groupingBy { it.status }.eachCount()
                        Text(
                            listOf(
                                "${counts[PrivacyProfileEligibility.Status.AVAILABLE] ?: 0} verified",
                                "${counts[PrivacyProfileEligibility.Status.CHECKING] ?: 0} checking",
                                "${counts[PrivacyProfileEligibility.Status.NOT_VERIFIED] ?: 0} not verified",
                                "${counts[PrivacyProfileEligibility.Status.INCOMPATIBLE] ?: 0} incompatible"
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("privacy_profile_counts")
                        )
                        Text(
                            if (privacy.requireVerifiedRetention) {
                                "Every enabled profile is selectable. Sending requires on-device inference or a verified destination."
                            } else {
                                "Every enabled profile is selectable. For unverified providers, text is masked locally and the provider’s retention policy applies."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { privacyRefresh++ }, enabled = !privacyChecking, modifier = Modifier.testTag("privacy_profiles_recheck")) {
                                Text(if (privacyChecking) "Checking profiles…" else "Recheck profiles")
                            }
                        }
                    }
                    ProfileSearchField(query, { query = it }, Modifier.testTag("new_chat_search"))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProfileFilter.entries.forEach { option ->
                            FilterChip(
                                selected = filter == option,
                                onClick = { filterName = option.name },
                                label = { Text(option.title) }
                            )
                        }
                    }
                    TextButton(onClick = { optionsOpen = true }) { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_options)) }
                }
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_selected, currentSelection.size), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (hiddenCount > 0) Text(hiddenCount.toString() + " selected profile(s) hidden by filters", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                    if (kind == NewChatType.RESEARCH && blockers.isNotEmpty()) {
                        Text(blockers.joinToString("\n"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = viewModel::grantWebResearchAccess, enabled = !approvingResearch) { Text("Enable Research plugin globally") }
                            TextButton(onClick = onManageTools) { Text("Tools & Permissions") }
                        }
                    }
                    if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (profiles.none { it.enabled }) {
                        TextButton(onClick = onManageProfiles) { Text("Add or enable an AI profile") }
                    }
                    Button(
                        onClick = { viewModel.start(onCreated) },
                        enabled = canStart,
                        modifier = Modifier.fillMaxWidth().testTag("new_chat_start")
                    ) {
                        Text(if (creating) "Creating…" else "Start Chat")
                    }
                }
            }
        }
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets).testTag("new_chat_profiles_screen").pointerInput(Unit) {
                try {
                    awaitPointerEventScope {
                        while (true) pointerDown = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                    }
                } finally {
                    pointerDown = false
                }
            },
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (kind == NewChatType.SINGLE || kind == NewChatType.RESEARCH) {
                item(key = "profile_recommendations") {
                    Column {
                        TextButton(onClick = { showFirstMessage = !showFirstMessage }) {
                            Text(
                                if (showFirstMessage) {
                                    "Hide first message"
                                } else if (firstMessage.isBlank()) {
                                    "Match a first message"
                                } else {
                                    "Edit first message"
                                }
                            )
                        }
                        if (showFirstMessage) {
                            androidx.compose.material3.OutlinedTextField(
                                value = firstMessage,
                                onValueChange = viewModel::editFirstMessage,
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("First message") },
                                supportingText = { Text("Kept in your draft until you send it.") },
                                minLines = 2,
                                maxLines = 4,
                                enabled = !creating
                            )
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            ChatRouteChoice.entries.forEach { choice ->
                                val rank = if (choice == ChatRouteChoice.AUTO && kind == NewChatType.SINGLE) suggestedMode else choice
                                val research = kind == NewChatType.RESEARCH || rank == ChatRouteChoice.RESEARCH
                                val target = remember(rank, research, visible, availableUids, insights, gatewayAvailability, features, researchPolicy, privacySelected, privacyDecisions) {
                                    recommendedChatProfile(rank, visible.filter { it.uid in availableUids }, insights, gatewayAvailability, research, profileAllowed = { !privacySelected || privacyDecisions[it.uid]?.eligible == true }) { profile ->
                                        features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH) &&
                                            researchStartBlockReason(researchPolicy, features, profile.uid, !profile.disableAllTools && !profile.disableRemoteTools) == null
                                    }
                                }
                                TextButton(onClick = {
                                    proposedProfile = target
                                    proposedChoice = rank
                                    proposedResearch = research
                                }, enabled = target != null && !creating) {
                                    Text(
                                        if (choice == ChatRouteChoice.AUTO && rank != choice) {
                                            "Auto · " + rank.label
                                        } else if (choice == ChatRouteChoice.QUALITY && target == null) {
                                            "Quality · no comparable score"
                                        } else {
                                            choice.label
                                        }
                                    )
                                }
                            }
                        }
                        Text("Quality uses comparable benchmark scores recorded within 30 days. Your selected profile stays in place until you choose Use.", style = MaterialTheme.typography.bodySmall)
                        proposedProfile?.let { proposal ->
                            val stillConfigured = profiles.firstOrNull { it.uid == proposal.uid } == proposal
                            val evidence = qualityRouteEvidence(proposal, insights[proposal.uid])
                            val permitted = stillConfigured &&
                                proposal.enabled &&
                                (!privacySelected || privacyDecisions[proposal.uid]?.eligible == true) &&
                                (proposedChoice != ChatRouteChoice.QUALITY || evidence != null)
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${proposedChoice?.label.orEmpty()} suggestion: ${aiProfileDisplayName(proposal.name)}", style = MaterialTheme.typography.titleSmall)
                                if (evidence != null) {
                                    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
                                    val score = java.lang.String.format(locale, "%.1f", evidence.score)
                                    val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.DEFAULT, locale).format(java.util.Date(evidence.benchmarkAt))
                                    Text("Recorded score $score/100 · ${evidence.plan} suite ${evidence.suiteVersion} · ${if (evidence.community) "Community" else "Your benchmark"} · $date. ${evidence.successfulTrials}/${evidence.observedTrials} trials passed.", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    Text("This suggestion uses the profile's available capability and timing information. No current comparable quality score is available.", style = MaterialTheme.typography.bodySmall)
                                }
                                Button(
                                    onClick = {
                                        viewModel.chooseSuggestedProfile(proposal.uid, proposedResearch, expectedProfile = proposal)
                                        proposedProfile = null
                                    },
                                    enabled = permitted && !creating,
                                    modifier = Modifier.testTag("use_profile_suggestion")
                                ) { Text("Use ${aiProfileDisplayName(proposal.name)}") }
                            }
                        }
                    }
                }
            }
            if (accessibilityInteracting) {
                item(key = "gateway_profile_order") {
                    TextButton(
                        onClick = { displayedUids = desiredOrder.map { it.uid } },
                        enabled = desiredOrder.map { it.uid } != displayedUids
                    ) { Text(stringResource(R.string.gateway_availability_reorder)) }
                }
            }
            if (visible.isEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (profiles.isEmpty()) "No AI profiles are configured." else "No profiles match these filters.")
                        TextButton(onClick = {
                            filterName = ProfileFilter.ALL.name
                            labelKey = null
                            query = ""
                        }) { Text("Clear filters") }
                        TextButton(onClick = onManageProfiles) { Text("Manage AI Profiles") }
                    }
                }
            }
            items(visible, key = { it.uid }) { profile ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SelectPlatformProfileCard(
                        profile = profile,
                        privacyStatus = privacyDecisions[profile.uid]?.status.takeIf { privacySelected },
                        selected = profile.uid in currentSelection,
                        insight = insights[profile.uid]?.takeIf { it.matches(profile) },
                        onToggle = viewModel::toggleProfile,
                        onFavorite = { viewModel.toggleFavorite(profile.uid) },
                        onInsights = { route ->
                            detailsRoute = route
                            detailsContext = researchHash(priceContextKey(profile))
                            detailsUid = profile.uid
                        },
                        gatewayAvailability = gatewayAvailability[profile.uid],
                        animateGateway = profile.uid in visibleKeys && !optionsOpen && !sortOpen && !primaryOpen && !privacySettingsOpen && details == null,
                        onFocus = { focused ->
                            if (focused) {
                                focusedUid = profile.uid
                            } else if (focusedUid == profile.uid) {
                                focusedUid = null
                            }
                        }
                    )
                    if (privacySelected) {
                        val decision = viewModel.privacyDecision(profile)
                        Text(decision.explanation, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("privacy_profile_reason_${profile.uid}"))
                        decision.policyUrl?.let { url ->
                            val handler = androidx.compose.ui.platform.LocalUriHandler.current
                            TextButton(onClick = { handler.openUri(url) }) { Text("Provider privacy terms") }
                        }
                    }
                    modelPreparation[profile.uid]?.takeIf { profile.uid in currentSelection }?.let { state ->
                        GatewayModelPreparationContent(state) { viewModel.recheckGatewayModel(profile.uid) }
                    }
                }
            }
        }
    }
    if (privacySettingsOpen) {
        dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet(onDismissRequest = { privacySettingsOpen = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                TextButton(onClick = { privacySettingsOpen = false }, modifier = Modifier.align(Alignment.End)) { Text("Done") }
                PrivacyModePanel()
            }
        }
    }
    if (optionsOpen) {
        dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet(onDismissRequest = { optionsOpen = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (kind == NewChatType.RESEARCH) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_research_depth), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Web research · Depth " + researchDepth + "% · " + if (combined) "Combined" else "Combined when 2+ are selected",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.bodySmall
                            )
                            TextButton(onClick = { researchExpanded = !researchExpanded }) {
                                Text(if (researchExpanded) "Hide research settings" else "Adjust research depth")
                            }
                            if (researchExpanded) {
                                Slider(
                                    value = researchDepth.toFloat(),
                                    onValueChange = { viewModel.setResearchDepth(it.toInt()) },
                                    valueRange = 1f..100f,
                                    steps = 98
                                )
                                Text("Web only until Papers & Studies are explicitly permitted.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else {
                    Text(
                        when (kind) {
                            NewChatType.SINGLE, NewChatType.GITHUB -> "Select exactly one profile."
                            NewChatType.MULTI_CHAT -> "Select two or more profiles for independent chats."
                            NewChatType.COMBINED -> "Select two or more models for a comprehensive answer."
                            else -> ""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (labels.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        labels.forEach { label ->
                            ProfileLabelChip(label, labelKey == label.key, { labelKey = if (labelKey == label.key) null else label.key })
                        }
                        TextButton(onClick = { labelKey = null }) { Text("Clear labels") }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(visible.size.toString() + " profiles", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    Column {
                        TextButton(onClick = { sortOpen = true }) {
                            Icon(Icons.Rounded.Sort, null)
                            Text(sort.title, Modifier.padding(start = 6.dp))
                        }
                        DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                            ProfileSort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.title) },
                                    onClick = {
                                        sortName = option.name
                                        sortOpen = false
                                    }
                                )
                            }
                        }
                    }
                }
                if (combined && currentSelection.size >= 2) {
                    Column {
                        TextButton(onClick = { primaryOpen = true }) {
                            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_final_writer) + ": " + (profiles.firstOrNull { it.uid == primary }?.name?.let(::aiProfileDisplayName) ?: selectedNames.firstOrNull().orEmpty()))
                        }
                        DropdownMenu(expanded = primaryOpen, onDismissRequest = { primaryOpen = false }) {
                            currentSelection.forEach { uid ->
                                val name = profiles.firstOrNull { it.uid == uid }?.name?.let(::aiProfileDisplayName) ?: "Unavailable profile"
                                DropdownMenuItem(
                                    text = { Text(name, color = if (uid == primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                                    onClick = {
                                        viewModel.setPrimary(uid)
                                        primaryOpen = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    details?.let { insight ->
        detailsRoute?.let { route ->
            ProfileInsightDetailsDialog(insight, insightViewModel::refreshNow, { viewModel.toggleFavorite(insight.profile.uid) }, { detailsUid = null }, route)
        }
    }
}
