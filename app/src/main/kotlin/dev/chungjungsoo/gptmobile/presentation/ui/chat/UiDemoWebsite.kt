package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.annotation.SuppressLint
import android.content.Intent
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the bundled renderer runs. No URL, HTML, CSS or JS is accepted from the model. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun UiDemoWebsite(json: String) {
    var width by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0 to "Fit", 390 to "Phone", 768 to "Tablet", 1280 to "Desktop").forEach { (size, name) ->
                FilterChip(width == size, { width = size }, { Text(name) })
            }
        }
        Text("Offline website · changing viewport resets this view", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(vertical = 6.dp))
        if (failed || WebView.getCurrentWebViewPackage() == null) {
            Text("Web preview unavailable. Open Preview for the native controls.")
            return@Column
        }
        key(json, width) {
            val document = remember(json, width) { UiDemoExport.html(json, width) }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        isSaveEnabled = false
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                        settings.apply {
                            allowFileAccess = false
                            allowContentAccess = false
                            blockNetworkLoads = true
                            blockNetworkImage = true
                            cacheMode = WebSettings.LOAD_NO_CACHE
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            domStorageEnabled = false
                            javaScriptCanOpenWindowsAutomatically = false
                            setGeolocationEnabled(false)
                            setSupportMultipleWindows(false)
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            builtInZoomControls = true
                            displayZoomControls = false
                            javaScriptEnabled = true
                        }
                        setDownloadListener { _, _, _, _, _ -> }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                                WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))

                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                failed = true
                                return true
                            }
                        }
                        loadDataWithBaseURL(null, document, "text/html", "UTF-8", null)
                    }
                },
                onReset = null,
                onRelease = { view ->
                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                    view.destroy()
                }
            )
        }
    }
}

@Composable
internal fun UiDemoSource(json: String, privateMode: Boolean, useDesign: (() -> Unit)?) {
    var extension by remember { mutableStateOf("json") }
    val code = remember(json, extension) {
        when (extension) {
            "kt" -> UiDemoExport.compose(json)
            "html" -> UiDemoExport.html(json)
            else -> json
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("json" to "JSON", "html" to "HTML", "kt" to "Compose").forEach { (ext, title) ->
                FilterChip(extension == ext, { extension = ext }, { Text(title) })
            }
        }
        if (privateMode) {
            Text("Sharing and saving are disabled in private mode.")
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (useDesign != null) TextButton(onClick = useDesign) { Text("Use design") }
                key(extension) { DemoSave(extension, code) }
            }
        }
        Text("Original design data only. Local edits are excluded.", style = MaterialTheme.typography.labelSmall)
        if (extension == "kt") Text("Compose starter using your app theme. Review and test before integrating.", style = MaterialTheme.typography.labelSmall)
        val source: @Composable () -> Unit = {
            Text(code, Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        if (privateMode) source() else SelectionContainer { source() }
    }
}

@Composable
private fun DemoSave(extension: String, code: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun status(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val mime = when (extension) {
        "html" -> "text/html"
        "json" -> "application/json"
        else -> "text/plain"
    }
    var pending by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val snapshot = pending
        pending = null
        if (uri != null && snapshot == null) {
            status("Export expired. Please save again.")
        } else if (uri != null && snapshot != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(snapshot.toByteArray()) } != null }.getOrDefault(false)
                }
                status(if (saved) "Design saved" else "Unable to save the design")
            }
        }
    }
    TextButton(enabled = pending == null, onClick = {
        pending = code
        runCatching { picker.launch("NexusDemo.$extension") }.onFailure {
            pending = null
            status("Document picker unavailable")
        }
    }) { Text("Save .$extension") }
    TextButton(onClick = {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, code)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share preview source")) }.onFailure { status("Sharing unavailable") }
    }) { Text("Share source") }
}
