package com.nuvio.app.features.streams

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
            webViewClient = if (usesSharedFolderAdFilter(page)) {
                object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val host = request.url.host.orEmpty().lowercase()
                        if (host == sharedFolderAdDomain || host.endsWith(".$sharedFolderAdDomain")) {
                            return WebResourceResponse("text/plain", "UTF-8", ByteArray(0).inputStream())
                        }
                        return super.shouldInterceptRequest(view, request)
                    }
                }
            } else WebViewClient()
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
