package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedManifest
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun combinedRatingKey(message: MessageV2, digest: String): String {
    val revision = message.effectiveCombinedManifest()?.revisionId ?: message.effectiveRunId()
    return researchHash("${message.chatId}:${message.id}:${message.createdAt}:$revision:$digest")
}

@Composable
internal fun CombinedReplyRating(message: MessageV2, report: CombinedQualityReport?, profileNames: Map<String, String>) {
    val context = LocalContext.current.applicationContext
    val manifest = message.effectiveCombinedManifest()
    val answer = message.effectiveContent()
    key(message.id, manifest?.revisionId, message.effectiveRunId(), answer) {
        val loaded by produceState<Pair<String, Int>?>(null) {
            value = withContext(Dispatchers.IO) {
                val digest = manifest?.bodyDigest?.takeIf { it.isNotBlank() } ?: researchHash(answer)
                val preferences = context.getSharedPreferences("combined_reply_ratings", Context.MODE_PRIVATE)
                digest to preferences.getInt(combinedRatingKey(message, digest), 0)
            }
        }
        val (digest, initial) = loaded ?: return
        var stars by remember { mutableIntStateOf(initial) }
        fun rate(value: Int) {
            val editor = context.getSharedPreferences("combined_reply_ratings", Context.MODE_PRIVATE).edit()
            val id = combinedRatingKey(message, digest)
            if (value == 0) editor.remove(id) else editor.putInt(id, value)
            editor.apply()
            stars = value
        }
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Text(if (stars == 0) "Rate this combined reply" else "Your rating · $stars/5", style = MaterialTheme.typography.titleSmall)
                Row {
                    for (score in 1..5) {
                        IconButton(
                            onClick = { rate(score) },
                            modifier = Modifier.semantics {
                                contentDescription = "Rate $score out of 5"
                                selected = stars == score
                            }
                        ) {
                            Text(
                                if (score <= stars) "★" else "☆",
                                color = if (score <= stars) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.headlineSmall
                            )
                        }
                    }
                }
                if (stars > 0) TextButton(onClick = { rate(0) }) { Text("Clear rating") }
                if (report != null && report.finalAssessment && report.answerDigest == digest) {
                    CombinedQualityDashboardCard(report, answer, digest, profileNames)
                } else {
                    Text("Source coverage unavailable", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
