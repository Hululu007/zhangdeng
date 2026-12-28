package com.reel.core.data.sync

import com.reel.core.model.HomeSectionDefaults
import com.reel.core.model.HomeSectionPref

/**
 * Pure deterministic conflict-free merge engine shared by LAN Seamless Sync and Local JSON Backup.
 *
 * Design guarantees:
 * 1. WatchHistory & Watchlist: Last-Write-Wins (updatedAt/addedAt) + deletion tombstones so deleted items never resurrect.
 * 2. Sources: Smart dedup merge by fingerprint (normalized URL or ID) — adds new sources, updates matching sources by newer
 *    updatedAt, deletes only via explicit tombstones newer than updatedAt, and protects existing sources from empty-device wipes.
 *    Explicit overwriteSources=true replaces local sources when user triggers "以本机覆盖全屋源".
 * 3. HomeSections: Phone <-> Pad sync all sections; TV preserves its local "short_drama" enabled flag so Phone's default-on
 *    short drama never overrides TV's default-off red line.
 */
object SyncMergeEngine {

    data class HistoryMergeResult(
        val upserts: List<SyncHistoryRecord>,
        val deletes: List<String>,
        val mergedTombstones: Map<String, Long>
    )

    data class WatchlistMergeResult(
        val upserts: List<SyncWatchlistRecord>,
        val deletes: List<String>,
        val mergedTombstones: Map<String, Long>
    )

    data class SourceMergeResult(
        val upserts: List<SyncSourceRecord>,
        val deletes: List<String>,
        val mergedTombstones: Map<String, Long>
    )

    fun mergeHistories(
        local: List<SyncHistoryRecord>,
        remote: List<SyncHistoryRecord>,
        localTombstones: Map<String, Long>,
        remoteTombstones: Map<String, Long>
    ): HistoryMergeResult {
        val tombstones = mergeTombstones(localTombstones, remoteTombstones)
        val localMap = local.associateBy { it.mediaId }
        val remoteMap = remote.associateBy { it.mediaId }
        val allKeys = localMap.keys + remoteMap.keys + tombstones.keys

        val upserts = mutableListOf<SyncHistoryRecord>()
        val deletes = mutableListOf<String>()

        for (key in allKeys) {
            val l = localMap[key]
            val r = remoteMap[key]
            val delAt = tombstones[key] ?: 0L
            val winner: SyncHistoryRecord? = when {
                l != null && r != null -> {
                    val (primary, secondary) = if (r.updatedAt > l.updatedAt) (r to l) else (l to r)
                    mergeHistoryFields(primary, secondary)
                }
                r != null -> r
                else -> l
            }
            if (winner == null) continue
            if (delAt > winner.updatedAt) {
                if (l != null) deletes += key
            } else if (l == null || winner != l) {
                upserts += winner
            }
        }
        return HistoryMergeResult(upserts, deletes, tombstones)
    }

    /**
     * Three-tier safe non-blank field preservation so newer sparse records never wipe
     * valid covers, and episode-scoped rawPlayUrl NEVER leaks across episodes or sites.
     */
    private fun mergeHistoryFields(primary: SyncHistoryRecord, secondary: SyncHistoryRecord): SyncHistoryRecord {
        val mergedPoster = primary.posterUrl?.takeIf { it.isNotBlank() }
            ?: secondary.posterUrl?.takeIf { it.isNotBlank() }
        val mergedBackdrop = primary.backdropUrl?.takeIf { it.isNotBlank() }
            ?: secondary.backdropUrl?.takeIf { it.isNotBlank() }

        val sameSite = primary.siteKey.isNotBlank() && primary.siteKey == secondary.siteKey
        val mergedSiteName = if (sameSite) primary.siteName.ifBlank { secondary.siteName } else primary.siteName
        val mergedVodId = if (sameSite) primary.vodId.ifBlank { secondary.vodId } else primary.vodId
        val mergedRouteFlag = if (sameSite) primary.routeFlag.ifBlank { secondary.routeFlag } else primary.routeFlag

        val compatibleFlag = primary.routeFlag.isBlank() ||
            secondary.routeFlag.isBlank() ||
            primary.routeFlag == secondary.routeFlag
        val sameEpisode = if (primary.episodeName.isNotBlank() && secondary.episodeName.isNotBlank()) {
            primary.episodeName == secondary.episodeName
        } else {
            primary.episodeIndex != null && primary.episodeIndex == secondary.episodeIndex
        }
        val mergedRawUrl = if (sameSite && compatibleFlag && sameEpisode) {
            primary.rawPlayUrl.ifBlank { secondary.rawPlayUrl }
        } else {
            primary.rawPlayUrl
        }

        return primary.copy(
            posterUrl = mergedPoster,
            backdropUrl = mergedBackdrop,
            siteName = mergedSiteName,
            vodId = mergedVodId,
            routeFlag = mergedRouteFlag,
            rawPlayUrl = mergedRawUrl
        )
    }

