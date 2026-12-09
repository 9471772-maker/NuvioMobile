package com.nuvio.app.features.addons

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import io.ktor.http.decodeURLPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val websiteSearchWords = Regex("[\\p{L}\\p{M}\\p{N}]+")

internal fun matchesWebsiteSearch(query: String, vararg fields: String): Boolean {
    val searchableText = fields.joinToString(" ")
    return websiteSearchWords.findAll(query).all { searchableText.contains(it.value, ignoreCase = true) }
}

internal object WebsiteCatalogAddons {
    private data class Source(
        val key: String,
        val name: String,
        val url: String,
        val itemPath: Regex,
        val selector: String,
        val adult: Boolean = true,
    ) {
        val base = url.trimEnd('/') + "/"
        val host = Url(url).host
        val path = Url(base).encodedPath
        val origin = "https://$host"
        val prefix = "$key:"
        val catalogId = if (key == "krx18") "philippines-18" else "website"
        val isSharedFolderSource = key == "jvplayer" || key == "detik"
        val isJvVideo = isSharedFolderSource && itemPath.matches(path.trimEnd('/'))
        val addonId = when {
            key == "krx18" -> "app.nuvio.website.krx18.philippines"
            isJvVideo -> "app.nuvio.website.$key.video.${path.trimEnd('/').substringAfterLast('/')}"
            isSharedFolderSource && path.startsWith("/f/") ->
                "app.nuvio.website.$key.${path.trimEnd('/').substringAfterLast('/')}"
            else -> "app.nuvio.website.$key"
        }

        fun itemId(path: String): String =
            prefix + if (key == "krx18") path.removePrefix("/movies/") else path

        fun itemUrl(id: String): String? {
            if (!id.startsWith(prefix)) return null
            val suffix = id.removePrefix(prefix)
            val path = if (key == "krx18") "/movies/$suffix" else suffix
            if (!itemPath.matches(path)) return null
            return origin + path + if (key in setOf("moviebox", "flixquest", "badnews", "xvideos", "redtube", "jvplayer", "detik")) "" else "/"
        }
    }

    private val sources = listOf(
        Source("krx18", "Philippines Films (18+)", "https://krx18.com/tag/philippines-movie-18/",
            Regex("/movies/[a-zA-Z0-9_-]+"), "h2 a[href], h3 a[href], h4 a[href]"),
        Source("pinayjuicy", "PinayJuicy · Pinoy Movies (18+)", "https://pinayjuicy.com/categories/pinoy-movies-18/page/5/",
            Regex("/[a-zA-Z0-9_-]+"), "a[href]:has(img), h2 a[href], h3 a[href]"),
        Source("erome", "EroMe Explore (18+)", "https://www.erome.com/explore",
            Regex("/a/[a-zA-Z0-9]+"), "a[href]"),
        Source("koreanpornmovie", "Korean Films (18+)", "https://koreanpornmovie.com/",
            Regex("/[a-zA-Z0-9_-]+"), "a[href]:has(img), h2 a[href], h3 a[href]"),
        Source("eporner", "Eporner Videos (18+)", "https://www.eporner.com/",
            Regex("/(?:hd-porn/[a-zA-Z0-9]+(?:/[a-zA-Z0-9_%.-]+)?|video-[a-zA-Z0-9]+(?:/[a-zA-Z0-9_%.-]+)?)"), "a[href]"),
        Source("eroticmv", "EroticMV · Philippines", "https://eroticmv.com/category/country/philippines/",
            Regex("/(?:movies?/|videos?/)?[a-zA-Z0-9_-]+"), "article a[href], h2 a[href], h3 a[href], a[href]:has(img)"),
        Source("jennymovies", "JennyMovies · Thai", "https://www.jennymovies.com/thai/",
            Regex("/(?:thai/)?(?:movies?/|videos?/)?[a-zA-Z0-9_%.-]+"), "article a[href], h2 a[href], h3 a[href], a[href]:has(img)"),
        Source("xhamster", "Xhamster · Search", "https://xhamster.com/search/new",
            Regex("/videos/[a-zA-Z0-9_-]+"), "a[href*='/videos/']"),
        Source("xvideos", "XVideos", "https://www.xvideos.com/",
            Regex("/video(?:[.a-zA-Z0-9_-]+|/[a-zA-Z0-9_-]+)(?:/[a-zA-Z0-9_%.-]+)?"), "a[href*='/video']"),
        Source("youporn", "YouPorn", "https://www.youporn.com/",
            Regex("/watch/[0-9]+(?:/[a-zA-Z0-9_%.-]+)?"), "a[href*='/watch/']"),
        Source("redtube", "RedTube", "https://www.redtube.com/",
            Regex("/[0-9]+"), "a[href]"),
        Source("badnews", "Bad.news", "https://bad.news/",
            Regex("/t/[0-9]+"), "a[href*='/t/']"),
        Source("moviebox", "MovieBox Films", "https://moviebox01.com/",
            Regex("/detail/[a-zA-Z0-9_-]+"), "article:has(a[href*=SUBJECTS_MOVIE]) a.movie-card", adult = false),
        Source("flixquest", "FlixQuest", "https://web.flix.quest/",
            Regex("/movie/[0-9]+"), "a.tile[href]", adult = false),
        Source("mlwbd", "MLWBD", "https://fojik.site/",
            Regex("/movie/[a-zA-Z0-9_%.-]+"), "a[href*='/movie/']", adult = false),
        Source("jvplayer", "JVPlayer Cloud", "https://jvplayer.org/",
            Regex("/d/[a-zA-Z0-9]+"), "div.file-grid article.drive-file-card"),
        Source("detik", "Detik Watch", "https://detik.watch/",
            Regex("/d/[a-zA-Z0-9]+"), "div.file-grid article.drive-file-card"),
    )
    private const val emptyCatalog = """{"metas":[]}"""
    private val itemResource = Regex("(meta|stream)/movie/([^/]+)\\.json")
    private val durationPrefix = Regex("^\\d{1,2}:\\d{2}(?::\\d{2})?\\s+")
    private val playerMediaField = Regex("""(?:["'](?:file|src|playUrl|streamUrl|hlsUrl|videoUrl)["']|\bfile)\s*:\s*["'](https://[^"'\s\\]+)["']""")
    private val xvideosPlayerSource = Regex("""\bhtml5player\.setVideo(?:HLS|Url(?:High|Low))\s*\(\s*["'](https://[^"'\s\\]+)["']""")
    private val counterOnly = Regex("[\\d\\s.,:%]+")

