package com.nuvio.app.features.streams

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.ktor.http.Url
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.*

internal const val currentWebsiteVideo = """
(function findVideo(w) {
  const videos = Array.from(w.document.querySelectorAll('video'));
  const previewSelector = '.pc-hero-bg-video, .pc-detail-trailer';
  const previewSources = new Set(videos.filter(v => v.closest(previewSelector)).flatMap(v =>
    [v.currentSrc, v.src, ...Array.from(v.querySelectorAll('source'), source => source.src)]));
  const active = videos.find(v =>
    !v.paused && !v.ended && !v.mediaKeys && !v.webkitKeys && !v.closest(previewSelector) && !previewSources.has(v.currentSrc) && /^https:\/\//i.test(v.currentSrc));
  if (active) return JSON.stringify([active.currentSrc, w.location.href]);
  for (let i = 0; i < w.frames.length; i++) {
    try { const source = findVideo(w.frames[i]); if (source) return source; } catch (_) {}
  }
  return '';
})(window)
"""

private enum class WebsiteVideoAction { Play, Download, AutoPlay }

@Composable
internal fun WebsitePlayerDialog(
    page: String,
    onClose: () -> Unit,
    onDownload: (String, String) -> String,
    onNative: (String, String) -> Unit,
) {
    var request by remember(page) { mutableStateOf(0) }
    var pending by remember(page) { mutableStateOf<WebsiteVideoAction?>(null) }
    var message by remember(page) { mutableStateOf("") }
    var handedOff by remember(page) { mutableStateOf(false) }
    var autoHandoff by remember(page) { mutableStateOf(true) }

    LaunchedEffect(page, autoHandoff) {
        if (!autoHandoff) return@LaunchedEffect
        // Trigger instantly on open
        if (pending == null && message.isEmpty() && !handedOff) {
            pending = WebsiteVideoAction.AutoPlay
            request++
        }
        while (isActive && !handedOff) {
            delay(1000)
            if (pending == null && message.isEmpty() && !handedOff) {
                pending = WebsiteVideoAction.AutoPlay
                request++
            }
        }
    }

    LaunchedEffect(request) {
        if (pending != null) {
            delay(5000)
            if (pending != null) {
                pending = null
                autoHandoff = false
                message = "Video detection timed out. Please try again."
            }
        }
    }
    fun requestVideo(action: WebsiteVideoAction) {
        if (pending != null || handedOff) return
        pending = action
        message = ""
        request++
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            if (autoHandoff && pending != null && message.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text("Extracting video from website...")
                    }
                }
            } else {
            Column(Modifier.safeDrawingPadding()) {
                Row {
                    TextButton(onClick = onClose) { Text("Close") }
                    TextButton(onClick = {
                        autoHandoff = !autoHandoff
                        message = ""
                    }) {
                        Text(if (autoHandoff) "Auto: On" else "Auto: Off")
                    }
                    TextButton(enabled = pending == null, onClick = { requestVideo(WebsiteVideoAction.Play) }) {
                        Text("Use Nuvio player")
                    }
                }
                if (message.isNotEmpty()) Text(message)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    WebsitePlayerView(page, request, Modifier.fillMaxSize()) { completedRequest, result ->
                        if (completedRequest != request || handedOff) return@WebsitePlayerView
                        val action = pending
                        if (action == null) return@WebsitePlayerView
                        pending = null
                        if (action == WebsiteVideoAction.AutoPlay && !autoHandoff) return@WebsitePlayerView
                        val values = runCatching { Json.parseToJsonElement(result) as? JsonArray }.getOrNull()
                        fun value(index: Int) = (values?.getOrNull(index) as? JsonPrimitive)?.contentOrNull
                            ?.takeIf { it.startsWith("https://") && runCatching { Url(it).host.isNotBlank() }.getOrDefault(false) }
                        val media = value(0)
                        val referer = value(1)
                        if (media == null || referer == null) {
                            if (action == WebsiteVideoAction.Play || action == WebsiteVideoAction.Download) {
                                message = "Start the film on the page. Nuvio needs a direct video link to play or download it."
                            }
                        } else when (action) {
                            WebsiteVideoAction.Download -> message = onDownload(media, referer)
                            WebsiteVideoAction.Play, WebsiteVideoAction.AutoPlay -> {
                                if (!handedOff) {
                                    handedOff = true
                                    onNative(media, referer)
                                }
                            }
                            null -> Unit
                        }
                    }
                    ExtendedFloatingActionButton(
                        onClick = { requestVideo(WebsiteVideoAction.Download) },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    ) { Text("Download") }
                }
            }
            }
        }
    }
}

@Composable
internal expect fun WebsitePlayerView(page: String, request: Int, modifier: Modifier, onResult: (Int, String) -> Unit)
