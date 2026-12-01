package com.nuvio.app.features.addons

internal suspend fun fetchAddonResponseText(
    url: String,
    forceRefresh: Boolean = false,
): String =
    CustomAddonManifest.response(url) ?: WebsiteBookmarkAddons.response(url)
        ?: WebsiteCatalogAddons.response(url, forceRefresh)
        ?: FreeFilmAddons.response(url, forceRefresh)
        ?: fetchAddonHttpText(url, forceRefresh)

internal suspend fun fetchAddonHttpText(url: String, forceRefresh: Boolean): String =
    if (forceRefresh) {
        httpGetTextWithHeaders(
            url = url,
            headers = mapOf("Cache-Control" to "no-cache"),
        )
    } else {
        httpGetText(url)
    }
