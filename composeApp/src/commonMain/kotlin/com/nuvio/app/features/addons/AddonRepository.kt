package com.nuvio.app.features.addons

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.isAnonymous
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

@Serializable
private data class AddonRow(
    val url: String,
    val name: String? = null,
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

@Serializable
private data class AddonPushItem(
    val url: String,
    val name: String = "",
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

private const val ADDON_PUSH_DEBOUNCE_MS = 500L

private val DEFAULT_STREAMING_ADDON_MANIFESTS = listOf(
    "https://watchhub.strem.io/manifest.json",
    "https://caching.stremio.net/publicdomainmovies.now.sh/manifest.json",
)

object AddonRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AddonRepository")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _uiState = MutableStateFlow(AddonsUiState())
    val uiState: StateFlow<AddonsUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var currentProfileId: Int = 1
    private val activeRefreshJobs = mutableMapOf<String, Job>()
    private val pushJobsByProfile = mutableMapOf<Int, Job>()


    internal fun customAddonProfileId(): Int =
        currentProfileId

    fun initialize() {
        val effectiveProfileId = resolveEffectiveProfileId(ProfileRepository.activeProfileId)
        if (initialized) return
        initialized = true
        currentProfileId = effectiveProfileId
        log.d { "initialize() — loading local addons for profile $currentProfileId" }

        val storedUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(currentProfileId))
        val enabledByUrl = loadLocalEnabledStates()
        log.d { "initialize() — local addon count: ${storedUrls.size}" }
        if (storedUrls.isEmpty()) return

        val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
        _uiState.value = AddonsUiState(
            addons = storedUrls.map { manifestUrl ->
                existingByUrl[manifestUrl].toPendingAddon(
                    manifestUrl = manifestUrl,
                    enabled = enabledByUrl[manifestUrl],
                )
            },
        )

        storedUrls.forEach { manifestUrl ->
            val existing = existingByUrl[manifestUrl]
            val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == manifestUrl }
            if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                refreshAddon(manifestUrl)
            }
        }
    }

    fun areDefaultStreamingAddonsInitialized(profileId: Int): Boolean =
        AddonStorage.loadDefaultStreamingAddonsInitialized(resolveEffectiveProfileId(profileId))

    fun setDefaultStreamingAddonsInitialized(profileId: Int, initialized: Boolean) {
        AddonStorage.saveDefaultStreamingAddonsInitialized(
            resolveEffectiveProfileId(profileId),
            initialized,
        )
    }

    suspend fun seedDefaultStreamingAddonsIfNeeded(profileId: Int): Boolean {
        if (!AuthRepository.state.value.isAnonymous) return false
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            log.i { "Skipping default addon seeding for a secondary profile sharing primary addons" }
            return false
        }

        if (!initialized) initialize()
        val effectiveProfileId = resolveEffectiveProfileId(profileId)
        if (areDefaultStreamingAddonsInitialized(effectiveProfileId)) return false

        currentProfileId = effectiveProfileId
        var installedCount = 0

        for (manifestUrl in DEFAULT_STREAMING_ADDON_MANIFESTS) {
            if (_uiState.value.addons.any { it.manifestUrl == manifestUrl }) continue

            try {
                val manifest = withContext(Dispatchers.Default) {
                    val payload = fetchAddonResponseText(manifestUrl)
                    AddonManifestParser.parse(
                        manifestUrl = manifestUrl,
                        payload = payload,
                    )
                }

                val providesStreams = manifest.resources.any { it.name == "stream" }
                if (!providesStreams || manifest.behaviorHints.configurationRequired) {
                    log.w { "Skipping default addon that is not a ready-to-use stream provider: $manifestUrl" }
                    continue
                }

                _uiState.update { current ->
                    if (current.addons.any { it.manifestUrl == manifestUrl }) {
                        current
                    } else {
                        current.copy(
                            addons = current.addons + ManagedAddon(
                                manifestUrl = manifestUrl,
                                manifest = manifest,
                                isRefreshing = false,
                                errorMessage = null,
                            ),
                        )
                    }
                }
                installedCount++
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w(error) { "Unable to install default streaming addon: $manifestUrl" }
            }
        }

        if (installedCount > 0) persist()

        val allDefaultsPresent = DEFAULT_STREAMING_ADDON_MANIFESTS.all { manifestUrl ->
            _uiState.value.addons.any { it.manifestUrl == manifestUrl }
        }
        if (!allDefaultsPresent) {
            log.w { "Some default streaming addons are unavailable; initialization will retry later" }
            return false
        }

        setDefaultStreamingAddonsInitialized(effectiveProfileId, true)
        log.i { "Default streaming addons are ready for profile $effectiveProfileId (newly installed: $installedCount)" }
        return installedCount > 0
    }

    fun onProfileChanged(profileId: Int) {
        val effectiveProfileId = resolveEffectiveProfileId(profileId)
        if (effectiveProfileId == currentProfileId && initialized) return
        cancelActiveRefreshes()
        currentProfileId = effectiveProfileId
        initialized = false
        _uiState.value = AddonsUiState()
    }

    fun clearLocalState() {
        cancelActiveRefreshes()
        pushJobsByProfile.values.forEach(Job::cancel)
        pushJobsByProfile.clear()
        currentProfileId = 1
        initialized = false
        _uiState.value = AddonsUiState()
    }

    suspend fun pullFromServer(profileId: Int) {
        currentProfileId = resolveEffectiveProfileId(profileId)
        log.i { "pullFromServer() — profileId=$profileId, initialized=$initialized" }
        runCatching {
            val rows = SupabaseProvider.client.postgrest
                .from("addons")
                .select {
                    filter { eq("profile_id", currentProfileId) }
                    order("sort_order", Order.ASCENDING)
                }
                .decodeList<AddonRow>()

            val rowsByUrl = linkedMapOf<String, AddonRow>()
            rows.forEach { row ->
                val manifestUrl = ensureManifestSuffix(row.url)
                if (!rowsByUrl.containsKey(manifestUrl)) {
                    rowsByUrl[manifestUrl] = row.copy(url = manifestUrl)
                }
            }

            val localCustomUrls = AddonStorage
                .loadInstalledAddonUrls(currentProfileId)
                .filter(CustomAddonManifest::isCustomUrl)

            val localEnabledStates = loadLocalEnabledStates()

            val urls = (
                rowsByUrl.keys.filterNot(
                    CustomAddonManifest::isCustomUrl
                ) + localCustomUrls
            ).distinct()
            log.i { "pullFromServer() — server returned ${rows.size} addons" }
            urls.forEachIndexed { i, u -> log.d { "  server[$i]: $u" } }

            val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
            _uiState.value = AddonsUiState(
                addons = urls.map { url ->
                    val row = rowsByUrl[url]
                    existingByUrl[url].toPendingAddon(
                        manifestUrl = url,
                        userSetName = row?.name?.takeIf { it.isNotBlank() },
                        enabled = if (
                            CustomAddonManifest.isCustomUrl(url)
                        ) {
                            localEnabledStates[url] ?: true
                        } else {
                            row?.enabled
                        },
                    )
                },
            )
            persist()
            urls.forEach { url ->
                val existing = existingByUrl[url]
                val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == url }
                if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                    refreshAddon(url)
                }
            }
            initialized = true
            log.i { "pullFromServer() — applied ${urls.size} addons to state" }
        }.onFailure { e ->
            log.e(e) { "pullFromServer() — FAILED" }
        }
    }

    suspend fun awaitManifestsLoaded() {
        if (_uiState.value.addons.isEmpty()) return
        uiState.first { state ->
            state.addons.isEmpty() ||
                state.addons.any { it.manifest != null } ||
                state.addons.none { it.isRefreshing }
        }
    }


    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    suspend fun createCustomAddon(
        name: String,
        websiteUrl: String,
        directVideo: Boolean = false,
        posterUrl: String = "",
    ): AddAddonResult {
        if (!initialized) initialize()

        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(
                getString(Res.string.profile_primary_addons_required)
            )
        }

        val address = websiteUrl.trim()

        val directMedia = directVideo || runCatching {
            io.ktor.http.Url(address).encodedPath.lowercase().let {
                it.endsWith(".mp4") || it.endsWith(".m3u8")
            } && address.startsWith("https://")
        }.getOrDefault(false)

        if (!directMedia) {
            when (val detection = CustomAddonDetector.detect(address)) {
                is CustomAddonDetector.Detection.AddonManifest ->
                    return addAddon(detection.manifestUrl)

                is CustomAddonDetector.Detection.CatalogSource ->
                    return addAddon(detection.sourceManifestUrl)

                CustomAddonDetector.Detection.Bookmark -> {
                    // Double check: maybe the detector failed on Android but the host is known.
                    // Try to match the host against our known sources.
                    val parsed = runCatching { io.ktor.http.Url(address) }.getOrNull()
                    if (parsed != null) {
                        val manifest = WebsiteCatalogAddons.manifestForDeepLink(parsed.host, parsed.encodedPath)
                            ?: FreeFilmAddons.manifestForSource(address)
                        if (manifest != null) return addAddon(manifest)
                    }
                }
            }

            // Best-effort: try to extract a playable video from the page
            // itself before falling back to a plain website bookmark.
            val extracted = try {
                CustomAddonExtractor.extract(
                    id = kotlin.uuid.Uuid.random().toString(),
                    pageUrl = address,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // If the URL looks like a website, we want to know *why* it failed.
                // We'll return an error instead of silently falling back to a bookmark.
                return AddAddonResult.Error("Failed to extract video: ${error.message}")
            }
            if (extracted != null) {
                return installExtractedAddon(extracted)
            }
        }

        val profileId = currentProfileId
        val id = kotlin.uuid.Uuid.random().toString()
        val storageId = CustomAddonManifest.profileStorageId(
            profileId, id
        )
        val manifestUrl = CustomAddonManifest.manifestUrl(id)

        return try {
            val payload = CustomAddonManifest.generate(id, name, websiteUrl, directMedia, posterUrl)

            val manifest = AddonManifestParser.parse(
                manifestUrl = manifestUrl,
                payload = payload,
            )

            if (currentProfileId != profileId) {
                return AddAddonResult.Error("Active profile changed")
            }

            AddonStorage.saveCustomAddonDefinition(
                storageId, payload
            )

            _uiState.update { current ->
                current.copy(
                    addons = current.addons + ManagedAddon(
                        manifestUrl = manifestUrl,
                        manifest = manifest,
                        isRefreshing = false,
                        errorMessage = null,
                    ),
                )
            }

            persist()
            AddAddonResult.Success(manifest)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AddAddonResult.Error(
                error.message ?: "Unable to create custom addon"
            )
        }
    }

    /**
     * Persists an addon manifest produced by CustomAddonExtractor and adds it
     * to the current profile's addon list. Mirrors the bookmark-install path
     * but with a real catalog/meta/stream triple, so the extracted video shows
     * on Home and plays in the built-in player.
     */
    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    private suspend fun installExtractedAddon(payload: String): AddAddonResult {
        val profileId = currentProfileId
        val id = kotlin.uuid.Uuid.random().toString()
        val storageId = CustomAddonManifest.profileStorageId(profileId, id)
        val manifestUrl = CustomAddonManifest.manifestUrl(id)

        return try {
            val manifest = AddonManifestParser.parse(
                manifestUrl = manifestUrl,
                payload = payload,
            )

            if (currentProfileId != profileId) {
                return AddAddonResult.Error("Active profile changed")
            }

            AddonStorage.saveCustomAddonDefinition(storageId, payload)

            _uiState.update { current ->
                current.copy(
                    addons = current.addons + ManagedAddon(
                        manifestUrl = manifestUrl,
                        manifest = manifest,
                        isRefreshing = false,
                        errorMessage = null,
                    ),
                )
            }

            persist()
            AddAddonResult.Success(manifest)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AddAddonResult.Error(
                error.message ?: "Unable to install extracted addon"
            )
        }
    }

    suspend fun addAddon(rawUrl: String): AddAddonResult {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        log.i { "addAddon() — rawUrl=$rawUrl" }
        val manifestUrl = try {
            normalizeManifestUrl(rawUrl)
        } catch (error: IllegalArgumentException) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_invalid_url))
        }

        if (_uiState.value.addons.any { it.manifestUrl == manifestUrl }) {
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }

        val manifest = try {
            withContext(Dispatchers.Default) {
                val payload = fetchAddonResponseText(manifestUrl)
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }
        } catch (error: Throwable) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_load_manifest_failed))
        }

        _uiState.update { current ->
            current.copy(
                addons = current.addons + ManagedAddon(
                    manifestUrl = manifestUrl,
                    manifest = manifest,
                    isRefreshing = false,
                    errorMessage = null,
                ),
            )
        }
        persist()
        pushToServer()
        return AddAddonResult.Success(manifest)
    }

    fun removeAddon(manifestUrl: String) {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        log.i { "removeAddon() — $manifestUrl" }
        var changed = false
        _uiState.update { current ->
            val updatedAddons = current.addons.filterNot { it.manifestUrl == manifestUrl }
            changed = updatedAddons.size != current.addons.size
            if (changed) current.copy(addons = updatedAddons) else current
        }
        if (!changed) return
        if (CustomAddonManifest.isCustomUrl(manifestUrl)) {
            val id = manifestUrl
                .removePrefix("https://nuvio-custom.invalid/")
                .removeSuffix("/manifest.json")

            AddonStorage.removeCustomAddonDefinition(
                CustomAddonManifest.profileStorageId(
                    currentProfileId, id
                )
            )
        }
        persist()
        pushToServer()
    }

    fun moveAddon(fromIndex: Int, toIndex: Int) {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        var changed = false
        _uiState.update { current ->
            val addons = current.addons
            if (
                fromIndex !in addons.indices ||
                toIndex !in addons.indices ||
                fromIndex == toIndex
            ) {
                return@update current
            }

            val reordered = addons.toMutableList()
            val movingAddon = reordered.removeAt(fromIndex)
            reordered.add(toIndex, movingAddon)
            changed = true
            current.copy(addons = reordered)
        }
        if (!changed) return
        persist()
        pushToServer()
    }

    fun setAddonEnabled(manifestUrl: String, enabled: Boolean) {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        var shouldRefresh = false
        var changed = false
        _uiState.update { current ->
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl != manifestUrl || addon.enabled == enabled) {
                        addon
                    } else {
                        changed = true
                        shouldRefresh = enabled && !addon.isRefreshing
                        addon.copy(enabled = enabled)
                    }
                },
            )
        }
        if (!changed) return
        persist()
        pushToServer()
        if (shouldRefresh) {
            refreshAddon(manifestUrl, forceRefresh = true)
        }
    }

    fun refreshAll() {
        _uiState.value.addons.filter { it.enabled }.distinctBy { it.manifestUrl }.forEach { addon ->
            refreshAddon(
                manifestUrl = addon.manifestUrl,
                forceRefresh = true,
            )
        }
    }

    fun refreshAddon(
        manifestUrl: String,
        forceRefresh: Boolean = false,
    ) {
        val existingJob = activeRefreshJobs[manifestUrl]
        if (existingJob?.isActive == true) return

        val refreshProfileId = currentProfileId
        markRefreshing(manifestUrl)
        var refreshJob: Job? = null
        refreshJob = scope.launch {
            try {
                val result = runCatching {
                    val payload = fetchAddonResponseText(
                        url = manifestUrl,
                        forceRefresh = forceRefresh,
                    )
                    AddonManifestParser.parse(
                        manifestUrl = manifestUrl,
                        payload = payload,
                    )
                }

                result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                if (currentProfileId != refreshProfileId) return@launch

                _uiState.update { current ->
                    current.copy(
                        addons = current.addons.map { addon ->
                            if (addon.manifestUrl != manifestUrl) {
                                addon
                            } else {
                                result.fold(
                                    onSuccess = { manifest ->
                                        addon.copy(
                                            manifest = manifest,
                                            isRefreshing = false,
                                            errorMessage = null,
                                        )
                                    },
                                    onFailure = { error ->
                                        addon.copy(
                                            isRefreshing = false,
                                            errorMessage = error.message ?: getString(Res.string.addon_load_manifest_failed),
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
            } finally {
                if (activeRefreshJobs[manifestUrl] === refreshJob) {
                    activeRefreshJobs.remove(manifestUrl)
                }
            }
        }
        activeRefreshJobs[manifestUrl] = refreshJob
    }

    private fun pushToServer() {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        if (AuthRepository.state.value.isAnonymous) {
            log.d { "Skipping remote addon push for anonymous profile $currentProfileId; changes are saved locally" }
            return
        }
        val profileId = currentProfileId
        val addons = _uiState.value.addons
            .filterNot {
                CustomAddonManifest.isCustomUrl(it.manifestUrl)
            }
            .distinctBy { it.manifestUrl }
            .mapIndexed { index, addon ->
                AddonPushItem(
                    url = addon.manifestUrl,
                    name = addon.userSetName?.takeIf { it.isNotBlank() } ?: addon.manifest?.name ?: "",
                    enabled = addon.enabled,
                    sortOrder = index,
                )
            }
        pushJobsByProfile[profileId]?.cancel()
        var pushJob: Job? = null
        pushJob = scope.launch {
            try {
                delay(ADDON_PUSH_DEBOUNCE_MS)
                log.d { "pushToServer() — profileId=$profileId, pushing ${addons.size} addons" }
                val params = buildJsonObject {
                    put("p_profile_id", profileId)
                    put("p_addons", json.encodeToJsonElement(addons))
                    putSyncOriginClientId()
                }
                SupabaseProvider.client.postgrest.rpc("sync_push_addons", params)
                log.d { "pushToServer() — success" }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.e(error) { "pushToServer() — FAILED" }
            } finally {
                if (pushJobsByProfile[profileId] === pushJob) {
                    pushJobsByProfile.remove(profileId)
                }
            }
        }
        pushJobsByProfile[profileId] = pushJob
    }

    private fun markRefreshing(manifestUrl: String) {
        _uiState.update { current ->
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl == manifestUrl) {
                        addon.copy(
                            isRefreshing = true,
                            errorMessage = null,
                        )
                    } else {
                        addon
                    }
                },
            )
        }
    }

    private fun persist() {
        val addons = _uiState.value.addons
        AddonStorage.saveInstalledAddonUrls(
            currentProfileId,
            dedupeManifestUrls(addons.map { it.manifestUrl }),
        )
        AddonStorage.saveAddonEnabledStates(
            currentProfileId,
            addons.associate { it.manifestUrl to it.enabled },
        )
    }

    private fun loadLocalEnabledStates(): Map<String, Boolean> =
        AddonStorage.loadAddonEnabledStates(currentProfileId)
            .mapKeys { (url, _) -> ensureManifestSuffix(url) }

    private fun cancelActiveRefreshes() {
        activeRefreshJobs.values.forEach(Job::cancel)
        activeRefreshJobs.clear()
    }

    private fun resolveEffectiveProfileId(profileId: Int): Int {
        val active = ProfileRepository.state.value.activeProfile
        return if (active != null && active.profileIndex != 1 && active.usesPrimaryAddons) 1 else profileId
    }

    private fun isUsingPrimaryAddonsFromSecondaryProfile(): Boolean {
        val active = ProfileRepository.state.value.activeProfile
        return active != null && active.profileIndex != 1 && active.usesPrimaryAddons
    }
}

private fun ManagedAddon?.toPendingAddon(
    manifestUrl: String,
    userSetName: String? = null,
    enabled: Boolean? = null,
): ManagedAddon =
    when {
        this == null -> ManagedAddon(
            manifestUrl = manifestUrl,
            isRefreshing = enabled ?: true,
            userSetName = userSetName,
            enabled = enabled ?: true,
        )
        manifest != null -> copy(
            manifestUrl = manifestUrl,
            isRefreshing = false,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        isRefreshing -> copy(
            manifestUrl = manifestUrl,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        else -> copy(
            manifestUrl = manifestUrl,
            isRefreshing = enabled ?: this.enabled,
            errorMessage = null,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
    }

private fun dedupeManifestUrls(urls: List<String>): List<String> =
    urls.map(::ensureManifestSuffix).distinct()

private fun ensureManifestSuffix(url: String): String {
    val path = url.substringBefore("?").trimEnd('/')
    val query = url.substringAfter("?", "")
    val withSuffix = if (path.endsWith("/manifest.json")) path else "$path/manifest.json"
    return if (query.isEmpty()) withSuffix else "$withSuffix?$query"
}

private fun normalizeManifestUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    require(trimmed.isNotEmpty()) { runBlocking { getString(Res.string.addons_error_enter_url) } }

    val normalizedScheme = when {
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("stremio://") -> "https://${trimmed.removePrefix("stremio://")}"
        else -> "https://$trimmed"
    }

    val withoutFragment = normalizedScheme.substringBefore("#")
    val query = withoutFragment.substringAfter("?", "")
    val path = withoutFragment.substringBefore("?").trimEnd('/')
    WebsiteCatalogAddons.manifestForSource(path)?.let { return it }
    FreeFilmAddons.manifestForSource(path)?.let { return it }
    val manifestPath = if (path.endsWith("/manifest.json")) {
        path
    } else {
        "$path/manifest.json"
    }

    return if (query.isEmpty()) manifestPath else "$manifestPath?$query"
}
