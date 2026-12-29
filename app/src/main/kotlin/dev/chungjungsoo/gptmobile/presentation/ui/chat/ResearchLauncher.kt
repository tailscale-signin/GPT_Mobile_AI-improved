package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.isPresetBlockedByIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.researchReadinessReason
import dev.chungjungsoo.gptmobile.data.model.researchStartBlockReason
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchAction
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchMenu
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchSheet
import dev.chungjungsoo.gptmobile.studio.mesh.meshHint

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
                TextButton(onClick = { menu = true }, enabled = startup.interactive, modifier = Modifier.testTag("research_mode_menu")) {
                    Text("Research", style = MaterialTheme.typography.titleMedium)
                    Icon(Icons.Rounded.ExpandMore, "Switch mode", Modifier.size(18.dp))
                }
            } else {
                Text("Research", style = MaterialTheme.typography.titleMedium)
            }
        },
        actions = { ResearchLibraryButton(onLibrary) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        expandedHeight = 52.dp
    )
    ResearchMenu("Switch chat mode", expanded = startup.visible && menu, onDismissRequest = { menu = false }) {
        val alternatives = startup.modes.filterNot { it == NewChatType.RESEARCH }
        if (alternatives.isEmpty() && startup.onOpenBatch == null) {
            Text("No other chat modes are available.", Modifier.padding(16.dp))
        }
        alternatives.forEach { mode ->
            DropdownMenuItem(
                text = { Text(startupModeLabel(mode)) },
                modifier = Modifier.testTag("research_mode_${mode.name}"),
                enabled = startup.interactive,
                onClick = {
                    menu = false
                    onSelectMode(mode)
                }
            )
        }
        startup.onOpenBatch?.let { openBatch ->
            DropdownMenuItem(
                text = { Text("Batch Mode") },
                modifier = Modifier.testTag("research_mode_BATCH"),
                enabled = startup.batchAllowed,
                onClick = {
                    menu = false
                    openBatch()
                }
            )
        }
    }
}

