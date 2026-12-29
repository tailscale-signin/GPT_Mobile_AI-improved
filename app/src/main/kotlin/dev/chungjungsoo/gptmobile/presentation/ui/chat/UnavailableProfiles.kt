package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

/** Profiles that cannot answer until the person changes their model, account or allowance. */
internal object UnavailableProfiles {
    private val categories = setOf(
        "MODEL_UNAVAILABLE",
        "SELECTED_MODEL_NOT_AVAILABLE",
        "ENDPOINT_RETIRED",
        "BILLING_UNAVAILABLE",
        "BUDGET_RESTRICTED",
        "AUTHENTICATION_FAILED",
        "AUTH_REQUIRED",
        "ACCESS_FORBIDDEN"
    )

    /** One profile in a chat already explains its own failure. The summary helps when several answered together. */
    fun count(replies: List<MessageV2>): Int {
        val latest = replies.filter { !it.platformType.isNullOrBlank() }.associateBy { it.platformType }.values
        if (latest.size < 2) return 0
        return latest.count { reply -> reply.timeline.lastOrNull { it.profileFailure != null }?.profileFailure?.category in categories }
    }

    fun label(count: Int): String = if (count == 1) "1 profile unavailable" else "$count profiles unavailable"
}

@Composable
internal fun UnavailableProfilesNotice(replies: List<MessageV2>, onManage: () -> Unit) {
    val count = remember(replies) { UnavailableProfiles.count(replies) }
    if (count == 0) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            UnavailableProfiles.label(count),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = onManage) { Text(stringResource(R.string.manage_chat_profiles)) }
    }
}
