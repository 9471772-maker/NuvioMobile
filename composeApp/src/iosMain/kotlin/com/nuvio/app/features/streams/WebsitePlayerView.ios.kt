package com.nuvio.app.features.streams

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.*
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration

@OptIn(ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal actual fun WebsitePlayerView(page: String, request: Int, modifier: Modifier, onResult: (Int, String) -> Unit) {
    val view = remember(page) {
        WKWebView(frame = CGRectZero.readValue(), configuration = WKWebViewConfiguration().apply {
            allowsInlineMediaPlayback = true
        })
    }
    UIKitView(factory = { view }, modifier = modifier)
    DisposableEffect(view) {
        NSURL.URLWithString(page)?.let { view.loadRequest(NSURLRequest.requestWithURL(it)) }
        onDispose { view.stopLoading() }
    }
    LaunchedEffect(request) {
        if (request > 0) view.evaluateJavaScript(currentWebsiteVideo) { value, _ ->
            onResult(request, value as? String ?: "")
        }
    }
}
