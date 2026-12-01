package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

class DirectVideoAddonTest {

    @Test
    fun createsMp4Catalog() {
        val payload = CustomAddonManifest.generate(
            "testvideo",
            "Sample Video",
            "https://example.com/sample.mp4",
            directVideo = true,
            posterUrl = "https://example.com/poster.jpg",
        )

        val data = Json.parseToJsonElement(payload).jsonObject

        assertEquals(3, data["resources"]!!.jsonArray.size)
        assertEquals(1, data["catalogs"]!!.jsonArray.size)
        assertEquals(
            "https://example.com/sample.mp4",
            data["videoUrl"]!!.jsonPrimitive.content
        )
        assertEquals(
            "https://example.com/poster.jpg",
            data["posterUrl"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun acceptsHlsUrl() {
        val payload = CustomAddonManifest.generate(
            "testhls",
            "Sample HLS",
            "https://example.com/master.m3u8",
            directVideo = true,
        )

        val data = Json.parseToJsonElement(payload).jsonObject
        assertEquals(1, data["catalogs"]!!.jsonArray.size)
    }

    @Test
    fun rejectsOrdinaryWebpageAsDirectVideo() {
        assertFails {
            CustomAddonManifest.generate(
                "invalid",
                "Website",
                "https://example.com/videos/",
                directVideo = true,
            )
        }
    }

    @Test
    fun preservesWebsiteBookmarks() {
        val payload = CustomAddonManifest.generate(
            "bookmark",
            "Website",
            "https://example.com/",
        )

        val data = Json.parseToJsonElement(payload).jsonObject
        assertEquals(0, data["catalogs"]!!.jsonArray.size)
    }
}
