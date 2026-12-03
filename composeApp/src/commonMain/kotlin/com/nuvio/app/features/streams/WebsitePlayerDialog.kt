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
  if (w.location.hostname === 'moviebox01.com' || w.location.hostname === 'www.moviebox01.com') {
    if (!/^\/movies\/[^/]+\/?$/i.test(w.location.pathname)) return '';
    const previews = '.pc-hero-bg-video, .pc-detail-trailer, .vast-pre-roll, .vast-pre-roll__video';
    const video = Array.from(w.document.querySelectorAll('video.art-video')).find(v =>
      !v.closest(previews) && !v.paused && !v.ended && v.readyState >= 2 &&
      Number.isFinite(v.duration) && v.duration > 0 && !v.mediaKeys && !v.webkitKeys &&
      /^https:\/\//i.test(v.currentSrc));
    return video ? JSON.stringify([video.currentSrc, w.location.href]) : '';
  }

  // --- 1. AD BLOCKING & POPUP KILLER ---
  try {
    w.open = function() { return null; }; // Kill popups
    w.alert = function() { return true; };
    w.confirm = function() { return true; };
    
    // Hide common ad containers every 500ms
    setInterval(() => {
      const ads = w.document.querySelectorAll('[id*="ad"], [class*="ad"], [class*="popup"], [id*="popup"], .overlay');
      ads.forEach(el => el.style.display = 'none');
    }, 500);
  } catch(e) {}

  // --- 2. DEEP VIDEO SEARCH ---
  // Look for standard <video> tags
  const videos = Array.from(w.document.querySelectorAll('video'));
  const active = videos.find(v => !v.paused && !v.ended && v.currentSrc && /^https:\/\//i.test(v.currentSrc));
  if (active) return JSON.stringify([active.currentSrc, w.location.href]);

  // Look in iframes
  const iframes = Array.from(w.document.querySelectorAll('iframe'));
  for (let frame of iframes) {
    try {
      if (frame.contentWindow) {
        const source = findVideo(frame.contentWindow);
        if (source) return source;
      }
    } catch(e) {}
  }

  // Look in script tags (Regex for .mp4, .m3u8, or 'file:' configs)
  const scripts = Array.from(w.document.querySelectorAll('script'));
  for (let script of scripts) {
    if (script.src) continue;
    const content = script.textContent || '';
    // Look for direct URLs
    const match = content.match(/["'](https?:\/\/[^"']+\.(?:mp4|m3u8)[^"']*)["']/i);
    if (match && match[1]) return JSON.stringify([match[1], w.location.href]);
    
    // Look for player config objects (e.g., file: "https://...")
    const fileMatch = content.match(/file\s*:\s*["'](https?:\/\/[^"']+)["']/i);
    if (fileMatch && fileMatch[1]) return JSON.stringify([fileMatch[1], w.location.href]);
  }

  // Look in the global window object for any string that looks like a video URL
  const windowKeys = Object.keys(w);
  for (let key of windowKeys) {
    try {
      const val = w[key];
      if (typeof val === 'string' && /^https?:\/\/.*\.(mp4|m3u8)/i.test(val)) return JSON.stringify([val, w.location.href]);
    } catch(e) {}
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

@Composable
internal expect fun WebsitePlayerView(page: String, request: Int, modifier: Modifier, onResult: (Int, String) -> Unit)
