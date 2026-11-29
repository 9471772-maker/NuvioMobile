package com.nuvio.app.features.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Downloads a self-contained HLS VOD package into [stagingDirectory]. */
internal suspend fun transferAndroidHlsDownload(
    item: DownloadItem,
    stagingDirectory: File,
    client: OkHttpClient = downloadHttpClient,
    onProgress: (downloadedBytes: Long) -> Unit,
): File = coroutineScope {
    val activeCall = AtomicReference<Call?>(null)
    val downloadedBytes = AtomicLong(0L)

    val transfer = async(Dispatchers.IO) {
        try {
            val sourceOrigin = Request.Builder().url(item.sourceUrl).build().url
            val hlsClient = client.newBuilder()
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val target = request.url
                    val safeRequest = if (
                        target.scheme == sourceOrigin.scheme &&
                        target.host == sourceOrigin.host &&
                        target.port == sourceOrigin.port
                    ) {
                        request
                    } else {
                        request.newBuilder().apply {
                            item.sourceHeaders.keys.forEach { removeHeader(it) }
                        }.build()
                    }
                    chain.proceed(safeRequest)
                }
                .build()

            require(item.fileName.isNotBlank() && File(item.fileName).name == item.fileName) {
                "Invalid HLS download filename"
            }

            if (stagingDirectory.exists() && !stagingDirectory.deleteRecursively()) {
                throw IOException("Could not clear the partial HLS download")
            }
            if (!stagingDirectory.mkdirs() && !stagingDirectory.isDirectory) {
                throw IOException("Could not create HLS download directory")
            }

            fun report(bytes: Long) {
                onProgress(downloadedBytes.addAndGet(bytes))
            }

            fun request(url: String): Request = Request.Builder().url(url).apply {
                item.sourceHeaders.forEach { (key, value) ->
                    if (!key.equals("Range", true) &&
                        !key.equals("If-Range", true) &&
                        !key.equals("Accept-Encoding", true)
                    ) {
                        header(key, value)
                    }
                }
                header("Accept-Encoding", "identity")
            }.build()

            suspend fun fetchBytes(url: String): Pair<ByteArray, String> {
                currentCoroutineContext().ensureActive()
                val call = hlsClient.newCall(request(url))
                activeCall.set(call)

                return call.execute().use { response ->
                    if (!response.isSuccessful) throw DownloadHttpException(response.code)
                    if (isDownloadErrorDocument(response.header("Content-Type"))) {
                        throw IOException("Server returned a document instead of media")
                    }
                    val body = response.body ?: throw IOException("Empty HLS response")
                    body.bytes().also {
                        report(it.size.toLong())
                        activeCall.compareAndSet(call, null)
                    } to response.request.url.toString()
                }
            }

            suspend fun fetchFile(url: String, target: File) {
                currentCoroutineContext().ensureActive()
                target.parentFile?.let {
                    if (!it.isDirectory && !it.mkdirs()) {
                        throw IOException("Could not create HLS resource directory")
                    }
                }

                val call = hlsClient.newCall(request(url))
                activeCall.set(call)

                call.execute().use { response ->
                    if (!response.isSuccessful) throw DownloadHttpException(response.code)
                    if (isDownloadErrorDocument(response.header("Content-Type"))) {
                        throw IOException("Server returned a document instead of media")
                    }
                    val body = response.body ?: throw IOException("Empty HLS response")

                    body.byteStream().use { input ->
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                report(count.toLong())
                            }
                        }
                    }
                    activeCall.compareAndSet(call, null)
                }
            }

            suspend fun readPlaylist(url: String): HlsPlaylistParser.Playlist {
                val (bytes, finalUrl) = fetchBytes(url)
                return HlsPlaylistParser.parse(bytes.toString(Charsets.UTF_8), finalUrl)
            }

            writeHlsOfflinePackage(item.sourceUrl, ::readPlaylist, { url, path ->
                val target = File(stagingDirectory, path)
                fetchFile(url, target)
                target.length()
            }) { path, content ->
                val output = File(stagingDirectory, path)
                check(output.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                output.writeText(content, Charsets.UTF_8)
            }
            val indexFile = File(stagingDirectory, "index.m3u8")
            if (!indexFile.isFile) {
                throw IOException("HLS download did not produce an index playlist")
            }
            stagingDirectory
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            throw error
        }
    }

    try {
        transfer.await()
    } finally {
        activeCall.getAndSet(null)?.cancel()
    }
}