    private val jvSharePath = Regex("/(?:f|d)/[a-zA-Z0-9]+")

    private fun sourceForPage(url: Url): Source? {
        val source = sources.firstOrNull { sameWebsiteHost(url.host, it.host) } ?: return null
        if (!source.isSharedFolderSource) return source
        val sharePath = "/" + url.encodedPath.removePrefix("/").split('/').take(2).joinToString("/")
        return if (jvSharePath.matches(sharePath)) source.copy(url = source.origin + sharePath) else source
    }

    fun manifestForSource(url: String): String? {
        val parsed = runCatching { Url(url) }.getOrNull() ?: return null
        val path = parsed.encodedPath.trimEnd('/')
        // The MLWBD landing page links to the actual catalog on Fojik.
        val source = if (path.isEmpty() && sameWebsiteHost(parsed.host, "mlwbd.is")) {
            sources.first { it.key == "mlwbd" }
        } else {
            sourceForPage(parsed) ?: return null
        }
        val sourcePath = source.path.trimEnd('/')
        return if (path == sourcePath ||
            (source.isSharedFolderSource && path == "$sourcePath/manifest.json") ||
            (source.key == "xhamster" && path.isEmpty()) ||
            (source.key == "flixquest" && path == "/movies")
        ) {
            "${source.base}manifest.json"
        } else null
    }

    /**
     * Detects a deep link (e.g. /movies/some-film) into a known source and
     * returns that source's manifest URL. Per detection policy (a), any
     * recognised deep link installs the whole source catalog.
     */
    fun manifestForDeepLink(host: String, encodedPath: String): String? {
        val source = sources.firstOrNull { sameWebsiteHost(host, it.host) }
            ?: return null
        val path = encodedPath.trimEnd('/')
        if (path.isEmpty()) return null
        if (path == source.path.trimEnd('/')) return null
        
        // Be more forgiving: if it matches the item pattern, OR if it's a category/tag page on the same host,
        // we should still install the source catalog.
        val isCategoryPage = path.contains("/tag/") || path.contains("/category/") || path.contains("/categories/")
        if (!source.itemPath.containsMatchIn(path) && !isCategoryPage) return null
        
        return "${source.base}manifest.json"
    }

