package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import java.util.Locale

@Composable
internal fun languageName(tag: String, region: Boolean = false, displayLocale: Locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT): String {
    val locale = Locale.forLanguageTag(tag)
    val name = locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
    return if (region) "$name · ${locale.getDisplayCountry(displayLocale)}" else name
}

@Composable
internal fun TranslationSetup(
    pair: VoiceTranslationPair,
    change: (VoiceTranslationPair) -> Unit,
    spoken: Boolean,
    changeSpoken: (Boolean) -> Unit,
    settings: () -> Unit,
    close: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).testTag("translation_setup"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Close translation") }
            IconButton(onClick = settings) { Icon(Icons.Rounded.Tune, "Translation settings") }
        }
        VoiceSetupWave(Modifier.fillMaxWidth().height(152.dp))
        Text("Translate", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(
            "Speak or type in either language.",
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            textAlign = TextAlign.Center,
            color = colors.onSurfaceVariant
        )
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerHigh) {
                Column(Modifier.padding(8.dp)) {
                    LanguageMenu(pair.baseLanguage, true, Modifier.fillMaxWidth()) { change(pair.withLanguage(true, it)) }
                    HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                    LanguageMenu(pair.translationLanguage, true, Modifier.fillMaxWidth()) { change(pair.withLanguage(false, it)) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.VolumeUp, null, Modifier.padding(end = 12.dp))
                Text("Read translations aloud", Modifier.weight(1f))
                Switch(spoken, changeSpoken)
            }
        }
        Spacer(Modifier.weight(1f))
        Text("Questions are translated, not answered.", Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        Button(
            onClick = { change(pair.copy(setupComplete = true)) },
            modifier = Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 56.dp).testTag("translation_start")
        ) {
            Text("Start translating", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null)
        }
    }
}

@Composable
internal fun TranslationLanguages(pair: VoiceTranslationPair, change: (VoiceTranslationPair) -> Unit, enabled: Boolean) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 14.dp), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LanguageMenu(pair.baseLanguage, false, Modifier.weight(1f), enabled, pair.requiresExplicitSource) { change(pair.withLanguage(true, it)) }
            IconButton(onClick = { change(pair.swapped()) }, enabled = enabled, modifier = Modifier.testTag("translation_swap")) {
                Icon(Icons.Rounded.SwapHoriz, "Swap languages", tint = MaterialTheme.colorScheme.primary)
            }
            LanguageMenu(pair.translationLanguage, false, Modifier.weight(1f), enabled, pair.requiresExplicitSource) { change(pair.withLanguage(false, it)) }
        }
    }
}

@Composable
private fun LanguageMenu(
    tag: String,
    setup: Boolean,
    modifier: Modifier,
    enabled: Boolean = true,
    includeRegion: Boolean = false,
    onSelect: (String) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val locale = Locale.forLanguageTag(tag)
    val displayLocale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled) { open = true }.heightIn(min = if (setup) 76.dp else 48.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (setup) {
                Surface(Modifier.size(44.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Box(contentAlignment = Alignment.Center) { Text(locale.language.uppercase(Locale.ROOT)) }
                }
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f), horizontalAlignment = if (setup) Alignment.Start else Alignment.CenterHorizontally) {
                Text(languageName(tag, includeRegion, displayLocale), fontWeight = FontWeight.SemiBold, style = if (setup) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (setup) Text(locale.getDisplayCountry(displayLocale), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ExpandMore, null)
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            VoiceReplyLanguages.translationProfiles.forEach { profile ->
                DropdownMenuItem(
                    text = { Text(languageName(profile.tag, true, displayLocale)) },
                    onClick = {
                        open = false
                        onSelect(profile.tag)
                    },
                    enabled = enabled
                )
            }
        }
    }
}
