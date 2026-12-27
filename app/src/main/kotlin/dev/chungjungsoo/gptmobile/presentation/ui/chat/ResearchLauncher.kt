package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.researchReadinessReason
import dev.chungjungsoo.gptmobile.data.model.researchStartBlockReason
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshButton
import dev.chungjungsoo.gptmobile.studio.mesh.meshCommand
import dev.chungjungsoo.gptmobile.studio.mesh.meshHint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchLaunchBar(
    startup: ChatStartupExperience,
    onSelectMode: (NewChatType) -> Unit,
    onBack: () -> Unit,
    onLibrary: () -> Unit
) {
    var menu by rememberSaveable { mutableStateOf(false) }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(if (startup.visible) Icons.Rounded.Menu else Icons.AutoMirrored.Rounded.ArrowBack, if (startup.visible) "Chat history" else "Back")
            }
        },
        title = {
            if (startup.visible) {
                Box {
                    TextButton(onClick = { menu = true }, enabled = startup.interactive, modifier = Modifier.testTag("research_mode_menu")) {
                        Text("Research", style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.Rounded.ExpandMore, "Switch mode", Modifier.size(18.dp))
                    }
                    FadingDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        startup.modes.filterNot { it == NewChatType.RESEARCH }.forEach { mode ->
                            DropdownMenuItem(text = { Text(startupModeLabel(mode)) }, onClick = {
                                menu = false
                                onSelectMode(mode)
                            })
                        }
                    }
                }
            } else {
                Text("Research", style = MaterialTheme.typography.titleMedium)
            }
        },
        actions = { ResearchLibraryButton(onLibrary) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        expandedHeight = 52.dp
    )
}

@Composable
internal fun ResearchLibraryButton(onLibrary: () -> Unit) {
    TextButton(onClick = onLibrary, modifier = Modifier.heightIn(min = 48.dp).testTag("research_library")) {
        Icon(Icons.AutoMirrored.Rounded.LibraryBooks, null, Modifier.size(18.dp))
        Text("Library", Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun ResearchGlobe() {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(182.dp, 102.dp)) {
        val radius = size.height * 0.41f
        val line = Stroke(0.85.dp.toPx())
        drawCircle(accent.copy(alpha = 0.06f), radius)
        drawCircle(accent, radius, style = line)
        rotate(18f) {
            for (i in 1..4) {
                val x = radius * i / 5f
                drawOval(accent.copy(alpha = 0.65f), center - Offset(x, radius), Size(2 * x, 2 * radius), style = line)
                drawOval(accent.copy(alpha = 0.45f), center - Offset(radius, x), Size(2 * radius, 2 * x), style = line)
            }
        }
        rotate(-22f) {
            val orbit = Offset(radius * 1.94f, radius * 0.44f)
            drawOval(accent, center - orbit, Size(2 * orbit.x, 2 * orbit.y), style = line)
            drawCircle(accent, 3.dp.toPx(), center + Offset(orbit.x, 0f))
        }
        for (sign in listOf(-1, 1)) {
            val point = center + Offset(radius * 1.43f * sign, radius * 0.72f * sign)
            drawLine(accent, point - Offset(4.dp.toPx(), 0f), point + Offset(4.dp.toPx(), 0f), line.width)
            drawLine(accent, point - Offset(0f, 4.dp.toPx()), point + Offset(0f, 4.dp.toPx()), line.width)
        }
    }
}

@Composable
internal fun ResearchPermissions(
    selection: MultiSearchResearchSelection,
    features: AppFeatureSettings,
    profiles: List<PlatformV2>,
    selectedUids: List<String>,
    enabled: Boolean,
    onGrant: (String, Boolean) -> Unit,
    onProfileSettings: (String) -> Unit
) {
    if (!features.researchFeature.enabled || !selection.researchToggle) return
    val policy = selection.intelligence ?: features.researchFeature.intelligence
    if (policy?.supported == false) return
    val papers = selection.scope != ResearchContentScope.WEB_ONLY
    val blocked = profiles.filter { it.enabled && it.uid in selectedUids }.firstOrNull {
        val startBlocked = researchStartBlockReason(selection, features, it.uid, !it.disableAllTools && !it.disableRemoteTools) != null
        startBlocked || papers && !features.delegationFor(it.uid).deepResearch.academicSources
    } ?: return
    var confirm by rememberSaveable(blocked.uid, papers) { mutableStateOf(false) }
    val networkBlocked = blocked.disableAllTools || blocked.disableRemoteTools
    TextButton(
        enabled = enabled,
        onClick = { if (networkBlocked) onProfileSettings(blocked.uid) else confirm = true },
        modifier = Modifier.testTag("research_permission")
    ) {
        Text(if (networkBlocked) "Review tools for ${blocked.name}" else "Enable research for ${blocked.name}")
    }
    if (confirm) {
        FadingAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Allow research for ${blocked.name}?") },
            text = {
                Text(
                    if (papers) {
                        "Enable Deep Research and allow this profile to send queries to selected academic providers and the selected gateway. Existing tool and network restrictions still apply."
                    } else {
                        "Enable Deep Research using this profile’s authorized web search and reading tools. Academic permissions stay unchanged."
                    }
                )
            },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    confirm = false
                    onGrant(blocked.uid, papers)
                }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ResearchAttachButton(model: ChatViewModel, enabled: Boolean, onMeshes: (() -> Unit)?) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    var menu by rememberSaveable { mutableStateOf(false) }
    val scan = rememberScanPagePicker(model.chatRoom, model::addSelectedFile)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            coroutine.launch {
                val file = withContext(Dispatchers.IO) { copyFileToAppDirectory(context, uri) }
                if (file == null) model.notifyAttachmentCopyFailed() else model.addSelectedFile(file)
            }
        }
    }
    Box {
        IconButton(onClick = { menu = true }, enabled = enabled, modifier = Modifier.testTag("chat_attach")) {
            Icon(Icons.Rounded.Add, "Attach")
        }
        FadingDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (onMeshes != null) {
                DropdownMenuItem(text = { Text("3D Studio Alpha") }, onClick = {
                    menu = false
                    onMeshes()
                })
            }
            DropdownMenuItem(text = { Text("Attach a file") }, onClick = {
                menu = false
                picker.launch("*/*")
            })
            DropdownMenuItem(text = { Text("Attach a scanned page") }, onClick = {
                menu = false
                scan()
            })
        }
    }
}

