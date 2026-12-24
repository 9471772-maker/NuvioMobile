package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.catalog.CatalogTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class HomeCatalogDefinitionTest {
    private val definition = HomeCatalogDefinition(
        key = "addon:movie:popular",
        defaultTitle = "Popular - Movie",
        catalogName = "Popular",
        addonName = "Addon",
        manifestUrl = "https://example.com/manifest.json",
        type = "movie",
        catalogId = "popular",
        supportsPagination = true,
        descriptorSignature = "signature",
    )

    @Test
    fun `website catalog can open its search with an empty preview`() {
        val section = HomeCatalogSection(
            key = "xhamster",
            title = "xHamster",
            subtitle = "xHamster",
            addonName = "xHamster",
            target = CatalogTarget.Addon("https://www.xhamster.com/search/new/manifest.json", "movie", "website"),
            items = emptyList(),
        )
        assertTrue(section.canOpenCatalog(previewLimit = 10))
    }

    @Test
    fun `shows the type suffix by default`() {
        assertEquals("Popular - Movie", definition.titleFor(showCatalogType = true))
    }

    @Test
    fun `omits the type suffix when disabled`() {
        assertEquals("Popular", definition.titleFor(showCatalogType = false))
    }

    @Test
    fun `addon refresh signature tracks unresolved terminal and loaded manifest states`() {
        val pendingAddon = ManagedAddon(
            manifestUrl = "https://example.test/manifest.json",
            isRefreshing = true,
        )
        val failedAddon = pendingAddon.copy(
            isRefreshing = false,
            errorMessage = "Timed out",
        )
        val loadedAddon = pendingAddon.copy(
            manifest = AddonManifest(
                id = "addon",
                name = "Addon",
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "meta", types = listOf("movie"))),
                types = listOf("movie"),
                catalogs = emptyList(),
                transportUrl = pendingAddon.manifestUrl,
            ),
            isRefreshing = false,
        )

        val pendingSignature = buildAddonCatalogRefreshSignature(listOf(pendingAddon))
        val failedSignature = buildAddonCatalogRefreshSignature(listOf(failedAddon))
        val loadedSignature = buildAddonCatalogRefreshSignature(listOf(loadedAddon))

        assertTrue(pendingSignature.isNotEmpty())
        assertNotEquals(pendingSignature, failedSignature)
        assertNotEquals(pendingSignature, loadedSignature)
        assertNotEquals(failedSignature, loadedSignature)
        assertEquals(loadedSignature, buildAddonCatalogRefreshSignature(listOf(loadedAddon.copy(isRefreshing = true))))
        assertEquals(loadedSignature, buildAddonCatalogRefreshSignature(listOf(loadedAddon.copy(errorMessage = "Timed out"))))
    }
    @Test
    fun `manifest catalog additions and removals change refresh signature`() {
        val url = "https://example.test/manifest.json"
        val manifest = AddonManifest(
            id = "dynamic",
            name = "Dynamic",
            description = "",
            version = "1.0.0",
            resources = emptyList(),
            types = listOf("movie"),
            catalogs = listOf(AddonCatalog(type = "movie", id = "website-a", name = "Website A", extra = emptyList())),
            transportUrl = url,
        )
        val addon = ManagedAddon(manifestUrl = url, manifest = manifest)
        val added = addon.copy(manifest = manifest.copy(catalogs = manifest.catalogs +
            AddonCatalog(type = "movie", id = "website-b", name = "Website B", extra = emptyList())))
        val removed = addon.copy(manifest = manifest.copy(catalogs = emptyList()))
        val original = buildAddonCatalogRefreshSignature(listOf(addon))
        assertNotEquals(original, buildAddonCatalogRefreshSignature(listOf(added)))
        assertNotEquals(original, buildAddonCatalogRefreshSignature(listOf(removed)))
        assertTrue(buildAddonCatalogRefreshSignature(listOf(addon.copy(enabled = false))).isEmpty())
    }
}
