package com.reel.core.model

import kotlinx.serialization.Serializable

@Serializable
data class WatchHistory(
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
    fun progressFraction(): Float =
        if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

    fun formattedEpisodeLabel(): String {
        val raw = episodeName.trim()
        if (raw.isBlank()) return ""
        if (raw.all { it.isDigit() }) return "第${raw}集"
        return raw
    }

    fun remainingText(): String {
        if (durationMs <= 0L) return ""
        val remainMin = ((durationMs - positionMs).coerceAtLeast(0L) / 60_000L).toInt()
        if (remainMin <= 0) return "即将看完"
        val hours = remainMin / 60
        val mins = remainMin % 60
        return if (hours > 0) "剩 $hours 小时 $mins 分" else "剩 $mins 分钟"
    }
}

@Serializable
data class DiaryEntry(
    val id: Long = 0L,
    val mediaId: String,
    val title: String,
    val year: Int? = null,
    val posterUrl: String? = null,
    val watchedDate: String, // YYYY-MM-DD
    val rating: Float = 0f,
    val note: String = "",
    val createdAt: Long = 0L
)

@Serializable
data class CustomList(
    val id: Long = 0L,
    val name: String,
    val itemCount: Int = 0
)

@Serializable
data class FollowedShow(
    val mediaId: String,
    val title: String,
    val year: Int? = null,
    val posterUrl: String? = null,
    val kind: String = "SERIES",
    val lastKnownRemarks: String = "",
    val latestRemarks: String = "",
    val hasUpdate: Boolean = false,
    val addedAt: Long = 0L
)

data class YearStats(
    val watchedCount: Int = 0,
    val totalHours: Int = 0,
    val reviewCount: Int = 0
)
