package com.nuvio.app.features.addons

import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal object FreeFilmAddons {
    private const val archive = "https://archive.org"
    private const val commons = "https://commons.wikimedia.org"

    private enum class Source(val base: String, val key: String, val title: String) {
        Archive("https://archive.org/details/feature_films/", "archivefilms", "Internet Archive · Classic Films"),
        Commons("https://commons.wikimedia.org/wiki/Category:Films/", "commonsfilms", "Wikimedia Commons · Films"),
    }

    private val itemResource = Regex("(meta|stream)/movie/([^/]+)\\.json")
    private val archiveId = Regex("[A-Za-z0-9][A-Za-z0-9_.-]*")
    private val searchWords = Regex("[\\p{L}\\p{M}\\p{N}]+")

    fun manifestForSource(url: String): String? =
        Source.entries.firstOrNull { it.base.trimEnd('/') == url }?.let { "${it.base}manifest.json" }

    suspend fun response(url: String, forceRefresh: Boolean): String? {
        val source = Source.entries.firstOrNull { url.startsWith(it.base) } ?: return null
        val resource = url.removePrefix(source.base)
        if (resource == "manifest.json") return manifest(source).toString()

        val catalogPath = "catalog/movie/${source.key}"
        if (resource == "$catalogPath.json" ||
            (resource.startsWith("$catalogPath/") &&
                resource.endsWith(".json"))
        ) {
            val extras = resource
                .removePrefix(catalogPath)
                .removePrefix("/")
                .removeSuffix(".json")
                .split("&")
                .filter { it.contains("=") }
                .associate {
                    it.substringBefore("=") to
                        it.substringAfter("=").decodeURLPart()
                }

            val query = extras["search"]
            val skip = extras["skip"]
                ?.toIntOrNull()?.coerceIn(0, 10000) ?: 0

            val films = when (source) {
                Source.Archive ->
                    archiveCatalog(query, forceRefresh, skip)
                Source.Commons ->
                    commonsFilms(query, null, forceRefresh, skip)
            }
            return buildJsonObject {
                put("metas", buildJsonArray { films.forEach { add(it.metadata(source)) } })
            }.toString()
        }

        val (kind, encodedId) = itemResource.matchEntire(resource)?.destructured ?: return null
        val id = encodedId.decodeURLPart().takeIf { it.startsWith("${source.key}:") }
            ?.substringAfter(':') ?: return null
        val film = when (source) {
            Source.Archive -> archiveFilm(id, forceRefresh)
            Source.Commons -> commonsFilms(null, id.toLongOrNull()?.takeIf { it > 0 } ?: return null, forceRefresh)
                .firstOrNull()
        }
        return if (kind == "meta") {
            buildJsonObject { film?.let { put("meta", it.metadata(source)) } }.toString()
        } else {
            buildJsonObject {
                put("streams", buildJsonArray {
                    film?.streams?.forEach { media ->
                        addJsonObject {
                            put("name", "Play in Nuvio")
                            put("url", media)
                        }
                    }
                })
            }.toString()
        }
    }

    private data class Film(
        val id: String,
        val title: String,
        val poster: String?,
        val streams: List<String> = emptyList(),
    ) {
        fun metadata(source: Source) = buildJsonObject {
            put("id", "${source.key}:$id")
            put("type", "movie")
            put("name", title)
            poster?.let { put("poster", it) }
        }
    }

    private fun manifest(source: Source) = buildJsonObject {
        put("id", "app.nuvio.website.${source.key}")
        put("name", source.title)
        put("version", "1.0.0")
        put("types", buildJsonArray { add(JsonPrimitive("movie")) })
        put("idPrefixes", buildJsonArray { add(JsonPrimitive("${source.key}:")) })
        put("resources", buildJsonArray {
            listOf("catalog", "meta", "stream").forEach { add(JsonPrimitive(it)) }
        })
        put("catalogs", buildJsonArray {
            addJsonObject {
                put("id", source.key)
                put("type", "movie")
                put("name", source.title)
                put("extra", buildJsonArray {
                    addJsonObject { put("name", "search") }
                    addJsonObject { put("name", "skip") }
                })
            }
        })
    }

    private suspend fun archiveCatalog(
        query: String?,
        forceRefresh: Boolean,
        skip: Int = 0,
    ): List<Film> {
        val terms = searchWords.findAll(query.orEmpty()).take(12).map { " AND title:\"${it.value}\"" }.joinToString("")
        val filter = "collection:feature_films AND mediatype:movies AND subject:\"public domain\"$terms"
        val api = "$archive/advancedsearch.php?q=${filter.encodeURLParameter()}" +
            "&fl%5B%5D=identifier&fl%5B%5D=title&sort%5B%5D=downloads%20desc&rows=40&page=${skip / 40 + 1}&output=json"
        return load(api, forceRefresh).obj("response")?.rows("docs").orEmpty().mapNotNull { row ->
            val id = row.text("identifier")?.takeIf(archiveId::matches) ?: return@mapNotNull null
            val name = row.text("title")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            Film(id, name, "$archive/services/img/$id")
        }
    }

    private suspend fun archiveFilm(id: String, forceRefresh: Boolean): Film? {
        if (!archiveId.matches(id)) return null
        val result = load("$archive/metadata/$id", forceRefresh)
        val metadata = result.obj("metadata") ?: return null
        val title = metadata.text("title") ?: return null
        val streams = result.rows("files").mapNotNull { file ->
            if (file.text("private") in setOf("true", "1")) return@mapNotNull null
            val name = file.text("name") ?: return@mapNotNull null
            if (!name.endsWith(".mp4", ignoreCase = true)) return@mapNotNull null
            val parts = name.split('/')
            if (parts.any { it.isEmpty() || it == "." || it == ".." }) return@mapNotNull null
            "$archive/download/$id/${parts.joinToString("/") { it.encodeURLParameter() }}"
        }.distinct().take(4)
        return Film(id, title, "$archive/services/img/$id", streams)
    }

    private suspend fun commonsFilms(
        query: String?,
        pageId: Long?,
        forceRefresh: Boolean,
        skip: Int = 0,
    ): List<Film> {
        val terms = searchWords.findAll(query.orEmpty()).take(12).joinToString(" ") { it.value }
        val selector = if (pageId != null) {
            "pageids=$pageId"
        } else {
            val search = "filetype:video " + terms.ifBlank { "\"silent film\"" }
            "generator=search&gsrnamespace=6&gsrlimit=40&gsroffset=$skip&gsrsearch=${search.encodeURLParameter()}"
        }
        val api = "$commons/w/api.php?action=query&$selector&prop=imageinfo" +
            "&iiprop=url%7Cmime&iiurlwidth=320&format=json&formatversion=2"
        return load(api, forceRefresh).obj("query")?.rows("pages").orEmpty().mapNotNull { page ->
            val id = page.text("pageid") ?: return@mapNotNull null
            val info = page.rows("imageinfo").firstOrNull() ?: return@mapNotNull null
            if (info.text("mime") !in setOf("video/webm", "video/mp4")) return@mapNotNull null
            val media = info.text("url")?.takeIf { it.startsWith("https://upload.wikimedia.org/") }
                ?: return@mapNotNull null
            val title = page.text("title")?.removePrefix("File:")?.substringBeforeLast('.') ?: return@mapNotNull null
            Film(id, title, info.text("thumburl"), listOf(media))
        }
    }

    private suspend fun load(url: String, forceRefresh: Boolean): JsonObject =
        Json.parseToJsonElement(fetchAddonHttpText(url, forceRefresh)) as JsonObject

    private fun JsonObject.rows(key: String) = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}
