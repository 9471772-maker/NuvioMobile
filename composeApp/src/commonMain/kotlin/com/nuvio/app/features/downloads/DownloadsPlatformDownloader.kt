package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pStreamingEngine

internal suspend fun <T> withDownloadSource(
    item: DownloadItem,
    transfer: suspend (DownloadItem) -> T,
): T {
    val torrent = item.torrent ?: return transfer(item)
    return P2pStreamingEngine.withDownloadStream(torrent) { route ->
        check(route.fileSize > 0) { "Torrent file is empty" }
        transfer(item.copy(sourceUrl = route.url, expectedVideoSize = route.fileSize))
    }
}

internal data class DownloadPlatformRequest(
    val item: DownloadItem,
) {
    val sourceUrl: String get() = item.sourceUrl
    val sourceHeaders: Map<String, String> get() = item.sourceHeaders
    val destinationFileName: String get() = item.fileName
}

internal interface DownloadsTaskHandle {
    fun cancel()
}

internal expect object DownloadsPlatformDownloader {
    fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle

    fun restoreItem(item: DownloadItem): DownloadItem

    fun removeFile(localFileUri: String?): Boolean

    fun removePartialFile(destinationFileName: String): Boolean

    fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String?

    fun openDownloadsDirectory(): Boolean
}

internal fun isDownloadErrorDocument(contentType: String?): Boolean {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
    return type in setOf("text/html", "application/xhtml+xml", "application/json", "application/xml", "text/xml") ||
        type.endsWith("+json") || type.endsWith("+xml")
}
