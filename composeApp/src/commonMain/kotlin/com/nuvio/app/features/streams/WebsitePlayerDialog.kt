package com.nuvio.app.features.streams

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.ktor.http.Url
import kotlinx.serialization.json.*

internal const val currentWebsiteVideo = """
(function findVideo(w) {
  const active = Array.from(w.document.querySelectorAll('video')).find(v =>
    !v.paused && !v.ended && !v.closest('.pc-hero-bg-video') && /^https:\/\//i.test(v.currentSrc));
  if (active) return JSON.stringify([active.currentSrc, w.location.href]);
  for (let i = 0; i < w.frames.length; i++) {
    try { const source = findVideo(w.frames[i]); if (source) return source; } catch (_) {}
  }
  return '';
})(window)
"""

@Composable
internal fun WebsitePlayerDialog(page: String, onClose: () -> Unit, onNative: (String, String) -> Unit) {
    var request by remember(page) { mutableStateOf(0) }
    var message by remember(page) { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row {
                    TextButton(onClick = onClose) { Text("Close") }
                    TextButton(onClick = { request++ }) { Text("Use Nuvio player") }
                }
                if (message) Text("Start the video on the page first. Some videos play only in this view.")
                WebsitePlayerView(page, request, Modifier.weight(1f).fillMaxWidth()) { result ->
                    val values = runCatching { Json.parseToJsonElement(result) as? JsonArray }.getOrNull()
                    fun value(index: Int) = (values?.getOrNull(index) as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.startsWith("https://") && runCatching { Url(it).host.isNotBlank() }.getOrDefault(false) }
                    val media = value(0)
                    val referer = value(1)
                    if (media != null && referer != null) onNative(media, referer) else message = true
                }
            }
        }
    }
}

@Composable
internal expect fun WebsitePlayerView(page: String, request: Int, modifier: Modifier, onResult: (String) -> Unit)
