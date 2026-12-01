package com.nuvio.app.features.addons

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put

internal object WebsiteBookmarkAddons {

    private val manifests = mapOf(
        "https://nuvio-bookmarks.invalid/cinejoy-pk/manifest.json" to manifest("cinejoy-pk", "Cinejoy"),
        "https://nuvio-bookmarks.invalid/bingebang-sx/manifest.json" to manifest("bingebang-sx", "Bingebang"),
        "https://nuvio-bookmarks.invalid/watched-cx/manifest.json" to manifest("watched-cx", "Watched"),
        "https://nuvio-bookmarks.invalid/allflix-org/manifest.json" to manifest("allflix-org", "Allflix"),
        "https://nuvio-bookmarks.invalid/daoban-lol/manifest.json" to manifest("daoban-lol", "Daoban"),
        "https://nuvio-bookmarks.invalid/cineshine-org/manifest.json" to manifest("cineshine-org", "Cineshine"),
        "https://nuvio-bookmarks.invalid/cinebros-net/manifest.json" to manifest("cinebros-net", "Cinebros"),
        "https://nuvio-bookmarks.invalid/moviepal-cc/manifest.json" to manifest("moviepal-cc", "Moviepal"),
        "https://nuvio-bookmarks.invalid/nexa-mov/manifest.json" to manifest("nexa-mov", "Nexa"),
        "https://nuvio-bookmarks.invalid/sleepy-lat/manifest.json" to manifest("sleepy-lat", "Sleepy"),
        "https://nuvio-bookmarks.invalid/reelix-ac/manifest.json" to manifest("reelix-ac", "Reelix"),
        "https://nuvio-bookmarks.invalid/fprime-at/manifest.json" to manifest("fprime-at", "Fprime"),
        "https://nuvio-bookmarks.invalid/movieorca-bz/manifest.json" to manifest("movieorca-bz", "Movieorca"),
        "https://nuvio-bookmarks.invalid/zenox-lol/manifest.json" to manifest("zenox-lol", "Zenox"),
        "https://nuvio-bookmarks.invalid/atlantic-bz/manifest.json" to manifest("atlantic-bz", "Atlantic"),
        "https://nuvio-bookmarks.invalid/vivarium-st/manifest.json" to manifest("vivarium-st", "Vivarium"),
        "https://nuvio-bookmarks.invalid/novahd-cc/manifest.json" to manifest("novahd-cc", "Novahd"),
        "https://nuvio-bookmarks.invalid/ghostflix-st/manifest.json" to manifest("ghostflix-st", "Ghostflix"),
        "https://nuvio-bookmarks.invalid/flystream-net/manifest.json" to manifest("flystream-net", "Flystream"),
        "https://nuvio-bookmarks.invalid/rivo-st/manifest.json" to manifest("rivo-st", "Rivo"),
        "https://nuvio-bookmarks.invalid/cinevu-icu/manifest.json" to manifest("cinevu-icu", "Cinevu"),
        "https://nuvio-bookmarks.invalid/movi47-site/manifest.json" to manifest("movi47-site", "Movi47"),
        "https://nuvio-bookmarks.invalid/framextv-pro/manifest.json" to manifest("framextv-pro", "Framextv"),
        "https://nuvio-bookmarks.invalid/zetmoon-live/manifest.json" to manifest("zetmoon-live", "Zetmoon"),
        "https://nuvio-bookmarks.invalid/zxcstream-com/manifest.json" to manifest("zxcstream-com", "Zxcstream"),
        "https://nuvio-bookmarks.invalid/flixeo-tv/manifest.json" to manifest("flixeo-tv", "Flixeo"),
        "https://nuvio-bookmarks.invalid/redflix-ac/manifest.json" to manifest("redflix-ac", "Redflix"),
        "https://nuvio-bookmarks.invalid/vexo-surf/manifest.json" to manifest("vexo-surf", "Vexo"),
        "https://nuvio-bookmarks.invalid/netprime-me/manifest.json" to manifest("netprime-me", "Netprime"),
    )