/** The original chat draft and permission-aware send path remain the sole owners of the first question. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchLauncher(
    model: ChatViewModel,
    startup: ChatStartupExperience,
    selection: MultiSearchResearchSelection,
    features: AppFeatureSettings,
    profiles: List<PlatformV2>,
    participants: List<String>,
    canSend: Boolean,
    gatewayBlocker: String?,
    onMeshes: (() -> Unit)?,
    meshPanel: @Composable ((() -> Unit)?) -> Unit,
    onSubmit: () -> Unit,
    onManageProfiles: () -> Unit,
    onProfileSettings: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val input = model.question
    val attachments by model.selectedAttachments.collectAsStateWithLifecycle()
    val preparing by model.sendPreparation.collectAsStateWithLifecycle()
    val enabled = preparing.isEmpty() && (!startup.visible || startup.interactive)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val questionReady = input.text.isNotBlank() && attachments.all { it.status == ChatAttachmentDraft.Status.Ready }
    val blocked = participants.firstNotNullOfOrNull { uid ->
        val profile = profiles.firstOrNull { it.uid == uid && it.enabled } ?: return@firstNotNullOfOrNull "Choose an available AI profile."
        researchReadinessReason(selection, features, uid, !profile.disableAllTools && !profile.disableRemoteTools)?.let { "${profile.name} · $it" }
    }
    val message = gatewayBlocker ?: blocked ?: startup.selection.notice.takeIf { startup.visible }
    val policy = selection.intelligence ?: features.researchFeature.intelligence
    val routeReady = remember(policy, profiles) { policy?.researchRouteIssue(profiles) == null }
    val submitEnabled = selection.researchToggle && canSend && enabled && questionReady && blocked == null && routeReady
    val openMesh = onMeshes?.takeIf { enabled }
    val reviewMesh = openMesh?.takeIf { meshCommand(input.text.toString()) }
    fun submitResearch() {
        if (!submitEnabled) return
        focus.clearFocus(force = true)
        keyboard?.hide()
        onSubmit()
    }
    fun submit() {
        if (reviewMesh != null) {
            focus.clearFocus(force = true)
            keyboard?.hide()
            reviewMesh()
        } else {
            submitResearch()
        }
    }
    // Keep the same permission, profile and readiness checks when sending the draft as text.
    meshPanel(if (submitEnabled) ::submitResearch else null)
    BoxWithConstraints(modifier.navigationBarsPadding(), contentAlignment = Alignment.Center) {
        val compact = maxHeight < 510.dp
        Column(
            Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(horizontal = 14.dp, vertical = 14.dp).testTag("research_launcher"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
        ) {
            if (!compact) {
                ResearchGlobe()
                Text(
                    "What would you like\nto research?",
                    style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() }
                )
            }
            Surface(
                shape = RoundedCornerShape(26.dp),
                border = BorderStroke(1.dp, colors.outlineVariant),
                color = colors.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (attachments.isNotEmpty()) FileThumbnailRow(attachments, model::removeSelectedFile, model::retrySelectedFile)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        BasicTextField(
                            state = input,
                            enabled = enabled,
                            modifier = Modifier.weight(1f).heightIn(min = 64.dp).padding(top = 8.dp)
                                .testTag("chat_message_input").semantics { contentDescription = "Research question" }
                                .onPreviewKeyEvent {
                                    if (it.isCtrlPressed && it.key == Key.Enter) {
                                        if (it.type == KeyEventType.KeyUp) submit()
                                        true
                                    } else {
                                        false
                                    }
                                },
                            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            decorator = { editor ->
                                Box(Modifier.fillMaxWidth()) {
                                    if (input.text.isEmpty()) Text("Ask a research question…", color = colors.onSurfaceVariant)
                                    editor()
                                }
                            }
                        )
                        if (openMesh != null && meshHint(input.text.toString())) MeshButton(openMesh)
                        ResearchAttachButton(model, enabled, openMesh)
                    }
                    ResearchRunOptions(
                        selection = selection,
                        defaults = features.researchFeature.intelligence,
                        profiles = profiles,
                        onChange = model::setConversationResearch,
                        enabled = enabled && selection.researchToggle,
                        participantLabel = if (startup.visible) startup.profileLabel else null,
                        participants = {
                            Text("Chat participants", style = MaterialTheme.typography.titleMedium)
                            if (startup.visible) {
                                StartupProfileDropdown(
                                    NewChatType.RESEARCH,
                                    startup.profiles,
                                    participants,
                                    enabled,
                                    model::selectStartupProfile,
                                    onManageProfiles,
                                    startup.selection.updating,
                                    model::removeUnavailableStartupProfiles
                                )
                                Text("Select multiple profiles to combine their findings.", style = MaterialTheme.typography.bodySmall)
                            } else {
                                Text(profiles.filter { it.uid in participants }.joinToString { it.name })
                            }
                        }
                    ) {
                        Button(
                            onClick = ::submit,
                            enabled = reviewMesh != null || submitEnabled,
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier.heightIn(min = 48.dp).testTag("research_start")
                        ) {
                            Text(
                                when {
                                    reviewMesh != null -> "Review 3D"
                                    preparing.isEmpty() -> "Start research"
                                    else -> "Starting…"
                                }
                            )
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = 6.dp).size(18.dp))
                        }
                    }
                }
            }
            message?.let { Text(it, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("chat_startup_notice")) }
            if (selection.researchToggle) {
                ResearchPermissions(selection, features, profiles, participants, enabled, model::grantAcademicResearch, onProfileSettings)
            } else {
                TextButton(
                    enabled = enabled,
                    onClick = { model.setConversationResearch(selection.copy(researchToggle = true)) }
                ) { Text("Turn research on") }
            }
            val savedGateway = features.gatewayAutomatic && features.gatewayVerifiedConnections.isNotEmpty()
            if (savedGateway &&
                participants.any { features.isToolPluginEnabledForProfile(it, ToolPluginId.CRAWLERS) }
            ) {
                var jobs by rememberSaveable { mutableStateOf(false) }
                Text("Automatic · A verified Gateway can read public pages with your enabled tools.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { jobs = true }, modifier = Modifier.testTag("research_gateway_jobs")) { Text("View Gateway crawl jobs") }
                if (jobs) {
                    FadingModalBottomSheet(onDismissRequest = { jobs = false }) {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            dev.chungjungsoo.gptmobile.presentation.ui.setting.CrawlerJobsPanel(gatewayProfiles = participants.toSet())
                        }
                    }
                }
            } else if (savedGateway && participants.isNotEmpty()) {
                TextButton(enabled = enabled, onClick = { onProfileSettings(participants.first()) }) {
                    Text("Review Crawlers permission for automatic Gateway reading")
                }
            }
            TextButton(onClick = model::openChatModelDialog, enabled = enabled && participants.isNotEmpty(), modifier = Modifier.testTag("chat_startup_configure_mode")) {
                Text("Advanced options")
            }
        }
    }
}

/** The compact strip edits only the next task, never the accepted plan visible in the transcript. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchNextTurn(
    model: ChatViewModel,
    selection: MultiSearchResearchSelection,
    features: AppFeatureSettings,
    profiles: List<PlatformV2>,
    participants: List<String>,
    onProfileSettings: (String) -> Unit,
    onLibrary: () -> Unit,
    enabled: Boolean
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val effective = selection.forResearchEditor()
    val displayedEffort = effective.effortPreset?.availableWhen(LocalUltraEnabled.current)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.weight(1f).testTag("research_next_turn")) {
            Text(
                "Research · ${displayedEffort?.composerTitle()} · ${effective.presetSourceTarget} sources",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
        }
        ResearchLibraryButton(onLibrary)
    }
    if (open) {
        FadingModalBottomSheet(onDismissRequest = { open = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Next research question", style = MaterialTheme.typography.titleLarge)
                ResearchRunOptions(selection, features.researchFeature.intelligence, profiles, model::setConversationResearch, enabled)
                ResearchPermissions(selection, features, profiles, participants, enabled, model::grantAcademicResearch, onProfileSettings)
                Button(onClick = { open = false }, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
        }
    }
}
