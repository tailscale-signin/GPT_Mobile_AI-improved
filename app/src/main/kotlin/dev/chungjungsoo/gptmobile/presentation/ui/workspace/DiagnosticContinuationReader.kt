package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.chungjungsoo.gptmobile.data.workspace.readDiagnosticContinuationRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Read on demand; no recovery action is dispatched by inspecting a saved continuation. */
@Composable
internal fun DiagnosticContinuationReader(chatId: Int?, load: suspend (Int, JsonObject, Int) -> JsonObject?) {
    var expanded by remember(chatId) { mutableStateOf(false) }
    var input by remember(chatId) { mutableStateOf("") }
    var request by remember(chatId) { mutableStateOf<Triple<String, Int, String?>?>(null) }
    var page by remember(chatId) { mutableStateOf<JsonObject?>(null) }
    var status by remember(chatId) { mutableStateOf<String?>(null) }
    LaunchedEffect(chatId, request) {
        page = null
        val current = request ?: return@LaunchedEffect
        status = "Reading saved source…"
        try {
            page = withContext(Dispatchers.IO) { readDiagnosticContinuationRequest(chatId, current.first, current.second, current.third, load) }
            status = if (page == null) "This reference is unavailable for the selected conversation or its saved source has changed." else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "The saved source could not be read."
        }
    }
    Column {
        TextButton(onClick = { expanded = !expanded }, enabled = chatId != null, modifier = Modifier.testTag("diagnostic_continuation_open")) { Text("Read diagnostic continuation") }
        if (expanded) {
            Text("Paste a reference record from this conversation's diagnostic export to read its saved evidence or recovery cursor. Credentials remain hidden.")
            OutlinedTextField(input, { if (it.length <= 16_384) input = it }, label = { Text("Diagnostic reference record") }, maxLines = 5, modifier = Modifier.testTag("diagnostic_continuation_reference"))
            TextButton(onClick = { request = Triple(input, 0, null) }, enabled = input.isNotBlank(), modifier = Modifier.testTag("diagnostic_continuation_read")) { Text("Read source") }
            status?.let { Text(it) }
            page?.let { current ->
                val content = if (current["schema"] == JsonPrimitive("gptmobile.protected-semantic-page.v1")) {
                    current["rows"]?.let { kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), it) }.orEmpty()
                } else {
                    (current["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                }
                SelectionContainer { Text(content, modifier = Modifier.testTag("diagnostic_continuation_content")) }
                if (current["complete"] != JsonPrimitive(true)) {
                    TextButton(onClick = { (current["next_offset"] as? JsonPrimitive)?.intOrNull?.let { next -> request = Triple(requireNotNull(request).first, next, (current["value_sha256"] as? JsonPrimitive)?.contentOrNull) } }, modifier = Modifier.testTag("diagnostic_continuation_next")) { Text("Next page") }
                }
            }
            TextButton(onClick = {
                request = null
                page = null
                status = null
                input = ""
            }) { Text("Clear") }
        }
    }
}