    fun response(url: String): String? = manifests[url]

    private val websites = mapOf(
        "https://nuvio-bookmarks.invalid/cinejoy-pk/manifest.json" to "https://cinejoy.pk",
        "https://nuvio-bookmarks.invalid/bingebang-sx/manifest.json" to "https://bingebang.sx",
        "https://nuvio-bookmarks.invalid/watched-cx/manifest.json" to "https://watched.cx/home",
        "https://nuvio-bookmarks.invalid/allflix-org/manifest.json" to "https://allflix.org",
        "https://nuvio-bookmarks.invalid/daoban-lol/manifest.json" to "https://daoban.lol",
        "https://nuvio-bookmarks.invalid/cineshine-org/manifest.json" to "https://cineshine.org",
        "https://nuvio-bookmarks.invalid/cinebros-net/manifest.json" to "https://cinebros.net",
        "https://nuvio-bookmarks.invalid/moviepal-cc/manifest.json" to "https://moviepal.cc",
        "https://nuvio-bookmarks.invalid/nexa-mov/manifest.json" to "https://nexa.mov",
        "https://nuvio-bookmarks.invalid/sleepy-lat/manifest.json" to "https://sleepy.lat",
        "https://nuvio-bookmarks.invalid/reelix-ac/manifest.json" to "https://reelix.ac",
        "https://nuvio-bookmarks.invalid/fprime-at/manifest.json" to "https://fprime.at",
        "https://nuvio-bookmarks.invalid/movieorca-bz/manifest.json" to "https://movieorca.bz",
        "https://nuvio-bookmarks.invalid/zenox-lol/manifest.json" to "https://zenox.lol",
        "https://nuvio-bookmarks.invalid/atlantic-bz/manifest.json" to "https://atlantic.bz",
        "https://nuvio-bookmarks.invalid/vivarium-st/manifest.json" to "https://vivarium.st",
        "https://nuvio-bookmarks.invalid/novahd-cc/manifest.json" to "https://novahd.cc",
        "https://nuvio-bookmarks.invalid/ghostflix-st/manifest.json" to "https://ghostflix.st",
        "https://nuvio-bookmarks.invalid/flystream-net/manifest.json" to "https://flystream.net",
        "https://nuvio-bookmarks.invalid/rivo-st/manifest.json" to "https://rivo.st",
        "https://nuvio-bookmarks.invalid/cinevu-icu/manifest.json" to "https://cinevu.icu",
        "https://nuvio-bookmarks.invalid/movi47-site/manifest.json" to "https://movi47.site/home",
        "https://nuvio-bookmarks.invalid/framextv-pro/manifest.json" to "https://framextv.pro",
        "https://nuvio-bookmarks.invalid/zetmoon-live/manifest.json" to "https://zetmoon.live",
        "https://nuvio-bookmarks.invalid/zxcstream-com/manifest.json" to "https://zxcstream.com",
        "https://nuvio-bookmarks.invalid/flixeo-tv/manifest.json" to "https://flixeo.tv/home",
        "https://nuvio-bookmarks.invalid/redflix-ac/manifest.json" to "https://redflix.ac",
        "https://nuvio-bookmarks.invalid/vexo-surf/manifest.json" to "https://vexo.surf",
        "https://nuvio-bookmarks.invalid/netprime-me/manifest.json" to "https://netprime.me",
    )

    fun websiteUrl(url: String): String? = websites[url]



    fun manifest(
        id: String,
        name: String,
    ): String = buildJsonObject {
        put("id", "app.nuvio.bookmark.$id")
        put("name", name)
        put("version", "1.0.0")
        put("description", "Installable website bookmark. Native streaming not verified.")
        put("types", buildJsonArray {})
        put("resources", buildJsonArray {})
        put("catalogs", buildJsonArray {})
    }.toString()
}
