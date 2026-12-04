package com.nuvio.app.features.addons

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import io.ktor.http.Url
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import io.ktor.http.decodeURLPart

internal object CustomAddonManifest {

    private val validId = Regex("[a-zA-Z0-9_-]{1,100}")


    private const val prefix =
        "https://nuvio-custom.invalid/"


    fun profileStorageId(
        profileId: Int,
        id: String,
    ): String {
        require(profileId > 0)
        require(validId.matches(id))
        return "${profileId}_$id"
    }

    fun manifestUrl(id: String): String {
        require(validId.matches(id))
        return "$prefix$id/manifest.json"
    }

    fun isCustomUrl(url: String): Boolean =
        url.startsWith(prefix)

    fun response(url: String): String? {
        if (!isCustomUrl(url)) return null

        val path = url.removePrefix(prefix)
        val id = path.substringBefore("/")
        require(validId.matches(id))

        val payload = AddonStorage.loadCustomAddonDefinition(
            profileStorageId(
                AddonRepository.customAddonProfileId(), id
            )
        ) ?: error("Custom addon is not available for this profile")

        if (url == manifestUrl(id)) return payload

        val definition = Json.parseToJsonElement(payload).jsonObject
        val resource = path.substringAfter("/").decodeURLPart()

        // Extracted single-video addon (from CustomAddonExtractor).
        val extractedMedia = definition["_mediaUrls"] as? kotlinx.serialization.json.JsonArray
        if (extractedMedia != null) {
            val name = definition["name"]?.jsonPrimitive?.contentOrNull ?: "Custom video"
            val poster = definition["_poster"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("https://") }
            val page = definition["_pageUrl"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("https://") }
            val itemId = "customvideo:$id"
            val meta = buildJsonObject {
                put("id", itemId)
                put("type", "movie")
                put("name", name)
                poster?.let { put("poster", it) }
            }
            return when {
                resource == "catalog/movie/videos.json" ->
                    buildJsonObject {
                        put("metas", buildJsonArray { add(meta) })
                    }.toString()

                resource == "meta/movie/$itemId.json" ->
                    buildJsonObject { put("meta", meta) }.toString()

                resource == "stream/movie/$itemId.json" ->
                    buildJsonObject {
                        put("streams", buildJsonArray {
                            extractedMedia.forEach { element ->
                                val url = (element as? JsonPrimitive)?.contentOrNull
                                    ?: return@forEach
                                addJsonObject {
                                    put("name", "Play in Nuvio")
                                    put("url", url)
                                    if (page != null && WebsiteCatalogAddons.websiteNeedsReferer(page, url)) {
                                        put("behaviorHints", buildJsonObject {
                                            put("proxyHeaders", buildJsonObject {
                                                put("request", buildJsonObject { put("Referer", page) })
                                            })
                                        })
                                    }
                                }
                            }
                        })
                    }.toString()

                else -> error("Unsupported custom addon resource")
            }
        }

        val media = definition["videoUrl"]?.jsonPrimitive?.contentOrNull
            ?: error("No video catalog available")
        val name = definition["name"]!!.jsonPrimitive.content
        val poster = definition["posterUrl"]?.jsonPrimitive?.contentOrNull
        val itemId = "customvideo:$id"

        val meta = buildJsonObject {
            put("id", itemId)
            put("type", "movie")
            put("name", name)
            poster?.let { put("poster", it) }
        }

        return when {
            resource == "catalog/movie/videos.json" ->
                buildJsonObject {
                    put("metas", buildJsonArray { add(meta) })
                }.toString()

            resource.startsWith("catalog/movie/videos/search=") &&
                resource.endsWith(".json") ->
                buildJsonObject {
                    val query = resource.substringAfter("search=")
                        .removeSuffix(".json")
                    put("metas", buildJsonArray {
                        if (name.contains(query, ignoreCase = true)) add(meta)
                    })
                }.toString()

            resource == "meta/movie/$itemId.json" ->
                buildJsonObject { put("meta", meta) }.toString()

            resource == "stream/movie/$itemId.json" ->
                buildJsonObject {
                    put("streams", buildJsonArray {
                        addJsonObject {
                            put("name", "Play in Nuvio")
                            put("url", media)
                        }
                    })
                }.toString()

            else -> error("Unsupported custom addon resource")
        }
    }


    fun websiteUrl(manifestUrl: String): String? {
        if (!isCustomUrl(manifestUrl)) return null

        return runCatching {
            val payload = response(manifestUrl)
                ?: return null

            Json.parseToJsonElement(payload)
                .jsonObject["websiteUrl"]
                ?.jsonPrimitive
                ?.contentOrNull
        }.getOrNull()
    }

    fun generate(
        id: String,
        name: String,
        websiteUrl: String,
        directVideo: Boolean = false,
        posterUrl: String = "",
    ): String {
        require(validId.matches(id)) {
            "Invalid custom addon ID"
        }

        require(name.isNotBlank() && name.length <= 100) {
            "Enter an addon name between 1 and 100 characters"
        }

        val address = websiteUrl.trim()
        val parsed = Url(address)

        require(
            address.startsWith("https://") &&
            address.length <= 2048 &&
            address.none { it.isWhitespace() || it.isISOControl() } &&
            parsed.host.isNotBlank() &&
            parsed.user == null &&
            parsed.password == null
        ) {
            "Enter a valid HTTPS website URL"
        }

        if (directVideo) {
            require(
                parsed.encodedPath.lowercase().let {
                    it.endsWith(".mp4") || it.endsWith(".m3u8")
                }
            ) { "Enter a direct MP4 or HLS video URL" }

            val poster = posterUrl.trim()
            if (poster.isNotEmpty()) {
                val image = Url(poster)
                require(
                    poster.startsWith("https://") &&
                    poster.length <= 2048 &&
                    poster.none { it.isWhitespace() || it.isISOControl() } &&
                    image.host.isNotBlank() &&
                    image.user == null &&
                    image.password == null
                ) { "Enter a valid HTTPS poster URL" }
            }

            return buildJsonObject {
                put("id", "app.nuvio.custom.$id")
                put("name", name.trim())
                put("version", "1.0.0")
                put("description", "User-provided direct video")
                put("videoUrl", address)
                if (poster.isNotEmpty()) put("posterUrl", poster)
                put("types", buildJsonArray {
                    add(JsonPrimitive("movie"))
                })
                put("idPrefixes", buildJsonArray {
                    add(JsonPrimitive("customvideo:$id"))
                })
                put("resources", buildJsonArray {
                    listOf("catalog", "meta", "stream").forEach {
                        add(JsonPrimitive(it))
                    }
                })
                put("catalogs", buildJsonArray {
                    addJsonObject {
                        put("id", "videos")
                        put("type", "movie")
                        put("name", name.trim())
                        put("extra", buildJsonArray {
                            addJsonObject { put("name", "search") }
                        })
                    }
                })
            }.toString()
        }

        return buildJsonObject {
            put("id", "app.nuvio.custom.$id")
            put("name", name.trim())
            put("version", "1.0.0")
            put("description", "User-created website bookmark")
            put("websiteUrl", address)
            put("types", buildJsonArray {})
            put("resources", buildJsonArray {})
            put("catalogs", buildJsonArray {})
        }.toString()
    }
}
