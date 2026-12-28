package com.reel.core.database.dao

import androidx.room.*
import com.reel.core.database.entity.*
import kotlinx.coroutines.flow.Flow

@Dao
interface HistoryDao {
    @Query("SELECT * FROM watch_history ORDER BY updatedAt DESC, mediaId ASC LIMIT :limit")
    fun observeContinueWatching(limit: Int = 20): Flow<List<WatchHistoryEntity>>

    @Query("SELECT * FROM watch_history ORDER BY updatedAt DESC, mediaId ASC")
    suspend fun getAll(): List<WatchHistoryEntity>

    @Query("SELECT * FROM watch_history WHERE mediaId = :mediaId LIMIT 1")
    suspend fun getByMediaId(mediaId: String): WatchHistoryEntity?

    @Query("SELECT * FROM watch_history WHERE mediaId = :mediaId LIMIT 1")
    fun observeByMediaId(mediaId: String): Flow<WatchHistoryEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WatchHistoryEntity)

    @Query("DELETE FROM watch_history WHERE mediaId = :mediaId")
    suspend fun delete(mediaId: String)

    @Query("DELETE FROM watch_history")
    suspend fun clearAll()

    @Query("SELECT * FROM skip_config WHERE mediaKey = :mediaKey LIMIT 1")
    suspend fun getSkipConfig(mediaKey: String): SkipConfigEntity?

    @Query("SELECT * FROM skip_config")
    suspend fun getAllSkipConfigs(): List<SkipConfigEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSkipConfig(entity: SkipConfigEntity)

    @Query("DELETE FROM skip_config WHERE mediaKey = :mediaKey")
    suspend fun deleteSkipConfig(mediaKey: String)

    @Query("UPDATE watch_history SET posterUrl = COALESCE(:posterUrl, posterUrl), backdropUrl = COALESCE(:backdropUrl, backdropUrl) WHERE mediaId = :mediaId")
    suspend fun updatePoster(mediaId: String, posterUrl: String?, backdropUrl: String?)
}

@Dao
interface DiaryDao {
    @Query("SELECT * FROM diary_entries ORDER BY watchedDate DESC, createdAt DESC")
    fun observeDiary(): Flow<List<DiaryEntryEntity>>

    @Query("SELECT * FROM diary_entries ORDER BY watchedDate DESC, createdAt DESC")
    suspend fun getAll(): List<DiaryEntryEntity>

    @Query("SELECT * FROM diary_entries WHERE mediaId = :mediaId ORDER BY createdAt DESC LIMIT 1")
    fun observeLatestForMedia(mediaId: String): Flow<DiaryEntryEntity?>

    @Query("SELECT * FROM diary_entries WHERE mediaId = :mediaId ORDER BY createdAt DESC LIMIT 1")
    suspend fun getByMediaId(mediaId: String): DiaryEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DiaryEntryEntity): Long

    @Query("DELETE FROM diary_entries WHERE mediaId = :mediaId")
    suspend fun deleteByMediaId(mediaId: String)

    @Query("DELETE FROM diary_entries")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM diary_entries WHERE watchedDate LIKE :yearPrefix")
    fun observeYearCount(yearPrefix: String): Flow<Int>

    @Query("SELECT COALESCE(SUM(runtimeMinutes), 0) FROM diary_entries WHERE watchedDate LIKE :yearPrefix")
    fun observeYearMinutes(yearPrefix: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM diary_entries WHERE watchedDate LIKE :yearPrefix AND note != ''")
    fun observeYearReviewCount(yearPrefix: String): Flow<Int>
}

@Dao
interface WatchlistDao {
    @Query("SELECT * FROM watchlist ORDER BY hasUpdate DESC, addedAt DESC")
    fun observeAll(): Flow<List<WatchlistEntity>>

    @Query("SELECT * FROM watchlist ORDER BY hasUpdate DESC, addedAt DESC")
    suspend fun getAll(): List<WatchlistEntity>