@Composable
internal fun ResearchLibraryButton(onLibrary: () -> Unit) {
    TextButton(
        onClick = onLibrary,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.heightIn(min = 48.dp).testTag("research_library")
    ) {
        Icon(Icons.AutoMirrored.Rounded.LibraryBooks, null, Modifier.size(18.dp))
        Text("Library", Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun ResearchGlobe() {
    val primary = MaterialTheme.colorScheme.primary
    val base = MaterialTheme.colorScheme.primaryContainer
    // Recolour the illustration by luminance while retaining its shading and transparent edges.
    val orbit = remember(primary, base) {
        val matrix = ColorMatrix()
        fun channel(row: Int, from: Float, to: Float) {
            val delta = to - from
            matrix[row, 0] = delta * 0.213f
            matrix[row, 1] = delta * 0.715f
            matrix[row, 2] = delta * 0.072f
            matrix[row, 4] = from * 255f
        }
        channel(0, base.red, primary.red)
        channel(1, base.green, primary.green)
        channel(2, base.blue, primary.blue)
        ColorFilter.colorMatrix(matrix)
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Image(painterResource(R.drawable.research_orbit), null, Modifier.fillMaxWidth().aspectRatio(418f / 174), colorFilter = orbit)
        Text(
            buildAnnotatedString {
                append("What should\nwe ")
                withStyle(SpanStyle(color = primary)) { append("explore?") }
            },
            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 29.sp, lineHeight = 34.sp),
            modifier = Modifier.fillMaxWidth(0.54f).semantics { heading() }
        )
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
    // A profile grant cannot turn global Research intelligence back on.
    if (policy?.supported == false || selection.isPresetBlockedByIntelligenceSettings(features)) return
    val papers = selection.scope != ResearchContentScope.WEB_ONLY
    val blockedProfiles = profiles.filter { it.enabled && it.uid in selectedUids }.filter {
        val startBlocked = researchStartBlockReason(selection, features, it.uid, !it.disableAllTools && !it.disableRemoteTools) != null
        startBlocked || papers && !features.delegationFor(it.uid).deepResearch.academicSources
    }
    blockedProfiles.forEach { blocked ->
        key(blocked.uid) {
            var confirm by rememberSaveable(blocked.uid, papers) { mutableStateOf(false) }
            val networkBlocked = blocked.disableAllTools || blocked.disableRemoteTools
            val reason = researchReadinessReason(selection, features, blocked.uid, !networkBlocked)
            Text("${blocked.name} · ${reason.orEmpty()}", style = MaterialTheme.typography.bodyMedium)
            TextButton(
                enabled = enabled,
                onClick = { if (networkBlocked) onProfileSettings(blocked.uid) else confirm = true },
                modifier = Modifier.testTag("research_permission")
            ) {
                Text(
                    if (networkBlocked) {
                        "Review tools for ${blocked.name}"
                    } else if (papers) {
                        "Review papers access for ${blocked.name}"
                    } else {
                        "Enable research for ${blocked.name}"
                    }
                )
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
    }
}

@Composable
private fun ResearchAttachButton(model: ChatViewModel, enabled: Boolean, onMeshes: (() -> Unit)?, onImages: (() -> Unit)?) {
    var menu by rememberSaveable { mutableStateOf(false) }
    val scan = rememberScanPagePicker(model.chatRoom, model::addSelectedFile)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(model::importChatFile)
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(8)) { uris ->
        uris.distinct().forEach(model::importChatFile)
    }
    Box {
        IconButton(onClick = { menu = true }, enabled = enabled, modifier = Modifier.testTag("chat_attach")) {
            Icon(Icons.Rounded.Add, "Attach")
        }
        ResearchMenu("Attach to research", expanded = menu, onDismissRequest = { menu = false }) {
            if (onImages != null) {
                DropdownMenuItem(text = { Text("Image Studio") }, onClick = {
                    menu = false
                    onImages()
                })
            }
            if (onMeshes != null) {
                DropdownMenuItem(text = { Text("3D Studio Alpha") }, onClick = {
                    menu = false
                    onMeshes()
                })
            }
            DropdownMenuItem(text = { Text("Attach photos") }, onClick = {
                menu = false
                photos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            })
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
    onImages: (() -> Unit)?,
    meshPanel: @Composable ((() -> Unit)?) -> Unit,
    meshShortcut: @Composable (ComposerOverlayAnchor) -> Unit,
    privateMode: Boolean,
    onSubmit: () -> Unit,
    onTextOnly: () -> Unit,
    onManageProfiles: () -> Unit,
    onProfileSettings: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val input = model.question
    val meshAnchor = remember(input) { ComposerOverlayAnchor() }
    val attachments by model.selectedAttachments.collectAsStateWithLifecycle()
    val preparing by model.sendPreparation.collectAsStateWithLifecycle()
    val enabled = preparing.isEmpty() && (!startup.visible || startup.interactive)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val questionReady = input.text.isNotBlank() && attachments.all { it.status == ChatAttachmentDraft.Status.Ready }
    val submitEnabled = enabled && questionReady && selection.researchToggle
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = profiles.filter { it.uid in participants }.joinToString { it.name }
    val openMesh = onMeshes?.takeIf { enabled }
    val reviewMesh = openMesh?.takeIf { reviewMeshInChat(input.text.toString(), privateMode) }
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
    meshPanel(if (submitEnabled) onTextOnly else null)
    Column(
        modifier.background(colors.background).navigationBarsPadding().testTag("research_launcher"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            Modifier.weight(1f).widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ResearchGlobe()
            Surface(
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.34f)),
                color = colors.surfaceContainer,
                modifier = Modifier.fillMaxWidth().trackComposerAnchor(meshAnchor)
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    if (attachments.isNotEmpty()) FileThumbnailRow(attachments, model::removeSelectedFile, model::retrySelectedFile, offerPhotoTools = true)
                    BasicTextField(
                        state = input,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(6.dp)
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
                    Row(Modifier.fillMaxWidth().testTag("research_composer_actions"), verticalAlignment = Alignment.CenterVertically) {
                        ResearchAttachButton(model, enabled, openMesh, onImages?.takeIf { enabled })
                        // Measure the cube and options first so large type cannot push either out of the row.
                        Box(Modifier.weight(1f)) {
                            TextButton(onClick = { sheet = "templates" }, enabled = enabled, modifier = Modifier.testTag("research_templates")) {
                                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(17.dp))
                                Text("Templates", Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (openMesh != null && meshHint(input.text.toString())) meshShortcut(meshAnchor)
                        IconButton(onClick = { sheet = "advanced" }, enabled = enabled, modifier = Modifier.size(48.dp).testTag("research_options")) {
                            Icon(Icons.Rounded.Tune, "Research options")
                        }
                    }
                }
            }
            ResearchRunOptions(
                selection = selection,
                defaults = features.researchFeature.intelligence,
                profiles = profiles,
                onChange = model::setConversationResearch,
                enabled = enabled && selection.researchToggle,
                participantLabel = if (startup.visible && participants.isNotEmpty()) startup.profileLabel else selected,
                participants = { close ->
                    if (startup.visible) {
                        ResearchParticipants(
                            profiles = startup.profiles,
                            selectedUids = participants,
                            enabled = enabled,
                            onSelect = model::selectStartupProfile,
                            removeUnavailable = model::removeUnavailableStartupProfiles,
                            onManage = onManageProfiles,
                            close = close
                        )
                    } else {
                        Text(selected.ifBlank { "Choose an available AI profile." })
                        TextButton(onClick = {
                            close()
                            model.openChatModelDialog()
                        }, enabled = enabled) { Text("Manage profiles") }
                    }
                }
            )
            if (!selection.researchToggle) {
                TextButton(enabled = enabled, onClick = { model.setConversationResearch(selection.copy(researchToggle = true)) }) { Text("Turn research on") }
            }
            val notice = gatewayBlocker ?: startup.selection.notice.takeIf { startup.visible && !canSend }
            notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("chat_startup_notice")) }
        }
        ResearchAction(
            onClick = ::submit,
            enabled = reviewMesh != null || submitEnabled,
            modifier = Modifier.widthIn(max = 620.dp).padding(horizontal = 20.dp, vertical = 12.dp).testTag("research_start")
        ) {
            Text(
                if (reviewMesh != null) {
                    "Review 3D"
                } else if (preparing.isNotEmpty()) {
                    "Starting…"
                } else {
                    "Review plan"
                }
            )
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = 8.dp).size(18.dp))
        }
    }
    when (sheet) {
        "templates" -> ResearchTemplates(
            onDismiss = { sheet = null },
            onChoose = { template ->
                input.edit {
                    replace(length, length, (if (length > 0) "\n" else "") + template)
                    this.selection = androidx.compose.ui.text.TextRange(length)
                }
                sheet = null
            }
        )
        "advanced" -> ResearchAdvancedOptions(model, selection, features, profiles, enabled, { sheet = null }) {
            val savedGateway = features.gatewayAutomatic && features.gatewayVerifiedConnections.isNotEmpty()
            if (savedGateway &&
                participants.any { features.isToolPluginEnabledForProfile(it, ToolPluginId.CRAWLERS) }
            ) {
                var jobs by rememberSaveable { mutableStateOf(false) }
                Text("Automatic · A verified Gateway can read public pages with your enabled tools.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { jobs = true }, modifier = Modifier.testTag("research_gateway_jobs")) { Text("View Gateway crawl jobs") }
                if (jobs) {
                    ResearchSheet(onDismissRequest = { jobs = false }) {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            dev.chungjungsoo.gptmobile.presentation.ui.setting.CrawlerJobsPanel(gatewayProfiles = participants.toSet())
                        }
                    }
                }
            } else if (savedGateway && participants.isNotEmpty()) {
                TextButton(enabled = enabled, onClick = {
                    sheet = null
                    onProfileSettings(participants.first())
                }) {
                    Text("Review Crawlers permission for automatic Gateway reading")
                }
            }
            TextButton(onClick = {
                sheet = null
                model.openChatModelDialog()
            }, enabled = enabled && participants.isNotEmpty(), modifier = Modifier.testTag("chat_startup_configure_mode")) {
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
        ResearchSheet(onDismissRequest = { open = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Next research question", style = MaterialTheme.typography.titleLarge)
                ResearchRunOptions(
                    selection,
                    features.researchFeature.intelligence,
                    profiles,
                    model::setConversationResearch,
                    enabled,
                    participantLabel = profiles.filter { it.enabled && it.uid in participants }.joinToString { it.name }
                )
                ResearchPermissions(selection, features, profiles, participants, enabled, model::grantAcademicResearch, onProfileSettings)
                Button(onClick = { open = false }, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
        }
    }
}
