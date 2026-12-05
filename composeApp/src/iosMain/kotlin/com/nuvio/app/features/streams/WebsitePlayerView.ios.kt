package com.nuvio.app.features.streams

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.*
import platform.WebKit.WKContentRuleListStore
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
        var disposed = false
        val address = NSURL.URLWithString(page)
        if (address != null) {
            val pageRequest = NSURLRequest.requestWithURL(address)
            val ruleStore = if (usesSharedFolderAdFilter(page)) WKContentRuleListStore.defaultStore() else null
            if (ruleStore != null) {
                val rules = """[{"trigger":{"url-filter":".*","if-domain":["*$sharedFolderAdDomain"]},"action":{"type":"block"}}]"""
                ruleStore.compileContentRuleListForIdentifier(
                    "NuvioSharedFolderAds",
                    encodedContentRuleList = rules,
                    completionHandler = { ruleList, _ ->
                        if (!disposed) {
                            ruleList?.let { view.configuration.userContentController.addContentRuleList(it) }
                            view.loadRequest(pageRequest)
                        }
                    },
                )
            } else {
                view.loadRequest(pageRequest)
            }
        }
        onDispose {
            disposed = true
            view.stopLoading()
        }
    }
    LaunchedEffect(request) {
        if (request > 0) view.evaluateJavaScript(currentWebsiteVideo) { value, _ ->
            onResult(request, value as? String ?: "")
        }
    }
}
