package dev.chungjungsoo.gptmobile.ui.component

import android.annotation.SuppressLint
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.chungjungsoo.gptmobile.R
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SandboxedArtifactView(
    title: String,
    content: String,
    isHtmlOrSvg: Boolean = true,
    modifier: Modifier = Modifier,
    edits: ArtifactEdits? = null,
    onCopy: ((String) -> Unit)? = null,
    onAsk: ((String) -> Boolean)? = null,
    allowExport: Boolean = false,
    incomplete: Boolean = false,
    openFirst: Boolean = false
) {
    val state = edits ?: remember(content) { ArtifactEdits(content) }
    key(state, allowExport, incomplete) {
        var expanded by remember { mutableStateOf(false) }
        var mode by remember {
            mutableStateOf(
                if (incomplete || !isHtmlOrSvg || content.length > MAX_ARTIFACT_CHARS) {
                    "Code"
                } else if (openFirst) {
                    "Preview"
                } else {
                    "Open"
                }
            )
        }
        var scripts by remember(state.draft, mode) { mutableStateOf(false) }
        var viewport by remember { mutableIntStateOf(0) }
        var appearance by remember { mutableStateOf("App") }
        var compare by remember { mutableStateOf(false) }
        var restart by remember { mutableIntStateOf(0) }
        var notice by remember { mutableStateOf("") }
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
            if (scripts) {
                scripts = false
                mode = "Open"
                notice = "Scripts stopped while the app was in the background."
            }
        }
        val editable = isHtmlOrSvg && content.length <= MAX_ARTIFACT_CHARS
        val svg = title.equals("svg", true)
        val export = if (allowExport && isHtmlOrSvg) artifactExport(svg) { notice = it } else null
        val panel: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("$title · v${state.index + 1}" + if (state.changed) " · Edited" else "", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = {
                        if (!expanded && mode == "Open" && editable) mode = "Preview"
                        expanded = !expanded
                    }) { Text(if (expanded) "Close" else "Expand") }
                }
                if (incomplete) Text("Recovered source · Scripts unavailable for incomplete answers.", style = MaterialTheme.typography.bodySmall)
                if (content.length > MAX_ARTIFACT_CHARS) Text("Source exceeds the preview limit.", style = MaterialTheme.typography.bodySmall)
                if (editable) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(mode == "Preview", { mode = "Preview" }, { Text(stringResource(R.string.artifact_preview)) })
                        Spacer(Modifier.width(6.dp))
                        FilterChip(mode == "Code", { mode = "Code" }, { Text(stringResource(R.string.artifact_code)) })
                        Spacer(Modifier.width(6.dp))
                        FilterChip(mode == "Edit", { mode = "Edit" }, { Text("Edit") })
                        if (mode == "Preview" || mode == "Edit") {
                            TextButton({ mode = "Open" }) { Text("Hide") }
                        }
                    }
                }
                if (mode == "Preview") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (!incomplete) {
                            Row(
                                Modifier.weight(1f).toggleable(scripts, role = Role.Switch) { scripts = it },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.artifact_scripts), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                                Switch(checked = scripts, onCheckedChange = null)
                            }
                        }
                        TextButton({ restart++ }) { Text("Restart") }
                    }
                }
                val comparing = compare && mode == "Preview" && state.draft != content
                if (mode == "Preview" && expanded) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        for (width in listOf(0, 320, 390, 600, 840)) {
                            FilterChip(viewport == width, { viewport = width }, { Text(if (width == 0) "Fit" else "$width dp") })
                            Spacer(Modifier.width(6.dp))
                        }
                        for (scheme in listOf("App", "Light", "Dark")) {
                            FilterChip(appearance == scheme, { appearance = scheme }, { Text(scheme) })
                            Spacer(Modifier.width(6.dp))
                        }
                        if (state.draft != content) {
                            FilterChip(comparing, { compare = !compare }, { Text("Compare original") })
                        }
                    }
                }
                if (mode == "Open") {
                    Text("Tap Preview to open offline · Scripts off", style = MaterialTheme.typography.bodySmall)
                } else {
                    val area = if (expanded) Modifier.weight(1f) else Modifier.height(if (mode == "Edit") 420.dp else 280.dp)
                    Column(area.fillMaxWidth()) {
                        if (mode == "Edit") {
                            OutlinedTextField(
                                value = state.draft,
                                onValueChange = {
                                    notice = if (it.length > MAX_ARTIFACT_CHARS) "Source limit reached." else ""
                                    state.edit(it)
                                },
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                label = { Text("Source · Live preview without scripts") },
                                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                            )
                        }
                        if (mode == "Code") {
                            key(state.draft) { ArtifactSource(state.draft) }
                        } else {
                            if (comparing && expanded) {
                                Text("Original · Scripts off", style = MaterialTheme.typography.labelMedium)
                                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                                    Box(if (viewport > 0) Modifier.widthIn(max = viewport.dp) else Modifier.fillMaxWidth()) {
                                        ArtifactBrowser(content, false, appearance) { compare = false }
                                    }
                                }
                                Text("Current", style = MaterialTheme.typography.labelMedium)
                            }
                            val bounds = if (expanded && viewport > 0) Modifier.widthIn(max = viewport.dp) else Modifier
                            Box(bounds.fillMaxWidth().weight(1f).align(Alignment.CenterHorizontally)) {
                                var rendered by remember { mutableStateOf(state.draft) }
                                LaunchedEffect(state.draft) {
                                    if (mode == "Edit") delay(350)
                                    rendered = state.draft
                                }
                                val enabled = scripts && mode == "Preview" && rendered == state.draft
                                key(restart, enabled) {
                                    ArtifactBrowser(rendered, enabled, appearance) {
                                        scripts = false
                                        mode = "Code"
                                        notice = "Preview unavailable. The code is shown here. Tap Preview to try again."
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (state.changed) {
                        TextButton({ state.save() }) { Text("Save version") }
                        TextButton({ state.select(state.index) }) { Text("Discard edits") }
                    } else if (state.last > 0) {
                        TextButton({ state.select(state.index - 1) }, enabled = state.index > 0) { Text("Previous") }
                        TextButton({ state.select(state.index + 1) }, enabled = state.index < state.last) { Text("Next") }
                    }
                    if (editable && !state.changed) {
                        TextButton({ state.duplicate() }) { Text("Duplicate") }
                    }
                    if (onCopy != null) TextButton({ onCopy(state.draft) }) { Text("Copy") }
                    if (export != null) TextButton({ export(state.draft) }) { Text("Download") }
                    if (onAsk != null && editable) {
                        TextButton({
                            val prompt = artifactRevisionDraft(state.draft, svg)
                            notice = when {
                                !artifactDraftFits(prompt) -> "Source too long for a revision. Shorten it or download the file."
                                !onAsk(prompt) -> "Your message already has a draft. Finish it before asking for changes."
                                else -> {
                                    expanded = false
                                    scripts = false
                                    "Source added to your draft. Describe the changes before sending."
                                }
                            }
                        }) { Text("Ask AI") }
                    }
                }
                if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            if (!expanded) panel() else Text(title, Modifier.padding(16.dp))
        }
        if (expanded) {
            Dialog({ expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) { panel() }
            }
        }
    }
}

@Composable
private fun ArtifactSource(source: String) {
    val blocks by produceState<List<String>?>(null, source) {
        value = withContext(Dispatchers.Default) { artifactSourceBlocks(source) }
    }
    val ready = blocks
    if (ready == null) {
        Text("Preparing source…", style = MaterialTheme.typography.bodySmall)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(ready) { block ->
            Text(
                block.removeSuffix("\n").removeSuffix("\r"),
                modifier = Modifier.fillMaxWidth(),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        }
    }
}

@Composable
private fun artifactExport(svg: Boolean, report: (String) -> Unit): (String) -> Unit {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val contract = remember(svg) { ActivityResultContracts.CreateDocument(if (svg) "image/svg+xml" else "text/html") }
    val launcher = rememberLauncherForActivityResult(contract) { uri ->
        val source = pending
        pending = null
        if (source != null && uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(source) }
                    }
                    report("Saved")
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    report("Unable to save. Choose another location.")
                }
            }
        }
    }
    if (confirm) {
        val cancel = {
            confirm = false
            pending = null
        }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("Save source file?") },
            text = { Text("Opening this file elsewhere can run scripts and access the internet. Review the source first.") },
            confirmButton = {
                TextButton({
                    confirm = false
                    try {
                        launcher.launch(if (svg) "preview.svg" else "preview.html")
                    } catch (_: android.content.ActivityNotFoundException) {
                        pending = null
                        report("No file picker available.")
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(cancel) { Text("Cancel") } }
        )
    }
    return {
        pending = it
        confirm = true
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ArtifactBrowser(content: String, scriptsEnabled: Boolean, appearance: String, onFailure: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = when (appearance) {
        "Light" -> false
        "Dark" -> true
        else -> colors.background.luminance() < 0.5f
    }
    fun Color.css() = "#" + (toArgb() and 0xffffff).toString(16).padStart(6, '0')
    val palette = when (appearance) {
        "Light" -> "--app-surface:#faf9ff;--app-text:#201e27;--app-primary:#5b38aa"
        "Dark" -> "--app-surface:#191821;--app-text:#f4f1ff;--app-primary:#cdbaff"
        else -> "--app-surface:${colors.surface.css()};--app-text:${colors.onSurface.css()};--app-primary:${colors.primary.css()}"
    }
    val documentHtml by produceState<String?>(null, content, scriptsEnabled, palette to dark) {
        value = withContext(Dispatchers.Default) {
            wrapInSandboxHtml("<style>:root{$palette}</style>" + content, scriptsEnabled, dark)
        }
    }
    val ready = documentHtml
    if (ready == null) {
        Text("Preparing preview…", style = MaterialTheme.typography.bodySmall)
        return
    }
    if (remember { runCatching { WebView.getCurrentWebViewPackage() }.getOrNull() == null }) {
        LaunchedEffect(Unit) { onFailure() }
        return
    }
    val opened = remember { System.nanoTime() }
    AndroidView<View>(
        factory = { ctx ->
            // The provider may be removed or updated between the package check and construction.
            val browser = try {
                ArtifactPreviewWebView(ctx)
            } catch (_: RuntimeException) {
                null
            }
            if (browser == null) {
                onFailure()
                View(ctx)
            } else {
                browser.apply {
                    isSaveEnabled = false
                    isSaveFromParentEnabled = false
                    importantForContentCapture = android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                    importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    setDownloadListener { _, _, _, _, _ -> }
                    settings.apply {
                        setGeolocationEnabled(false)
                        javaScriptEnabled = false
                        blockNetworkLoads = true
                        blockNetworkImage = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(false)
                        allowFileAccess = false
                        allowContentAccess = false
                        domStorageEnabled = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                    }
                    webViewClient = object : WebViewClient() {
                        /** A finished answer does not prove that its preview appeared. This event does, without its content. */
                        override fun onPageCommitVisible(view: WebView?, url: String?) {
                            val elapsed = (System.nanoTime() - opened) / 1_000_000L
                            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Preview", "ARTIFACT_VISIBLE · characters=${content.length} · elapsedMs=$elapsed")
                        }

                        override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                            (view as? ArtifactPreviewWebView)?.dispose()
                            onFailure()
                            return true
                        }

                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                            if (request?.url?.scheme in setOf("data", "blob", "about")) return null
                            return WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                403,
                                "Blocked",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }
                }
            }
        },
        onReset = null,
        onRelease = { view -> (view as? ArtifactPreviewWebView)?.dispose() },
        update = { view ->
            if (view is ArtifactPreviewWebView && !view.disposed && view.tag != ready) {
                try {
                    view.stopLoading()
                    view.settings.javaScriptEnabled = scriptsEnabled
                    view.tag = ready
                    view.loadDataWithBaseURL(null, ready, "text/html", "UTF-8", null)
                } catch (_: RuntimeException) {
                    onFailure()
                }
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}

internal fun wrapInSandboxHtml(raw: String, scriptsEnabled: Boolean = false, dark: Boolean = false): String {
    val scriptPolicy = if (scriptsEnabled) "'unsafe-inline'" else "'none'"
    val policy = "default-src 'none'; script-src $scriptPolicy; style-src 'unsafe-inline'; img-src data: blob:; media-src data: blob:; font-src data:; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; worker-src 'none'"
    val scheme = if (dark) "dark" else "light"
    val inner = """
        <!doctype html><meta http-equiv="Content-Security-Policy" content="$policy">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>:root{color-scheme:$scheme}body{margin:0;padding:12px;font-family:sans-serif;color:CanvasText;background:Canvas}img,svg,canvas{max-width:100%}</style>
    """.trimIndent() + raw
    // Keep the untrusted document in an opaque origin, even when scripts are explicitly enabled.
    val escaped = inner.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
    val permissions = if (scriptsEnabled) "allow-scripts" else ""
    return """
        <!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
        <style>body{margin:0}iframe{position:fixed;inset:0;width:100%;height:100%;border:0}</style>
        <iframe title="Offline preview" sandbox="$permissions" referrerpolicy="no-referrer" srcdoc="$escaped"></iframe>
    """.trimIndent()
}

private class ArtifactPreviewWebView(context: android.content.Context) : WebView(context) {
    var disposed = false
        private set

    fun dispose() {
        if (disposed) return
        disposed = true
        (parent as? android.view.ViewGroup)?.removeView(this)
        destroy()
    }
}
