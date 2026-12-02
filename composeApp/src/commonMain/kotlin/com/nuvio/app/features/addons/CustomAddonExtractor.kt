package com.nuvio.app.features.addons

import com.fleeksoft.ksoup.Ksoup
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Best-effort extractor that turns a user-supplied page URL into a
 * single-item installable addon if the page exposes a directly playable
 * video file.
 *
 * Scope is intentionally "Level 1": direct media URLs, <video> tags,
 * og:video meta tags, JSON-LD VideoObject, and inline player configs.
 * DRM/JS-API-only sources are out of scope and will return null.
 */
internal object CustomAddonExtractor {

    private const val timeoutMs = 10_000L

    /**
     * Returns the extracted manifest JSON string if the page exposes at least
     * one playable media URL; otherwise null.
     *
     * The returned manifest embeds the resolved media URLs and poster under
     * `_mediaUrls`, `_pageUrl` and `_poster` fields, which
     * CustomAddonManifest.response(...) serves back to the addon engine.
     */
    suspend fun extract(
        id: String,
        pageUrl: String,
    ): String? {
        // 1. Handle Known Cloud Providers (Direct Link Conversion)
        val directCloudLink = convertCloudLinkToDirect(pageUrl)
        if (directCloudLink != null) {
            return buildManifest(id, "Cloud Video", null, pageUrl, listOf(directCloudLink))
        }

        // 2. Fallback to HTML Scraping for normal websites
        val html = try {
            withTimeoutOrNull(timeoutMs) {
                fetchAddonHttpText(pageUrl, forceRefresh = false)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (e: Exception) {
            println("CustomAddonExtractor: fetch failed - ${e.message}")
            return null
        } ?: run {
            println("CustomAddonExtractor: fetch timed out")
            return null
        }

        var media = try {
            WebsiteCatalogAddons.directWebsiteMedia(html, pageUrl)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }

        // Directory Indexing Fallback: If no videos found in standard tags, look for a list of links to video files
        if (media.isEmpty()) {
            val document = Ksoup.parse(html, pageUrl)
            media = document.select("a[href$=.mp4], a[href$=.m3u8], a[href$=.webm], a[href$=.mkv]")
                .mapNotNull { it.absUrl("href") }
                .distinct()
        }
        if (media.isEmpty()) return null

        val document = Ksoup.parse(html, pageUrl)
        val title = sequenceOf(
            document.selectFirst("meta[property=og:title]")?.attr("content"),
            document.selectFirst("meta[name=twitter:title]")?.attr("content"),
            document.title(),
            pageUrl.substringAfterLast('/').substringBefore('?'),
        )
            .map { it?.trim().orEmpty() }
            .firstOrNull { it.isNotEmpty() }
            ?: "Custom video"

        val poster = sequenceOf(
            document.selectFirst("meta[property=og:image]")?.attr("content"),
            document.selectFirst("meta[property=og:image:secure_url]")?.attr("content"),
            document.selectFirst("meta[name=twitter:image]")?.attr("content"),
        )
            .map { it?.trim().orEmpty() }
            .firstOrNull { it.startsWith("https://") }

        return buildManifest(id, title, poster, pageUrl, media)
    }

    private fun convertCloudLinkToDirect(url: String): String? {
        return try {
            when {
                // Google Drive
                url.contains("drive.google.com/file/d/") -> {
                    val id = url.substringAfter("/file/d/").substringBefore("/")
                    if (id.isNotBlank()) "https://drive.google.com/uc?export=download&id=$id" else null
                }
                url.contains("drive.google.com/open?id=") -> {
                    val id = url.substringAfter("id=").substringBefore("&")
                    if (id.isNotBlank()) "https://drive.google.com/uc?export=download&id=$id" else null
                }
                // Dropbox
                url.contains("dropbox.com/") -> {
                    url.replace("?dl=0", "?raw=1").replace("&dl=0", "&raw=1")
                }
                // OneDrive
                url.contains("1drv.ms/") || url.contains("onedrive.live.com/") -> {
                    if (url.contains("?")) "$url&download=1" else "$url?download=1"
                }
                // MediaFire
                url.contains("mediafire.com/file/") -> {
                    url.replace("mediafire.com/file/", "mediafire.com/download/")
                }
                // pCloud
                url.contains("pcloud.link/") || url.contains("u.pcloud.link/publink/show?code=") -> {
                    if (url.contains("?")) "$url&dl=1" else "$url?dl=1"
                }
                // Box
                url.contains("app.box.com/s/") -> {
                    url.replace("app.box.com/s/", "app.box.com/shared/static/")
                }
                // WebDAV / Nextcloud / OwnCloud / Synology
                url.contains("/remote.php/dav/files/") || url.contains("/webdav/") -> {
                    url
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildManifest(
        id: String,
        title: String,
        poster: String?,
        pageUrl: String,
        media: List<String>,
    ): String {
        val itemId = "customvideo:$id"
        val addonId = "app.nuvio.custom.$id"
        return buildJsonObject {
            put("id", addonId)
            put("name", title.take(80))
            put("version", "1.0.0")
            put(
                "description",
                "User-provided video extracted from " +
                    (runCatching { Url(pageUrl).host }.getOrNull() ?: pageUrl),
            )
            put("types", buildJsonArray { add(JsonPrimitive("movie")) })
            put("idPrefixes", buildJsonArray { add(JsonPrimitive(itemId)) })
            put("resources", buildJsonArray {
                listOf("catalog", "meta", "stream").forEach { add(JsonPrimitive(it)) }
            })
            put("catalogs", buildJsonArray {
                addJsonObject {
                    put("id", "videos")
                    put("type", "movie")
                    put("name", title.take(80))
                    put("extra", buildJsonArray {
                        addJsonObject { put("name", "search") }
                        addJsonObject { put("name", "skip") }
                    })
                }
            })
            put("_mediaUrls", buildJsonArray { media.forEach { add(JsonPrimitive(it)) } })
            put("_pageUrl", pageUrl)
            put("_poster", poster ?: "")
        }.toString()
    }
}
