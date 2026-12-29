package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.DatePickerDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun memoryDay(time: Long): String = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

internal fun memoryScopeLabel(scope: String, projects: Map<String, String>): String {
    val base = scope.substringBefore(":branch:")
    val label = when {
        base.startsWith("private:") -> "Private chat"
        base == "personal" -> "Personal"
        else -> projects[base] ?: "Unavailable project"
    }
    return if (base == scope) label else "$label · Branch ${scope.substringAfter(":branch:")}"
}

internal val VaultFact.assistantManaged get() = memoryType == "QUESTION_STYLE" || memoryType == "ROUTINE"

internal fun VaultFact.typeLabel() = (meaning?.kind ?: memoryType).lowercase().replace('_', ' ').replaceFirstChar { it.titlecase() }

@Composable
internal fun MemoryCardHeader(entry: VaultFact) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val accent = when {
            entry.awaitingReview -> MaterialTheme.colorScheme.error
            entry.memoryType == "PREFERENCE" || entry.assistantManaged -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        }
        Text(entry.typeLabel(), modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = accent)
        if (entry.pinned) Icon(Icons.Rounded.PushPin, "Pinned", tint = accent)
        if (entry.localOnly) Icon(Icons.Rounded.Lock, "Phone only", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun MemoryScopeChooser(projects: Map<String, String>, value: String, exclude: String? = null, onSelect: (String) -> Unit) {
    Text("Scope", style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (mapOf("personal" to "Personal") + projects).forEach { (key, label) ->
            if (key != exclude) {
                val duplicate = projects.values.count { it == label } > 1 || label == "Personal" && key != "personal"
                FilterChip(selected = value == key, onClick = { onSelect(key) }, label = { Text(if (duplicate) "$label · ${key.takeLast(6)}" else label) })
            }
        }
    }
}

@Composable
internal fun MemoryDate(label: String, value: Long?, enabled: Boolean, optional: Boolean = false, onChange: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Text(label, style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.weight(1f)) {
            Icon(Icons.Rounded.CalendarMonth, null)
            Text(value?.let(::memoryDay) ?: if (optional) "No expiry" else "Choose a date", Modifier.padding(start = 6.dp))
        }
        if (optional && value != null) TextButton(onClick = { onChange(null) }, enabled = enabled) { Text("Clear") }
    }
    if (open) {
        DisposableEffect(context, value) {
            val zone = ZoneId.systemDefault()
            val tomorrow = LocalDate.now(zone).plusDays(1)
            val day = value?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }?.coerceAtLeast(tomorrow) ?: tomorrow
            val picker = DatePickerDialog(context, { _, year, month, date ->
                onChange(LocalDate.of(year, month + 1, date).atStartOfDay(zone).toInstant().toEpochMilli())
            }, day.year, day.monthValue - 1, day.dayOfMonth)
            picker.datePicker.minDate = tomorrow.atStartOfDay(zone).toInstant().toEpochMilli()
            picker.setOnDismissListener { open = false }
            picker.show()
            onDispose {
                picker.setOnDismissListener(null)
                picker.dismiss()
            }
        }
    }
}

@Composable
internal fun MoveMemoryDialog(entry: VaultFact, projects: Map<String, String>, busy: Boolean, error: String?, viewModel: FactVaultViewModel, close: () -> Unit) {
    var destination by remember(entry) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Move memory") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Currently in ${memoryScopeLabel(entry.scope, projects)}")
                MemoryScopeChooser(projects, destination, entry.scope) { destination = it }
                if (destination.isNotBlank()) {
                    Text(if (destination == "personal") "Eligible personal chats and projects that include personal memories can use this." else "Only eligible chats in ${memoryScopeLabel(destination, projects)} can use this.")
                    Text(if (entry.localOnly) "Stays on this phone." else "Sharing still follows your profile and cloud settings.")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && destination.isNotBlank(), onClick = { viewModel.move(entry.id, entry.revision, destination, close) }) { Text("Move") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
    )
}

@Composable
internal fun MemoryChangeDialog(proposal: VaultFact, current: List<VaultFact>, project: String, busy: Boolean, error: String?, viewModel: FactVaultViewModel, close: () -> Unit) {
    var date by remember(proposal) { mutableStateOf<Long?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("When should this change?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(project, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Current", style = MaterialTheme.typography.labelMedium)
                        current.forEach { Text(it.fact.target.name) }
                        Text("Proposed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(proposal.meaning?.evidenceQuote?.takeIf(String::isNotBlank) ?: proposal.fact.target.name)
                    }
                }
                MemoryDate("Change on", date, !busy) { date = it }
                date?.let { Text("Keep the current value until the start of ${memoryDay(it)}, then use the new one.", style = MaterialTheme.typography.bodySmall) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = { date?.let { viewModel.scheduleChange(proposal.id, proposal.revision, it, close) } }, enabled = !busy && date != null, modifier = Modifier.fillMaxWidth()) { Text("Schedule this change") }
                OutlinedButton(onClick = {
                    viewModel.setFactEnabled(proposal.id, true)
                    close()
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Replace now") }
                TextButton(onClick = {
                    viewModel.delete(proposal.id)
                    close()
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Keep current and dismiss") }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Cancel") } }
    )
}
