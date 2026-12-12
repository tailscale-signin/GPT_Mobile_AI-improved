package dev.chungjungsoo.gptmobile.presentation.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.chungjungsoo.gptmobile.R

@Composable
internal fun GatewayHistorySearchField(query: String, matches: Int, total: Int, partial: Boolean, onQuery: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = { if (it.length <= GatewayHistoryQuery.MAX_LENGTH) onQuery(it) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("gateway_history_search"),
        label = { Text(stringResource(R.string.gateway_history_search)) },
        placeholder = { Text(stringResource(R.string.gateway_history_hint)) },
        supportingText = {
            Text(stringResource(if (partial) R.string.gateway_history_partial else R.string.gateway_history_count, matches, total))
        },
        trailingIcon = if (query.isEmpty()) {
            null
        } else {
            { TextButton(onClick = { onQuery("") }) { Text(stringResource(R.string.gateway_history_clear)) } }
        }
    )
}
