package dev.chungjungsoo.gptmobile.presentation.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.FeaturePreparation
import dev.chungjungsoo.gptmobile.presentation.PreparationStatus
import dev.chungjungsoo.gptmobile.presentation.StartupFeature

/** Core navigation stays usable while optional local features prepare or recover. */
@Composable
internal fun FeaturePreparationHost(content: @Composable () -> Unit) {
    val states by FeaturePreparation.states.collectAsStateWithLifecycle()
    // Never move the composer for a queued scan or a brief local inventory read.
    val failed = states.firstOrNull { it.status == PreparationStatus.FAILED }
    val preparing = states.any { it.status == PreparationStatus.PREPARING }
    val showProgress by produceState(false, preparing) {
        value = false
        if (preparing) {
            kotlinx.coroutines.delay(500)
            value = true
        }
    }
    val pending = failed ?: states.firstOrNull { showProgress && it.status == PreparationStatus.PREPARING }
    Column(Modifier.fillMaxSize()) {
        if (pending != null) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val name = stringResource(if (pending.feature == StartupFeature.LOCAL_MODELS) R.string.local_models else R.string.feature_download_preparation)
                    Text(
                        stringResource(if (pending.status == PreparationStatus.FAILED) R.string.feature_preparation_failed else R.string.feature_preparation_waiting, name),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (pending.status == PreparationStatus.FAILED) {
                        TextButton(onClick = { FeaturePreparation.retry(pending.feature) }) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
        }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { content() }
    }
}
