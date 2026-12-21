package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicenseScreen(
    onNavigationClick: () -> Unit
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val libraries = produceLibraries(R.raw.aboutlibraries)
    val context = LocalContext.current
    var showSourceNotices by remember { mutableStateOf(false) }
    val sourceNotices by produceState("") {
        value = withContext(Dispatchers.IO) {
            listOf(
                "amazon-mcp",
                "jsoup",
                "sonic-NOTICES",
                "kokoro-sherpa-onnx-NOTICES",
                "tiny-voca-portuguese-LICENSE",
                "tiny-voca-portuguese-NOTICE",
                "pronuncia-v2-NOTICE",
                "pronuncia-v2-tables-MPL-1.1",
                "mediapipe-speech-models-NOTICES",
                "streaming-asr-NOTICES",
                "recognition-models-NOTICES"
            ).joinToString("\n\n") { name ->
                "$name\n\n" + context.assets.open("licenses/$name.txt").bufferedReader().use { it.readText() }
            }
        }
    }
    if (showSourceNotices) {
        AlertDialog(
            onDismissRequest = { showSourceNotices = false },
            title = { Text("Additional source notices") },
            text = { Text(sourceNotices, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { showSourceNotices = false }) { Text(stringResource(R.string.close)) } }
        )
    }

    Scaffold(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LicenseTopAppBar(onNavigationClick, scrollBehavior)
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding)
        ) {
            Text("GPT Mobile software license", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
            Text(
                "GPT Mobile application code is proprietary. All rights reserved by its respective owners. Third-party components retain their respective licenses.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )

            TextButton(onClick = { showSourceNotices = true }) { Text("Additional source licenses") }
            LibrariesContainer(libraries.value, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun LicenseTopAppBar(
    onNavigationClick: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior
) {
    LargeTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onBackground
        ),
        title = {
            Text(
                modifier = Modifier.padding(4.dp),
                text = stringResource(R.string.license),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        navigationIcon = {
            IconButton(
                modifier = Modifier.padding(4.dp),
                onClick = onNavigationClick
            ) {
                Icon(imageVector = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.go_back))
            }
        },
        scrollBehavior = scrollBehavior
    )
}
