package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Drafts are handed to the active chat composer for review before sending. */
internal val LocalChartQuestion = compositionLocalOf<((String) -> Unit)?> { null }

/** Append the entire confirmed selection in one edit, including both observations. */
internal fun TextFieldState.appendChartQuestion(prompt: String) {
    edit {
        if (length > 0) append("\n\n")
        append(prompt)
        placeCursorAtEnd()
    }
}

@Serializable
internal data class ChartLabels(val title: String, val columns: List<String>)

internal object ChartLabelStore {
    fun key(data: AnswerDataset): String {
        val bytes = Json.encodeToString(AnswerDataset.serializer(), data).toByteArray(Charsets.UTF_8)
        return "labels:" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun valid(labels: ChartLabels, count: Int): Boolean =
        labels.title.isNotBlank() &&
            labels.title.length <= 120 &&
            labels.title.none(Char::isISOControl) &&
            labels.columns.size == count &&
            labels.columns.distinct().size == count &&
            labels.columns.all { it.isNotBlank() && it.length <= 80 && it.none(Char::isISOControl) }

    fun read(store: SharedPreferences, key: String, data: AnswerDataset): AnswerDataset {
        val raw = store.getString(key, null) ?: return data
        val labels = try {
            Json.decodeFromString(ChartLabels.serializer(), raw)
        } catch (_: SerializationException) {
            return data
        }
        return if (valid(labels, data.columns.size)) data.copy(title = labels.title, columns = labels.columns) else data
    }

    fun save(store: SharedPreferences, key: String, labels: ChartLabels) {
        val editor = store.edit()
        val keys = store.all.keys.filter { it.startsWith("labels:") }
        if (key !in keys && keys.size >= 100) editor.remove(keys.first())
        editor.putString(key, Json.encodeToString(ChartLabels.serializer(), labels)).apply()
    }
}

@Composable
internal fun EditChartLabels(data: AnswerDataset, onSave: (ChartLabels?) -> Unit) {
    var open by remember(data) { mutableStateOf(false) }
    var title by remember(data) { mutableStateOf(data.title) }
    var columns by remember(data) { mutableStateOf(data.columns) }
    TextButton(onClick = {
        title = data.title
        columns = data.columns
        open = true
    }) { Text("Edit labels") }
    if (open) {
        WithoutResponseSelection {
            val labels = ChartLabels(title.trim(), columns.map(String::trim))
            AlertDialog(
                onDismissRequest = { open = false },
                title = { Text("Edit chart labels") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (LocalPrivateChat.current) {
                            Text("In private chat, labels last only while this chart is open.")
                        } else {
                            Text("Changes apply to this chart on this device. Data values stay unchanged.")
                        }
                        OutlinedTextField(title, { title = it.take(120) }, label = { Text("Title") })
                        columns.forEachIndexed { index, column ->
                            OutlinedTextField(
                                column,
                                { value -> columns = columns.toMutableList().also { it[index] = value.take(80) } },
                                label = { Text("Column ${index + 1}") }
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        onSave(labels)
                        open = false
                    }, enabled = ChartLabelStore.valid(labels, data.columns.size)) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        onSave(null)
                        open = false
                    }) { Text("Reset labels") }
                    TextButton(onClick = { open = false }) { Text("Cancel") }
                }
            )
        }
    }
}

@Composable
internal fun AskAboutChartPoint(
    data: AnswerDataset,
    index: Int,
    second: Int? = null,
    measures: List<Int> = (1 until data.columns.size).toList()
) {
    val onDraft = LocalChartQuestion.current ?: return
    if (index !in data.rows.indices || second != null && second !in data.rows.indices) return
    val context = remember(data, index, second, measures) { data.chartContext(listOfNotNull(index, second), measures) }
    var open by remember(context) { mutableStateOf(false) }
    var question by remember(context) {
        mutableStateOf(if (second == null) "What does this observation tell us?" else "How do these two observations compare?")
    }
    TextButton(onClick = { open = true }) {
        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp))
        Text(if (second == null) "Ask AI about selection" else "Ask AI about both", Modifier.padding(start = 8.dp))
    }
    if (open) {
        WithoutResponseSelection {
            AlertDialog(
                onDismissRequest = { open = false },
                title = { Text("Ask about this data") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(data.title)
                        Text(context)
                        OutlinedTextField(question, { question = it.take(1500) }, modifier = Modifier.fillMaxWidth(), label = { Text("Question") })
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            onDraft("${question.trim()}\n\nChart: ${data.title}\n$context")
                            open = false
                        },
                        enabled = question.isNotBlank()
                    ) { Text("Add to draft") }
                },
                dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } }
            )
        }
    }
}