    suspend fun response(url: String, forceRefresh: Boolean): String? {
        val parsed = runCatching { Url(url) }.getOrNull() ?: return null
        val source = sourceForPage(parsed) ?: return null
        val resource = when {
            parsed.encodedPath.startsWith(source.path) -> parsed.encodedPath.removePrefix(source.path)
            source.key == "xhamster" -> parsed.encodedPath.removePrefix("/")
            else -> return null
        }
        val searchPrefix = "catalog/movie/${source.catalogId}/search="
        if (resource.startsWith(searchPrefix) && resource.endsWith(".json")) {
            val query = resource.removePrefix(searchPrefix).removeSuffix(".json").decodeURLPart().trim()
            if (query.isEmpty()) return emptyCatalog
            if (source.key == "eporner") {
                epornerCatalog(source, forceRefresh, query)?.takeUnless { it == emptyCatalog }?.let { return it }
            }
            val searchPage = when (source.key) {
                "badnews" -> "${source.origin}/search/q-${query.encodeURLParameter()}"
                "xhamster" -> "${source.origin}/search/${query.encodeURLParameter()}"
                "xvideos" -> "${source.origin}/?k=${query.encodeURLParameter()}"
                "youporn" -> "${source.origin}/search/?query=${query.encodeURLParameter()}"
                "redtube" -> "${source.origin}/?search=${query.encodeURLParameter()}"
                "eroticmv", "jennymovies", "mlwbd" -> "${source.origin}/?s=${query.encodeURLParameter()}"
                else -> null
            }
            if (searchPage != null) {
                val results = try {
                    catalog(source, fetchWebsiteCatalogHtml(source, searchPage, forceRefresh), query, searchPage, forceRefresh)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    emptyCatalog
                }
                if (results != emptyCatalog) return results
            }
            return catalog(source, fetchWebsiteCatalogHtml(source, source.url, forceRefresh), query, forceRefresh = forceRefresh)
        }
        return when (resource) {
            "manifest.json" -> manifest(source)
            "catalog/movie/${source.catalogId}.json" ->
                if (source.key == "eporner") {
                    epornerCatalog(source, forceRefresh)
                        ?: catalog(source, fetchWebsiteCatalogHtml(source, source.url, forceRefresh), forceRefresh = forceRefresh)
                } else {
                    catalog(source, fetchWebsiteCatalogHtml(source, source.url, forceRefresh), forceRefresh = forceRefresh)
                }
            else -> {
                val (kind, encodedId) = itemResource.matchEntire(resource)?.destructured ?: return null
                val id = encodedId.decodeURLPart()
                val itemUrl = source.itemUrl(id) ?: return null
                if (kind == "meta") {
                    val document = Ksoup.parse(fetchAddonHttpText(itemUrl, forceRefresh), itemUrl)
                    val title = document.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
                        ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.takeIf { it.isNotBlank() }
                        ?: document.title().takeIf { it.isNotBlank() }
                        ?: error("The website did not return a recognizable film page.")
                    buildJsonObject {
                        put("meta", buildJsonObject {
                            put("id", id)
                            put("type", "movie")
                            put("name", title)
                            val poster = when (source.key) {
                                "moviebox" -> {
                                    val payload = document.selectFirst("script#__NUXT_DATA__")?.data().orEmpty()
                                    movieBoxPosters(payload)[Url(itemUrl).encodedPath.trimEnd('/')]
                                        ?: detailPoster(document)
                                }
                                else -> detailPoster(document)
                            }
                            poster?.let { put("poster", it) }
                        })
                    }.toString()
                } else {
                    websiteStreams(itemUrl, resolveMedia = source.key != "flixquest")
                }
            }
        }
    }

    internal const val sitePlayerName = "Play website video inside Nuvio"

    private val flixQuestPlayerPath = Regex("/(?:watch/movie/[0-9]+|watch/tv/[0-9]+/[0-9]+/[0-9]+|tv/[0-9]+)")

    internal fun isStripchatLivePage(url: String): Boolean =
        url == "https://stripchat.com/girls/bangladeshi"

    internal fun supportsSitePlayer(url: String): Boolean =
        isStripchatLivePage(url) || isFlixQuestPlayerPage(url) || sources.any { it.key in setOf("moviebox", "pinayjuicy", "jennymovies", "eroticmv", "xvideos", "youporn", "redtube", "jvplayer", "detik") &&
            url.startsWith(it.origin + "/") && it.itemPath.matches(Url(url).encodedPath.trimEnd('/')) }

