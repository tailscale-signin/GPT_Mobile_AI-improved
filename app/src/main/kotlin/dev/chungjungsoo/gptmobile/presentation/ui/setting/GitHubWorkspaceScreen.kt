package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Commit
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Launch
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubDraftRepair
import dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthConfiguration
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog as Dialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.diagnosticFrameTiming
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubFadeProfile
import dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightIsolationHost
import dev.chungjungsoo.gptmobile.presentation.ui.chat.pendingGitHubTurnApproval
import dev.chungjungsoo.gptmobile.presentation.ui.workspace.currentWorkflowRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubWorkspaceScreen(
    connection: ToolConnection,
    onDismiss: () -> Unit,
    viewModel: GitHubWorkspaceViewModel = hiltViewModel(),
    onOpenConversation: (Int) -> Unit = {},
    programmer: GitHubProgrammerViewModel = hiltViewModel(),
    initialProfileUid: String? = null,
    initialChatId: Int? = null,
    initialTargetMessageId: Int = -1,
    initialContext: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext? = null,
    newConversation: Boolean = false,
    privacyModeLocked: Boolean = false,
    onReviewEvidenceAccess: () -> Unit = {},
    onNavigateToLocalModels: () -> Unit = {},
    onManageProfiles: () -> Unit = {},
    onProfileSettings: (String) -> Unit = { onManageProfiles() }
) {
    androidx.compose.runtime.DisposableEffect(Unit) {
        val release = dev.chungjungsoo.gptmobile.data.diagnostics.FrameTimingRecorder.screen("GitHubWorkspace")
        onDispose { release() }
    }
    val workspaceContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var fadeProfile by remember(workspaceContext) { mutableStateOf(GitHubFadeProfile.ADAPTIVE) }
    var fadePreferenceTouched by remember(workspaceContext) { mutableStateOf(false) }
    // SharedPreferences can load its XML on first access; never touch disk from Compose.
    LaunchedEffect(workspaceContext) {
        val persisted = withContext(Dispatchers.IO) {
            workspaceContext.getSharedPreferences("github_workspace_appearance", android.content.Context.MODE_PRIVATE)
                .getString("header_fade", null)
        }
        // The asynchronous load must not overwrite a new selection made while it ran.
        if (!fadePreferenceTouched) {
            fadeProfile = GitHubFadeProfile.entries.firstOrNull { it.name == persisted } ?: GitHubFadeProfile.ADAPTIVE
        }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val programmerState by programmer.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.connection?.connectionUid, state.selection, state.headSha, state.commits, state.staged, state.editorDrafts, state.patchStage, state.cachedProfileUid, state.recentChatId) { programmer.bind(state) }
    val navigationTrace = remember(connection.connectionUid, initialChatId) { GitHubNavigationTrace() }
    androidx.compose.runtime.DisposableEffect(navigationTrace) { onDispose { navigationTrace.close() } }
    // The saved route labels the workspace while its exact room and privacy policy load.
    // It must never substitute for the ViewModel's accepted conversation identity.
    val savedContext = initialContext?.takeIf {
        initialChatId != null &&
            initialChatId > 0 &&
            it.connectionUid == connection.connectionUid &&
            (state.selection == null || state.selection == it.repository)
    }
    val visibleProgrammer = programmerState.forWorkspaceConversation(connection.connectionUid, state.selection, savedContext, privacyModeLocked)
    val commandContext = visibleProgrammer.context
    val latestRepositoryFailure = remember(visibleProgrammer.runs) { visibleProgrammer.runs.maxByOrNull { it.createdAt }?.terminalError }
    val repositoryAccessFailure = remember(state.error, visibleProgrammer.error, latestRepositoryFailure) {
        listOf(state.error, visibleProgrammer.error, latestRepositoryFailure).filterNotNull()
            .map { dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.classify(it).category }
            .firstOrNull { it in setOf("GITHUB_REPOSITORY_UNAVAILABLE", "GITHUB_REF_UNAVAILABLE", "GITHUB_NOT_FOUND_OR_INACCESSIBLE", "GITHUB_NOT_FOUND_OR_HIDDEN") }
    }
    val engineeringModel: dev.chungjungsoo.gptmobile.presentation.ui.chat.GatewayEngineeringViewModel = hiltViewModel()
    val engineering by engineeringModel.state.collectAsStateWithLifecycle()
    dev.chungjungsoo.gptmobile.presentation.ui.chat.GatewayEngineeringObservation(engineeringModel, visibleProgrammer.chatId)
    val engineeringProfile = visibleProgrammer.profiles.firstOrNull { it.uid == commandContext?.mainProfileUid }
    val repositoryGraphProfile = dev.chungjungsoo.gptmobile.data.github.engineeringGatewayProfile(
        visibleProgrammer.profiles,
        visibleProgrammer.profileSettings.engineeringGatewayProfileUid
    )
    val jobsModel: GatewayJobsViewModel = hiltViewModel()
    val gatewayJobs by jobsModel.state.collectAsStateWithLifecycle()
    GatewayJobsObservation(jobsModel, commandContext?.mainProfileUid ?: visibleProgrammer.profileUid)
    val privateWorkspace = privacyModeLocked || programmerState.privacyModeLocked != false
    dev.chungjungsoo.gptmobile.presentation.common.PrivateConversationScreenProtection(privateWorkspace)
    val repositoryMapAvailable = !privateWorkspace && commandContext != null && visibleProgrammer.chatId?.let { it > 0 } == true && visibleProgrammer.chatId == programmerState.chatId
    var inventoryOpen by rememberSaveable(connection.connectionUid, state.selection, visibleProgrammer.chatId) { mutableStateOf(false) }
    var repositoryMapOpen by remember(commandContext) { mutableStateOf(false) }
    val engineeringBinding = if (dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy.supportsSavedJobs(engineeringProfile)) {
        engineering.bindings.lastOrNull { it.chatId == visibleProgrammer.chatId && (it.request.profileId ?: it.profileUid) == engineeringProfile?.uid && it.job?.terminal == false }
    } else {
        null
    }
    LaunchedEffect(connection.connectionUid, initialProfileUid, initialChatId, privacyModeLocked) {
        programmer.configureSession(initialProfileUid, initialChatId, newConversation, privacyModeLocked)
    }
    LaunchedEffect(commandContext, programmerState.draftLoaded, programmerState.conversationResolved, programmerState.chatId, state.uiReady, state.setupRequired) {
        if (state.uiReady && !state.setupRequired && commandContext != null && programmerState.draftLoaded && programmerState.conversationResolved && programmerState.chatId == null) programmer.ensureConversation()
    }
    val commitReview: dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubReviewViewModel = hiltViewModel()
    val pendingCommit by commitReview.pendingEngineeringTask.collectAsStateWithLifecycle()
    val savedEngineeringTasks by commitReview.engineeringTasks.collectAsStateWithLifecycle()
    val nativeDecisions by commitReview.decisionReceipts.collectAsStateWithLifecycle()
    val nativeApprovalProgress by commitReview.nativeApprovalProgress.collectAsStateWithLifecycle()
    val pendingEngineeringRun by commitReview.selectedEngineeringRun.collectAsStateWithLifecycle()
    val approvalChatId = visibleProgrammer.chatId
    LaunchedEffect(commandContext, approvalChatId) {
        commitReview.restrictTo(commandContext, approvalChatId)
        if (commandContext != null) commitReview.observeWorkspaceApproval(commandContext)
    }
    LaunchedEffect(nativeDecisions, approvalChatId, commandContext?.ref) {
        nativeDecisions.lastOrNull { it.chatId == approvalChatId && it.branch == commandContext?.ref && it.sha != null }
            ?.sha?.let(viewModel::acceptPublishedCommit)
    }
    val buildsViewModel: GitHubBuildsViewModel = hiltViewModel()
    val buildsState by buildsViewModel.state.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val workspaceScroll = rememberScrollState()
    val setupScroll = rememberScrollState()
    var tab by rememberSaveable { mutableIntStateOf(3) }
    val collapsibleWorkspace = !state.setupRequired && (state.selection != null || savedContext != null)
    val collapsibleHeader = tab == GitHubWorkspaceDestination.CHAT.id && collapsibleWorkspace
    val workspaceHeader = rememberSaveable(connection.connectionUid, saver = GitHubHeaderState.Saver) { GitHubHeaderState() }
    val headerState = rememberGitHubHeaderState(workspaceHeader, collapsibleHeader, connection.connectionUid, initialChatId, visibleProgrammer.chatId)
    LaunchedEffect(workspaceHeader, collapsibleHeader) {
        if (collapsibleHeader) return@LaunchedEffect
        val expanded = withContext(Dispatchers.IO) {
            workspaceContext.getSharedPreferences("github_workspace_appearance", android.content.Context.MODE_PRIVATE)
                .getBoolean("header_expanded", false)
        }
        workspaceHeader.restorePreference(expanded)
    }
    val showWorkspaceIdentity = headerState.showsIdentity(collapsibleWorkspace)
    val headerExpanded = headerState.isExpanded(collapsibleHeader)
    var exportChatId by rememberSaveable { mutableStateOf<Int?>(null) }
    var recoveryRequest by remember(visibleProgrammer.chatId) { mutableStateOf<dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubRecoveryRequest?>(null) }
    LaunchedEffect(tab, state.commitDetail) { workspaceScroll.scrollTo(0) }
    LaunchedEffect(tab, state.selection, state.headSha, state.busy, state.repositoryRefresh, state.error) { viewModel.onSectionVisible(tab) }
    var repositoryMenu by remember { mutableStateOf(false) }
    val selectionMenus = remember(connection.connectionUid, state.installationId, state.selection?.fullName) { GitHubWorkspaceSelectionMenus() }
    var fileQuery by remember(state.selection?.fullName, state.directory) { mutableStateOf("") }
    var branchName by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var prTitle by rememberSaveable { mutableStateOf("") }
    var prBody by rememberSaveable { mutableStateOf("") }
    var createPr by remember { mutableStateOf(false) }
    var confirmCommit by remember { mutableStateOf(false) }
    var confirmClose by remember { mutableStateOf(false) }
    var engineeringReviewOpen by rememberSaveable { mutableStateOf(false) }
    var acknowledgedBranchEvents by rememberSaveable(connection.connectionUid) { mutableStateOf(emptyList<String>()) }
    var editorDirty by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(connection.connectionUid) {
        if (viewModel.state.value.connection?.connectionUid != connection.connectionUid) viewModel.open(connection, initialContext)
    }
    fun copy(value: String) {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("GitHub workspace", value))) }
    }
    var leaveChat by remember { mutableStateOf<((() -> Unit) -> Unit)?>(null) }
    fun closeWorkspace() {
        if (state.busy) return
        scope.launch {
            if (state.staged.isNotEmpty() || state.editorDrafts.isNotEmpty() || state.patchStage != null || editorDirty) {
                confirmClose = true
            } else {
                viewModel.close { onDismiss() }
            }
        }
    }
    fun close() {
        val leave = leaveChat
        if (leave != null) leave { closeWorkspace() } else closeWorkspace()
    }
    fun openChanges() {
        if (state.staged.isNotEmpty() || state.patchStage != null) {
            tab = 1
        } else if (commandContext != null) {
            engineeringReviewOpen = true
        }
    }
    val canNavigate = !state.busy && !editorDirty && state.staged.isEmpty() && state.editorDrafts.isEmpty() && state.patchStage == null
    val branchProposal = remember(commandContext, visibleProgrammer.events, acknowledgedBranchEvents) {
        commandContext?.let { context -> latestBranchProposal(visibleProgrammer.events, context, acknowledgedBranchEvents) }
    }
    LaunchedEffect(branchProposal?.eventId, canNavigate) {
        if (canNavigate && branchProposal != null) {
            acknowledgedBranchEvents = (acknowledgedBranchEvents + branchProposal.eventId).takeLast(100)
            viewModel.selectBranch(branchProposal.branch, visibleProgrammer.chatId)
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalGitHubCompositionTiming provides GitHubCompositionTiming(navigationTrace, state.recentChatId != null || savedContext != null)) {
        GitHubWorkspaceDialog(visibleProgrammer.chatId, tab, onDismissRequest = { close() }) {
            if (inventoryOpen) {
                val profileUid = commandContext?.mainProfileUid ?: visibleProgrammer.profileUid
                val target = remember(profileUid, visibleProgrammer.profiles, visibleProgrammer.profileSettings.engineeringGatewayProfileUid, privateWorkspace) {
                    profileUid?.takeUnless { privateWorkspace }?.let {
                        dev.chungjungsoo.gptmobile.data.network.gateway.gatewayDashboardTarget(it, visibleProgrammer.profiles, visibleProgrammer.profileSettings.engineeringGatewayProfileUid)
                    }
                }
                GitHubWorkspaceInventory(visibleProgrammer, target, privateWorkspace, onDismiss = { inventoryOpen = false })
            }
            if (repositoryMapOpen && repositoryMapAvailable && commandContext != null) {
                dev.chungjungsoo.gptmobile.presentation.ui.chat.RepositoryGraphPanel(
                    commandContext,
                    repositoryGraphProfile,
                    onDismiss = { repositoryMapOpen = false },
                    onConfigureGateway = {
                        repositoryMapOpen = false
                        tab = 5
                    }
                )
            }
            val overlayChatHeader = collapsibleHeader &&
                visibleProgrammer.chatId != null &&
                commandContext != null &&
                repositoryAccessFailure == null &&
                state.error.isNullOrBlank() &&
                visibleProgrammer.error.isNullOrBlank()
            val floatingToggle = overlayChatHeader && !headerExpanded
            val workspaceNavigation: @Composable () -> Unit = {
                val workspaceTabs = buildList {
                    add(GitHubWorkspaceDestination.CHAT.id to "Chat")
                    if (gatewayJobs.configured) add(GitHubWorkspaceDestination.JOBS.id to (gatewayJobs.counts?.active?.takeIf { it > 0 }?.let { "Jobs ($it)" } ?: "Jobs"))
                    add(GitHubWorkspaceDestination.STATUS.id to "Status")
                    add(GitHubWorkspaceDestination.SETTINGS.id to "Settings")
                }
                Column {
                    AnimatedVisibility(
                        visible = headerExpanded,
                        enter = expandVertically(expandFrom = Alignment.Top) + slideInVertically { -it },
                        exit = shrinkVertically(shrinkTowards = Alignment.Top) + slideOutVertically { -it }
                    ) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            workspaceTabs.forEach { (id, label) ->
                                val isSelected = tab == id || id == 5 && tab in setOf(0, 1, 4)
                                OutlinedButton(
                                    onClick = { tab = id },
                                    enabled = !editorDirty,
                                    modifier = Modifier.heightIn(min = 48.dp).semantics { selected = isSelected },
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, MaterialTheme.colorScheme.primary.copy(alpha = if (isSelected) 1f else 0.35f)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(containerColor = Color.Transparent)
                                ) { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
                            }
                        }
                    }
                    if (headerExpanded && showWorkspaceIdentity) {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            GitHubChatProgress(
                                visibleProgrammer,
                                engineeringBinding?.job,
                                nativeApprovalProgress,
                                engineeringRunId = engineeringBinding?.localRunId ?: engineeringBinding?.request?.requestId
                            )
                        }
                    }
                    if (headerExpanded && showWorkspaceIdentity && collapsibleHeader && commandContext != null) visibleProgrammer.chatId?.let { GitHubChatChecks(it) }
                }
            }
            Scaffold(
                modifier = Modifier.diagnosticFrameTiming("GitHubWorkspace").fillMaxSize().imePadding().drawWithContent {
                    drawContent()
                    if (state.uiReady || savedContext != null) navigationTrace.firstUsefulFrame(cached = state.recentChatId != null || savedContext != null)
                },
                containerColor = MaterialTheme.colorScheme.surface,
                topBar = {
                    GitHubWorkspaceHeader(floatingToggle) {
                        TopAppBar(
                            colors = if (overlayChatHeader || !headerExpanded) {
                                androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                            } else {
                                androidx.compose.material3.TopAppBarDefaults.topAppBarColors()
                            },
                            expandedHeight = if (collapsibleHeader) 48.dp else 64.dp,
                            title = {
                                val repository = state.selection ?: savedContext?.repository
                                if (showWorkspaceIdentity) {
                                    Column(Modifier.testTag("github_workspace_identity")) {
                                        Text(repository?.fullName ?: "Set up GitHub", style = MaterialTheme.typography.titleLarge.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize * 0.7f), color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            repository?.ref ?: connection.name,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            },
                            navigationIcon = { if (headerExpanded) IconButton(onClick = { close() }, enabled = !state.busy) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close workspace") } },
                            actions = {
                                if (collapsibleWorkspace) {
                                    val chatId = visibleProgrammer.chatId
                                    if (collapsibleHeader && headerExpanded && chatId != null && commandContext != null) {
                                        androidx.compose.runtime.key(chatId, commandContext.repository) {
                                            GitHubChatActions(
                                                repositoryLoaded = state.selection != null,
                                                mapAvailable = repositoryMapAvailable,
                                                hasChanges = state.staged.isNotEmpty() || state.patchStage != null,
                                                hasTask = visibleProgrammer.runs.any { it.chatId == chatId },
                                                onBrowseFiles = { tab = 0 },
                                                onOpenChecks = { tab = 4 },
                                                onOpenMap = { repositoryMapOpen = true },
                                                onReviewChanges = ::openChanges,
                                                onOpenInventory = { inventoryOpen = true }
                                            ) { dismiss ->
                                                dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowExecutionPanel(
                                                    state = visibleProgrammer,
                                                    onRecovery = { request ->
                                                        dismiss()
                                                        recoveryRequest = request
                                                    },
                                                    onExport = {
                                                        dismiss()
                                                        exportChatId = chatId
                                                    },
                                                    approvalPending = savedEngineeringTasks.any { it.taskId == pendingCommit && it.state == "AWAITING_APPROVAL" },
                                                    onReviewApproval = dismiss,
                                                    onProfileSettings = { uid ->
                                                        dismiss()
                                                        onProfileSettings(uid)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    GitHubHeaderToggle(headerState) {
                                        headerState.toggle()
                                        if (!collapsibleHeader) {
                                            val expanded = headerState.expanded
                                            scope.launch(Dispatchers.IO) {
                                                workspaceContext.getSharedPreferences("github_workspace_appearance", android.content.Context.MODE_PRIVATE)
                                                    .edit().putBoolean("header_expanded", expanded).apply()
                                            }
                                        }
                                    }
                                }
                            }
                        )
                        if (overlayChatHeader) workspaceNavigation()
                    }
                },
                bottomBar = {}
            ) { padding ->
                // With no top bar, the parent consumes only the system insets. The chevron
                // overlays the transcript and must never count toward its scroll padding.
                val overlayExpanded = overlayChatHeader && headerExpanded
                val workspaceInsets = gitHubWorkspaceInsets(padding, overlayExpanded)
                val setupVisible = state.setupRequired || state.selection == null && (savedContext == null || tab != GitHubWorkspaceDestination.CHAT.id)
                Column(Modifier.fillMaxSize().padding(workspaceInsets).then(if (setupVisible) Modifier.verticalScroll(setupScroll) else Modifier)) {
                    if (setupVisible && !state.uiReady && state.error == null) {
                        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        return@Column
                    }
                    if (setupVisible) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            GitHubSetupOverview(
                                title = if (state.selection == null) "Choose your repository" else "Open your repository chat",
                                description = if (state.selection == null) "Select the project you want to work on." else "Check the branch and AI profile before opening the chat."
                            )
                        }
                    }
                    if (tab == 5 || setupVisible) {
                        GitHubWorkspaceRepositoryCard(
                            state = state,
                            visibleProgrammer = visibleProgrammer,
                            initialProfileUid = initialProfileUid,
                            tab = tab,
                            canNavigate = canNavigate,
                            chatId = visibleProgrammer.chatId,
                            selectionMenus = selectionMenus,
                            repositoryMenu = repositoryMenu,
                            onRepositoryMenuChange = { repositoryMenu = it },
                            viewModel = viewModel,
                            programmer = programmer,
                            onManageProfiles = onManageProfiles
                        )
                    }
                    if (repositoryAccessFailure != null) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (repositoryAccessFailure == "GITHUB_REF_UNAVAILABLE") "Repository ref unavailable" else "Repository unavailable or inaccessible", style = MaterialTheme.typography.titleSmall)
                            Text("Account: ${state.login.ifBlank { "Not verified" }} · Connection: ${(state.connection ?: connection).name}", style = MaterialTheme.typography.bodySmall)
                            (state.selection ?: commandContext?.repository)?.let { selected -> Text("Repository: ${selected.fullName}\nRef: ${selected.ref}", style = MaterialTheme.typography.bodySmall) }
                            Text("Your saved request is retained. Refresh access or choose a repository to continue.", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = viewModel::refreshRepositoryAccess, enabled = state.selection != null && !state.busy && !state.authRefresh && !state.repositoryRefresh) { Text("Refresh access") }
                                OutlinedButton(onClick = {
                                    tab = GitHubWorkspaceDestination.SETTINGS.id
                                    viewModel.onRepositoryPickerOpened()
                                    repositoryMenu = true
                                }, enabled = !state.busy && !state.authRefresh && !state.repositoryRefresh) { Text("Change repository") }
                            }
                        }
                    }
                    if (setupVisible) return@Column
                    if (tab != 5) {
                        listOfNotNull(state.error, visibleProgrammer.error).distinct().joinToString("\n").takeIf(String::isNotBlank)?.let { error ->
                            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().heightIn(max = 80.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp))
                        }
                    }
                    if (!overlayChatHeader) workspaceNavigation()
                    Column(Modifier.weight(1f).then(if (tab in setOf(3, 4, 6)) Modifier else Modifier.verticalScroll(workspaceScroll)).padding(if (tab in setOf(3, 4, 6)) 0.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (state.selection == null && tab !in setOf(3, 5, 6)) {
                            WorkspaceEmpty(Icons.Rounded.FolderOpen, "Your code, within reach", "Choose a repository above to browse files, prepare changes and review pull requests.")
                        } else {
                            when (tab) {
                                6 -> GatewayJobsScreen(jobsModel, onOpenConversation = { chatId ->
                                    if (chatId == visibleProgrammer.chatId) tab = GitHubWorkspaceDestination.CHAT.id else onOpenConversation(chatId)
                                }, modifier = Modifier.fillMaxSize())
                                4 -> {
                                    val selection = requireNotNull(state.selection)
                                    GitHubBuildsPanel(connection.connectionUid, selection.owner, selection.repo, selection.ref, Modifier.fillMaxSize(), buildsViewModel)
                                }
                                3 -> {
                                    val chatId = visibleProgrammer.chatId
                                    if (chatId != null && commandContext != null) {
                                        GitHubChatFrame(Modifier.weight(1f), headerState, floatingToggle) {
                                            GitHubChatConversation(
                                                chatId = chatId,
                                                targetMessageId = if (chatId == initialChatId) initialTargetMessageId else -1,
                                                headerHeight = if (overlayExpanded) padding.calculateTopPadding() else 0.dp,
                                                headerExpanded = headerExpanded,
                                                fadeProfile = fadeProfile,
                                                profileUid = commandContext.mainProfileUid,
                                                // Keep the live request context aligned with the workspace without replacing the composer.
                                                context = commandContext,
                                                onBack = { closeWorkspace() },
                                                onOpenConversation = onOpenConversation,
                                                onReviewEvidenceAccess = onReviewEvidenceAccess,
                                                onProfileSettings = onProfileSettings,
                                                onNavigateToLocalModels = onNavigateToLocalModels,
                                                registerExit = { leaveChat = it },
                                                recoveryRequest = recoveryRequest,
                                                onRecoveryHandled = { recoveryRequest = null },
                                                exportRequested = exportChatId == chatId,
                                                onExportHandled = { exportChatId = null },
                                                nativeApproval = pendingGitHubTurnApproval(
                                                    chatId,
                                                    pendingCommit,
                                                    savedEngineeringTasks.any { it.taskId == pendingCommit && it.state == "AWAITING_APPROVAL" },
                                                    nativeApprovalProgress?.takeIf { it.matches(commandContext, chatId) }
                                                ),
                                                nativeDecisions = nativeDecisions.filter { it.chatId == chatId },
                                                bottomInteractionContent = {
                                                    dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubChatApprovalCard(commitReview) { sha ->
                                                        val publishedBranch = commitReview.review.value?.branch
                                                        if (publishedBranch == commandContext.ref) viewModel.acceptPublishedCommit(sha)
                                                        commitReview.refreshEngineeringTasks()
                                                    }
                                                }
                                            )
                                        }
                                    } else {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            if (visibleProgrammer.profileUid == null) {
                                                GitHubProfilePicker(visibleProgrammer.profiles, visibleProgrammer.selectedProfileUid ?: initialProfileUid, programmer::selectProfile)
                                                if (visibleProgrammer.profiles.isEmpty()) TextButton(onClick = onManageProfiles) { Text("Add an AI profile") }
                                            } else if (visibleProgrammer.error == null) {
                                                androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                                                Text("Preparing GitHub chat…")
                                            }
                                            visibleProgrammer.error?.let {
                                                Text(it, color = MaterialTheme.colorScheme.error)
                                                if (visibleProgrammer.conversationRestoreFailed) {
                                                    OutlinedButton(onClick = programmer::retryConversationRestore) { Text("Retry opening conversation") }
                                                }
                                                OutlinedButton(onClick = { closeWorkspace() }) { Text("Back to conversations") }
                                                OutlinedButton(onClick = { tab = 5 }) { Text("Repository and AI profile settings") }
                                            }
                                        }
                                    }
                                }
                                5 -> {
                                    Text("Header fade", style = MaterialTheme.typography.titleSmall)
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GitHubFadeProfile.entries.forEach { profile ->
                                            androidx.compose.material3.FilterChip(
                                                selected = profile == fadeProfile,
                                                onClick = {
                                                    fadeProfile = profile
                                                    fadePreferenceTouched = true
                                                    // Persist on IO; a fast settings click must not block the UI thread.
                                                    scope.launch(Dispatchers.IO) {
                                                        workspaceContext.getSharedPreferences("github_workspace_appearance", android.content.Context.MODE_PRIVATE)
                                                            .edit().putString("header_fade", profile.name).apply()
                                                    }
                                                },
                                                label = { Text(profile.label) }
                                            )
                                        }
                                    }
                                    GitHubProgrammerSettings(
                                        state,
                                        visibleProgrammer,
                                        programmer::selectProfile,
                                        programmer::setPrepareIndex,
                                        viewModel::prepareCodeIndex,
                                        programmer::setProfileSettings,
                                        onExport = {
                                            exportChatId = visibleProgrammer.chatId
                                            tab = 3
                                        },
                                        onOpenRepositoryMap = if (repositoryMapAvailable) {
                                            { repositoryMapOpen = true }
                                        } else {
                                            null
                                        },
                                        onDecisionMode = programmer::setDecisionMode,
                                        onCopilotEnabled = programmer::setCopilotEnabled,
                                        onBatchModes = programmer::batchModes,
                                        onAdmissionSetting = programmer::admissionSetting,
                                        onOpenInventory = { inventoryOpen = true },
                                        onManageConnections = onReviewEvidenceAccess
                                    )
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Continuous engineering", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "Continue new Gateway jobs across saved sessions for up to 72 hours within the accepted model budget.",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                        androidx.compose.material3.Switch(
                                            checked = engineering.options.durationHours == 0,
                                            onCheckedChange = engineeringModel::setContinuousEngineering,
                                            enabled = !engineering.busy && visibleProgrammer.chatId != null
                                        )
                                    }
                                    if (state.selection != null) {
                                        OutlinedTextField(branchName, { branchName = it }, label = { Text("New working branch") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                        Button(onClick = {
                                            viewModel.createBranch(branchName.trim(), state.headSha, visibleProgrammer.chatId)
                                        }, enabled = state.canWrite && canNavigate && branchName.isNotBlank()) { Text("Create working branch") }
                                        WorkspaceAction(Icons.Rounded.Check, "Checks & builds") { tab = 4 }
                                        WorkspaceAction(Icons.Rounded.Refresh, "Refresh repository") { viewModel.refreshBranch() }
                                        WorkspaceAction(Icons.Rounded.Launch, "Open repository on GitHub") { state.selection?.let { uriHandler.openUri("https://github.com/${it.fullName}") } }
                                        WorkspaceAction(Icons.Rounded.AccountTree, "Status and pull requests") { tab = 2 }
                                        WorkspaceAction(Icons.Rounded.FolderOpen, "Repository files") { tab = 0 }
                                        WorkspaceAction(Icons.Rounded.Commit, "Review changes") { openChanges() }
                                    }
                                }
                                0 -> GitHubWorkspaceFiles(
                                    state = state,
                                    viewModel = viewModel,
                                    fileQuery = fileQuery,
                                    onFileQueryChange = { fileQuery = it },
                                    editorDirty = editorDirty,
                                    onEditorDirtyChange = { editorDirty = it },
                                    onCopy = ::copy
                                )
                                1 -> {
                                    Text("Prepare your changes", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                    if (state.selection?.ref == state.defaultBranch) {
                                        OutlinedTextField(branchName, { branchName = it }, label = { Text("New working branch") }, leadingIcon = { Icon(Icons.Rounded.AccountTree, null) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                        Button(onClick = {
                                            viewModel.createBranch(branchName.trim(), state.headSha, visibleProgrammer.chatId)
                                        }, enabled = state.canWrite && canNavigate && branchName.isNotBlank()) { Text("Create branch") }
                                    }
                                    if (state.staged.isEmpty() && state.patchStage == null) WorkspaceEmpty(Icons.Rounded.Commit, "No staged changes", "Browse files from Settings, then stage your changes for review.")
                                    state.staged.forEach { file ->
                                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Rounded.Description, null, Modifier.size(20.dp).padding(end = 6.dp))
                                                    Text(file.path, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                                    IconButton(onClick = { viewModel.unstage(file.path) }, enabled = !state.busy && !editorDirty) { Icon(Icons.Rounded.Close, "Unstage ${file.path}") }
                                                }
                                                Text("${file.original.lines().size} → ${file.content.lines().size} lines", style = MaterialTheme.typography.labelSmall)
                                                Text("Before", style = MaterialTheme.typography.labelMedium)
                                                WorkspaceCode(file.original)
                                                Text("After", style = MaterialTheme.typography.labelMedium)
                                                WorkspaceCode(file.content)
                                            }
                                        }
                                    }
                                    state.patchStage?.let { GitHubPatchPreview(it) }
                                    if (state.staged.isNotEmpty() || state.patchStage != null) {
                                        OutlinedTextField(message, { message = it.take(4000) }, label = { Text("Commit message") }, modifier = Modifier.fillMaxWidth())
                                        Button(onClick = { confirmCommit = true }, enabled = state.canWrite && !state.busy && !editorDirty && message.isNotBlank()) {
                                            Icon(Icons.Rounded.Commit, null, Modifier.padding(end = 8.dp), tint = MaterialTheme.colorScheme.onPrimary)
                                            Text(if (state.patchStage != null) "Commit reviewed patch" else "Commit ${state.staged.size} files")
                                        }
                                        OutlinedButton(onClick = viewModel::discard, enabled = !state.busy && !editorDirty) { Text("Discard staged changes") }
                                    }
                                }
                                2 -> {
                                    val selection = requireNotNull(state.selection)
                                    var taskDetailsOpen by rememberSaveable(state.selection?.fullName, visibleProgrammer.chatId) { mutableStateOf(false) }
                                    var allPullsOpen by rememberSaveable(state.selection?.fullName) { mutableStateOf(false) }
                                    val statusProfile = visibleProgrammer.profiles.singleOrNull {
                                        it.uid == (commandContext?.mainProfileUid ?: state.cachedProfileUid ?: initialProfileUid)
                                    }
                                    val statusModel: GitHubLiveStatusViewModel = hiltViewModel()
                                    val queueRepair: ((GitHubDraftRepair) -> Unit)? = if (commandContext != null && !visibleProgrammer.submitting) {
                                        { repair -> programmer.repairDraft(repair, onOpenConversation) }
                                    } else {
                                        null
                                    }
                                    val statusActions = rememberGitHubStatusActions(statusModel, connection, selection, visibleProgrammer.chatId, statusProfile, queueRepair)
                                    // Status is bound to the actually loaded revision, even before
                                    // a chat exists; gateway admission rechecks selected permissions.
                                    val mapContext = state.selection?.takeIf {
                                        state.headSha.matches(Regex("[a-fA-F0-9]{40}"))
                                    }?.let { selected ->
                                        statusProfile?.let { selectedProfile ->
                                            dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext(
                                                connectionUid = connection.connectionUid,
                                                owner = selected.owner,
                                                repo = selected.repo,
                                                ref = selected.ref,
                                                commitSha = state.headSha,
                                                mainProfileUid = selectedProfile.uid
                                            )
                                        }
                                    }
                                    val dashboardTask = remember(visibleProgrammer.chatId, visibleProgrammer.runs) {
                                        visibleProgrammer.runs.filter { it.chatId == visibleProgrammer.chatId }
                                            .maxWithOrNull(compareBy({ it.createdAt }, { it.userMessageId }))?.userMessageId
                                    }
                                    val savedJobs = remember(engineering.bindings, visibleProgrammer.chatId, visibleProgrammer.context) {
                                        journeyJobs(engineering.bindings, visibleProgrammer)
                                    }
                                    val dashboardJob = dashboardTask?.let(savedJobs::get)
                                    val delegation: DelegationActivityViewModel = hiltViewModel()
                                    val delegationActivity by delegation.history.runs.collectAsStateWithLifecycle()
                                    val activeDelegationRuns by delegation.runs.activeRuns.collectAsStateWithLifecycle()
                                    val workflow: dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowViewModel = hiltViewModel()
                                    val selectedRunId = currentWorkflowRun(visibleProgrammer)?.runId
                                    LaunchedEffect(visibleProgrammer.chatId, selectedRunId) {
                                        workflow.bind(visibleProgrammer.chatId, selectedRunId)
                                    }
                                    val workflowEvidence by workflow.evidence.collectAsStateWithLifecycle()
                                    GitHubExecutionDashboard(
                                        state = visibleProgrammer,
                                        verifications = workflowEvidence.verifications,
                                        selection = selection,
                                        headSha = state.headSha,
                                        job = dashboardJob,
                                        endpoint = connection.endpointUrl,
                                        profileName = statusProfile?.name,
                                        connection = connection,
                                        statusModel = statusModel,
                                        pulls = state.pullRequests,
                                        staged = state.staged,
                                        patchStage = state.patchStage,
                                        refreshPulls = viewModel::loadPullRequests,
                                        repositoryDetails = {
                                            GitHubRepositoryStatusPanel(
                                                connection,
                                                selection,
                                                state.pullRequests,
                                                viewModel::loadPullRequests,
                                                chatId = visibleProgrammer.chatId,
                                                profile = statusProfile,
                                                graphContext = mapContext.takeUnless { privateWorkspace },
                                                allowGatewayInventory = !privateWorkspace,
                                                model = statusModel,
                                                graphProfile = repositoryGraphProfile,
                                                onConfigureGateway = { tab = 5 },
                                                actions = statusActions,
                                                observeLiveStatus = false
                                            )
                                        },
                                        recoveryDetails = {
                                            TextButton(onClick = { taskDetailsOpen = true }) { Text("Open task recovery controls") }
                                        },
                                        savedJourneyJobs = savedJobs,
                                        journeyActivity = delegationActivity,
                                        journeyActiveRunIds = activeDelegationRuns.values.filter { it.chatId == visibleProgrammer.chatId }.map { it.runId }.toSet()
                                    )
                                    OutlinedButton(onClick = { taskDetailsOpen = !taskDetailsOpen }, modifier = Modifier.fillMaxWidth()) {
                                        Text(if (taskDetailsOpen) "Hide task details" else "Task details")
                                    }
                                    if (taskDetailsOpen) {
                                        dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowExecutionPanel(
                                            state = visibleProgrammer,
                                            onRecovery = { request ->
                                                recoveryRequest = request
                                                tab = 3
                                            },
                                            onExport = {
                                                exportChatId = visibleProgrammer.chatId
                                                tab = 3
                                            },
                                            approvalPending = savedEngineeringTasks.any { it.taskId == pendingCommit && it.state == "AWAITING_APPROVAL" },
                                            onReviewApproval = { tab = 3 },
                                            onProfileSettings = onProfileSettings
                                        )
                                        visibleProgrammer.chatId?.let { GitHubChatChecks(it, expanded = true) }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Pull requests", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                        IconButton(onClick = viewModel::loadPullRequests, enabled = !state.busy) { Icon(Icons.Rounded.Refresh, "Refresh pull requests") }
                                        IconButton(onClick = { createPr = !createPr }, enabled = state.canWrite) { Icon(if (createPr) Icons.Rounded.Close else Icons.Rounded.Add, "Create draft pull request") }
                                    }
                                    if (createPr) {
                                        OutlinedTextField(prTitle, { prTitle = it }, label = { Text("Pull request title") }, modifier = Modifier.fillMaxWidth())
                                        OutlinedTextField(prBody, { prBody = it }, label = { Text("Description & validation") }, modifier = Modifier.fillMaxWidth())
                                        Text("Target branch: ${state.defaultBranch}", style = MaterialTheme.typography.labelMedium)
                                        Button(onClick = { viewModel.createPullRequest(prTitle, prBody) }, enabled = state.canWrite && canNavigate && state.selection?.ref != state.defaultBranch && prTitle.isNotBlank()) { Text("Create draft pull request") }
                                    }
                                    if (state.pullRequests.isEmpty() && !state.busy) WorkspaceEmpty(Icons.Rounded.AccountTree, "No pull requests loaded", "Refresh to see the repository's open requests, or create a draft from your working branch.")
                                    (if (allPullsOpen) state.pullRequests else state.pullRequests.take(3)).forEach { pr ->
                                        GitHubPullRequestActionTile(
                                            pr,
                                            statusActions,
                                            !state.busy,
                                            inspect = { pr.text("number").toIntOrNull()?.let { viewModel.inspectPullRequest(it) } },
                                            open = pr.text("html_url").takeIf { it.startsWith("https://github.com/") }?.let { url -> { uriHandler.openUri(url) } }
                                        )
                                    }
                                    if (state.pullRequests.size > 3) {
                                        TextButton(onClick = { allPullsOpen = !allPullsOpen }) {
                                            Text(if (allPullsOpen) "Show fewer pull requests" else "Show all ${state.pullRequests.size} pull requests")
                                        }
                                    }
                                    if (state.morePullRequests && (allPullsOpen || state.pullRequests.size <= 3)) OutlinedButton(onClick = viewModel::morePullRequests, enabled = !state.busy) { Text("Load more pull requests") }
                                    OutlinedButton(onClick = viewModel::refreshVisibleChecks, enabled = !state.busy && state.pullRequests.isNotEmpty()) { Text("Refresh checks for first 5 PRs") }
                                    state.pullDetail?.let { WorkspaceCode(it) }
                                    if (state.pullPackage?.get("files_continuation") != null) OutlinedButton(onClick = { viewModel.continuePullReview() }, enabled = !state.busy) { Text("Next changed files") }
                                    if (state.pullPackage?.get("checks_continuation") != null) OutlinedButton(onClick = { viewModel.continuePullReview(checks = true) }, enabled = !state.busy) { Text("Next checks") }
                                }
                            }
                        }
                    }
                }
            }
            if (engineeringReviewOpen && commandContext != null) {
                Dialog(onDismissRequest = { engineeringReviewOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                    Scaffold(modifier = Modifier.fillMaxSize().imePadding(), topBar = { TopAppBar(title = { Text("Review changes") }, navigationIcon = { IconButton(onClick = { engineeringReviewOpen = false }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to AI programmer") } }) }) { inset ->
                        Column(Modifier.fillMaxSize().padding(inset)) {
                            dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubReviewPanel(model = commitReview, programmerContext = commandContext)
                        }
                    }
                }
            }
            if (confirmCommit) {
                AlertDialog(
                    onDismissRequest = { confirmCommit = false },
                    title = { Text("Commit reviewed changes?") },
                    text = {
                        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(state.selection?.fullName.orEmpty(), style = MaterialTheme.typography.titleSmall)
                            Text("Branch: ${state.selection?.ref}")
                            Text(message.lineSequence().firstOrNull().orEmpty())
                            if (state.patchStage != null) Text("• Apply the reviewed exact patch")
                            state.staged.take(8).forEach { file -> Text("• ${if (file.original.isEmpty()) "Add" else "Update"} ${file.path}") }
                            if (state.staged.size > 8) Text("• ${state.staged.size - 8} more files")
                        }
                    },
                    confirmButton = {
                        OutlinedButton(onClick = {
                            confirmCommit = false
                            if (state.patchStage != null) viewModel.commitExactPatch(message) else viewModel.commit(message)
                        }) { Text("Approve & continue") }
                    },
                    dismissButton = { OutlinedButton(onClick = { confirmCommit = false }) { Text("Cancel") } }
                )
            }
            if (confirmClose) {
                AlertDialog(
                    onDismissRequest = { confirmClose = false },
                    title = { Text("Save changes and close?") },
                    text = { Text("Your editor changes and staged patches will remain available when you reopen this workspace.") },
                    confirmButton = {
                        OutlinedButton(onClick = {
                            viewModel.close { onDismiss() }
                        }) { Text("Save and close") }
                    },
                    dismissButton = { OutlinedButton(onClick = { confirmClose = false }) { Text("Keep editing") } }
                )
            }
        }
    }
}

@Composable
internal fun GitHubWorkspaceDialog(chatId: Int?, tab: Int, onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // The workspace draws in its own window above the activity's isolation layer.
        HighlightIsolationHost(sessionKey = chatId to tab, content = content)
    }
}

@Composable
private fun WorkspaceBadge(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp)) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
private fun WorkspaceEmpty(icon: ImageVector, title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(36.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WorkspaceCode(content: String) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        SelectionContainer {
            Text(content, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(12.dp))
        }
    }
}

