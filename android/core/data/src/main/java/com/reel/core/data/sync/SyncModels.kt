package com.reel.core.data.sync

import com.reel.core.database.entity.SourceConfigEntity
import com.reel.core.database.entity.WatchHistoryEntity
import com.reel.core.database.entity.WatchlistEntity
import com.reel.core.model.HomeSectionPref
import kotlinx.serialization.Serializable

@Serializable
enum class SyncDeviceType {
    PHONE,
    TABLET,
    TV
}

@Serializable
data class SyncPeer(
    val deviceId: String,
    val deviceName: String,
    val deviceType: SyncDeviceType,
    val familyId: String,
    val host: String,
    val port: Int,
    val lastSeenAt: Long = System.currentTimeMillis()
)

@Serializable
data class SyncBeacon(
    val deviceId: String,
    val deviceName: String,
    val deviceType: SyncDeviceType,
    val familyId: String,
    val port: Int,
    val pendingInviteTargets: List<String> = emptyList()
)

@Serializable
data class SyncHistoryRecord(
    val mediaId: String,
    val title: String,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val siteKey: String,
    val siteName: String,
    val vodId: String,
    val episodeIndex: Int? = null,
    val episodeName: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedAt: Long = 0L
) {
    fun toEntity(): WatchHistoryEntity = WatchHistoryEntity(
        mediaId = mediaId,
        title = title,
        posterUrl = posterUrl,
        backdropUrl = backdropUrl,
        siteKey = siteKey,
        siteName = siteName,
        vodId = vodId,
        episodeIndex = episodeIndex,
        episodeName = episodeName,
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = updatedAt
    )

    companion object {
        fun fromEntity(e: WatchHistoryEntity): SyncHistoryRecord = SyncHistoryRecord(
            mediaId = e.mediaId,
            title = e.title,
            posterUrl = e.posterUrl,
            backdropUrl = e.backdropUrl,
            siteKey = e.siteKey,
            siteName = e.siteName,
            vodId = e.vodId,
            episodeIndex = e.episodeIndex,
            episodeName = e.episodeName,
            positionMs = e.positionMs,
            durationMs = e.durationMs,
            updatedAt = e.updatedAt
        )
    }
}

@Serializable
data class SyncWatchlistRecord(
    val mediaId: String,
    val title: String,
    val year: Int? = null,
    val posterUrl: String? = null,
    val addedAt: Long = 0L,
    val kind: String = "SERIES",
    val lastKnownRemarks: String = "",
    val latestRemarks: String = "",
    val hasUpdate: Boolean = false
) {
    fun toEntity(): WatchlistEntity = WatchlistEntity(
        mediaId = mediaId,
        title = title,
        year = year,
        posterUrl = posterUrl,
        addedAt = addedAt,
        kind = kind,
        lastKnownRemarks = lastKnownRemarks,
        latestRemarks = latestRemarks,
        hasUpdate = hasUpdate
    )

    companion object {
        fun fromEntity(e: WatchlistEntity): SyncWatchlistRecord = SyncWatchlistRecord(
            mediaId = e.mediaId,
            title = e.title,
            year = e.year,
            posterUrl = e.posterUrl,
            addedAt = e.addedAt,
            kind = e.kind,
            lastKnownRemarks = e.lastKnownRemarks,
            latestRemarks = e.latestRemarks,
            hasUpdate = e.hasUpdate
        )
    }
}

@Serializable
data class SyncSourceRecord(
    val id: String,
    val fingerprint: String,
    val name: String,
    val url: String,
    val rawJson: String,
    val siteCount: Int = 0,
    val liveCount: Int = 0,
    val isActive: Boolean = true,
    val updatedAt: Long = 0L
) {
    fun toEntity(): SourceConfigEntity = SourceConfigEntity(
        id = id,
        name = name,
        url = url,
        rawJson = rawJson,
        siteCount = siteCount,
        liveCount = liveCount,
        isActive = isActive,
        updatedAt = updatedAt
    )

    companion object {
        fun fingerprintOf(url: String, id: String): String {
            val cleanUrl = url.trim().lowercase()
            return if (cleanUrl.isNotBlank()) "url:$cleanUrl" else "id:${id.trim()}"
        }

        fun fromEntity(e: SourceConfigEntity): SyncSourceRecord = SyncSourceRecord(
            id = e.id,
            fingerprint = fingerprintOf(e.url, e.id),
            name = e.name,
            url = e.url,
            rawJson = e.rawJson,
            siteCount = e.siteCount,
            liveCount = e.liveCount,
            isActive = e.isActive,
            updatedAt = e.updatedAt
        )
    }
}

@Serializable
data class SyncHomeSectionItem(
    val id: String,
    val enabled: Boolean
)

@Serializable
data class SyncHomeSectionsPayload(
    val updatedAt: Long = 0L,
    val originDeviceType: SyncDeviceType = SyncDeviceType.PHONE,
    val items: List<SyncHomeSectionItem> = emptyList()
) {
    companion object {
        fun fromPrefs(
            prefs: List<HomeSectionPref>,
            updatedAt: Long,
            originDeviceType: SyncDeviceType
        ): SyncHomeSectionsPayload = SyncHomeSectionsPayload(
            updatedAt = updatedAt,
            originDeviceType = originDeviceType,
            items = prefs.map { SyncHomeSectionItem(it.id, it.enabled) }
        )
    }
}

@Serializable
data class LamplitSyncSnapshot(
    val schemaVersion: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val deviceId: String = "",
    val deviceName: String = "",
    val deviceType: SyncDeviceType = SyncDeviceType.PHONE,
    val histories: List<SyncHistoryRecord> = emptyList(),
    val historyTombstones: Map<String, Long> = emptyMap(),
    val watchlist: List<SyncWatchlistRecord> = emptyList(),
    val watchlistTombstones: Map<String, Long> = emptyMap(),
    val sources: List<SyncSourceRecord> = emptyList(),
    val sourceTombstones: Map<String, Long> = emptyMap(),
    val homeSections: SyncHomeSectionsPayload? = null,
    val overwriteSources: Boolean = false
)

@Serializable
data class HandoffPlayRequest(
    val fromDeviceName: String = "",
    val fromDeviceType: SyncDeviceType = SyncDeviceType.PHONE,
    val mediaId: String,
    val title: String,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val siteKey: String,
    val siteName: String = "",
    val vodId: String,
    val episodeIndex: Int = 0,
    val episodeName: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val sentAt: Long = System.currentTimeMillis()
)

@Serializable
data class FamilyInviteRequest(
    val fromDeviceId: String = "",
    val fromDeviceName: String = "",
    val fromDeviceType: SyncDeviceType = SyncDeviceType.PHONE,
    val targetDeviceId: String = "",
    val familyId: String,
    val familySecret: String,
    val sentAt: Long = System.currentTimeMillis()
)

data class SyncApplySummary(
    val historiesAddedOrUpdated: Int = 0,
    val historiesDeleted: Int = 0,
    val watchlistAddedOrUpdated: Int = 0,
    val watchlistDeleted: Int = 0,
    val sourcesAddedOrUpdated: Int = 0,
    val sourcesDeleted: Int = 0,
    val homeSectionsUpdated: Boolean = false
) {
    val totalChanges: Int
        get() = historiesAddedOrUpdated + historiesDeleted +
            watchlistAddedOrUpdated + watchlistDeleted +
            sourcesAddedOrUpdated + sourcesDeleted +
            if (homeSectionsUpdated) 1 else 0
}