    @Query("SELECT * FROM watchlist WHERE mediaId = :mediaId LIMIT 1")
    suspend fun getByMediaId(mediaId: String): WatchlistEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM watchlist WHERE mediaId = :mediaId)")
    fun observeExists(mediaId: String): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WatchlistEntity)

    @Query("UPDATE watchlist SET latestRemarks = :latestRemarks, hasUpdate = :hasUpdate WHERE mediaId = :mediaId")
    suspend fun updateProgressStatus(mediaId: String, latestRemarks: String, hasUpdate: Boolean)

    @Query("UPDATE watchlist SET posterUrl = COALESCE(:posterUrl, posterUrl) WHERE mediaId = :mediaId")
    suspend fun updatePoster(mediaId: String, posterUrl: String?)

    @Query("UPDATE watchlist SET lastKnownRemarks = :seenRemarks, latestRemarks = :seenRemarks, hasUpdate = 0 WHERE mediaId = :mediaId")
    suspend fun markUpdateSeen(mediaId: String, seenRemarks: String)

    @Query("DELETE FROM watchlist WHERE mediaId = :mediaId")
    suspend fun delete(mediaId: String)

    @Query("DELETE FROM watchlist")
    suspend fun clearAll()
}

@Dao
interface CustomListDao {
    @Query("SELECT * FROM custom_lists ORDER BY createdAt DESC")
    fun observeLists(): Flow<List<CustomListEntity>>

    @Query("SELECT * FROM custom_lists ORDER BY createdAt DESC")
    suspend fun getAllLists(): List<CustomListEntity>

    @Query("SELECT * FROM custom_list_items WHERE listId = :listId ORDER BY addedAt DESC")
    fun observeItems(listId: Long): Flow<List<CustomListItemEntity>>

    @Query("SELECT * FROM custom_list_items ORDER BY addedAt DESC")
    suspend fun getAllItems(): List<CustomListItemEntity>

    @Query("SELECT listId FROM custom_list_items WHERE mediaId = :mediaId")
    fun observeListIdsForMedia(mediaId: String): Flow<List<Long>>

    @Query("SELECT COUNT(*) FROM custom_list_items WHERE listId = :listId")
    suspend fun countItems(listId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertList(entity: CustomListEntity): Long

    @Query("DELETE FROM custom_lists WHERE id = :listId")
    suspend fun deleteList(listId: Long)

    @Query("DELETE FROM custom_list_items WHERE listId = :listId")
    suspend fun deleteAllItemsInList(listId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addItem(item: CustomListItemEntity)

    @Query("DELETE FROM custom_list_items WHERE listId = :listId AND mediaId = :mediaId")
    suspend fun removeItem(listId: Long, mediaId: String)
}

@Dao
interface TmdbCacheDao {
    @Query("SELECT * FROM tmdb_cache WHERE cacheKey = :cacheKey AND cachedAt >= :minValidEpochMs LIMIT 1")
    suspend fun getValid(cacheKey: String, minValidEpochMs: Long): TmdbCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TmdbCacheEntity)

    @Query("DELETE FROM tmdb_cache WHERE cachedAt < :minValidEpochMs")
    suspend fun pruneExpired(minValidEpochMs: Long)
}

@Dao
interface SourceConfigDao {
    @Query("SELECT * FROM source_configs ORDER BY isActive DESC, updatedAt DESC")
    fun observeAll(): Flow<List<SourceConfigEntity>>

    @Query("SELECT * FROM source_configs ORDER BY isActive DESC, updatedAt DESC")
    suspend fun getAll(): List<SourceConfigEntity>

    @Query("SELECT * FROM source_configs WHERE isActive = 1 LIMIT 1")
    fun observeActive(): Flow<SourceConfigEntity?>

    @Query("SELECT * FROM source_configs WHERE isActive = 1 LIMIT 1")
    suspend fun getActive(): SourceConfigEntity?

    @Query("SELECT * FROM source_configs WHERE isActive = 1 ORDER BY updatedAt DESC")
    suspend fun getAllActive(): List<SourceConfigEntity>

    @Query("SELECT * FROM source_configs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SourceConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SourceConfigEntity)

    @Query("UPDATE source_configs SET isActive = (id = :activeId)")
    suspend fun setActive(activeId: String)

    @Query("UPDATE source_configs SET isActive = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE source_configs SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchUpdatedAt(id: String, updatedAt: Long)

    @Query("DELETE FROM source_configs WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface LiveSourceDao {
    @Query("SELECT * FROM live_sources ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<LiveSourceEntity>>

    @Query("SELECT * FROM live_sources WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): LiveSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LiveSourceEntity)

    @Query("DELETE FROM live_sources WHERE id = :id")
    suspend fun deleteById(id: String)
}
