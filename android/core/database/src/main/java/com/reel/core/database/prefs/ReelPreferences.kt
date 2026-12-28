package com.reel.core.database.prefs

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.reelDataStore by preferencesDataStore(name = "reel_prefs")

@Singleton
class ReelPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ACTIVE_SITE_KEY = stringPreferencesKey("active_site_key")
        val TMDB_BASE_URL = stringPreferencesKey("tmdb_base_url")
        val TMDB_IMAGE_BASE_URL = stringPreferencesKey("tmdb_image_base_url")
        val TMDB_API_KEY = stringPreferencesKey("tmdb_api_key")
        val DOUBAN_HOT_ENABLED = booleanPreferencesKey("douban_hot_enabled")
        val SPIDER_WARNING_ACCEPTED = booleanPreferencesKey("spider_warning_accepted")
        val SEARCH_HISTORY = stringPreferencesKey("search_history_v1")
        val SEARCH_HISTORY_LIBRARY = stringPreferencesKey("search_history_library_v1")
        val SEARCH_HISTORY_SHORT_DRAMA = stringPreferencesKey("search_history_short_drama_v1")
        val HOME_SECTION_PREFS = stringPreferencesKey("home_section_prefs_v1")
        val TV_HOME_SECTION_PREFS = stringPreferencesKey("tv_home_section_prefs_v1")
        val TV_LAUNCH_DIRECTLY_TO_LIVE = booleanPreferencesKey("tv_launch_directly_to_live")
        val TV_LIVE_CHANNEL_UP_IS_NEXT = booleanPreferencesKey("tv_live_channel_up_is_next")
        val TV_AUDIO_PASSTHROUGH_ENABLED = booleanPreferencesKey("tv_audio_passthrough_enabled")
        val TV_VOICE_ENHANCE_ENABLED = booleanPreferencesKey("tv_voice_enhance_enabled")
        val TV_LAST_LIVE_CHANNEL_URL = stringPreferencesKey("tv_last_live_channel_url")
        val TV_FAVORITE_LIVE_CHANNEL_URLS = stringSetPreferencesKey("tv_favorite_live_channel_urls")
        val ACTIVE_LIVE_SOURCE_ID = stringPreferencesKey("active_live_source_id")
        val HOME_SECTION_PREFS_UPDATED_AT = longPreferencesKey("home_section_prefs_updated_at")
        val TV_HOME_SECTION_PREFS_UPDATED_AT = longPreferencesKey("tv_home_section_prefs_updated_at")
        val SYNC_ENABLED = booleanPreferencesKey("lan_sync_enabled")
        val SYNC_DEVICE_ID = stringPreferencesKey("lan_sync_device_id")
        val SYNC_DEVICE_NAME = stringPreferencesKey("lan_sync_device_name")
        val SYNC_FAMILY_ID = stringPreferencesKey("lan_sync_family_id")
        val SYNC_FAMILY_SECRET = stringPreferencesKey("lan_sync_family_secret")
        val SYNC_TOMBSTONES_HISTORY = stringPreferencesKey("lan_sync_tombstones_history")
        val SYNC_TOMBSTONES_WATCHLIST = stringPreferencesKey("lan_sync_tombstones_watchlist")
        val SYNC_TOMBSTONES_SOURCES = stringPreferencesKey("lan_sync_tombstones_sources")
        val SYNC_KNOWN_FAMILY_PEERS = stringPreferencesKey("lan_sync_known_family_peers")
        val UPDATE_MIRRORS_JSON = stringPreferencesKey("update_remote_mirrors_v1")
        val VOD_PREFETCH_ENABLED = booleanPreferencesKey("vod_hls_prefetch_enabled")
        val HLS_AD_FILTER_ENABLED = booleanPreferencesKey("vod_hls_ad_filter_enabled")
        val AD_SITE_PENALTIES = stringPreferencesKey("ad_site_penalties_v1")
        val TV_ELDER_MODE_ENABLED = booleanPreferencesKey("tv_elder_mode_enabled")
        val SUBTITLE_FONT_SIZE_SP = androidx.datastore.preferences.core.floatPreferencesKey("subtitle_font_size_sp")
        val SUBTITLE_BOTTOM_PADDING_DP = androidx.datastore.preferences.core.floatPreferencesKey("subtitle_bottom_padding_dp")
        val SUBTITLE_BG_ALPHA = androidx.datastore.preferences.core.floatPreferencesKey("subtitle_bg_alpha")
        val NIGHT_MODE_ENABLED = booleanPreferencesKey("player_night_mode_enabled")
        val PHONE_VOICE_ENHANCE_ENABLED = booleanPreferencesKey("phone_voice_enhance_enabled")
        val SYNC_TOMBSTONES_CUSTOM_LISTS = stringPreferencesKey("lan_sync_tombstones_custom_lists")
    }

    val activeSiteKey: Flow<String?> = context.reelDataStore.data.map { it[Keys.ACTIVE_SITE_KEY] }

    val tmdbBaseUrl: Flow<String> = context.reelDataStore.data.map {
        it[Keys.TMDB_BASE_URL]?.takeIf(String::isNotBlank) ?: DEFAULT_TMDB_BASE_URL
    }

    val tmdbImageBaseUrl: Flow<String> = context.reelDataStore.data.map {
        it[Keys.TMDB_IMAGE_BASE_URL]?.takeIf(String::isNotBlank) ?: DEFAULT_TMDB_IMAGE_URL
    }

    val tmdbApiKey: Flow<String> = context.reelDataStore.data.map {
        it[Keys.TMDB_API_KEY].orEmpty()
    }

    val doubanHotEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.DOUBAN_HOT_ENABLED] ?: false
    }

    val spiderWarningAccepted: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.SPIDER_WARNING_ACCEPTED] ?: false
    }

    private fun searchHistoryKey(scope: String): Preferences.Key<String> = when (scope) {
        "library" -> Keys.SEARCH_HISTORY_LIBRARY
        "short_drama" -> Keys.SEARCH_HISTORY_SHORT_DRAMA
        else -> Keys.SEARCH_HISTORY
    }

    val searchHistory: Flow<List<String>> = observeSearchHistory("home")

    fun observeSearchHistory(scope: String = "home"): Flow<List<String>> {
        val key = searchHistoryKey(scope)
        return context.reelDataStore.data.map { prefs ->
            prefs[key].orEmpty()
                .split("\u001F")
                .map { it.trim() }
                .filter { it.isNotBlank() }
        }
    }

    suspend fun addSearchHistory(keyword: String, scope: String = "home") {
        val kw = keyword.trim()
        if (kw.isBlank()) return
        val key = searchHistoryKey(scope)
        context.reelDataStore.edit { prefs ->
            val existing = prefs[key].orEmpty()
                .split("\u001F")
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.equals(kw, ignoreCase = true) }
            val updated = (listOf(kw) + existing).take(20)
            prefs[key] = updated.joinToString("\u001F")
        }
    }

    suspend fun removeSearchHistory(keyword: String, scope: String = "home") {
        val key = searchHistoryKey(scope)
        context.reelDataStore.edit { prefs ->
            val updated = prefs[key].orEmpty()
                .split("\u001F")
                .map { it.trim() }
                .filter { it.isNotBlank() && it != keyword }
            prefs[key] = updated.joinToString("\u001F")
        }
    }

    suspend fun clearSearchHistory(scope: String = "home") {
        val key = searchHistoryKey(scope)
        context.reelDataStore.edit { it.remove(key) }
    }

    val homeSectionPrefs: Flow<List<com.reel.core.model.HomeSectionPref>> = context.reelDataStore.data.map { prefs ->
        val raw = prefs[Keys.HOME_SECTION_PREFS].orEmpty()
        val defaults = com.reel.core.model.HomeSectionDefaults.DEFAULT_SECTIONS
        if (raw.isBlank()) return@map defaults
        val parsed = raw.split("|").mapNotNull { token ->
            val parts = token.split(":")
            val id = parts.getOrNull(0)?.trim().orEmpty()
            val enabled = parts.getOrNull(1) != "0"
            val def = defaults.firstOrNull { it.id == id } ?: return@mapNotNull null
            def.copy(enabled = enabled)
        }
        val missing = defaults.filter { def -> parsed.none { it.id == def.id } }
        parsed + missing
    }

    suspend fun saveHomeSectionPrefs(sections: List<com.reel.core.model.HomeSectionPref>) {
        val encoded = sections.joinToString("|") { "${it.id}:${if (it.enabled) "1" else "0"}" }
        context.reelDataStore.edit {
            it[Keys.HOME_SECTION_PREFS] = encoded
            it[Keys.HOME_SECTION_PREFS_UPDATED_AT] = System.currentTimeMillis()
        }
    }

    suspend fun resetHomeSectionPrefs() {
        context.reelDataStore.edit { it.remove(Keys.HOME_SECTION_PREFS) }
    }

    suspend fun getTmdbBaseUrl(): String = tmdbBaseUrl.first()
    suspend fun getTmdbImageBaseUrl(): String = tmdbImageBaseUrl.first()
    suspend fun getTmdbApiKey(): String = tmdbApiKey.first()
    suspend fun isDoubanHotEnabled(): Boolean = doubanHotEnabled.first()

    suspend fun setActiveSiteKey(key: String) {
        context.reelDataStore.edit { it[Keys.ACTIVE_SITE_KEY] = key }
    }

    suspend fun clearActiveSiteKey() {
        context.reelDataStore.edit { it.remove(Keys.ACTIVE_SITE_KEY) }
    }

    suspend fun setTmdbConfig(baseUrl: String, imageBaseUrl: String, apiKey: String) {
        context.reelDataStore.edit {
            it[Keys.TMDB_BASE_URL] = baseUrl.trim().trimEnd('/')
            it[Keys.TMDB_IMAGE_BASE_URL] = imageBaseUrl.trim().trimEnd('/')
            it[Keys.TMDB_API_KEY] = apiKey.trim()
        }
    }

    suspend fun setDoubanHotEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.DOUBAN_HOT_ENABLED] = enabled }
    }

    suspend fun setSpiderWarningAccepted(accepted: Boolean) {
        context.reelDataStore.edit { it[Keys.SPIDER_WARNING_ACCEPTED] = accepted }
    }

    // --- TV-specific preferences (isolated from phone defaults) ---

    val tvHomeSectionPrefs: Flow<List<com.reel.core.model.HomeSectionPref>> = context.reelDataStore.data.map { prefs ->
        val raw = prefs[Keys.TV_HOME_SECTION_PREFS].orEmpty()
        val tvDefaults = com.reel.core.model.HomeSectionDefaults.DEFAULT_SECTIONS.map { def ->
            if (def.id == "short_drama") def.copy(enabled = false) else def
        }
        if (raw.isBlank()) return@map tvDefaults
        val parsed = raw.split("|").mapNotNull { token ->
            val parts = token.split(":")
            val id = parts.getOrNull(0)?.trim().orEmpty()
            val enabled = parts.getOrNull(1) != "0"
            val def = tvDefaults.firstOrNull { it.id == id } ?: return@mapNotNull null
            def.copy(enabled = enabled)
        }
        val missing = tvDefaults.filter { def -> parsed.none { it.id == def.id } }
        parsed + missing
    }

    suspend fun saveTvHomeSectionPrefs(
        sections: List<com.reel.core.model.HomeSectionPref>,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        val encoded = sections.joinToString("|") { "${it.id}:${if (it.enabled) "1" else "0"}" }
        context.reelDataStore.edit {
            it[Keys.TV_HOME_SECTION_PREFS] = encoded
            it[Keys.TV_HOME_SECTION_PREFS_UPDATED_AT] = updatedAt
        }
    }

    suspend fun getHomeSectionPrefsUpdatedAt(): Long =
        context.reelDataStore.data.first()[Keys.HOME_SECTION_PREFS_UPDATED_AT] ?: 0L

    suspend fun getTvHomeSectionPrefsUpdatedAt(): Long =
        context.reelDataStore.data.first()[Keys.TV_HOME_SECTION_PREFS_UPDATED_AT] ?: 0L

    suspend fun saveHomeSectionPrefsWithTimestamp(
        sections: List<com.reel.core.model.HomeSectionPref>,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        val encoded = sections.joinToString("|") { "${it.id}:${if (it.enabled) "1" else "0"}" }
        context.reelDataStore.edit {
            it[Keys.HOME_SECTION_PREFS] = encoded
            it[Keys.HOME_SECTION_PREFS_UPDATED_AT] = updatedAt
        }
    }

    val lanSyncEnabled: Flow<Boolean> = context.reelDataStore.data.map { it[Keys.SYNC_ENABLED] ?: true }
    val lanSyncFamilyId: Flow<String> = context.reelDataStore.data.map { it[Keys.SYNC_FAMILY_ID].orEmpty() }
    val lanSyncFamilySecret: Flow<String> = context.reelDataStore.data.map { it[Keys.SYNC_FAMILY_SECRET].orEmpty() }
    val lanSyncDeviceId: Flow<String> = context.reelDataStore.data.map { it[Keys.SYNC_DEVICE_ID].orEmpty() }
    val lanSyncDeviceName: Flow<String> = context.reelDataStore.data.map { it[Keys.SYNC_DEVICE_NAME].orEmpty() }

    suspend fun setLanSyncEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.SYNC_ENABLED] = enabled }
    }

    suspend fun ensureLanSyncDeviceIdentity(defaultName: String): Pair<String, String> {
        val cur = context.reelDataStore.data.first()
        val existingId = cur[Keys.SYNC_DEVICE_ID].orEmpty()
        val existingName = cur[Keys.SYNC_DEVICE_NAME].orEmpty()
        if (existingId.isNotBlank() && existingName.isNotBlank()) return existingId to existingName
        val newId = existingId.ifBlank { java.util.UUID.randomUUID().toString().replace("-", "").take(12) }
        val newName = existingName.ifBlank { defaultName }
        context.reelDataStore.edit {
            it[Keys.SYNC_DEVICE_ID] = newId
            it[Keys.SYNC_DEVICE_NAME] = newName
        }
        return newId to newName
    }

    suspend fun setLanSyncDeviceName(name: String) {
        val clean = name.trim().take(24)
        if (clean.isNotBlank()) {
            context.reelDataStore.edit { it[Keys.SYNC_DEVICE_NAME] = clean }
        }
    }

    suspend fun getOrCreateSyncFamily(): Pair<String, String> {
        val cur = context.reelDataStore.data.first()
        val fid = cur[Keys.SYNC_FAMILY_ID].orEmpty()
        val sec = cur[Keys.SYNC_FAMILY_SECRET].orEmpty()
        if (fid.isNotBlank() && sec.isNotBlank()) return fid to sec
        val random = java.security.SecureRandom()
        val newFid = "%06d".format(random.nextInt(900_000) + 100_000)
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val newSec = (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        context.reelDataStore.edit {
            it[Keys.SYNC_FAMILY_ID] = newFid
            it[Keys.SYNC_FAMILY_SECRET] = newSec
        }
        return newFid to newSec
    }

    suspend fun joinSyncFamily(familyId: String, familySecret: String) {
        context.reelDataStore.edit {
            it[Keys.SYNC_FAMILY_ID] = familyId.trim()
            it[Keys.SYNC_FAMILY_SECRET] = familySecret.trim()
            it[Keys.SYNC_ENABLED] = true
        }
    }

    suspend fun leaveSyncFamily() {
        context.reelDataStore.edit {
            it.remove(Keys.SYNC_FAMILY_ID)
            it.remove(Keys.SYNC_FAMILY_SECRET)
        }
    }

    private fun tombstoneKey(bucket: String): Preferences.Key<String> = when (bucket) {
        "history" -> Keys.SYNC_TOMBSTONES_HISTORY
        "watchlist" -> Keys.SYNC_TOMBSTONES_WATCHLIST
        "custom_lists" -> Keys.SYNC_TOMBSTONES_CUSTOM_LISTS
        else -> Keys.SYNC_TOMBSTONES_SOURCES
    }

    suspend fun getTombstones(bucket: String): Map<String, Long> {
        val raw = context.reelDataStore.data.first()[tombstoneKey(bucket)].orEmpty()
        if (raw.isBlank()) return emptyMap()
        return raw.split("\n").mapNotNull { line ->
            val idx = line.lastIndexOf('\t')
            if (idx <= 0) return@mapNotNull null
            val k = line.substring(0, idx)
            val ts = line.substring(idx + 1).toLongOrNull() ?: return@mapNotNull null
            k to ts
        }.toMap()
    }

    suspend fun recordTombstone(bucket: String, key: String, deletedAt: Long = System.currentTimeMillis()) {
        val clean = key.trim()
        if (clean.isBlank()) return
        val prefKey = tombstoneKey(bucket)
        context.reelDataStore.edit { prefs ->
            val map = prefs[prefKey].orEmpty().split("\n").mapNotNull { line ->
                val idx = line.lastIndexOf('\t')
                if (idx <= 0) return@mapNotNull null
                val k = line.substring(0, idx)
                val ts = line.substring(idx + 1).toLongOrNull() ?: return@mapNotNull null
                k to ts
            }.toMap(LinkedHashMap())
            val prev = map[clean] ?: 0L
            if (deletedAt >= prev) map[clean] = deletedAt
            // Keep latest 300 tombstones to bound DataStore size
            val trimmed = map.entries.sortedByDescending { it.value }.take(300)
            prefs[prefKey] = trimmed.joinToString("\n") { "${it.key}\t${it.value}" }
        }
    }

    suspend fun replaceTombstones(bucket: String, tombstones: Map<String, Long>) {
        val prefKey = tombstoneKey(bucket)
        val trimmed = tombstones.entries.sortedByDescending { it.value }.take(300)
        context.reelDataStore.edit { prefs ->
            prefs[prefKey] = trimmed.joinToString("\n") { "${it.key}\t${it.value}" }
        }
    }

    suspend fun removeTombstone(bucket: String, key: String) {
        val clean = key.trim()
        if (clean.isBlank()) return
        removeTombstones(bucket, setOf(clean))
    }

    suspend fun removeTombstones(bucket: String, keys: Set<String>) {
        val cleanedKeys = keys.map { it.trim() }.filter { it.isNotBlank() }.toSet()
        if (cleanedKeys.isEmpty()) return
        val prefKey = tombstoneKey(bucket)
        context.reelDataStore.edit { prefs ->
            val raw = prefs[prefKey].orEmpty()
            if (raw.isBlank()) return@edit
            val map = raw.split("\n").mapNotNull { line ->
                val idx = line.lastIndexOf('\t')
                if (idx <= 0) return@mapNotNull null
                val k = line.substring(0, idx)
                val ts = line.substring(idx + 1).toLongOrNull() ?: return@mapNotNull null
                k to ts
            }.toMap(LinkedHashMap())
            var changed = false
            for (k in cleanedKeys) {
                if (map.remove(k) != null) changed = true
            }
            if (changed) {
                val trimmed = map.entries.sortedByDescending { it.value }.take(300)
                prefs[prefKey] = trimmed.joinToString("\n") { "${it.key}\t${it.value}" }
            }
        }
    }

    suspend fun resetTvHomeSectionPrefs() {
        context.reelDataStore.edit { it.remove(Keys.TV_HOME_SECTION_PREFS) }
    }

    val launchDirectlyToLive: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.TV_LAUNCH_DIRECTLY_TO_LIVE] ?: false
    }

    suspend fun setLaunchDirectlyToLive(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.TV_LAUNCH_DIRECTLY_TO_LIVE] = enabled }
    }

    val liveChannelUpIsNext: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.TV_LIVE_CHANNEL_UP_IS_NEXT] ?: true
    }

    suspend fun setLiveChannelUpIsNext(upIsNext: Boolean) {
        context.reelDataStore.edit { it[Keys.TV_LIVE_CHANNEL_UP_IS_NEXT] = upIsNext }
    }

    val audioPassthroughEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.TV_AUDIO_PASSTHROUGH_ENABLED] ?: true
    }

    suspend fun setAudioPassthroughEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.TV_AUDIO_PASSTHROUGH_ENABLED] = enabled }
    }

    val voiceEnhanceEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.TV_VOICE_ENHANCE_ENABLED] ?: false
    }

    suspend fun setVoiceEnhanceEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.TV_VOICE_ENHANCE_ENABLED] = enabled }
    }

    val vodPrefetchEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.VOD_PREFETCH_ENABLED] ?: true
    }

    suspend fun setVodPrefetchEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.VOD_PREFETCH_ENABLED] = enabled }
    }

    val hlsAdFilterEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.HLS_AD_FILTER_ENABLED] ?: true
    }

    suspend fun setHlsAdFilterEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.HLS_AD_FILTER_ENABLED] = enabled }
    }

    val adSitePenalties: Flow<Map<String, Int>> = context.reelDataStore.data.map { prefs ->
        decodeAdSitePenalties(prefs[Keys.AD_SITE_PENALTIES].orEmpty())
    }

    suspend fun getAdSitePenalties(): Map<String, Int> =
        decodeAdSitePenalties(context.reelDataStore.data.first()[Keys.AD_SITE_PENALTIES].orEmpty())

    suspend fun recordAdSitePenalty(siteKey: String, delta: Int, minFloor: Int = 1) {
        val clean = siteKey.trim().replace("=", "").replace(";", "")
        if (clean.isBlank()) return
        context.reelDataStore.edit { prefs ->
            val map = decodeAdSitePenalties(prefs[Keys.AD_SITE_PENALTIES].orEmpty()).toMutableMap()
            val cur = map[clean] ?: 0
            val next = maxOf(cur + delta, minFloor).coerceIn(1, 20)
            map.remove(clean)
            map[clean] = next
            val trimmed = if (map.size > 200) {
                map.entries.toList().takeLast(200).associate { it.key to it.value }
            } else map
            prefs[Keys.AD_SITE_PENALTIES] = trimmed.entries.joinToString(";") { "${it.key}=${it.value}" }
        }
    }

    suspend fun clearAdSitePenalties() {
        context.reelDataStore.edit { it.remove(Keys.AD_SITE_PENALTIES) }
    }

    private fun decodeAdSitePenalties(raw: String): Map<String, Int> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, Int>()
        for (entry in raw.split(";")) {
            val idx = entry.indexOf('=')
            if (idx <= 0) continue
            val k = entry.substring(0, idx).trim()
            val v = entry.substring(idx + 1).trim().toIntOrNull() ?: continue
            if (k.isNotBlank() && v > 0) out[k] = v.coerceAtMost(20)
        }
        return out
    }

    suspend fun getLanSyncKnownPeersJson(): String = context.reelDataStore.data.first()[Keys.SYNC_KNOWN_FAMILY_PEERS].orEmpty()

    suspend fun saveLanSyncKnownPeersJson(raw: String) {
        context.reelDataStore.edit { prefs ->
            if (raw.isBlank()) prefs.remove(Keys.SYNC_KNOWN_FAMILY_PEERS)
            else prefs[Keys.SYNC_KNOWN_FAMILY_PEERS] = raw
        }
    }

    suspend fun getRemoteUpdateMirrors(): List<String> {
        val raw = context.reelDataStore.data.first()[Keys.UPDATE_MIRRORS_JSON].orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").map { it.trim() }.filter { it.startsWith("http://") || it.startsWith("https://") }
    }

    suspend fun saveRemoteUpdateMirrors(mirrors: List<String>) {
        val clean = mirrors.map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
        if (clean.isEmpty()) return
        context.reelDataStore.edit { prefs ->
            prefs[Keys.UPDATE_MIRRORS_JSON] = clean.joinToString("\n")
        }
    }

    val lastLiveChannelUrl: Flow<String?> = context.reelDataStore.data.map {
        it[Keys.TV_LAST_LIVE_CHANNEL_URL]?.takeIf(String::isNotBlank)
    }

    suspend fun setLastLiveChannelUrl(url: String) {
        context.reelDataStore.edit { it[Keys.TV_LAST_LIVE_CHANNEL_URL] = url.trim() }
    }

    val favoriteLiveChannelUrls: Flow<Set<String>> = context.reelDataStore.data.map {
        it[Keys.TV_FAVORITE_LIVE_CHANNEL_URLS].orEmpty()
    }

    suspend fun toggleFavoriteLiveChannel(url: String) {
        val key = url.trim()
        if (key.isBlank()) return
        context.reelDataStore.edit { prefs ->
            val current = prefs[Keys.TV_FAVORITE_LIVE_CHANNEL_URLS].orEmpty().toMutableSet()
            if (!current.add(key)) current.remove(key)
            prefs[Keys.TV_FAVORITE_LIVE_CHANNEL_URLS] = current
        }
    }

    val activeLiveSourceId: Flow<String?> = context.reelDataStore.data.map {
        it[Keys.ACTIVE_LIVE_SOURCE_ID]?.takeIf(String::isNotBlank)
    }

    suspend fun getActiveLiveSourceId(): String? = activeLiveSourceId.first()

    suspend fun setActiveLiveSourceId(id: String?) {
        context.reelDataStore.edit { prefs ->
            if (id.isNullOrBlank()) prefs.remove(Keys.ACTIVE_LIVE_SOURCE_ID)
            else prefs[Keys.ACTIVE_LIVE_SOURCE_ID] = id.trim()
        }
    }

    val tvElderModeEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.TV_ELDER_MODE_ENABLED] ?: false
    }

    suspend fun setTvElderModeEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.TV_ELDER_MODE_ENABLED] = enabled }
    }

    val subtitleFontSizeSp: Flow<Float> = context.reelDataStore.data.map {
        it[Keys.SUBTITLE_FONT_SIZE_SP] ?: 18f
    }

    suspend fun setSubtitleFontSizeSp(sp: Float) {
        context.reelDataStore.edit { it[Keys.SUBTITLE_FONT_SIZE_SP] = sp.coerceIn(12f, 34f) }
    }

    val subtitleBottomPaddingDp: Flow<Float> = context.reelDataStore.data.map {
        it[Keys.SUBTITLE_BOTTOM_PADDING_DP] ?: 28f
    }

    suspend fun setSubtitleBottomPaddingDp(dp: Float) {
        context.reelDataStore.edit { it[Keys.SUBTITLE_BOTTOM_PADDING_DP] = dp.coerceIn(8f, 120f) }
    }

    val subtitleBgAlpha: Flow<Float> = context.reelDataStore.data.map {
        it[Keys.SUBTITLE_BG_ALPHA] ?: 0.55f
    }

    suspend fun setSubtitleBgAlpha(alpha: Float) {
        context.reelDataStore.edit { it[Keys.SUBTITLE_BG_ALPHA] = alpha.coerceIn(0f, 0.9f) }
    }

    val nightModeEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.NIGHT_MODE_ENABLED] ?: false
    }

    suspend fun setNightModeEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.NIGHT_MODE_ENABLED] = enabled }
    }

    val phoneVoiceEnhanceEnabled: Flow<Boolean> = context.reelDataStore.data.map {
        it[Keys.PHONE_VOICE_ENHANCE_ENABLED] ?: false
    }

    suspend fun setPhoneVoiceEnhanceEnabled(enabled: Boolean) {
        context.reelDataStore.edit { it[Keys.PHONE_VOICE_ENHANCE_ENABLED] = enabled }
    }

    companion object {
        const val DEFAULT_TMDB_BASE_URL = "https://api.themoviedb.org/3"
        const val DEFAULT_TMDB_IMAGE_URL = "https://image.tmdb.org/t/p"
    }
}
