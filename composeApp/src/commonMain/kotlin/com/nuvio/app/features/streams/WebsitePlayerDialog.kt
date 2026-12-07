package com.nuvio.app.features.streams

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.features.addons.WebsiteCatalogAddons
import io.ktor.http.Url
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.*

internal fun usesSharedFolderAdFilter(page: String): Boolean =
    runCatching { Url(page).host.lowercase().removePrefix("www.") }.getOrNull() in
        setOf("jvplayer.org", "detik.watch")

internal const val sharedFolderAdDomain = "ragtagscanella.com"

internal const val currentWebsiteVideo = """
(function findVideo(w) {
  if (w.location.hostname === 'web.flix.quest') {
    if (!/^\/watch\/(?:movie\/\d+|tv\/\d+\/\d+\/\d+)\/?${"$"}/.test(w.location.pathname)) return '';
    const video = Array.from(w.document.querySelectorAll('video')).find(v => {
      if (v.paused || v.ended || v.readyState < 2 || v.mediaKeys || v.webkitKeys ||
          v.crossOrigin === 'use-credentials' || !/^https:\/\//i.test(v.currentSrc)) return false;
      const mediaUrl = new URL(v.currentSrc);
      return !/(^|\.)flix\.quest${"$"}/i.test(mediaUrl.hostname) &&
          /\.(?:mp4|m4v|mov|m3u8|mpd|webm)${"$"}/i.test(mediaUrl.pathname);
    });
    return video ? JSON.stringify([video.currentSrc, w.location.href]) : '';
  }

  if (w.location.hostname === 'moviebox01.com' || w.location.hostname === 'www.moviebox01.com') {
    if (!/^\/movies\/[^/]+\/?$/i.test(w.location.pathname)) return '';
    const previews = '.pc-hero-bg-video, .pc-detail-trailer, .vast-pre-roll, .vast-pre-roll__video';
    const video = Array.from(w.document.querySelectorAll('video.art-video')).find(v =>
      !v.closest(previews) && !v.paused && !v.ended && v.readyState >= 2 &&
      Number.isFinite(v.duration) && v.duration > 0 && !v.mediaKeys && !v.webkitKeys &&
      /^https:\/\//i.test(v.currentSrc));
    return video ? JSON.stringify([video.currentSrc, w.location.href]) : '';
  }

  const ads = '.vast-pre-roll, .vast-pre-roll__video, .vjs-ad-playing, .jw-flag-ads, [data-ad], [data-trailer]';
  const active = Array.from(w.document.querySelectorAll('video')).find(v =>
    !v.closest(ads) && !v.paused && !v.ended && v.readyState >= 2 &&
    !v.mediaKeys && !v.webkitKeys && /^https:\/\//i.test(v.currentSrc));
  if (active) return JSON.stringify([active.currentSrc, w.location.href]);

  for (const frame of w.document.querySelectorAll('iframe')) {
    if (frame.closest(ads)) continue;
    try {
      if (frame.contentWindow) {
        const source = findVideo(frame.contentWindow);
        if (source) return source;
      }
    } catch (_) {}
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
    val flixQuest = WebsiteCatalogAddons.isFlixQuestPlayerPage(page)
    var request by remember(page) { mutableStateOf(0) }
    var pending by remember(page) { mutableStateOf<WebsiteVideoAction?>(null) }
    var message by remember(page) { mutableStateOf("") }
    var handedOff by remember(page) { mutableStateOf(false) }
    var autoHandoff by remember(page) { mutableStateOf(!flixQuest) }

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
                    if (!flixQuest) TextButton(onClick = {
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
                                message = if (flixQuest) {
                                    "This film uses the FlixQuest player. You can continue watching here."
                                } else {
                                    "Start the film on the page. Nuvio needs a direct video link to play or download it."
                                }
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
                    if (!flixQuest) ExtendedFloatingActionButton(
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
