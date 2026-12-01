package com.nuvio.app.features.addons

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CustomAddonManifestTest {

    @Test
    fun generatesValidManifest() {
        val payload = CustomAddonManifest.generate(
            "test-addon",
            "My Media Library",
            "https://example.com/"
        )

        val manifest = Json.parseToJsonElement(payload).jsonObject

        assertEquals(
            "app.nuvio.custom.test-addon",
            manifest["id"]?.jsonPrimitive?.content
        )

        assertEquals(
            "My Media Library",
            manifest["name"]?.jsonPrimitive?.content
        )

        assertEquals(
            "https://example.com/",
            manifest["websiteUrl"]?.jsonPrimitive?.content
        )
    }

    @Test
    fun generatedManifestIsAcceptedByNuvio() {
        val url = CustomAddonManifest.manifestUrl("test-addon")

        val payload = CustomAddonManifest.generate(
            "test-addon",
            "Personal Library",
            "https://example.com/"
        )

        val manifest = AddonManifestParser.parse(
            manifestUrl = url,
            payload = payload,
        )

        assertEquals("app.nuvio.custom.test-addon", manifest.id)
        assertEquals("Personal Library", manifest.name)
        assertEquals("1.0.0", manifest.version)
        assertEquals(url, manifest.transportUrl)
        assertTrue(manifest.catalogs.isEmpty())
    }

    @Test
    fun rejectsInvalidUrls() {
        val invalidUrls = listOf(
            "",
            "not-a-url",
            "http://example.com",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://user:password@example.com",
            "https://example.com/a b"
        )

        invalidUrls.forEach { url ->
            assertFails {
                CustomAddonManifest.generate(
                    "test-addon",
                    "Test Addon",
                    url
                )
            }
        }
    }

    @Test
    fun rejectsEmptyName() {
        assertFails {
            CustomAddonManifest.generate(
                "test-addon",
                "",
                "https://example.com"
            )
        }
    }

    @Test
    fun separatesProfileStorageKeys() {
        assertNotEquals(
            CustomAddonManifest.profileStorageId(1, "test"),
            CustomAddonManifest.profileStorageId(2, "test")
        )
    }

    @Test
    fun generatesInternalManifestUrl() {
        val url = CustomAddonManifest.manifestUrl("test-addon")

        assertTrue(CustomAddonManifest.isCustomUrl(url))

        assertEquals(
            "https://nuvio-custom.invalid/test-addon/manifest.json",
            url
        )
    }
}