@androidx.compose.runtime.Stable
internal class GitHubWorkspaceSelectionMenus {
    var installationMenu by mutableStateOf(false)
    var branchMenu by mutableStateOf(false)
}

/** Keep selector composition separate from the live chat: ART must be able to compile each UI branch. */
@Composable
internal fun GitHubWorkspaceRepositoryCard(
    state: GitHubWorkspaceState,
    visibleProgrammer: GitHubProgrammerState,
    initialProfileUid: String?,
    tab: Int,
    canNavigate: Boolean,
    chatId: Int?,
    selectionMenus: GitHubWorkspaceSelectionMenus,
    repositoryMenu: Boolean,
    onRepositoryMenuChange: (Boolean) -> Unit,
    viewModel: GitHubWorkspaceViewModel,
    programmer: GitHubProgrammerViewModel,
    onManageProfiles: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.recoveryRepository?.let { repository ->
                Text("Saved edits for $repository are preserved. Choose that repository to recover them.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = viewModel::discardSavedRecovery, enabled = !state.busy) {
                    Icon(Icons.Rounded.Close, null, Modifier.padding(end = 8.dp))
                    Text("Discard saved edits")
                }
            }
            if (state.appAuthorization) {
                val installation = state.installations.firstOrNull { it.text("id") == state.installationId }
                OutlinedButton(onClick = { selectionMenus.installationMenu = true }, enabled = canNavigate, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.AccountTree, null, Modifier.padding(end = 8.dp))
                    Text(installation?.get("account")?.jsonObject?.text("login")?.let { "Installation: $it" } ?: "Choose GitHub App installation")
                }
                DropdownMenu(expanded = selectionMenus.installationMenu, onDismissRequest = { selectionMenus.installationMenu = false }) {
                    state.installations.forEach { item ->
                        val suspended = item["suspended_at"] != null && item["suspended_at"] != kotlinx.serialization.json.JsonNull
                        DropdownMenuItem(
                            text = { Text(item["account"]?.jsonObject?.text("login").orEmpty() + if (suspended) " (suspended)" else "") },
                            leadingIcon = { Icon(Icons.Rounded.AccountTree, null) },
                            enabled = !suspended && !state.busy,
                            onClick = {
                                selectionMenus.installationMenu = false
                                viewModel.selectInstallation(item.text("id"))
                            }
                        )
                    }
                    if (state.moreInstallations) DropdownMenuItem(text = { Text("Load more installations") }, enabled = !state.busy, onClick = viewModel::moreInstallations)
                }
                if (state.selection != null && state.moreInstallations && !state.canWrite && installation == null) {
                    OutlinedButton(
                        onClick = viewModel::moreInstallations,
                        enabled = !state.busy && !state.authRefresh && !state.repositoryRefresh,
                        modifier = Modifier.testTag("github_installation_lookup_continue")
                    ) { Text("Load more installations") }
                }
                OutlinedButton(onClick = { uriHandler.openUri(GitHubPublicAuthConfiguration.project().installationManagementUrl(state.connection?.oauthClientId)) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Launch, null, Modifier.padding(end = 8.dp))
                    Text("Manage GitHub repository access")
                }
                if (state.installations.isEmpty()) Text("Install the GitHub App on the repositories you want to use, then reopen this workspace.", style = MaterialTheme.typography.bodySmall)
                installation?.get("permissions")?.jsonObject?.let { permissions ->
                    Text("App permissions: Contents ${permissions.text("contents").ifBlank { "none" }}, Pull requests ${permissions.text("pull_requests").ifBlank { "none" }}, Actions ${permissions.text("actions").ifBlank { "none" }}. GitHub also checks your account permissions and repository rules.", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    onRepositoryMenuChange(true)
                }, enabled = canNavigate && (!state.appAuthorization || state.installationId != null), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.FolderOpen, null, Modifier.padding(end = 8.dp))
                    Text(state.selection?.fullName ?: "Choose a repository", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (state.selection != null) WorkspaceBadge(if (state.canWrite) "Can edit" else "Read only")
                if (repositoryMenu) {
                    LaunchedEffect(state.authRefresh, state.repositoryRefresh, state.busy, state.error) {
                        if (!state.authRefresh && !state.repositoryRefresh && !state.busy && state.error == null) viewModel.onRepositoryPickerOpened()
                    }
                    val choices = remember(state.repositories) { state.repositories.map { it.text("full_name") }.filter { it.substringBefore('/').isNotBlank() && it.substringAfter('/', "").isNotBlank() } }
                    GitHubWorkspacePicker(
                        title = "Choose a repository",
                        searchLabel = "Find repository",
                        choices = choices,
                        selected = state.selection?.fullName,
                        loading = state.busy || state.authRefresh || state.repositoryRefresh,
                        error = state.error,
                        more = state.moreRepositories,
                        onLoadMore = viewModel::moreRepositories,
                        onRetry = viewModel::onRepositoryPickerOpened,
                        onDismiss = { onRepositoryMenuChange(false) },
                        onSelect = { name ->
                            onRepositoryMenuChange(false)
                            if (name != state.selection?.fullName || state.headSha.isBlank()) viewModel.selectRepository(name.substringBefore('/'), name.substringAfter('/'))
                        }
                    )
                }
            }
            if (state.selection != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        selectionMenus.branchMenu = true
                    }, enabled = canNavigate) {
                        Icon(Icons.Rounded.AccountTree, null, Modifier.size(18.dp).padding(end = 4.dp))
                        Text(state.selection?.ref.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (selectionMenus.branchMenu) {
                        LaunchedEffect(state.authRefresh, state.repositoryRefresh, state.busy, state.error) {
                            if (!state.authRefresh && !state.repositoryRefresh && !state.busy && state.error == null) viewModel.onBranchPickerOpened()
                        }
                        GitHubWorkspacePicker(
                            title = "Choose a branch",
                            searchLabel = "Find branch",
                            choices = state.branches,
                            selected = state.selection?.ref,
                            loading = state.busy || state.authRefresh || state.repositoryRefresh,
                            error = state.error,
                            more = state.moreBranches,
                            onLoadMore = viewModel::moreBranches,
                            onRetry = viewModel::onBranchPickerOpened,
                            onDismiss = { selectionMenus.branchMenu = false },
                            onSelect = { branch ->
                                selectionMenus.branchMenu = false
                                if (branch != state.selection?.ref || state.headSha.isBlank()) viewModel.selectBranch(branch, chatId)
                            }
                        )
                    }
                    if (state.headSha.isNotBlank()) WorkspaceBadge(state.headSha.take(8))
                }
                if (tab != 3) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        OutlinedButton(onClick = viewModel::useInChats, enabled = !state.busy && state.headSha.isNotBlank()) {
                            Icon(Icons.Rounded.Check, null, Modifier.size(18.dp).padding(end = 4.dp))
                            Text("Use in chats")
                        }
                        OutlinedButton(onClick = viewModel::clearChatContext, enabled = !state.busy) { Text("Clear chat context") }
                    }
                }
            }
            listOfNotNull(state.error, visibleProgrammer.error).distinct().joinToString("\n").takeIf(String::isNotBlank)?.let { error ->
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = viewModel::clearError) { Text("Dismiss") }
            }
            if (state.setupRequired) {
                GitHubProfilePicker(visibleProgrammer.profiles, visibleProgrammer.selectedProfileUid ?: visibleProgrammer.profileUid ?: initialProfileUid, programmer::selectProfile)
                TextButton(onClick = onManageProfiles, enabled = !state.busy) {
                    Text(if (visibleProgrammer.profiles.isEmpty()) "Add an AI profile" else "Manage AI profiles")
                }
                Button(
                    onClick = viewModel::completeSetup,
                    enabled = !state.busy && state.composerReadiness == dev.chungjungsoo.gptmobile.data.github.GitHubComposerReadiness.READY && state.selection != null && state.headSha.isNotBlank() && visibleProgrammer.profileUid != null,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Open GitHub chat") }
            }
            if ((state.busy || state.authRefresh || state.repositoryRefresh) && (state.selection == null || state.setupRequired)) {
                androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text("Loading your GitHub selection…", style = MaterialTheme.typography.bodySmall)
            }
            state.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.heightIn(max = 72.dp).verticalScroll(rememberScrollState())) }
        }
    }
}

