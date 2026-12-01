package com.nuvio.app.features.addons

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import io.ktor.http.Url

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

        val id = url.removePrefix(prefix)
            .removeSuffix("/manifest.json")

        require(validId.matches(id) &&
            url == manifestUrl(id)) {
            "Invalid custom addon URL"
        }

        val profileId = AddonRepository.customAddonProfileId()

        return AddonStorage.loadCustomAddonDefinition(
            profileStorageId(profileId, id)
        ) ?: error("Custom addon is not available for this profile")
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
