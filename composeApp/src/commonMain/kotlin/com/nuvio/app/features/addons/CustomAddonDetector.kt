package com.nuvio.app.features.addons

import io.ktor.http.Url

/**
 * Classifies a user-entered URL from the "Create Custom Addon" flow.
 *
 * The result drives whether the URL is installed through the real addon
 * engine (so it can contribute Home catalogs), or saved as a website
 * bookmark.
 */
internal object CustomAddonDetector {

    sealed interface Detection {
        /** An addon manifest that can be installed directly. */
        data class AddonManifest(val manifestUrl: String) : Detection

        /** A URL belonging to a known catalog source; installs the source's manifest. */
        data class CatalogSource(val sourceManifestUrl: String) : Detection

        /** Unsupported website; saved as a bookmark. */
        object Bookmark : Detection
    }

    fun detect(rawUrl: String): Detection {
        val address = rawUrl.trim()
        if (address.isEmpty()) return Detection.Bookmark

        val sourcePath = address
            .substringBefore("#")
            .substringBefore("?")
            .trimEnd('/')

        // 1) Explicit addon manifest URL.
        if (sourcePath.endsWith("/manifest.json")) {
            return Detection.AddonManifest(address)
        }

        // 2) Explicit check for jvplayer folders
        if (sourcePath.contains("jvplayer.org/f/")) {
            return Detection.CatalogSource("https://jvplayer.org/manifest.json")
        }

        // 3) Known catalog source — exact root, or a deep link into one.
        detectCatalogSource(sourcePath)?.let { return Detection.CatalogSource(it) }

        // 3) Fallback.
        return Detection.Bookmark
    }

    /**
     * Returns the manifest URL to install for a known source, or null.
     *
     * Matches both the source root (e.g. /tag/philippines-movie-18) and any
     * deep link into it (e.g. /movies/some-film), per detection policy (a).
     */
    private fun detectCatalogSource(sourcePath: String): String? {
        // Exact-root matches (existing behavior).
        WebsiteCatalogAddons.manifestForSource(sourcePath)?.let { return it }
        FreeFilmAddons.manifestForSource(sourcePath)?.let { return it }

        // Deep-link matches.
        val parsed = runCatching { Url(sourcePath) }.getOrNull() ?: return null
        return WebsiteCatalogAddons.manifestForDeepLink(parsed.host, parsed.encodedPath)
    }
}