/** Keep file editing in its own compiled method instead of the live workspace composition. */
@Composable
internal fun GitHubWorkspaceFiles(
    state: GitHubWorkspaceState,
    viewModel: GitHubWorkspaceViewModel,
    fileQuery: String,
    onFileQueryChange: (String) -> Unit,
    editorDirty: Boolean,
    onEditorDirtyChange: (Boolean) -> Unit,
    onCopy: (String) -> Unit
) {
    val uriHandler = LocalUriHandler.current
    GitHubRepositoryInsights(state, onSearch = { query, mode -> viewModel.searchRevision(query, mode) }, onContinueSearch = { viewModel.searchRevision("", continuation = true) }, onExplainCi = viewModel::explainFailedCi, onMarkReviewed = viewModel::markReviewed, onChanges = viewModel::changesSinceReview, onOpenFile = viewModel::readFile)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { viewModel.browse("") }, enabled = !state.busy && !editorDirty) {
            Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
            Text("Root")
        }
        val segments = state.directory.split('/').filter(String::isNotBlank)
        segments.forEachIndexed { index, segment ->
            Text("/", color = MaterialTheme.colorScheme.outline)
            OutlinedButton(onClick = { viewModel.browse(segments.take(index + 1).joinToString("/")) }, enabled = !state.busy && !editorDirty) { Text(segment) }
        }
    }
    if (state.file == null) {
        OutlinedTextField(fileQuery, onFileQueryChange, singleLine = true, label = { Text("Filter loaded files") }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, modifier = Modifier.fillMaxWidth())
        val entries = state.entries.filter { it.text("name").contains(fileQuery, true) }.sortedWith(compareBy({ it.text("type") != "dir" }, { it.text("name").lowercase() }))
        if (entries.isEmpty() && !state.busy) WorkspaceEmpty(Icons.Rounded.Search, if (fileQuery.isBlank()) "This folder is empty" else "No matching files", if (state.moreEntries) "Load more files to keep looking." else "Try another folder or search.")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(entries, key = { it.text("path") }) { entry ->
                Surface(onClick = { if (entry.text("type") == "dir") viewModel.browse(entry.text("path")) else viewModel.readFile(entry.text("path")) }, enabled = !state.busy, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (entry.text("type") == "dir") Icons.Rounded.Folder else Icons.Rounded.Description, null, Modifier.size(22.dp))
                        Text(entry.text("name"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (state.staged.any { it.path == entry.text("path") }) WorkspaceBadge("Staged")
                    }
                }
            }
        }
        if (state.moreEntries) OutlinedButton(onClick = viewModel::moreFiles, enabled = !state.busy) { Text("Load more files") }
    } else {
        val file = requireNotNull(state.file)
        val original = file.text("content")
        val path = file.text("path")
        var anchor by rememberSaveable(path, state.headSha) { mutableStateOf("") }
        var replacement by rememberSaveable(path, state.headSha) { mutableStateOf("") }
        var patchEditor by rememberSaveable(path, state.headSha) { mutableStateOf(false) }
        var edited by rememberSaveable(path, state.headSha) { mutableStateOf(state.editorDrafts[path] ?: state.staged.firstOrNull { it.path == path }?.content ?: original) }
        LaunchedEffect(path, state.headSha) {
            onEditorDirtyChange(edited != (state.staged.firstOrNull { it.path == path }?.content ?: original))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(path.substringAfterLast('/'), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { onCopy(path) }) { Icon(Icons.Rounded.ContentCopy, "Copy file path") }
            file.text("html_url").takeIf { it.startsWith("https://github.com/") }?.let { url -> IconButton(onClick = { uriHandler.openUri(url) }) { Icon(Icons.Rounded.Launch, "Open file on GitHub") } }
        }
        Text("Lines ${file.text("start_line")}–${file.text("end_line")} of ${file.text("total_lines")} · ${original.toByteArray().size} excerpt bytes", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { viewModel.browse(state.directory) }, enabled = !state.busy && !editorDirty) { Text("Back to files") }
        if (!file.flag("complete_file")) {
            Text("Bounded source excerpt. Use an exact patch to change this range safely.", style = MaterialTheme.typography.bodySmall)
            WorkspaceCode(original)
            if (file.flag("has_more")) OutlinedButton(onClick = viewModel::moreFileRange, enabled = !state.busy) { Text("Next source range") }
        } else {
            OutlinedTextField(edited, {
                if (it.toByteArray().size <= 256_000) {
                    edited = it
                    viewModel.editDraft(path, it, original)
                    onEditorDirtyChange(edited != (state.staged.firstOrNull { staged -> staged.path == path }?.content ?: original))
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 480.dp), label = { Text("File content") }, textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), readOnly = !state.canWrite || state.busy || state.selection?.ref == state.defaultBranch)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { if (viewModel.stage(path, original, edited)) onEditorDirtyChange(false) }, enabled = state.canWrite && !state.busy && state.selection?.ref != state.defaultBranch && editorDirty) {
                    Icon(Icons.Rounded.Add, null, Modifier.padding(end = 6.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    Text("Stage")
                }
                OutlinedButton(onClick = {
                    edited = state.staged.firstOrNull { it.path == path }?.content ?: original
                    viewModel.editDraft(path, edited, original)
                    onEditorDirtyChange(false)
                }, enabled = !state.busy && editorDirty) { Text("Reset editor") }
            }
            if (state.selection?.ref == state.defaultBranch) Text("Create a working branch in Settings to start editing.", style = MaterialTheme.typography.bodySmall)
            if (editorDirty) Text("Stage or reset your edits before leaving this file.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        if (state.canWrite && state.selection?.ref != state.defaultBranch) {
            OutlinedButton(onClick = { patchEditor = !patchEditor }, enabled = !state.busy && !editorDirty) { Text(if (patchEditor) "Hide exact patch editor" else "Prepare an exact patch") }
            if (patchEditor) {
                OutlinedTextField(anchor, { anchor = it.take(16000) }, label = { Text("Exact existing text") }, modifier = Modifier.fillMaxWidth(), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                OutlinedTextField(replacement, { replacement = it.take(16000) }, label = { Text("Replacement text") }, modifier = Modifier.fillMaxWidth(), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                Button(onClick = { viewModel.stageExactPatch(anchor, replacement) }, enabled = !state.busy && anchor.isNotEmpty() && anchor != replacement && state.staged.isEmpty()) { Text("Preview exact patch") }
            }
        }
    }
}

@Composable
private fun WorkspaceAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Icon(icon, null, Modifier.size(18.dp).padding(end = 4.dp))
        Text(label)
    }
}
