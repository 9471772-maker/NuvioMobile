package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals

class WebsiteCatalogPlaybackTest {
    @Test
    fun movieBoxCoverUsesTheMatchingDetailPath() {
        val data = """[{"detailPath":1,"cover":2},"title-a",{"url":3},"https://cdn.example/a.jpg",{"detailPath":1,"cover":999}]"""
        assertEquals(mapOf("/detail/title-a" to "https://cdn.example/a.jpg"), WebsiteCatalogAddons.movieBoxPosters(data))
    }

    @Test
    fun movieBoxSelectsPlayerUrlAndExcludesRepeatedPreview() {
        val html = """
            <video class="pc-hero-bg-video" src="https://cdn.example/preview.mp4"></video>
            <link rel="preload" as="video" href="https://cdn.example/preview.mp4">
            <script id="__NUXT_DATA__" type="application/json">
            [{"url":1,"playStatus":2,"playbackSourceMode":3},"https://cdn.example/full.m3u8",200,"hls"]
            </script>
        """.trimIndent()
        assertEquals(listOf("https://cdn.example/full.m3u8"),
            WebsiteCatalogAddons.directWebsiteMedia(html, "https://moviebox01.com/detail/test"))
        assertEquals(emptyList(), WebsiteCatalogAddons.directWebsiteMedia(
            html.replace("https://cdn.example/full.m3u8", ""), "https://moviebox01.com/detail/test"))
    }
}