    internal fun isFlixQuestPlayerPage(url: String): Boolean {
        if (!url.startsWith("https://web.flix.quest/")) return false
        return runCatching { flixQuestPlayerPath.matches(Url(url).encodedPath.trimEnd('/')) }.getOrDefault(false)
    }

    // A remote catalog may label the same FlixQuest title "Open on website".
    // Promote only known title/player routes, not arbitrary addon webpages.
    internal fun flixQuestCatalogPlayerPage(url: String): String? {
        if (isFlixQuestPlayerPage(url)) return url
        val origin = "https://web.flix.quest"
        if (!url.startsWith("$origin/")) return null
        val path = runCatching { Url(url).encodedPath.trimEnd('/') }.getOrNull() ?: return null
        if (!Regex("/movie/[0-9]+").matches(path)) return null
        return "$origin/watch" + url.removePrefix(origin)
    }

    internal fun websiteNeedsReferer(page: String, media: String): Boolean =
        !(Url(page).host == "bad.news" && Url(media).host == "video.twimg.com")

    private suspend fun websiteStreams(itemUrl: String, resolveMedia: Boolean): String {
        val media = linkedMapOf<String, String>()
        val playerPage = if (itemUrl.startsWith("https://web.flix.quest/movie/")) {
            itemUrl.replaceFirst("/movie/", "/watch/movie/")
        } else {
            itemUrl
        }
        val html = if (resolveMedia) fetchPlayerPage(itemUrl) else null
        if (html != null) {
            if (Url(itemUrl).host == "www.eporner.com") {
                epornerPlayerSources(html, itemUrl).forEach { media[it] = itemUrl }
            }
            if (media.isEmpty()) playableWebsiteMedia(html, itemUrl).forEach { media[it] = itemUrl }
            if (media.isEmpty()) {
                val frameUrls = Ksoup.parse(html, itemUrl).select("iframe[src], iframe[data-src]")
                    .map { it.absUrl("data-src").ifBlank { it.absUrl("src") } }
                    .filter { frame ->
                        val url = runCatching { Url(frame) }.getOrNull()
                        frame.startsWith("https://") && url?.host == Url(itemUrl).host && frame != itemUrl
                    }.distinct().take(3)
                for (frame in frameUrls) {
                    val page = fetchPlayerPage(frame, itemUrl) ?: continue
                    playableWebsiteMedia(page, frame).forEach { media[it] = frame }
                    if (media.isNotEmpty()) break
                }
            }
        }
        return buildJsonObject {
            put("streams", buildJsonArray {
                for ((url, page) in media) {
                    addJsonObject {
                        put("name", "Play in Nuvio")
                        put("url", url)
                        if (websiteNeedsReferer(page, url)) put("behaviorHints", buildJsonObject {
                            put("proxyHeaders", buildJsonObject {
                                put("request", buildJsonObject { put("Referer", page) })
                            })
                        })
                    }
                }
                if (supportsSitePlayer(playerPage)) addJsonObject {
                    put("name", sitePlayerName)
                    put("externalUrl", playerPage)
                }
                addJsonObject {
                    put("name", "Open on website")
                    put("externalUrl", itemUrl)
                }
            })
        }.toString()
    }

    private suspend fun epornerPlayerSources(html: String, page: String): List<String> {
        val id = Regex("/(?:video-|hd-porn/)([A-Za-z0-9]+)").find(Url(page).encodedPath)
            ?.groupValues?.get(1) ?: return emptyList()
        val token = Regex("""\bhash\s*[:=]\s*["']([0-9a-fA-F]{32})["']""").find(html)
            ?.groupValues?.get(1) ?: return emptyList()
        val key = token.chunked(8).joinToString("") { it.toLong(16).toString(36) }
        val endpoint = "https://www.eporner.com/xhr/video/$id?hash=$key&device=generic&domain=www.eporner.com&fallback=false"
        val payload = fetchPlayerPage(endpoint, page) ?: return emptyList()
        val data = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        val formats = data?.get("sources") as? JsonObject ?: return emptyList()
        return formats.entries.sortedBy { it.key != "mp4" }.flatMap { (_, group) ->
            (group as? JsonObject)?.entries.orEmpty().sortedBy {
                val height = it.key.takeWhile(Char::isDigit).toIntOrNull() ?: 720
                kotlin.math.abs(height - 720)
            }.mapNotNull { (_, format) ->
                (format as? JsonObject)?.text("src")?.takeIf { it.startsWith("https://") }
            }
        }.distinct()
    }

