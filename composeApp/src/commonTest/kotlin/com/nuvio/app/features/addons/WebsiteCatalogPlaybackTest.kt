package com.nuvio.app.features.addons

import com.fleeksoft.ksoup.Ksoup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebsiteCatalogPlaybackTest {
    @Test
    fun flixQuestCatalogLinksOpenTheCorrectWebsitePlayer() {
        val origin = "https://web.flix.quest"
        assertEquals("$origin/watch/movie/37958",
            WebsiteCatalogAddons.flixQuestCatalogPlayerPage("$origin/movie/37958"))
        val episode = "$origin/watch/tv/33238/2/7"
        assertEquals(episode, WebsiteCatalogAddons.flixQuestCatalogPlayerPage(episode))
        assertEquals("$origin/tv/33238", WebsiteCatalogAddons.flixQuestCatalogPlayerPage("$origin/tv/33238"))
        for (url in listOf("$origin/movies", "$origin/watch/tv/33238", "$origin/movie/title",
            "https://web.flix.quest.example/movie/37958", "http://web.flix.quest/movie/37958")) {
            assertEquals(null, WebsiteCatalogAddons.flixQuestCatalogPlayerPage(url))
        }
    }

    @Test
    fun detikShareLinksInstallAndExposePublicMedia() {
        val folder = "https://detik.watch/f/example123"
        val video = "https://detik.watch/d/example123"
        assertEquals("$folder/manifest.json", WebsiteCatalogAddons.manifestForSource(folder))
        assertEquals("$video/manifest.json", WebsiteCatalogAddons.manifestForSource(video))
        assertTrue(WebsiteCatalogAddons.supportsSitePlayer(video))
        assertFalse(WebsiteCatalogAddons.supportsSitePlayer(folder))
        val html = """<a href="/storage/sample.mp4?token=abc">Video</a>"""
        assertEquals(listOf("https://detik.watch/storage/sample.mp4?token=abc"),
            WebsiteCatalogAddons.directWebsiteMedia(html, video, includeMediaLinks = true))
    }

    @Test
    fun jvPlayerShareLinksResolveToTheirOwnAddons() {
        for (path in listOf("/f/example123", "/d/example123")) {
            val manifest = "https://jvplayer.org$path/manifest.json"
            assertEquals(manifest, WebsiteCatalogAddons.manifestForSource("https://jvplayer.org$path/"))
            assertEquals(manifest, WebsiteCatalogAddons.manifestForSource("https://www.jvplayer.org$path/manifest.json"))
            assertEquals(CustomAddonDetector.Detection.CatalogSource(manifest),
                CustomAddonDetector.detect("https://jvplayer.org$path?from=share"))
        }
        assertTrue(WebsiteCatalogAddons.supportsSitePlayer("https://jvplayer.org/d/example123"))
        assertFalse(WebsiteCatalogAddons.supportsSitePlayer("https://jvplayer.org/f/example123"))
        assertFalse(WebsiteCatalogAddons.supportsSitePlayer("https://jvplayer.org.example/d/example123"))
    }


    @Test
    fun websiteCardSupportsAdditionalPosterAttributes() {
        for (attribute in listOf(
            "data-poster",
            "data-image",
            "data-cover",
            "data-thumbnail",
            "data-lazy",
            "data-original-src",
            "data-image-src",
            "data-thumb",
        )) {
            val document = Ksoup.parse(
                """<a href="/movie/example"><img $attribute="https://cdn.example/cover.jpg"></a>""",
                "https://example.com/",
            )
            assertEquals(
                "https://cdn.example/cover.jpg",
                WebsiteCatalogAddons.cardPoster(document),
            )
        }
    }


    @Test
    fun websitePlayerConfigurationSuppliesDirectMedia() {
        val xvideos = """<script>html5player.setVideoHLS('https://cdn.example/full.m3u8');</script>"""
        val mediaDefinition = """<script>var player = {"videoUrl":"https://cdn.example/full.mp4"};</script>"""
        assertEquals(listOf("https://cdn.example/full.m3u8"),
            WebsiteCatalogAddons.directWebsiteMedia(xvideos, "https://www.xvideos.com/video.example/film"))
        for (page in listOf("https://www.youporn.com/watch/123/film/", "https://www.redtube.com/123")) {
            assertTrue(WebsiteCatalogAddons.supportsSitePlayer(page))
            assertEquals(listOf("https://cdn.example/full.mp4"), WebsiteCatalogAddons.directWebsiteMedia(mediaDefinition, page))
        }
    }

    @Test
    fun websiteSearchMatchesMultipleTermsAcrossFields() {
        assertTrue(matchesWebsiteSearch("18+ KRX18", "Philippines Films (18+)", "https://krx18.com/"))
        assertTrue(matchesWebsiteSearch("2023 suki", "Suki (2023)"))
        assertTrue(matchesWebsiteSearch("影片", "最新影片"))
        assertFalse(matchesWebsiteSearch("suki 2024", "Suki (2023)"))
    }

    @Test
    fun eroticMvFilmCanOpenInNuvioWebsitePlayer() {
        assertTrue(WebsiteCatalogAddons.supportsSitePlayer("https://eroticmv.com/suki-2023/"))
        assertFalse(WebsiteCatalogAddons.supportsSitePlayer("https://eroticmv.com/category/country/philippines/"))
        assertFalse(WebsiteCatalogAddons.supportsSitePlayer("https://eroticmv.com.example/suki-2023/"))
    }

    @Test
    fun websiteCardUsesTheLazyCoverInsteadOfThePlaceholder() {
        val document = Ksoup.parse(
            """<a href="/movies/example"><img src="/images/lightbox-blank.gif" data-echo="//cdn.example/cover.jpg"></a>""",
            "https://krx18.com/",
        )
        assertEquals("https://cdn.example/cover.jpg", WebsiteCatalogAddons.cardPoster(document))
    }

    @Test
    fun websiteDetailUsesPostPreviewAndIgnoresUnrelatedImages() {
        val document = Ksoup.parse(
            """<meta property="og:image" content="//pbs.twimg.com/example.jpg"><img src="/avatar.jpg">""",
            "https://bad.news/t/123",
        )
        assertEquals("https://pbs.twimg.com/example.jpg", WebsiteCatalogAddons.detailPoster(document))
        assertEquals(null, WebsiteCatalogAddons.cardPoster(Ksoup.parse(
            """<img src="/images/lightbox-blank.gif" data-echo="https://cdn.example">""",
            "https://bad.news/",
        )))
    }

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
            <div class="pc-detail-trailer">
              <video><source src="https://cdn.example/mobile-trailer.mp4"></video>
            </div>
            <meta property="og:video" content="https://cdn.example/mobile-trailer.mp4">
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
