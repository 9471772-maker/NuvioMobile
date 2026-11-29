package com.nuvio.app.features.downloads

import io.ktor.utils.io.errors.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun writeHlsOfflinePackage(
    sourceUrl: String,
    readPlaylist: suspend (String) -> HlsPlaylistParser.Playlist,
    fetchFile: suspend (String, String) -> Long,
    writePlaylist: (String, String) -> Unit,
) {
    fun validateMediaPlaylist(playlist: HlsPlaylistParser.Playlist) {
        if (!playlist.isVod) throw IOException("Live HLS playlists cannot be downloaded")
        if (playlist.hasByteRanges) {
            throw IOException("HLS byte-range playlists are not supported yet")
        }
        if (playlist.lines.any { it.startsWith("#EXT-X-SESSION-KEY:") }) {
            throw IOException("HLS session encryption keys are not supported")
        }
        if (playlist.encryptionMethods.any {
            !it.equals("AES-128", true) && !it.equals("NONE", true)
        }) {
            throw IOException("Unsupported HLS encryption method")
        }
        if (playlist.encryptionKeyFormats.any { !it.equals("identity", true) }) {
            throw IOException("DRM-protected HLS content is not supported")
        }
        if (playlist.encryptionMethods.any { it.equals("AES-128", true) } &&
            playlist.resources.none { it.type == HlsPlaylistParser.ResourceType.KEY }
        ) {
            throw IOException("AES-128 HLS playlist is missing its key URI")
        }
        if (playlist.resources.any {
            it.type == HlsPlaylistParser.ResourceType.PLAYLIST
        }) {
            throw IOException("Nested HLS playlists are not supported")
        }
        if (playlist.resources.any {
            it.type == HlsPlaylistParser.ResourceType.SUBTITLE
        }) {
            throw IOException("External HLS subtitle playlists are not supported")
        }
    }

    fun safeExtension(url: String, fallback: String): String {
        val extension = url.substringBefore('#')
            .substringBefore('?')
            .substringAfterLast('.', "")
        return if (extension.matches(Regex("[A-Za-z0-9]{1,8}"))) {
            ".$extension"
        } else {
            fallback
        }
    }

    suspend fun downloadMediaPlaylist(
        playlist: HlsPlaylistParser.Playlist,
        relativeDirectory: String,
    ) {
        validateMediaPlaylist(playlist)

        val conflictingResource = playlist.resources
            .groupBy { it.url }
            .values
            .firstOrNull { resources ->
                resources.map { it.type }.distinct().size > 1
            }
        if (conflictingResource != null) {
            throw IOException("An HLS resource URL is used for conflicting resource types")
        }

        val localUris = linkedMapOf<String, String>()
        var segmentIndex = 0
        var mapIndex = 0
        var keyIndex = 0

        playlist.resources.distinctBy { it.url }.forEach { resource ->
            currentCoroutineContext().ensureActive()

            val relativePath = when (resource.type) {
                HlsPlaylistParser.ResourceType.SEGMENT ->
                    "$relativeDirectory/segments/segment_${segmentIndex++}${safeExtension(resource.url, ".bin")}"
                HlsPlaylistParser.ResourceType.MAP ->
                    "$relativeDirectory/maps/map_${mapIndex++}${safeExtension(resource.url, ".bin")}"
                HlsPlaylistParser.ResourceType.KEY ->
                    "$relativeDirectory/keys/key_${keyIndex++}.key"
                else -> throw IOException("Unsupported HLS resource in media playlist")
            }.removePrefix("/")

            val size = fetchFile(resource.url, relativePath)
            if (resource.type == HlsPlaylistParser.ResourceType.KEY && size != 16L
            ) {
                throw IOException("Invalid AES-128 HLS key: expected 16 bytes")
            }

            val localReference = if (relativeDirectory.isEmpty()) {
                relativePath
            } else {
                relativePath.removePrefix("$relativeDirectory/")
            }
            localUris[resource.url] = localReference
        }

        val playlistPath = if (relativeDirectory.isEmpty()) {
            "index.m3u8"
        } else {
            "$relativeDirectory/index.m3u8"
        }

        writePlaylist(playlistPath, playlist.rewriteUris(localUris))
    }

    val sourcePlaylist = readPlaylist(sourceUrl)
    if (sourcePlaylist.lines.any { it.startsWith("#EXT-X-SESSION-KEY:") }) {
        throw IOException("HLS session encryption keys are not supported")
    }
    if (sourcePlaylist.encryptionMethods.any {
        !it.equals("AES-128", true) && !it.equals("NONE", true)
    }) {
        throw IOException("Unsupported HLS encryption method")
    }
    if (sourcePlaylist.encryptionKeyFormats.any { !it.equals("identity", true) }) {
        throw IOException("DRM-protected HLS content is not supported")
    }
    if (sourcePlaylist.encryptionMethods.any { it.equals("AES-128", true) } &&
        sourcePlaylist.resources.none { it.type == HlsPlaylistParser.ResourceType.KEY }
    ) {
        throw IOException("AES-128 HLS playlist is missing its key URI")
    }


    if (!sourcePlaylist.isMaster) {
        downloadMediaPlaylist(sourcePlaylist, "")
    } else {
        val variant = sourcePlaylist.highestBandwidthVariant()
            ?: throw IOException("HLS master playlist has no playable variants")

        val audioRendition = variant.audioGroup?.let { group ->
            sourcePlaylist.renditions
                .filter {
                    it.type.equals("AUDIO", true) &&
                        it.groupId == group &&
                        it.url != null
                }
                .sortedWith(
                    compareByDescending<HlsPlaylistParser.Rendition> { it.isDefault }
                        .thenByDescending { it.isAutoselect }
                )
                .firstOrNull()
        }

        val videoPlaylist = readPlaylist(variant.url)
        downloadMediaPlaylist(videoPlaylist, "video")

        if (audioRendition != null) {
            val audioPlaylist = readPlaylist(audioRendition.url!!)
            downloadMediaPlaylist(audioPlaylist, "audio")
        }

        val masterLines = mutableListOf("#EXTM3U", "#EXT-X-VERSION:6")

        if (audioRendition != null) {
            val name = (audioRendition.name ?: "Audio")
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
            masterLines +=
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"$name\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio/index.m3u8\""
        }

        val attributes = mutableListOf(
            "BANDWIDTH=${variant.bandwidth.coerceAtLeast(1L)}"
        )
        variant.averageBandwidth?.let {
            attributes += "AVERAGE-BANDWIDTH=$it"
        }
        variant.resolution?.let {
            attributes += "RESOLUTION=$it"
        }
        variant.codecs?.let {
            attributes += "CODECS=\"${it.replace("\"", "")}\""
        }
        if (audioRendition != null) attributes += "AUDIO=\"audio\""

        masterLines += "#EXT-X-STREAM-INF:${attributes.joinToString(",")}"
        masterLines += "video/index.m3u8"
        writePlaylist("index.m3u8", masterLines.joinToString("\n", postfix = "\n"))
    }
}