    fun mergeWatchlist(
        local: List<SyncWatchlistRecord>,
        remote: List<SyncWatchlistRecord>,
        localTombstones: Map<String, Long>,
        remoteTombstones: Map<String, Long>
    ): WatchlistMergeResult {
        val tombstones = mergeTombstones(localTombstones, remoteTombstones)
        val localMap = local.associateBy { it.mediaId }
        val remoteMap = remote.associateBy { it.mediaId }
        val allKeys = localMap.keys + remoteMap.keys + tombstones.keys

        val upserts = mutableListOf<SyncWatchlistRecord>()
        val deletes = mutableListOf<String>()

        for (key in allKeys) {
            val l = localMap[key]
            val r = remoteMap[key]
            val delAt = tombstones[key] ?: 0L
            val winner: SyncWatchlistRecord? = when {
                l != null && r != null -> {
                    val (primary, secondary) = if (r.addedAt > l.addedAt) (r to l) else (l to r)
                    val mergedPoster = primary.posterUrl?.takeIf { it.isNotBlank() }
                        ?: secondary.posterUrl?.takeIf { it.isNotBlank() }
                    primary.copy(posterUrl = mergedPoster)
                }
                r != null -> r
                else -> l
            }
            if (winner == null) continue
            if (delAt > winner.addedAt) {
                if (l != null) deletes += key
            } else if (l == null || winner != l) {
                upserts += winner
            }
        }
        return WatchlistMergeResult(upserts, deletes, tombstones)
    }

    fun mergeSources(
        local: List<SyncSourceRecord>,
        remote: List<SyncSourceRecord>,
        localTombstones: Map<String, Long>,
        remoteTombstones: Map<String, Long>,
        overwriteSources: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): SourceMergeResult {
        // Empty-device safety lock: a freshly installed device with zero sources and zero tombstones
        // must NEVER clear an existing device's sources.
        if (remote.isEmpty() && remoteTombstones.isEmpty() && !overwriteSources) {
            return SourceMergeResult(emptyList(), emptyList(), localTombstones)
        }

        if (overwriteSources && remote.isNotEmpty()) {
            val overwrittenFps = remote.map { it.fingerprint }.toSet()
            val mergedAllTombstones = mergeTombstones(localTombstones, remoteTombstones)
            val maxClearedTombstoneTs = overwrittenFps.mapNotNull { mergedAllTombstones[it] }.maxOrNull() ?: 0L
            val minFreshTs = maxOf(nowMs, maxClearedTombstoneTs + 1L)
            val refreshedRemote = remote.map { r ->
                if (r.updatedAt < minFreshTs) r.copy(updatedAt = minFreshTs) else r
            }
            val remoteIds = refreshedRemote.map { it.id }.toSet()
            val deletes = local.map { it.id }.filterNot { it in remoteIds }
            val cleanedTombstones = mergedAllTombstones.filterKeys { it !in overwrittenFps }
            return SourceMergeResult(
                upserts = refreshedRemote,
                deletes = deletes,
                mergedTombstones = cleanedTombstones
            )
        }

        val tombstones = mergeTombstones(localTombstones, remoteTombstones)
        val localByFp = local.associateBy { it.fingerprint }
        val remoteByFp = remote.associateBy { it.fingerprint }
        val allFps = localByFp.keys + remoteByFp.keys + tombstones.keys

        val upserts = mutableListOf<SyncSourceRecord>()
        val deletes = mutableListOf<String>()

        for (fp in allFps) {
            val l = localByFp[fp]
            val r = remoteByFp[fp]
            val delAt = tombstones[fp] ?: 0L
            val winner = when {
                l != null && r != null -> if (r.updatedAt > l.updatedAt) r.copy(id = l.id) else l
                r != null -> r
                else -> l
            }
            if (winner == null) continue
            if (delAt > winner.updatedAt) {
                if (l != null) deletes += l.id
            } else if (l == null || winner.updatedAt > l.updatedAt) {
                if (winner != l) upserts += winner
            }
        }
        return SourceMergeResult(upserts, deletes, tombstones)
    }

