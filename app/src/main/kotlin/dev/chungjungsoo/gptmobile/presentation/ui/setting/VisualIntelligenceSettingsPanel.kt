package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences

@Composable
internal fun VisualIntelligenceSettingsPanel() {
    val context = LocalContext.current
    val store = remember(context) { VisualPreferences.store(context) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(store) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Visual Intelligence", style = MaterialTheme.typography.titleLarge)
        VisualPreferences.switches.forEach { (key, label) ->
            val checked = remember(revision, key) { VisualPreferences.enabled(store, key) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                Switch(checked, onCheckedChange = { store.edit().putBoolean(key, it).apply() })
            }
        }
        Text("Factual chart data is always validated.", style = MaterialTheme.typography.bodySmall)
        listOf("theme" to VisualPreferences.themes, "frequency" to VisualPreferences.frequencies).forEach { (key, options) ->
            Text(if (key == "theme") "Graph colour theme" else "Visualization frequency", style = MaterialTheme.typography.titleSmall)
            val selected = remember(revision, key) { store.getString(key, if (key == "frequency") "Rich" else "Adaptive") }
            options.forEach { option ->
                FilterChip(selected = selected == option, onClick = { store.edit().putString(key, option).apply() }, label = { Text(option) })
            }
        }
    }
}