    private suspend fun playableWebsiteMedia(html: String, page: String): List<String> =
        directWebsiteMedia(html, page, includeMediaLinks = sourceForPage(Url(page))?.isSharedFolderSource == true)
            .filter { candidate ->
                if (Url(candidate).host != "gvideo.eporner.com") return@filter true
                try {
                    val response = httpRequestRaw("HEAD", candidate, mapOf("Referer" to page), "")
                    val type = response.headers.entries.firstOrNull {
                        it.key.equals("Content-Type", ignoreCase = true)
                    }?.value.orEmpty()
                    response.status == 405 || response.status == 501 ||
                        (response.status in 200..299 && !type.startsWith("text/html", ignoreCase = true))
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    true // Some media endpoints support only GET.
                }
            }

    private suspend fun fetchPlayerPage(url: String, referer: String? = null): String? = try {
        httpGetTextWithHeaders(url, buildMap {
            put("Cache-Control", "no-cache")
            if (referer != null) put("Referer", referer)
        })
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private const val nonContentMediaSelector =
        ".pc-hero-bg-video, .pc-detail-trailer, .vast-pre-roll, .vast-pre-roll__video, " +
            ".vjs-ad-playing, .jw-state-playing.jw-flag-ads, [data-ad], [data-trailer]"

    internal fun directWebsiteMedia(
        html: String,
        itemUrl: String,
        includeMediaLinks: Boolean = false,
    ): List<String> {
        val document = Ksoup.parse(html, itemUrl)
        val host = Url(itemUrl).host
        val movieBox = sameWebsiteHost(host, "moviebox01.com")
        val previewUrls = document.select(nonContentMediaSelector)
            .flatMap { element -> listOf(element) + element.select("video, source, a[href], link[href]") }
            .flatMap { element ->
                listOf("src", "data-src", "data-hls", "data-source", "href").map(element::absUrl)
            }
            .filter(String::isNotBlank).toSet()
        val directUrls = buildList {
            if (movieBox) {
                document.selectFirst("script#__NUXT_DATA__")?.let { script ->
                    val table = runCatching { Json.parseToJsonElement(script.data()) as? JsonArray }.getOrNull()
                    if (table != null) {
                        for (state in table.filterIsInstance<JsonObject>()) {
                            if ("playStatus" !in state || "playbackSourceMode" !in state) continue
                            val index = state.text("url")?.toIntOrNull() ?: continue
                            val source = (table.getOrNull(index) as? JsonPrimitive)?.contentOrNull ?: continue
                            add(source to "")
                        }
                    }
                }
            }
            for (element in document.select("video, video source")) {
                for (attribute in listOf("src", "data-src", "data-hls", "data-source")) {
                    if (element.hasAttr(attribute)) add(element.absUrl(attribute) to element.attr("type"))
                }
            }
            for (link in document.select("a[href][download], a[href*='/dload/']")) {
                val href = link.absUrl("href")
                val isEpornerDownload = Url(itemUrl).host == "www.eporner.com" &&
                    href.startsWith("https://www.eporner.com/dload/")
                add(href to if (isEpornerDownload) "video/mp4" else "")
            }
            for (element in document.select("link[rel=preload][as=video][href], a[href$=.m3u8], a[href$=.mp4]")) {
                add(element.absUrl("href") to element.attr("type"))
            }
            if (includeMediaLinks) {
                for (link in document.select("a[href]")) add(link.absUrl("href") to "")
            }
            for (script in document.select("script:not([src])")) {
                val config = script.data().replace("\\/", "/")
                if (host == "www.xvideos.com") {
                    xvideosPlayerSource.findAll(config).forEach { add(it.groupValues[1] to "") }
                }
                for (match in playerMediaField.findAll(config)) {
                    val candidate = match.groupValues[1]
                    add(candidate to "")
                }
            }
            for (element in document.select("meta[property=og:video], meta[property=og:video:url], meta[property=og:video:secure_url]")) {
                add(element.absUrl("content") to "")
            }
            for (script in document.select("script[type=application/ld+json]")) {
                val data = runCatching { Json.parseToJsonElement(script.data()) }.getOrNull()
                if (data != null && !movieBox) addVideoMetadata(data)
            }
        }

        return directUrls.mapNotNull { (candidate, declaredType) ->
            if (candidate in previewUrls) return@mapNotNull null
            if (!candidate.startsWith("https://", ignoreCase = true)) return@mapNotNull null
            val url = runCatching { Url(candidate) }.getOrNull() ?: return@mapNotNull null
            if (url.host.isBlank() || url.user != null || url.password != null) return@mapNotNull null
            val format = url.encodedPath.substringAfterLast('.').lowercase()
            val mime = declaredType.substringBefore(';').trim().lowercase()
            candidate.takeIf {
                format in setOf("mp4", "m4v", "webm", "mkv", "mov", "m3u8", "mpd") ||
                    mime in setOf("video/mp4", "video/webm", "video/x-matroska", "video/quicktime", "application/vnd.apple.mpegurl",
                        "application/x-mpegurl", "application/dash+xml")
            }
        }.distinct()
    }

    private fun MutableList<Pair<String, String>>.addVideoMetadata(data: JsonElement) {
        when (data) {
            is JsonArray -> data.forEach { addVideoMetadata(it) }
            is JsonObject -> {
                val type = data["@type"]
                if ((type as? JsonPrimitive)?.contentOrNull == "VideoObject" ||
                    (type as? JsonArray)?.any { (it as? JsonPrimitive)?.contentOrNull == "VideoObject" } == true
                ) {
                    data.text("contentUrl")?.let { add(it to data.text("encodingFormat").orEmpty()) }
                }
                data["@graph"]?.let { addVideoMetadata(it) }
                data["video"]?.let { addVideoMetadata(it) }
            }
            else -> Unit
        }
    }

    private suspend fun epornerCatalog(source: Source, forceRefresh: Boolean, query: String? = null): String? {
        val videos = try {
            val payload = fetchAddonHttpText(
                "${source.origin}/api/v2/video/search/?query=${query?.encodeURLParameter() ?: "all"}&per_page=50&page=1&order=latest&format=json",
                forceRefresh,
            )
            val response = Json.parseToJsonElement(payload) as? JsonObject
            response?.get("videos") as? JsonArray ?: return null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
        val seen = mutableSetOf<String>()
        val items = buildJsonArray {
            for (element in videos) {
                val video = element as? JsonObject ?: continue
                val url = video.text("url")?.let { runCatching { Url(it) }.getOrNull() } ?: continue
                val title = video.text("title")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val path = url.encodedPath.trimEnd('/')
                if (!url.host.removePrefix("www.").equals(source.host.removePrefix("www."), ignoreCase = true) ||
                    !source.itemPath.matches(path)) continue
                val id = video.text("id") ?: path
                if (!seen.add(id)) continue
                val thumbnail = (video["default_thumb"] as? JsonObject)?.text("src")
                addJsonObject {
                    put("id", source.itemId(path))
                    put("type", "movie")
                    put("name", title)
                    thumbnail?.takeIf { it.startsWith("https://") }?.let { put("poster", it) }
                }
            }
        }
        if (query == null && items.size < 2) return null
        return buildJsonObject { put("metas", items) }.toString()
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun manifest(source: Source): String = buildJsonObject {
        put("id", source.addonId)
        put("name", source.name)
        put("description", if (source.key == "flixquest") {
            "Browse FlixQuest films and open their pages on FlixQuest."
        } else {
            "Browse or search videos and play available streams in Nuvio."
        })
        put("version", "1.1.0")
        put("types", buildJsonArray { add(JsonPrimitive("movie")) })
        put("idPrefixes", buildJsonArray { add(JsonPrimitive(source.prefix)) })
        put("resources", buildJsonArray {
            for (resource in listOf("catalog", "meta", "stream")) add(JsonPrimitive(resource))
        })
        put("catalogs", buildJsonArray {
            addJsonObject {
                put("type", "movie")
                put("id", source.catalogId)
                put("name", source.name)
                put("extra", buildJsonArray { addJsonObject { put("name", "search") } })
            }
        })
        put("behaviorHints", buildJsonObject { put("adult", source.adult) })
    }.toString()

    internal fun movieBoxPosters(payload: String): Map<String, String> {
        val table = runCatching { Json.parseToJsonElement(payload) as? JsonArray }.getOrNull() ?: return emptyMap()
        fun resolve(record: JsonObject, key: String): JsonElement? =
            record.text(key)?.toIntOrNull()?.let(table::getOrNull)

        return buildMap {
            for (record in table) {
                if (record !is JsonObject) continue
                val slug = (resolve(record, "detailPath") as? JsonPrimitive)?.contentOrNull ?: continue
                val cover = resolve(record, "cover") as? JsonObject ?: continue
                val url = (resolve(cover, "url") as? JsonPrimitive)?.contentOrNull ?: continue
                if (url.startsWith("https://")) put("/detail/$slug", url)
            }
        }
    }

    internal fun detailPoster(document: Element): String? =
        document.select(
            "meta[property=og:image:secure_url], meta[property=og:image], meta[name=twitter:image], " +
                "meta[property=twitter:image], link[rel=image_src], video[poster]",
        )
            .firstNotNullOfOrNull { element ->
                imageUrl(element, "content") ?: imageUrl(element, "href") ?: imageUrl(element, "poster")
            }

    internal fun cardPoster(card: Element): String? =
        card.select("img, video[poster]").firstNotNullOfOrNull { image ->
            sequenceOf(
                "data-src",
                "data-lazy-src",
                "data-original",
                "data-echo",
                "data-poster",
                "data-image",
                "data-cover",
                "data-thumbnail",
                "data-lazy",
                "data-original-src",
                "data-image-src",
                "data-thumb",
                "poster",
                "src",
            )
                .firstNotNullOfOrNull { imageUrl(image, it) }
        }

    private fun imageUrl(element: Element, attribute: String): String? {
        val candidate = element.absUrl(attribute)
        if (!candidate.startsWith("https://")) return null
        val path = runCatching { Url(candidate).encodedPath }.getOrNull() ?: return null
        return candidate.takeIf { path.length > 1 && !path.endsWith("/lightbox-blank.gif") }
    }

    private suspend fun fetchWebsiteCatalogHtml(source: Source, page: String, forceRefresh: Boolean): String {
        if (source.key !in setOf("youporn", "redtube", "jennymovies", "xvideos")) {
            return fetchAddonHttpText(page, forceRefresh)
        }
        val response = withTimeoutOrNull(15_000) {
            httpRequestRaw(
                method = "GET",
                url = page,
                headers = buildMap {
                    put("Accept", "text/html, application/xhtml+xml")
                    if (forceRefresh) put("Cache-Control", "no-cache")
                },
                body = "",
                maxResponseBodyBytes = 4 * 1024 * 1024,
            )
        } ?: error("${source.name} did not respond in time.")
        check(response.status in 200..299) { "${source.name} returned HTTP ${response.status}." }
        return response.body
    }

    private suspend fun sharedFolderCatalog(
        source: Source,
        document: Element,
        query: String?,
        forceRefresh: Boolean,
    ): String {
        val childPaths = linkedSetOf(source.path.trimEnd('/'))
        val pending = ArrayDeque<String>()
        fun enqueueFolders(folder: Element) {
            for (anchor in folder.select("a.folder-chip[href]")) {
                val url = runCatching { Url(anchor.absUrl("href")) }.getOrNull() ?: continue
                val path = url.encodedPath.trimEnd('/')
                if (childPaths.size >= 25) break
                if (sameWebsiteHost(url.host, source.host) && path.startsWith("/f/") &&
                    jvSharePath.matches(path) && childPaths.add(path)
                ) pending.addLast(path)
            }
        }

        val items = sharedFolderItems(source, document).toMutableList()
        enqueueFolders(document)
        var firstError: Exception? = null
        withTimeoutOrNull(15_000) {
            while (pending.isNotEmpty() && items.size < 250) {
                val page = source.origin + pending.removeFirst()
                val child = try {
                    Ksoup.parse(fetchWebsiteCatalogHtml(source, page, forceRefresh), page)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (firstError == null) firstError = error
                    continue
                }
                items += sharedFolderItems(source, child)
                enqueueFolders(child)
            }
        }
        if (items.isEmpty()) {
            firstError?.let { throw it }
            error("${source.name} did not return any recognizable video cards.")
        }
        return buildJsonObject {
            put("metas", buildJsonArray {
                for (item in items.distinctBy { it["id"] }.take(250)) {
                    if (query == null || matchesWebsiteSearch(query, item.text("name").orEmpty())) add(item)
                }
            })
        }.toString()
    }

    private fun sharedFolderItems(source: Source, document: Element): List<JsonObject> =
        document.select(source.selector).mapNotNull { card ->
            val links = card.select("a[href]")
            val anchor = card.selectFirst("a.file-name[href]") ?: links.firstOrNull() ?: return@mapNotNull null
            val path = itemPath(source, anchor) ?: return@mapNotNull null
            val title = sequenceOf(anchor.attr("title"), anchor.text(), links.firstOrNull()?.attr("aria-label").orEmpty())
                .map(String::trim)
                .firstOrNull(String::isNotEmpty) ?: return@mapNotNull null
            buildJsonObject {
                put("id", source.itemId(path))
                put("type", "movie")
                put("name", title)
                cardPoster(card)?.let { put("poster", it) }
            }
        }

    private suspend fun catalog(
        source: Source,
        html: String,
        query: String? = null,
        page: String = source.url,
        forceRefresh: Boolean = false,
    ): String {
        val document = Ksoup.parse(html, page)
        if (source.isJvVideo) {
            val title = document.selectFirst("meta[property=og:title]")?.attr("content")
                ?.trim()?.takeIf(String::isNotEmpty)
                ?: document.title().trim().ifBlank { "${source.name} Video" }
            val poster = detailPoster(document)
                ?: document.selectFirst("img.thumbnail[src]")?.absUrl("src")?.takeIf(String::isNotBlank)
            return buildJsonObject {
                put("metas", buildJsonArray {
                    if (query == null || matchesWebsiteSearch(query, title)) addJsonObject {
                        put("id", source.itemId(source.path.trimEnd('/')))
                        put("type", "movie")
                        put("name", title)
                        poster?.let { put("poster", it) }
                    }
                })
            }.toString()
        }
        if (source.isSharedFolderSource) return sharedFolderCatalog(source, document, query, forceRefresh)
        val cardPosters = document.select("a[href]").mapNotNull { anchor ->
            val path = itemPath(source, anchor) ?: return@mapNotNull null
            val poster = cardPoster(anchor) ?: return@mapNotNull null
            path to poster
        }.toMap()
        val posters = cardPosters.toMutableMap()
        if (source.key == "moviebox") {
            val payload = document.selectFirst("script#__NUXT_DATA__")?.data().orEmpty()
            posters.putAll(movieBoxPosters(payload))
        }
        val items = document.select(source.selector).mapNotNull { anchor ->
            val path = itemPath(source, anchor) ?: return@mapNotNull null
            val title = sequenceOf(
                if (source.key == "flixquest") anchor.selectFirst(".tile-name")?.text().orEmpty() else "",
                anchor.attr("title"),
                anchor.attr("aria-label"),
                anchor.text(),
                anchor.selectFirst("img")?.attr("alt").orEmpty(),
            )
                .map { it.trim().removePrefix("go to ").removeSuffix(" detail page").replace(durationPrefix, "").trim() }
                .firstOrNull { it.isNotBlank() && !counterOnly.matches(it) } ?: return@mapNotNull null
            path to title
        }.distinctBy { it.first }.filter { (_, title) ->
            query == null || page != source.url || matchesWebsiteSearch(query, title)
        }
        check(query != null || items.isNotEmpty()) { "The website did not return a recognizable catalog." }

        if (source.key == "krx18" || source.key == "badnews") {
            val missingPaths = items.map { it.first }.filterNot(posters::containsKey)
            val requestSlots = Semaphore(8)
            val posterLock = Mutex()
            coroutineScope {
                withTimeoutOrNull(8_000) {
                    missingPaths.map { path ->
                        async {
                            val itemUrl = source.itemUrl(source.itemId(path)) ?: return@async
                            requestSlots.withPermit {
                                val poster = try {
                                    detailPoster(Ksoup.parse(fetchAddonHttpText(itemUrl, forceRefresh), itemUrl))
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    null
                                }
                                if (poster != null) posterLock.withLock { posters[path] = poster }
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        return buildJsonObject {
            put("metas", buildJsonArray {
                for ((path, title) in items) {
                    addJsonObject {
                        put("id", source.itemId(path))
                        put("type", "movie")
                        put("name", title)
                        posters[path]?.let { put("poster", it) }
                    }
                }
            })
        }.toString()
    }

    private fun itemPath(source: Source, anchor: Element): String? {
        val url = runCatching { Url(anchor.absUrl("href")) }.getOrNull() ?: return null
        if (!sameWebsiteHost(url.host, source.host)) return null
        return url.encodedPath.trimEnd('/').takeIf(source.itemPath::matches)
    }

    private fun sameWebsiteHost(left: String, right: String): Boolean =
        left.lowercase().removePrefix("www.") == right.lowercase().removePrefix("www.")
}