    fun mergeHomeSections(
        local: List<HomeSectionPref>,
        localUpdatedAt: Long,
        remote: SyncHomeSectionsPayload?,
        targetIsTv: Boolean
    ): List<HomeSectionPref>? {
        if (remote == null || remote.items.isEmpty() || remote.updatedAt <= localUpdatedAt) {
            return null
        }
        val localShortDramaEnabled = local.firstOrNull { it.id == "short_drama" }?.enabled ?: !targetIsTv
        val baseCatalog = (local + HomeSectionDefaults.DEFAULT_SECTIONS).distinctBy { it.id }
        val ordered = remote.items.mapNotNull { item ->
            val def = baseCatalog.firstOrNull { it.id == item.id } ?: return@mapNotNull null
            val enabled = if (targetIsTv && item.id == "short_drama") localShortDramaEnabled else item.enabled
            def.copy(enabled = enabled)
        }
        val missing = baseCatalog.filter { def -> ordered.none { it.id == def.id } }.map { def ->
            if (targetIsTv && def.id == "short_drama") def.copy(enabled = localShortDramaEnabled) else def
        }
        val merged = ordered + missing
        return if (merged == local) null else merged
    }

    fun mergeSkipConfigs(
        local: List<SyncSkipConfig>,
        remote: List<SyncSkipConfig>
    ): List<SyncSkipConfig> {
        if (remote.isEmpty()) return emptyList()
        val localMap = local.associateBy { it.mediaKey }
        return remote.filter { r ->
            val l = localMap[r.mediaKey]
            l == null || (l != r && (r.introSeconds > 0 || r.outroSeconds > 0))
        }
    }

    fun mergeCustomLists(
        local: List<SyncCustomList>,
        remote: List<SyncCustomList>
    ): List<SyncCustomList> {
        if (remote.isEmpty()) return emptyList()
        val localByName = local.associateBy { it.name.trim().lowercase() }
        val result = mutableListOf<SyncCustomList>()
        for (r in remote) {
            val key = r.name.trim().lowercase()
            if (key.isEmpty()) continue
            val l = localByName[key]
            if (l == null) {
                result += r
            } else {
                val mergedItems = (l.items + r.items)
                    .groupBy { it.mediaId }
                    .map { (_, grp) -> grp.maxByOrNull { it.addedAt }!! }
                    .sortedByDescending { it.addedAt }
                if (mergedItems.size > l.items.size) {
                    result += l.copy(items = mergedItems)
                }
            }
        }
        return result
    }

    private fun mergeTombstones(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> {
        val out = LinkedHashMap<String, Long>(a)
        for ((k, ts) in b) {
            val cur = out[k] ?: 0L
            if (ts > cur) out[k] = ts
        }
        return out
    }
}
