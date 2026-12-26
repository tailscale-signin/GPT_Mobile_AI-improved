package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyCategory
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.presentation.common.PrivateConversationScreenProtection
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class PrivacyModeViewModel @Inject constructor(
    private val store: PrivacyModeStore,
    settings: SettingRepository
) : ViewModel() {
    val state = store.state
    val updates = store.updates
    internal val authority get() = store.verifier.authority
    internal val verifier get() = store.verifier
    internal val openRouterProfiles = settings.observePlatformV2s().map { profiles ->
        profiles.filter {
            it.enabled &&
                it.compatibleType == ClientType.OPENROUTER &&
                it.apiUrl.trimEnd('/') in OpenRouterIdentity.endpoints &&
                !it.token.isNullOrBlank()
        }.distinctBy { it.uid }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setEnabled(enabled: Boolean) = store.requestEnabled(enabled)

    fun retrySaving() = store.retrySaving()

    suspend fun privateTerms() = withContext(Dispatchers.IO) { store.privateTerms().joinToString("\n") }
    suspend fun saveTerms(value: String) = withContext(Dispatchers.IO) { store.savePrivateTerms(value) }

    fun setCategory(category: PrivacyCategory, enabled: Boolean) = store.requestCategory(category, enabled)
}

/** Background privacy is independent of the switch and lock in each chat. */
@Composable
internal fun PrivacyModePanel(viewModel: PrivacyModeViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val updates by viewModel.updates.collectAsStateWithLifecycle()
    val profiles by viewModel.openRouterProfiles.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = if (state.enabled) colors.primaryContainer else colors.surfaceContainerHigh
        ) {
            PrivacySwitch(
                title = "Background privacy",
                detail = "Pause Virtual Assist and background updates. New chats start with Privacy Mode off. Turn it on above Send.",
                tag = "settings_privacy_mode",
                checked = state.enabled,
                onChange = viewModel::setEnabled
            )
        }
        if (updates.saving) Text("Saving…", style = MaterialTheme.typography.bodySmall)
        if (updates.failed) {
            Text("Couldn’t save your choices.", color = colors.error)
            TextButton(onClick = viewModel::retrySaving, enabled = !updates.saving, modifier = Modifier.testTag("privacy_settings_retry")) {
                Text("Try again")
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("What to hide", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                "In private chats, your device replaces matching details before sending. It can miss some details.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.testTag("privacy_guarantees_explained")
            )
        }
        Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
            Column {
                @Composable
                fun categorySwitch(category: PrivacyCategory) {
                    PrivacySwitch(
                        title = category.title,
                        detail = category.description,
                        tag = "privacy_category_${category.name}",
                        checked = category in state.categories,
                        onChange = { viewModel.setCategory(category, it) }
                    )
                }
                val common = listOf(PrivacyCategory.IDENTITIES, PrivacyCategory.CONTACTS, PrivacyCategory.LOCATIONS)
                common.forEach { categorySwitch(it) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
                val others = PrivacyCategory.entries.filter { it !in common && it != PrivacyCategory.CUSTOM }
                PrivacyDisclosure(
                    "More categories",
                    "${others.count { it in state.categories }} of ${others.size} on",
                    "privacy_customize"
                ) {
                    others.forEach { categorySwitch(it) }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
                PrivacyDisclosure("My private words", "Add names or phrases to hide", "privacy_words") {
                    PrivacySwitch(
                        title = "Hide my words",
                        detail = "Use the list saved on this device.",
                        tag = "privacy_category_CUSTOM",
                        checked = PrivacyCategory.CUSTOM in state.categories,
                        onChange = { viewModel.setCategory(PrivacyCategory.CUSTOM, it) }
                    )
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        PrivateTermsEditor(viewModel)
                    }
                }
            }
        }
        Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
            Column {
                PrivacyDisclosure("Provider privacy", "Check what OpenRouter may keep", "settings_verified_retention") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        ProviderVerificationSetup(viewModel.authority, viewModel.verifier, profiles)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
                PrivacyDisclosure("How it works", "Saved chats, temporary chats and tools", "privacy_details") {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("A saved private chat stays locked. Other chats keep their own privacy choices. Turn on Temporary Chat separately to remove a chat when you close it.", style = MaterialTheme.typography.bodySmall)
                        Text("Yellow highlights show details replaced or restored on this device. To keep messages on your device, choose an on-device model.", style = MaterialTheme.typography.bodySmall)
                        Text("Privacy Mode is available in Single, Multi and Combined chats. Passwords and other details are hidden from the AI only there. Local tools such as the calculator can run; connected tools stay off.", style = MaterialTheme.typography.bodySmall)
                        Text("Routine diagnostics leave out private text. A full forensic export can include the original messages. Review it before sharing.", style = MaterialTheme.typography.bodySmall)
                        PrivacyBenchmarkPanel()
                    }
                }
            }
        }
    }
}

/** The entire row is a single switch, including its label and explanation. */
@Composable
private fun PrivacySwitch(title: String, detail: String, tag: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(tag)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun PrivacyDisclosure(title: String, detail: String, tag: String, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .clickable(role = Role.Button) { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(
            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
    }
    if (expanded) content()
}

@Composable
internal fun PrivateTermsEditor(viewModel: PrivacyModeViewModel) {
    PrivateConversationScreenProtection(true)
    var terms by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(viewModel, attempt) {
        loading = true
        loadFailed = false
        try {
            terms = viewModel.privateTerms()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        } finally {
            loading = false
        }
    }
    if (loadFailed) {
        Text("Couldn’t load your private words.", color = MaterialTheme.colorScheme.error)
        TextButton(onClick = { attempt++ }, modifier = Modifier.testTag("privacy_words_retry")) { Text("Try again") }
        return
    }
    OutlinedTextField(
        value = terms,
        onValueChange = {
            if (it.length <= 8192) terms = it
            saved = false
        },
        enabled = !loading && !saving,
        label = { Text("One word or phrase per line") },
        maxLines = 5,
        modifier = Modifier.fillMaxWidth().testTag("privacy_words_editor")
    )
    TextButton(enabled = !loading && !saving, modifier = Modifier.testTag("privacy_words_save"), onClick = {
        if (!saving) {
            saving = true
            val value = terms
            scope.launch {
                try {
                    viewModel.saveTerms(value)
                    saved = true
                    error = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = true
                } finally {
                    saving = false
                }
            }
        }
    }) { Text(if (saved) "Words saved" else "Save words") }
    if (error) Text("Couldn’t save your private words. Try again.", color = MaterialTheme.colorScheme.error)
}
