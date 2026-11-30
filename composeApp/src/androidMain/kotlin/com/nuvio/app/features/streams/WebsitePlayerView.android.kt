package com.nuvio.app.features.streams

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.json.*

@Composable
internal actual fun WebsitePlayerView(page: String, request: Int, modifier: Modifier, onResult: (Int, String) -> Unit) {
    var view by remember { mutableStateOf<WebView?>(null) }
    AndroidView(modifier = modifier, factory = { context ->
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = WebViewClient()
            loadUrl(page)
            view = this
        }
    }, onRelease = { it.stopLoading(); it.destroy() }, update = {})
    LaunchedEffect(request, view) {
        if (request > 0) view?.evaluateJavascript(currentWebsiteVideo) { raw ->
            onResult(request, runCatching { Json.parseToJsonElement(raw).jsonPrimitive.contentOrNull }.getOrNull().orEmpty())
        }
    }
}
