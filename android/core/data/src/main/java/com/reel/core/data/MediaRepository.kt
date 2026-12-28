package com.reel.core.data

import android.content.Context
import com.reel.core.data.home.HealthCheckScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import com.reel.core.data.home.HomeAggregator
import com.reel.core.database.dao.*
import com.reel.core.database.entity.*
import com.reel.core.database.export.DiaryCsvExporter
import com.reel.core.database.prefs.ReelPreferences
import com.reel.core.live.LivePlaylistParser
import com.reel.core.live.XmltvEpgParser
import com.reel.core.metadata.HomeFeedGenerator
import com.reel.core.metadata.MetadataEnricher
import com.reel.core.metadata.TitleCleaner
import com.reel.core.model.*
import com.reel.core.source.aggregate.SourceAggregator
import com.reel.core.source.config.TvBoxConfigParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MediaRepository @Inject constructor(
    private val historyDao: HistoryDao,
    private val diaryDao: DiaryDao,
    private val watchlistDao: WatchlistDao,
    private val customListDao: CustomListDao,
    private val sourceConfigDao: SourceConfigDao,
    private val aggregatedHomeDao: AggregatedHomeDao,
    private val playabilityDao: PlayabilityDao,
    private val trendingDao: TrendingDao,
    private val liveSourceDao: LiveSourceDao,
    private val prefs: ReelPreferences,
    private val sourceAggregator: SourceAggregator,
    private val metadataEnricher: MetadataEnricher,
    private val homeFeedGenerator: HomeFeedGenerator,
    private val homeAggregator: HomeAggregator,
    private val healthCheckScheduler: HealthCheckScheduler,
    private val trendingMatcher: com.reel.core.data.trending.TrendingMatcher,
    private val playabilityProbe: com.reel.core.source.probe.PlayabilityProbe,
    private val tmdbClient: com.reel.core.metadata.TmdbClient,
    private val doubanClient: com.reel.core.metadata.DoubanClient,
    private val okHttpClient: OkHttpClient,
    private val followedUpdateNotifier: com.reel.core.data.notify.FollowedUpdateNotifier,
    @ApplicationContext private val appContext: Context
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mediaMemoryCache = ConcurrentHashMap<String, MediaItem>()
    private val trendingBgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var trendingRefreshJob: Job? = null
    private var homeRefreshBgJob: Job? = null
    private var posterUpgradeJob: Job? = null
    private val trendingStatusFlow = MutableStateFlow("")
    private val globalTrendingFlow = MutableStateFlow<Pair<List<MediaItem>, String>>(emptyList<MediaItem>() to "TMDB")

    fun observeGlobalTrending(): Flow<Pair<List<MediaItem>, String>> = globalTrendingFlow.asStateFlow()

    fun launchHomeRefreshInBackground(defaultTmdbApiKey: String, forceRestart: Boolean = true) {
        if (forceRestart) {
            homeRefreshBgJob?.cancel()
            trendingRefreshJob?.cancel()
        } else if (homeRefreshBgJob?.isActive == true) {
            return
        }
        homeRefreshBgJob = trendingBgScope.launch {
            runCatching {
                refreshHomeInBackground(
                    defaultTmdbApiKey = defaultTmdbApiKey,
                    manualRefresh = forceRestart
                )
            }
        }
    }

    fun cacheMedia(item: MediaItem) {
        mediaMemoryCache[item.id] = item
    }

    fun getCachedMedia(id: String): MediaItem? = mediaMemoryCache[id]

    suspend fun getMediaById(id: String): MediaItem? {
        mediaMemoryCache[id]?.let { return it }
        aggregatedHomeDao.getFilm(id)?.toMediaItem()?.also(::cacheMedia)?.let { return it }
        watchlistDao.getByMediaId(id)?.let { w ->
            return MediaItem(
                id = w.mediaId,
                title = w.title,
                year = w.year,
                kind = runCatching { MediaKind.valueOf(w.kind) }.getOrDefault(MediaKind.SERIES),
                posterUrl = w.posterUrl,
                remarks = w.latestRemarks.ifBlank { w.lastKnownRemarks }
            ).also(::cacheMedia)
        }
        diaryDao.getByMediaId(id)?.let { d ->
            return MediaItem(
                id = d.mediaId,
                title = d.title,
                year = d.year,
                posterUrl = d.posterUrl
            ).also(::cacheMedia)
        }
        historyDao.getByMediaId(id)?.let { h ->
            return MediaItem(
                id = h.mediaId,
                title = h.title,
                posterUrl = h.posterUrl,
                backdropUrl = h.backdropUrl
            ).also(::cacheMedia)
        }
        return null
    }

    fun observeSearchHistory(scope: String = "home"): Flow<List<String>> = prefs.observeSearchHistory(scope)

    suspend fun addSearchHistory(keyword: String, scope: String = "home") = prefs.addSearchHistory(keyword, scope)

    suspend fun removeSearchHistory(keyword: String, scope: String = "home") = prefs.removeSearchHistory(keyword, scope)

    suspend fun clearSearchHistory(scope: String = "home") = prefs.clearSearchHistory(scope)

    fun observeFollowedShows(): Flow<List<FollowedShow>> =
        watchlistDao.observeAll().map { list ->
            list.map { w ->
                FollowedShow(
                    mediaId = w.mediaId,
                    title = w.title,
                    year = w.year,
                    posterUrl = w.posterUrl,
                    kind = w.kind,
                    lastKnownRemarks = w.lastKnownRemarks,
                    latestRemarks = w.latestRemarks,
                    hasUpdate = w.hasUpdate,
                    addedAt = w.addedAt
                )
            }
        }

    fun observeHomeSectionPrefs(): Flow<List<HomeSectionPref>> = prefs.homeSectionPrefs

    suspend fun saveHomeSectionPrefs(sections: List<HomeSectionPref>) = prefs.saveHomeSectionPrefs(sections)

    suspend fun resetHomeSectionPrefs() = prefs.resetHomeSectionPrefs()

    suspend fun unfollowShow(mediaId: String) {
        watchlistDao.delete(mediaId)
        prefs.recordTombstone("watchlist", mediaId)
    }

    suspend fun clearFollowedShows() {
        watchlistDao.clearAll()
    }

    suspend fun removeDiaryEntry(mediaId: String) {
        diaryDao.deleteByMediaId(mediaId)
    }

    suspend fun clearDiary() {
        diaryDao.clearAll()
    }

    suspend fun markFollowedShowSeen(mediaId: String, currentRemarks: String) {
        val existing = watchlistDao.getByMediaId(mediaId) ?: return
        val seen = currentRemarks.ifBlank { existing.latestRemarks.ifBlank { existing.lastKnownRemarks } }
        watchlistDao.markUpdateSeen(mediaId, seen)
    }

    suspend fun checkFollowedShowUpdates() {
        val followed = watchlistDao.getAll()
        if (followed.isEmpty()) return
        val newlyUpdated = mutableListOf<FollowedShow>()
        for (item in followed) {
            val film = aggregatedHomeDao.getFilm(item.mediaId) ?: continue
            val freshRemarks = film.latestRemarks.trim()
            if (freshRemarks.isNotBlank() && freshRemarks != item.lastKnownRemarks.trim()) {
                val isNewTrigger = !item.hasUpdate || freshRemarks != item.latestRemarks.trim()
                watchlistDao.updateProgressStatus(item.mediaId, freshRemarks, hasUpdate = true)
                if (isNewTrigger) {
                    newlyUpdated += FollowedShow(
                        mediaId = item.mediaId,
                        title = item.title,
                        year = item.year,
                        posterUrl = item.posterUrl,
                        kind = item.kind,
                        lastKnownRemarks = item.lastKnownRemarks,
                        latestRemarks = freshRemarks,
                        hasUpdate = true,
                        addedAt = item.addedAt
                    )
                }
            }
        }
        if (newlyUpdated.isNotEmpty()) {
            followedUpdateNotifier.notifyUpdatedShows(newlyUpdated)
        }
    }

    suspend fun removeContinueWatching(mediaId: String) {
        historyDao.delete(mediaId)
        prefs.recordTombstone("history", mediaId)
    }

    suspend fun clearWatchHistory() {
        historyDao.clearAll()
    }

    suspend fun clearTransientCaches() {
        homeRefreshBgJob?.cancel()
        trendingRefreshJob?.cancel()
        aggregatedHomeDao.clearFilms()
        aggregatedHomeDao.clearSourceEntries()
        aggregatedHomeDao.clearRoutes()
        trendingDao.clearAllMatchRecords()
        trendingDao.clearAllSnapshots()
        healthCheckScheduler.clearSiteLivenessCache()
        homeAggregator.resetRotation()
        mediaMemoryCache.clear()
        globalTrendingFlow.value = emptyList<MediaItem>() to "TMDB"
    }

    fun observeAllShortDramas(limit: Int = 2000): Flow<List<MediaItem>> =
        combine(
            sourceConfigDao.observeAll(),
            aggregatedHomeDao.observeShortDramas(limit)
        ) { cfgs, list ->
            if (cfgs.none { it.isActive }) return@combine emptyList()
            list.filterNot { e ->
                val meta = "${e.title} ${e.unifiedCategory} ${e.posterUrl.orEmpty()} ${e.contentKindReason}"
                e.kind == MediaKind.ANIME.name ||
                    com.reel.core.data.home.CategoryMapper.isAnimeOrDonghua(e.unifiedCategory, e.title) ||
                    com.reel.core.data.home.CategoryMapper.isBilibiliText(meta) ||
                    com.reel.core.data.home.CategoryMapper.isRankListPlaceholderTitle(e.title) ||
                    com.reel.core.data.home.CategoryMapper.isHongGuoSite(e.mergeKey, e.title)
            }.map { it.toMediaItem().also(::cacheMedia) }
        }

    /**
     * Refreshes short dramas from CMS short-drama categories (e.g. 量子/非凡 短剧)
     * and non-HongGuo, non-Bilibili dedicated short-drama Type 3 sites.
     */
    suspend fun refreshShortDramasFromSources(
        pagesPerSite: Int = 5,
        maxItemsPerSite: Int = 150
    ): Int {
        val cfg = getActiveConfig() ?: return 0
        val usable = cfg.supportedSites().filterNot { site ->
            isCloudOrMetaSite(site) ||
                com.reel.core.data.home.CategoryMapper.isHongGuoSite(site.key, site.name, site.api) ||
                com.reel.core.data.home.CategoryMapper.isBilibiliText("${site.key} ${site.name} ${site.api}")
        }
        val cmsSites = usable.filter { it.type == 0 || it.type == 1 }
        val shortType3Sites = usable.filter { site ->
            site.type == 3 && com.reel.core.data.home.CategoryMapper.isShortDramaSite(site.key, site.name)
        }
        var totalMerged = 0
        if (cmsSites.isNotEmpty()) {
            val cmsSummary = homeAggregator.aggregateFromSites(
                sites = cmsSites,
                perSiteTimeoutMs = 10_000L,
                pagesPerSite = pagesPerSite,
                overallTimeoutMs = 16_000L,
                maxItemsPerSite = maxItemsPerSite,
                maxCategoriesPerSite = 5,
                categoryNameFilter = { catName ->
                    val lower = catName.lowercase()
                    lower.contains("短剧") || lower.contains("微短剧") || lower.contains("爽剧") || lower.contains("漫剧")
                }
            )
            totalMerged = cmsSummary.mergedFilmCount
        }
        if (shortType3Sites.isNotEmpty()) {
            val t3Summary = homeAggregator.aggregateFromSites(
                sites = shortType3Sites,
                perSiteTimeoutMs = 10_000L,
                pagesPerSite = pagesPerSite,
                overallTimeoutMs = 18_000L,
                maxItemsPerSite = maxItemsPerSite,
                maxCategoriesPerSite = 6
            )
            totalMerged = t3Summary.mergedFilmCount
        }
        return totalMerged
    }

    fun observeAggregatedLibrary(category: String? = null, limit: Int = 2000): Flow<List<MediaItem>> {
        val source = when {
            category.isNullOrBlank() || category == "全部" -> aggregatedHomeDao.observeAggregatedLibrary(limit)
            category == "动漫" -> aggregatedHomeDao.observeByContentKind(ContentKind.ANIME.name, limit)
            else -> aggregatedHomeDao.observeByCategory(category, limit)
        }
        return source.map { list ->
            list.filterNot { e ->
                e.isShortDrama ||
                    com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(e.unifiedCategory, e.title, e.latestRemarks) ||
                    com.reel.core.data.home.CategoryMapper.isSportsOrLiveMatch(e.unifiedCategory, e.title)
            }.map { it.toMediaItem().also(::cacheMedia) }
        }
    }

    /**
     * Searches non-short-drama films across enabled clean video sources (for Library search).
     */
    suspend fun searchLibraryNonShortDramas(keyword: String): List<MediaItem> {
        val hits = searchAcrossSources(keyword)
        return hits.mapNotNull { vod ->
            val fromShortSite = vod.routes.isNotEmpty() && vod.routes.all { r ->
                com.reel.core.data.home.CategoryMapper.isShortDramaSite(r.siteKey, r.siteName)
            }
            val likelyShort = fromShortSite ||
                com.reel.core.data.home.CategoryMapper.isLikelyShortDrama("", vod.title, vod.remarks)
            if (likelyShort) return@mapNotNull null
            MediaItem(
                id = "lib_agg:${vod.normalizedTitle}",
                title = vod.title,
                year = vod.year,
                kind = vod.kind,
                posterUrl = vod.posterUrl,
                routes = vod.routes,
                remarks = vod.remarks,
                isShortDrama = false
            ).also(::cacheMedia)
        }
    }

    /**
     * Searches strictly short dramas by title across enabled clean video sources (for ShortDrama search).
     */
    suspend fun searchShortDramasOnline(keyword: String): List<MediaItem> {
        val kw = keyword.trim()
        if (kw.isBlank()) return emptyList()
        val cfg = getActiveConfig() ?: return emptyList()
        val targetSites = cfg.supportedSites().filter { site ->
            if (!isCleanVideoSearchSite(site)) return@filter false
            site.type == 0 || site.type == 1 ||
                com.reel.core.data.home.CategoryMapper.isShortDramaSite(site.key, site.name)
        }
        if (targetSites.isEmpty()) return emptyList()
        val hits = sourceAggregator.searchAll(targetSites, kw, perSiteTimeoutMs = 6_000L)
        return hits.mapNotNull { vod ->
            if (!vod.title.contains(kw, ignoreCase = true)) return@mapNotNull null
            val nonCloud = vod.routes.filterNot(com.reel.core.source.adapter.CloudDriveClassifier::isCloudRoute)
            if (nonCloud.isEmpty()) return@mapNotNull null
            val fromShortSite = nonCloud.any { r ->
                com.reel.core.data.home.CategoryMapper.isShortDramaSite(r.siteKey, r.siteName)
            }
            val likelyShort = fromShortSite ||
                com.reel.core.data.home.CategoryMapper.isLikelyShortDrama("", vod.title, vod.remarks)
            if (!likelyShort) return@mapNotNull null
            MediaItem(
                id = "sd_agg:${vod.normalizedTitle}",
                title = vod.title,
                year = vod.year,
                kind = vod.kind,
                posterUrl = vod.posterUrl,
                routes = nonCloud,
                remarks = vod.remarks,
                rawCategory = "短剧漫剧",
                isShortDrama = true
            ).also(::cacheMedia)
        }
    }

    fun observeSectionCards(sectionKey: String, limit: Int = 200): Flow<List<TrendingCardItem>> = when {
        sectionKey == "trending_tv" -> trendingDao.observeActiveMatchedRecords(TrendingKind.TV.name, limit).map { recs ->
            recs.mapNotNull { rec ->
                val film = rec.matchedMergeKey?.let { aggregatedHomeDao.getFilm(it) } ?: return@mapNotNull null
                if (film.playableSourceCount <= 0) return@mapNotNull null
                TrendingCardItem(film.toMediaItem().also(::cacheMedia), rec.badgeText, rec.trendScore, rec.platformCount, rec.bestRank)
            }.distinctBy { it.media.id }
        }.flowOn(Dispatchers.IO)

        sectionKey == "trending_movie" -> trendingDao.observeActiveMatchedRecords(TrendingKind.MOVIE.name, limit).map { recs ->
            recs.mapNotNull { rec ->
                val film = rec.matchedMergeKey?.let { aggregatedHomeDao.getFilm(it) } ?: return@mapNotNull null
                if (film.playableSourceCount <= 0) return@mapNotNull null
                TrendingCardItem(film.toMediaItem().also(::cacheMedia), rec.badgeText, rec.trendScore, rec.platformCount, rec.bestRank)
            }.distinctBy { it.media.id }
        }.flowOn(Dispatchers.IO)

        sectionKey == "trending_anime" -> trendingDao.observeActiveMatchedRecords(TrendingKind.ANIME.name, limit).map { recs ->
            recs.mapNotNull { rec ->
                val film = rec.matchedMergeKey?.let { aggregatedHomeDao.getFilm(it) } ?: return@mapNotNull null
                if (film.playableSourceCount <= 0) return@mapNotNull null
                TrendingCardItem(film.toMediaItem().also(::cacheMedia), rec.badgeText, rec.trendScore, rec.platformCount, rec.bestRank)
            }.distinctBy { it.media.id }
        }.flowOn(Dispatchers.IO)

        sectionKey == "trending_kids" -> trendingDao.observeActiveMatchedRecords(TrendingKind.KIDS.name, limit).map { recs ->
            recs.mapNotNull { rec ->
                val film = rec.matchedMergeKey?.let { aggregatedHomeDao.getFilm(it) } ?: return@mapNotNull null
                if (film.playableSourceCount <= 0) return@mapNotNull null
                TrendingCardItem(film.toMediaItem().also(::cacheMedia), rec.badgeText, rec.trendScore, rec.platformCount, rec.bestRank)
            }.distinctBy { it.media.id }
        }.flowOn(Dispatchers.IO)

        sectionKey == "global_trending" -> globalTrendingFlow.map { (list, _) ->
            list.take(limit).map { item ->
                item.also(::cacheMedia)
                val badge = when {
                    item.externalRatings.tmdb != null -> "TMDB ${item.externalRatings.tmdb}"
                    item.externalRatings.douban != null -> "豆瓣 ${item.externalRatings.douban}"
                    else -> ""
                }
                TrendingCardItem(item, badge)
            }
        }

        sectionKey == "hot_local" -> aggregatedHomeDao.observeHotList(limit).map { list ->
            list.map { TrendingCardItem(it.toMediaItem().also(::cacheMedia), it.latestRemarks) }
        }

        sectionKey == "anime" -> aggregatedHomeDao.observeByContentKind(ContentKind.ANIME.name, limit).map { list ->
            list.map { TrendingCardItem(it.toMediaItem().also(::cacheMedia), it.latestRemarks) }
        }

        sectionKey.startsWith("category:") -> {
            val cat = sectionKey.removePrefix("category:")
            aggregatedHomeDao.observeByCategory(cat, limit).map { list ->
                list.filterNot { e ->
                    e.isShortDrama ||
                        com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(e.unifiedCategory, e.title, e.latestRemarks) ||
                        com.reel.core.data.home.CategoryMapper.isSportsOrLiveMatch(e.unifiedCategory, e.title)
                }.map { TrendingCardItem(it.toMediaItem().also(::cacheMedia), it.latestRemarks) }
            }
        }

        else -> flowOf(emptyList())
    }

    suspend fun getWatchHistory(mediaId: String): WatchHistory? =
        historyDao.getByMediaId(mediaId)?.let {
            WatchHistory(
                mediaId = it.mediaId, title = it.title, posterUrl = it.posterUrl,
                backdropUrl = it.backdropUrl, siteKey = it.siteKey, siteName = it.siteName,
                vodId = it.vodId, episodeIndex = it.episodeIndex, episodeName = it.episodeName,
                positionMs = it.positionMs, durationMs = it.durationMs, updatedAt = it.updatedAt,
                routeFlag = it.routeFlag, rawPlayUrl = it.rawPlayUrl
            )
        }

    fun observeWatchHistory(mediaId: String): Flow<WatchHistory?> =
        historyDao.observeByMediaId(mediaId).map { ent ->
            ent?.let {
                WatchHistory(
                    mediaId = it.mediaId, title = it.title, posterUrl = it.posterUrl,
                    backdropUrl = it.backdropUrl, siteKey = it.siteKey, siteName = it.siteName,
                    vodId = it.vodId, episodeIndex = it.episodeIndex, episodeName = it.episodeName,
                    positionMs = it.positionMs, durationMs = it.durationMs, updatedAt = it.updatedAt,
                    routeFlag = it.routeFlag, rawPlayUrl = it.rawPlayUrl
                )
            }
        }

    fun observeContinueWatching(limit: Int = 20): Flow<List<WatchHistory>> =
        historyDao.observeContinueWatching(limit).map { list ->
            list.map {
                WatchHistory(
                    mediaId = it.mediaId, title = it.title, posterUrl = it.posterUrl,
                    backdropUrl = it.backdropUrl, siteKey = it.siteKey, siteName = it.siteName,
                    vodId = it.vodId, episodeIndex = it.episodeIndex, episodeName = it.episodeName,
                    positionMs = it.positionMs, durationMs = it.durationMs, updatedAt = it.updatedAt,
                    routeFlag = it.routeFlag, rawPlayUrl = it.rawPlayUrl
                )
            }
        }

    fun observeDiary(): Flow<List<DiaryEntry>> =
        diaryDao.observeDiary().map { list ->
            list.distinctBy { it.mediaId }.map {
                DiaryEntry(
                    id = it.id, mediaId = it.mediaId, title = it.title, year = it.year,
                    posterUrl = it.posterUrl, watchedDate = it.watchedDate, rating = it.rating,
                    note = it.note, createdAt = it.createdAt
                )
            }
        }

    fun observeYearStats(year: Int = LocalDate.now().year): Flow<YearStats> {
        val prefix = "$year-%"
        return combine(
            diaryDao.observeYearCount(prefix),
            diaryDao.observeYearMinutes(prefix),
            diaryDao.observeYearReviewCount(prefix)
        ) { count, mins, reviews ->
            YearStats(watchedCount = count, totalHours = mins / 60, reviewCount = reviews)
        }
    }

    fun observeIsInWatchlist(mediaId: String): Flow<Boolean> = watchlistDao.observeExists(mediaId)

    fun observeLatestDiary(mediaId: String): Flow<DiaryEntry?> =
        diaryDao.observeLatestForMedia(mediaId).map {
            it?.let { e ->
                DiaryEntry(e.id, e.mediaId, e.title, e.year, e.posterUrl, e.watchedDate, e.rating, e.note, e.createdAt)
            }
        }

    fun observeSourceConfigs(): Flow<List<SourceConfig>> =
        sourceConfigDao.observeAll().map { entities ->
            entities.mapNotNull { entity ->
                runCatching {
                    val parsed = TvBoxConfigParser.parse(entity.rawJson, entity.url, entity.name)
                    (parsed as? ParsedConfig.SingleRepo)?.config?.copy(
                        id = entity.id,
                        isActive = entity.isActive,
                        updatedAt = entity.updatedAt
                    )
                }.getOrNull()
            }
        }

    private fun stampSitesForConfig(cfg: SourceConfig): SourceConfig {
        val resolvedDefaultJar = if (cfg.spiderJar.isNotBlank()) {
            val md5Suffix = if (cfg.spiderJar.contains(";md5;", ignoreCase = true)) {
                ";md5;" + cfg.spiderJar.substringAfter(";md5;")
            } else ""
            val resolvedUrl = com.reel.core.source.spider.SpiderBridge.validateJarUrl(cfg.spiderJar, cfg.url)
            if (resolvedUrl != null) "$resolvedUrl$md5Suffix" else cfg.spiderJar
        } else ""
        val stampedSites = cfg.sites.map { site ->
            val siteJar = if (site.jar.isNotBlank()) {
                val md5Suffix = if (site.jar.contains(";md5;", ignoreCase = true)) {
                    ";md5;" + site.jar.substringAfter(";md5;")
                } else ""
                val resolvedUrl = com.reel.core.source.spider.SpiderBridge.validateJarUrl(site.jar, cfg.url)
                if (resolvedUrl != null) "$resolvedUrl$md5Suffix" else site.jar
            } else {
                resolvedDefaultJar
            }
            site.copy(jar = siteJar, configId = cfg.id)
        }
        return cfg.copy(sites = stampedSites)
    }

    suspend fun getEnabledConfigs(): List<SourceConfig> {
        val entities = sourceConfigDao.getAllActive()
        return entities.mapNotNull { entity ->
            val parsed = runCatching { TvBoxConfigParser.parse(entity.rawJson, entity.url, entity.name) }.getOrNull()
            (parsed as? ParsedConfig.SingleRepo)?.config
                ?.copy(id = entity.id, isActive = true, updatedAt = entity.updatedAt)
                ?.let(::stampSitesForConfig)
        }
    }

    suspend fun getSourceConfigRawJson(configId: String): String? =
        sourceConfigDao.getById(configId)?.rawJson?.takeIf(String::isNotBlank)

    suspend fun getActiveConfig(): SourceConfig? {
        val enabled = getEnabledConfigs()
        if (enabled.isEmpty()) return null
        val firstJarCfg = enabled.firstOrNull { it.spiderJar.isNotBlank() } ?: enabled.first()
        sourceAggregator.configureDefaultJar(firstJarCfg.spiderJar, firstJarCfg.url, firstJarCfg.id)
        if (enabled.size == 1) return enabled.first()

        // Multi-source merge: CMS (Type 0/1) first, then Type 3 Jar; deduplicate sites by key
        val mergedSites = enabled
            .flatMap { it.sites }
            .sortedBy { if (it.type == 0 || it.type == 1) 0 else 1 }
            .distinctBy { it.key }
        val mergedParses = enabled.flatMap { it.parses }.distinctBy { it.url }
        val mergedLives = enabled.flatMap { it.lives }.distinctBy { it.url }
        return SourceConfig(
            id = enabled.map { it.id }.sorted().joinToString(","),
            name = enabled.joinToString(" + ") { it.name },
            url = firstJarCfg.url,
            spiderJar = firstJarCfg.spiderJar,
            sites = mergedSites,
            parses = mergedParses,
            lives = mergedLives,
            isActive = true,
            updatedAt = enabled.maxOf { it.updatedAt }
        )
    }

    suspend fun importConfigFromUrl(url: String, customName: String? = null): ParsedConfig = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url.trim()).header("User-Agent", "Mozilla/5.0 Reel/0.1").build()
        val raw = okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        importConfigFromJson(raw, url.trim(), customName)
    }

    suspend fun importConfigFromJson(rawJson: String, sourceUrl: String, customName: String? = null): ParsedConfig {
        val name = customName?.takeIf(String::isNotBlank)
            ?: sourceUrl.substringAfterLast('/').substringBefore('?').ifBlank { "我的配置" }
        val parsed = TvBoxConfigParser.parse(rawJson, sourceUrl, name)
        if (parsed is ParsedConfig.SingleRepo) {
            val cfg = parsed.config
            if (cfg.sites.isEmpty() && cfg.lives.isEmpty()) {
                throw IllegalArgumentException("解析出 0 个站点：该地址不是有效的影视仓 JSON 配置或标准 CMS 采集接口，未设为使用中")
            }
            sourceConfigDao.upsert(
                SourceConfigEntity(
                    id = cfg.id,
                    name = cfg.name,
                    url = cfg.url,
                    rawJson = rawJson,
                    siteCount = cfg.sites.size,
                    liveCount = cfg.lives.size,
                    isActive = true,
                    updatedAt = System.currentTimeMillis()
                )
            )
            prefs.removeTombstone("sources", com.reel.core.data.sync.SyncSourceRecord.fingerprintOf(cfg.url, cfg.id))
            // Multi-source mode: keep previously enabled configs active while enabling the newly imported one
            clearHomeAggregationCacheForConfigSwitch()
            cfg.supportedSites().firstOrNull()?.let { prefs.setActiveSiteKey(it.key) }
        }
        return parsed
    }

    suspend fun toggleConfigEnabled(configId: String, enabled: Boolean) {
        val all = sourceConfigDao.observeAll().first()
        val target = all.firstOrNull { it.id == configId } ?: return
        if (enabled) {
            val parsed = runCatching { TvBoxConfigParser.parse(target.rawJson, target.url, target.name) }.getOrNull()
            val cfg = (parsed as? ParsedConfig.SingleRepo)?.config
            if (cfg == null || (cfg.sites.isEmpty() && cfg.lives.isEmpty())) {
                throw IllegalStateException("该配置包含 0 个站点（无效配置），不能启用")
            }
        }
        if (target.isActive != enabled) {
            sourceConfigDao.setEnabled(configId, enabled)
            sourceConfigDao.touchUpdatedAt(configId, System.currentTimeMillis())
            clearHomeAggregationCacheForConfigSwitch()
        }
    }

    suspend fun setActiveConfig(configId: String) {
        val all = sourceConfigDao.observeAll().first()
        val previousActiveId = all.firstOrNull { it.isActive }?.id
        val target = all.firstOrNull { it.id == configId }
        if (target != null) {
            val parsed = runCatching { TvBoxConfigParser.parse(target.rawJson, target.url, target.name) }.getOrNull()
            val cfg = (parsed as? ParsedConfig.SingleRepo)?.config
            if (cfg == null || (cfg.sites.isEmpty() && cfg.lives.isEmpty())) {
                throw IllegalStateException("该配置包含 0 个站点（无效配置），不能设为使用中")
            }
        }
        sourceConfigDao.setActive(configId)
        sourceConfigDao.touchUpdatedAt(configId, System.currentTimeMillis())
        if (previousActiveId != configId) {
            clearHomeAggregationCacheForConfigSwitch()
        }
    }

    suspend fun onSourcesSyncedFromPeer(defaultTmdbApiKey: String) {
        clearHomeAggregationCacheForConfigSwitch()
        getActiveConfig()?.supportedSites()?.firstOrNull()?.let { prefs.setActiveSiteKey(it.key) }
        launchHomeRefreshInBackground(defaultTmdbApiKey, forceRestart = true)
    }

    private suspend fun clearHomeAggregationCacheForConfigSwitch() {
        trendingRefreshJob?.cancel()
        aggregatedHomeDao.clearFilms()
        aggregatedHomeDao.clearSourceEntries()
        aggregatedHomeDao.clearRoutes()
        trendingDao.clearAllMatchRecords()
        trendingDao.clearAllSnapshots()
        trendingDao.clearAllMatchRecords()
        trendingDao.clearAllSnapshots()
        healthCheckScheduler.clearSiteLivenessCache()
        homeAggregator.resetRotation()
        mediaMemoryCache.clear()
    }

    suspend fun deleteConfig(configId: String): SourceConfig? {
        val all = sourceConfigDao.observeAll().first()
        val target = all.firstOrNull { it.id == configId } ?: return null
        sourceConfigDao.delete(configId)
        prefs.recordTombstone("sources", com.reel.core.data.sync.SyncSourceRecord.fingerprintOf(target.url, target.id))
        sourceAggregator.jarSpiderLoader()?.clearConfigCache(configId)

        // Always clear aggregation/route/memory caches on config deletion so no ghost routes or short dramas linger
        clearHomeAggregationCacheForConfigSwitch()

        val remainingActive = sourceConfigDao.getAllActive()
        if (remainingActive.isNotEmpty()) {
            return getActiveConfig()
        }

        val fallback = all
            .filter { it.id != configId }
            .firstNotNullOfOrNull { entity ->
                val parsed = runCatching {
                    TvBoxConfigParser.parse(entity.rawJson, entity.url, entity.name)
                }.getOrNull()
                val cfg = (parsed as? ParsedConfig.SingleRepo)?.config
                if (cfg != null && (cfg.sites.isNotEmpty() || cfg.lives.isNotEmpty())) {
                    cfg.copy(id = entity.id, isActive = true, updatedAt = entity.updatedAt)
                } else null
            }

        if (fallback != null) {
            sourceConfigDao.setActive(fallback.id)
            val firstSite = fallback.supportedSites().firstOrNull()
            if (firstSite != null) {
                prefs.setActiveSiteKey(firstSite.key)
            } else {
                prefs.clearActiveSiteKey()
            }
        } else {
            prefs.clearActiveSiteKey()
        }
        return fallback
    }

    fun observeActiveSiteKey(): Flow<String?> = prefs.activeSiteKey

    suspend fun selectActiveSite(siteKey: String) {
        prefs.setActiveSiteKey(siteKey)
    }

    fun observeTmdbConfig(): Flow<String> = combine(
        prefs.tmdbBaseUrl,
        prefs.tmdbImageBaseUrl,
        prefs.tmdbApiKey,
        prefs.doubanHotEnabled
    ) { base, img, key, douban -> "$base|$img|$key|$douban" }

    suspend fun testTmdbConnection(baseUrl: String, apiKey: String): Result<String> =
        tmdbClient.testConnection(baseUrl, apiKey)

    suspend fun loadHomeFeed(defaultTmdbApiKey: String): HomeFeed {
        val cfg = getActiveConfig()
        val activeSiteKey = prefs.activeSiteKey.first()
        val allSupported = cfg?.sites.orEmpty().filter { sourceAggregator.adapterFor(it) != null }
        val nonCloud = allSupported.filterNot { isCloudOrMetaSite(it) }
        val chosen = allSupported.firstOrNull { it.key == activeSiteKey }
        val candidates = buildList {
            if (chosen != null) add(chosen)
            addAll(nonCloud.filter { it.key != chosen?.key })
            addAll(allSupported.filter { s -> none { it.key == s.key } })
        }

        val feed = homeFeedGenerator.loadHome(
            date = LocalDate.now(),
            candidateSites = candidates,
            tmdbBaseUrl = prefs.getTmdbBaseUrl(),
            tmdbImageBaseUrl = prefs.getTmdbImageBaseUrl(),
            tmdbApiKey = prefs.getTmdbApiKey().ifBlank { defaultTmdbApiKey }
        )
        feed.todayFilm?.let { cacheMedia(it) }
        feed.newArrivals.forEach { cacheMedia(it) }
        feed.categoryShelves.forEach { shelf -> shelf.items.forEach { cacheMedia(it) } }
        return feed
    }

    private fun isCloudOrMetaSite(site: SiteConfig): Boolean =
        com.reel.core.source.adapter.CloudDriveClassifier.isCloudOrMetaSite(site)

    private fun isCleanVideoSearchSite(site: SiteConfig): Boolean {
        if (isCloudOrMetaSite(site)) return false
        if (com.reel.core.data.home.CategoryMapper.isHongGuoSite(site.key, site.name, site.api)) return false
        if (com.reel.core.data.home.CategoryMapper.isBilibiliText("${site.key} ${site.name} ${site.api}")) return false
        return !com.reel.core.data.home.ContentClassifier.deriveSiteVertical(site).shouldPreSkipInHomeAggregation
    }

    suspend fun loadSiteHome(site: SiteConfig) = run {
        getActiveConfig()
        sourceAggregator.adapterFor(site)?.fetchHome(site)
            ?.also { res -> res.items.forEach { cacheMedia(it) } }
    }

    suspend fun loadCategory(site: SiteConfig, typeId: String, page: Int = 1): List<MediaItem> {
        getActiveConfig()
        return sourceAggregator.adapterFor(site)?.fetchCategory(site, typeId, page).orEmpty()
            .also { list -> list.forEach { cacheMedia(it) } }
    }

    private fun normalizeForSearch(s: String): String =
        s.lowercase().replace(Regex("[\\s·・:：\\-—_《》【】\\[\\]()（）!！?？,，.。]"), "")

    private fun computeSearchRelevance(
        title: String,
        queryRaw: String,
        actors: List<String> = emptyList(),
        director: String = ""
    ): Int {
        val qNorm = normalizeForSearch(queryRaw)
        val tNorm = normalizeForSearch(title)
        if (qNorm.isEmpty() || tNorm.isEmpty()) return 0

        // Drop "[电影解说]" / "解说" recap clips unless the user explicitly searched for "解说"
        if (!queryRaw.contains("解说") && (title.contains("电影解说") || title.contains("[解说]") || title.contains("【解说】"))) {
            return 0
        }

        if (tNorm == qNorm) return 1000
        if (tNorm.startsWith(qNorm)) return 800
        if (tNorm.contains(qNorm)) return 650
        if (qNorm.length >= 3 && qNorm.startsWith(tNorm) && tNorm.length >= 2) return 500

        // Multi-token space-separated query: all tokens must appear in title
        val tokens = queryRaw.trim().split(Regex("\\s+")).map(::normalizeForSearch).filter { it.isNotEmpty() }
        if (tokens.size >= 2 && tokens.all { tNorm.contains(it) }) return 550

        // Actor / director match (when user searches a person's name)
        if (director.isNotBlank() && normalizeForSearch(director).contains(qNorm)) return 400
        if (actors.any { normalizeForSearch(it).contains(qNorm) }) return 400

        // High character overlap fallback for longer titles (e.g. minor punctuation/numeral variation like 两京15日)
        if (qNorm.length >= 4) {
            val qChars = qNorm.toList()
            val matched = qChars.count { it in tNorm }
            val ratio = matched.toDouble() / qChars.size
            if (ratio >= 0.75) return 300
        }
        return 0
    }

    suspend fun searchAcrossSources(keyword: String): List<AggregatedVod> {
        val sites = getActiveConfig()?.sites.orEmpty().filter(::isCleanVideoSearchSite)
        if (sites.isEmpty()) return emptyList()
        return sourceAggregator.searchAll(sites, keyword).mapNotNull { vod ->
            val nonCloud = vod.routes.filterNot(com.reel.core.source.adapter.CloudDriveClassifier::isCloudRoute)
            if (nonCloud.isEmpty()) return@mapNotNull null
            val score = computeSearchRelevance(vod.title, keyword)
            if (score <= 0) return@mapNotNull null
            score to vod.copy(routes = nonCloud)
        }
            .sortedWith(compareByDescending<Pair<Int, AggregatedVod>> { it.first }.thenByDescending { it.second.routes.size })
            .map { it.second }
    }

    data class SearchSuggestion(
        val title: String,
        val year: Int? = null,
        val tag: String = "",
        val isLocalHot: Boolean = false
    )

    /**
     * Two-layer live title autocomplete:
     * 1) Instant (<15ms) local hot catalog hits (ranked by prefix match + hot rankScore).
     * 2) Keyless Douban popular suggestions merged & deduplicated (hot local hits stay on top).
     */
    fun suggestTitlesFlow(query: String, scope: String): Flow<List<SearchSuggestion>> = flow {
        val kw = query.trim()
        if (kw.isEmpty()) {
            emit(emptyList())
            return@flow
        }
        val qNorm = normalizeForSearch(kw)
        if (qNorm.isEmpty()) {
            emit(emptyList())
            return@flow
        }

        // Layer 1: Instant local hot catalog (strictly scoped)
        val localPool = if (scope == "short_drama") {
            runCatching { aggregatedHomeDao.observeShortDramas(400).first() }.getOrDefault(emptyList())
        } else {
            runCatching { aggregatedHomeDao.getAllFilmsByHot(500) }.getOrDefault(emptyList())
        }
        val knownShortNorms: Set<String> = if (scope == "library") {
            runCatching { aggregatedHomeDao.observeShortDramas(400).first() }
                .getOrDefault(emptyList())
                .map { normalizeForSearch(it.title) }
                .toSet()
        } else emptySet()

        val localFilms = localPool
            .filter { e ->
                val tNorm = normalizeForSearch(e.title)
                val isShort = e.isShortDrama ||
                    com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(e.unifiedCategory, e.title, e.latestRemarks)
                tNorm.contains(qNorm) && when (scope) {
                    "short_drama" -> isShort
                    "library" -> !isShort && tNorm !in knownShortNorms
                    else -> true
                }
            }
            .sortedWith(
                compareByDescending<AggregatedFilmEntity> { normalizeForSearch(it.title).startsWith(qNorm) }
                    .thenByDescending { it.rankScore }
            )
            .distinctBy { normalizeForSearch(it.title) }
            .take(8)

        val localSuggestions = localFilms.map { e ->
            val isShort = e.isShortDrama ||
                com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(e.unifiedCategory, e.title, e.latestRemarks)
            val kindTag = when {
                isShort -> "短剧"
                e.kind == MediaKind.ANIME.name -> "动漫"
                e.kind == MediaKind.VARIETY.name -> "综艺"
                e.kind == MediaKind.MOVIE.name || e.kind == MediaKind.DOCUMENTARY.name -> "电影"
                else -> "剧集"
            }
            SearchSuggestion(
                title = e.title,
                year = e.year,
                tag = listOfNotNull(e.year?.toString(), kindTag).joinToString(" · "),
                isLocalHot = true
            )
        }
        emit(localSuggestions)

        // Layer 2: Douban popular suggestions (strictly skipped for short_drama; short-drama titles filtered out for library)
        if (scope != "short_drama") {
            val doubanList = runCatching { doubanClient.suggestTitles(kw, limit = 8) }.getOrDefault(emptyList())
            if (doubanList.isNotEmpty()) {
                val merged = LinkedHashMap<String, SearchSuggestion>()
                for (s in localSuggestions) {
                    merged.putIfAbsent(normalizeForSearch(s.title), s)
                }
                for (d in doubanList) {
                    val norm = normalizeForSearch(d.title)
                    if (norm.isEmpty() || merged.containsKey(norm)) continue
                    if (scope == "library") {
                        val isShortTitle = norm in knownShortNorms ||
                            com.reel.core.data.home.CategoryMapper.isLikelyShortDrama("", d.title, "")
                        if (isShortTitle) continue
                    }
                    merged[norm] = SearchSuggestion(
                        title = d.title,
                        year = d.year,
                        tag = listOfNotNull(d.year?.toString(), d.kindLabel).joinToString(" · "),
                        isLocalHot = false
                    )
                }
                val ranked = merged.values.sortedWith(
                    compareByDescending<SearchSuggestion> { normalizeForSearch(it.title).startsWith(qNorm) }
                        .thenByDescending { it.isLocalHot }
                        .thenByDescending { it.year ?: 0 }
                ).take(10)
                emit(ranked)
            }
        }
    }

    /**
     * Ultra-fast progressive search:
     * 1) Instant (<20ms) local Room cache hits appear immediately.
     * 2) 14-way latency-ranked online search streams results as fast sites respond (<=4s cap).
     */
    fun searchStreaming(keyword: String, scope: String): Flow<List<MediaItem>> = flow {
        val kw = keyword.trim()
        if (kw.isBlank()) {
            emit(emptyList())
            return@flow
        }

        // Step 1: Instant local Room hits so user sees results within ~20ms
        val localFilms = runCatching { aggregatedHomeDao.getAllFilmsByHot(500) }.getOrDefault(emptyList())
            .filter { e ->
                e.title.contains(kw, ignoreCase = true) && when (scope) {
                    "short_drama" -> e.isShortDrama || com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(e.unifiedCategory, e.title, e.latestRemarks)
                    "library" -> !(e.isShortDrama || com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(e.unifiedCategory, e.title, e.latestRemarks))
                    else -> true
                }
            }
            .take(25)
            .map { it.toMediaItem().also(::cacheMedia) }

        if (localFilms.isNotEmpty()) {
            emit(localFilms)
        }

        // Step 2: Progressive online search across latency-ranked sites
        val cfg = getActiveConfig() ?: return@flow
        val targetSites = when (scope) {
            "short_drama" -> cfg.supportedSites().filter { site ->
                if (!isCleanVideoSearchSite(site)) return@filter false
                site.type == 0 || site.type == 1 ||
                    com.reel.core.data.home.CategoryMapper.isShortDramaSite(site.key, site.name)
            }
            else -> cfg.sites.filter(::isCleanVideoSearchSite)
        }
        if (targetSites.isEmpty()) return@flow

        val localByNorm: Map<String, MediaItem> = localFilms.associateBy { normalizeForSearch(it.title) }
        sourceAggregator.searchAllStreaming(
            sites = targetSites,
            keyword = kw,
            maxConcurrency = 14,
            perSiteTimeoutMs = 3_500L,
            overallTimeoutMs = 4_000L
        ).collect { vods ->
            val onlineItems = vods.mapNotNull { vod ->
                val nonCloud = vod.routes.filterNot(com.reel.core.source.adapter.CloudDriveClassifier::isCloudRoute)
                if (nonCloud.isEmpty()) return@mapNotNull null
                val relevance = computeSearchRelevance(vod.title, kw)
                if (relevance <= 0) return@mapNotNull null
                val fromShortSite = nonCloud.any { r ->
                    com.reel.core.data.home.CategoryMapper.isShortDramaSite(r.siteKey, r.siteName)
                }
                val likelyShort = fromShortSite ||
                    com.reel.core.data.home.CategoryMapper.isLikelyShortDrama("", vod.title, vod.remarks)
                when (scope) {
                    "short_drama" -> {
                        if (!likelyShort) return@mapNotNull null
                    }
                    "library" -> {
                        if (likelyShort) return@mapNotNull null
                    }
                }
                val idPrefix = when (scope) {
                    "short_drama" -> "sd_agg"
                    "library" -> "lib_agg"
                    else -> "agg"
                }
                MediaItem(
                    id = "$idPrefix:${vod.normalizedTitle}",
                    title = vod.title,
                    year = vod.year,
                    kind = vod.kind,
                    posterUrl = vod.posterUrl,
                    routes = nonCloud,
                    remarks = vod.remarks,
                    isShortDrama = likelyShort
                ).also(::cacheMedia)
            }
            // Merge online hits (preferred, with live routes) + remaining local hits, ranked by relevance then route count
            val merged = LinkedHashMap<String, MediaItem>()
            for (item in onlineItems) {
                merged.putIfAbsent(normalizeForSearch(item.title), item)
            }
            for ((norm, localItem) in localByNorm) {
                merged.putIfAbsent(norm, localItem)
            }
            val ranked = merged.values.sortedWith(
                compareByDescending<MediaItem> { computeSearchRelevance(it.title, kw, it.cast, it.director) }
                    .thenByDescending { it.routes.size }
            )
            emit(ranked)
        }
    }

    fun observeHomeSections(): Flow<HomeSections> {
        val categoriesFlow = combine(
            aggregatedHomeDao.observeByCategory("国产剧", 60),
            aggregatedHomeDao.observeByCategory("国产电影", 60),
            aggregatedHomeDao.observeByCategory("综艺", 60),
            aggregatedHomeDao.observeByCategory("海外影视", 60)
        ) { drama, movie, variety, overseas ->
            listOf(
                "国产剧" to drama,
                "国产电影" to movie,
                "综艺" to variety,
                "海外影视" to overseas
            ).mapNotNull { (title, entities) ->
                val filtered = entities.filterNot { e ->
                    val ck = ContentKind.fromNameOrUnknown(e.contentKind)
                    val isNonMainVideo = ck == ContentKind.ANIME || ck == ContentKind.KIDS ||
                        ck == ContentKind.SHORT_DRAMA || ck == ContentKind.SPORTS ||
                        ck == ContentKind.MUSIC || ck == ContentKind.AUDIO ||
                        ck == ContentKind.LIFESTYLE || ck == ContentKind.OTHER_NON_VIDEO
                    val isAnimeTitle = com.reel.core.data.home.CategoryMapper.isAnimeOrDonghua(e.unifiedCategory, e.title)
                    val wrongForShelf = when (title) {
                        "国产电影" -> isNonMainVideo || isAnimeTitle || ck == ContentKind.VARIETY ||
                            ck == ContentKind.DOCUMENTARY || e.kind == MediaKind.SERIES.name || ck == ContentKind.TV
                        "国产剧" -> isNonMainVideo || isAnimeTitle || ck == ContentKind.VARIETY ||
                            ck == ContentKind.DOCUMENTARY || e.kind == MediaKind.MOVIE.name || ck == ContentKind.MOVIE
                        "海外影视" -> isNonMainVideo || isAnimeTitle || ck == ContentKind.VARIETY ||
                            com.reel.core.data.home.CategoryMapper.isDomesticRegionText(e.region, "") ||
                            (!com.reel.core.data.home.CategoryMapper.isOverseasRegionText(e.region, "") && e.region.isBlank())
                        else -> isNonMainVideo || isAnimeTitle
                    }
                    e.isShortDrama ||
                        wrongForShelf ||
                        com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(e.unifiedCategory, e.title, e.latestRemarks) ||
                        com.reel.core.data.home.CategoryMapper.isSportsOrLiveMatch(e.unifiedCategory, e.title)
                }
                if (filtered.isEmpty()) null
                else HomeCategoryShelf(title, title, filtered.map { it.toMediaItem().also(::cacheMedia) })
            }
        }
        val extraShelvesFlow = combine(
            aggregatedHomeDao.observeByContentKind(ContentKind.ANIME.name, 60),
            aggregatedHomeDao.observeShortDramas(60)
        ) { anime, shorts -> anime to shorts }
        val trendingFlow = combine(
            trendingDao.observeActiveSnapshot(),
            trendingDao.observeActiveMatchedRecords(TrendingKind.TV.name, 40),
            trendingDao.observeActiveMatchedRecords(TrendingKind.MOVIE.name, 40),
            trendingDao.observeActiveMatchedRecords(TrendingKind.ANIME.name, 40),
            trendingDao.observeActiveMatchedRecords(TrendingKind.KIDS.name, 40)
        ) { snap, tvRecs, movieRecs, animeRecs, kidsRecs ->
            listOf(snap, tvRecs, movieRecs, animeRecs, kidsRecs)
        }
        val baseHomeFlow = combine(
            observeSourceConfigs(),
            aggregatedHomeDao.observeHotList(200),
            categoriesFlow,
            extraShelvesFlow,
            aggregatedHomeDao.observeContentKindCounts()
        ) { cfgs, hot, shelves, (anime, shorts), kindRows ->
            val enabledCfgs = cfgs.filter { it.isActive }.ifEmpty { cfgs.take(1) }
            val activeSignature = enabledCfgs.map { it.id }.sorted().joinToString(",").takeIf { it.isNotBlank() }
            val breakdown = kindRows.associate { ContentKind.fromNameOrUnknown(it.contentKind) to it.count }
            val totalFilms = breakdown.values.sum()
            val eligibleFilms = breakdown.entries.filter { it.key.hotListEligible }.sumOf { it.value }
            val shortDramaFilms = breakdown[ContentKind.SHORT_DRAMA] ?: 0
            HomeSections(
                hotList = hot.map { it.toMediaItem().also(::cacheMedia) },
                categoryChannels = shelves,
                animeShelf = anime.map { it.toMediaItem().also(::cacheMedia) },
                shortDramaShelf = shorts.map { it.toMediaItem().also(::cacheMedia) },
                hasSource = cfgs.isNotEmpty(),
                activeConfigId = activeSignature,
                supportedSiteCount = enabledCfgs.flatMap { it.supportedSites() }.distinctBy { it.key }.size,
                unsupportedSiteCount = enabledCfgs.flatMap { it.sites.filterNot { s -> s.isSupportedInM2() } }.distinctBy { it.key }.size,
                filterStats = HomeFilterStats(
                    totalFilms = totalFilms,
                    eligibleFilms = eligibleFilms,
                    shortDramaFilms = shortDramaFilms,
                    filteredBreakdown = breakdown
                )
            )
        }
        return combine(baseHomeFlow, trendingFlow, trendingStatusFlow) { base, trendPack, statusText ->
            val snap = trendPack[0] as? TrendingSnapshotEntity
            @Suppress("UNCHECKED_CAST")
            val tvRecs = trendPack[1] as List<TrendingMatchRecordEntity>
            @Suppress("UNCHECKED_CAST")
            val movieRecs = trendPack[2] as List<TrendingMatchRecordEntity>
            @Suppress("UNCHECKED_CAST")
            val animeRecs = trendPack[3] as List<TrendingMatchRecordEntity>
            @Suppress("UNCHECKED_CAST")
            val kidsRecs = trendPack[4] as List<TrendingMatchRecordEntity>
            val now = System.currentTimeMillis()
            val ageMs = snap?.let { (now - it.fetchedAt).coerceAtLeast(0L) }
            val withinStaleCeiling = ageMs != null && ageMs <= com.reel.core.data.trending.TrendingMergePolicy.SNAPSHOT_STALE_MAX_MS

            if (snap == null || !withinStaleCeiling) {
                val reason = statusText.ifBlank {
                    if (snap == null) "等待爱优腾热播榜同步…" else "爱优腾快照已超48小时，暂用本地榜"
                }
                return@combine base.copy(
                    hotDramas = emptyList(),
                    hotMovies = emptyList(),
                    hotAnimes = emptyList(),
                    hotKids = emptyList(),
                    hotListMode = "LOCAL_FALLBACK",
                    hotListFallbackReason = reason
                )
            }

            suspend fun resolveCards(recs: List<TrendingMatchRecordEntity>): List<TrendingCardItem> =
                recs.mapNotNull { rec ->
                    val key = rec.matchedMergeKey ?: return@mapNotNull null
                    val film = aggregatedHomeDao.getFilm(key) ?: return@mapNotNull null
                    if (film.playableSourceCount <= 0) return@mapNotNull null
                    val media = film.toMediaItem().also(::cacheMedia)
                    TrendingCardItem(
                        media = media,
                        badgeText = rec.badgeText,
                        trendScore = rec.trendScore,
                        platformCount = rec.platformCount,
                        bestRank = rec.bestRank
                    )
                }

            val dramas = resolveCards(tvRecs).distinctBy { it.media.id }
            val movies = resolveCards(movieRecs).distinctBy { it.media.id }
            val animes = resolveCards(animeRecs).distinctBy { it.media.id }
            val kids = resolveCards(kidsRecs).distinctBy { it.media.id }
            if (dramas.isEmpty() && movies.isEmpty()) {
                base.copy(
                    hotDramas = emptyList(),
                    hotMovies = emptyList(),
                    hotAnimes = animes,
                    hotKids = kids,
                    hotListMode = "LOCAL_FALLBACK",
                    hotListFallbackReason = statusText.ifBlank { "爱优腾暂无可播命中，暂用本地榜" }
                )
            } else {
                val mode = if (ageMs < com.reel.core.data.trending.TrendingMergePolicy.SNAPSHOT_TTL_MS) {
                    "TRENDING_FRESH"
                } else {
                    "TRENDING_STALE"
                }
                base.copy(
                    hotDramas = dramas,
                    hotMovies = movies,
                    hotAnimes = animes,
                    hotKids = kids,
                    hotListMode = mode,
                    hotListFallbackReason = if (mode == "TRENDING_STALE") "using_stale_trending_snapshot" else ""
                )
            }
        }.flowOn(Dispatchers.IO)
    }

    data class HomeRefreshResult(
        val globalTrending: List<MediaItem> = emptyList(),
        val globalTrendingSource: String = "TMDB",
        val pendingRecheckCount: Int = 0,
        val report: com.reel.core.data.home.HealthCheckReport? = null
    )

    suspend fun refreshHomeInBackground(
        defaultTmdbApiKey: String,
        manualRefresh: Boolean = false,
        onFirstBatchReady: (() -> Unit)? = null
    ): HomeRefreshResult = coroutineScope {
        val cfg = getActiveConfig() ?: return@coroutineScope HomeRefreshResult()
        val usableSites = cfg.supportedSites()
        if (usableSites.isEmpty()) {
            onFirstBatchReady?.invoke()
            return@coroutineScope HomeRefreshResult()
        }

        // Launch Global Trending (TMDB priority -> Douban overseas keyless fallback) concurrently
        val apiKey = prefs.getTmdbApiKey().ifBlank { defaultTmdbApiKey }
        val tmdbDeferred = async(Dispatchers.IO) {
            val tmdbList = if (apiKey.isNotBlank()) {
                runCatching {
                    tmdbClient.trending(prefs.getTmdbBaseUrl(), prefs.getTmdbImageBaseUrl(), apiKey)
                        .take(40)
                        .onEach { cacheMedia(it) }
                }.getOrDefault(emptyList())
            } else emptyList()

            if (tmdbList.isNotEmpty()) {
                globalTrendingFlow.value = tmdbList to "TMDB"
                tmdbList to "TMDB"
            } else {
                val doubanList = runCatching {
                    doubanClient.fetchHotOverseas().take(36).onEach { cacheMedia(it) }
                }.getOrDefault(emptyList())
                if (doubanList.isNotEmpty()) {
                    globalTrendingFlow.value = doubanList to "豆瓣热榜"
                }
                doubanList to "豆瓣热榜"
            }
        }

        val cmsSites = usableSites.filter { it.type == 0 || it.type == 1 }
        val type3Sites = usableSites.filter { it.type == 3 }

        // 3-Way Parallel Pipeline (T = 0ms):
        // 1) Global Trending (tmdbDeferred above)
        // 2) 爱优腾 4-list Trending Fetch & Match (starts immediately, never blocked by CMS aggregation!)
        // 3) Stage 1 Fast Pass (~1-2s): fastest sites fetch latest homepage only & stream first 3 sites straight to Room!
        launchTrendingRefreshInBackground(usableSites, defaultTmdbApiKey, manualRefresh = manualRefresh)

        val report = if (cmsSites.isNotEmpty()) {
            // Stage 1: Ultra-fast latest-updates pass (1 request/site, 12-way concurrency, flush after fastest 3 sites)
            homeAggregator.aggregateFromSites(
                cmsSites,
                perSiteTimeoutMs = 3_000L,
                pagesPerSite = 1,
                overallTimeoutMs = 3_500L,
                maxItemsPerSite = 30,
                maxCategoriesPerSite = 1,
                maxConcurrency = 12,
                firstBatchSiteCount = 3,
                onFirstBatchFlushed = onFirstBatchReady
            )
            onFirstBatchReady?.invoke()

            // Stage 2: Deep category enrichment + Type 3 spiders + playability check + HD poster upgrade run silently in background
            trendingBgScope.launch {
                runCatching {
                    homeAggregator.aggregateFromSites(
                        cmsSites,
                        perSiteTimeoutMs = 6_000L,
                        pagesPerSite = 4,
                        overallTimeoutMs = 12_000L,
                        maxItemsPerSite = 120,
                        maxCategoriesPerSite = 6,
                        maxConcurrency = 12
                    )
                }
                if (type3Sites.isNotEmpty()) {
                    runCatching {
                        homeAggregator.aggregateFromSites(
                            type3Sites,
                            perSiteTimeoutMs = 6_000L,
                            pagesPerSite = 2,
                            overallTimeoutMs = 12_000L,
                            maxItemsPerSite = 80,
                            maxConcurrency = 8
                        )
                    }
                }
                runCatching {
                    healthCheckScheduler.runIncrementalCheck(
                        candidateLimit = 250,
                        maxConcurrency = 12,
                        options = com.reel.core.data.home.HealthCheckOptions(
                            globalConcurrency = 12,
                            perSiteConcurrency = 3,
                            enableSitePreProbe = true,
                            skipNonDirectRoutes = true,
                            useTightTimeouts = true,
                            singleRequestTimeoutMs = 4_000L,
                            stopOnFirstPass = true,
                            prioritizeTop30 = true,
                            overallDeadlineMs = 8_000L,
                            firstBatchThreshold = 6,
                            cmsSiteFastPass = true
                        ),
                        sites = cmsSites,
                        onFirstBatchReady = null
                    )
                }
                launchHomeShelfPosterUpgradeInBackground(defaultTmdbApiKey)
                runCatching { checkFollowedShowUpdates() }
                // If trending still has low match count after Stage 2 populated Room, auto-retry once so user never needs manual refresh
                val activeSnap = runCatching { trendingDao.getActiveSnapshot() }.getOrNull()
                val matchedNow = if (activeSnap != null) {
                    runCatching { trendingDao.getMatchedRecordsForSnapshot(activeSnap.snapshotId).size }.getOrDefault(0)
                } else 0
                if (matchedNow < 20 && trendingRefreshJob?.isActive != true) {
                    launchTrendingRefreshInBackground(usableSites, defaultTmdbApiKey, manualRefresh = true)
                }
            }
            null
        } else {
            // Type 3 only path: stream first 3 fast sites straight to Room
            homeAggregator.aggregateFromSites(
                usableSites,
                perSiteTimeoutMs = 4_500L,
                pagesPerSite = 1,
                overallTimeoutMs = 6_000L,
                maxConcurrency = 10,
                firstBatchSiteCount = 3,
                onFirstBatchFlushed = onFirstBatchReady
            )
            onFirstBatchReady?.invoke()
            trendingBgScope.launch {
                runCatching {
                    healthCheckScheduler.runIncrementalCheck(
                        candidateLimit = 250,
                        maxConcurrency = 12,
                        options = com.reel.core.data.home.HealthCheckOptions(
                            globalConcurrency = 12,
                            perSiteConcurrency = 3,
                            enableSitePreProbe = true,
                            skipNonDirectRoutes = true,
                            useTightTimeouts = true,
                            singleRequestTimeoutMs = 5_000L,
                            stopOnFirstPass = true,
                            prioritizeTop30 = true,
                            overallDeadlineMs = 12_000L,
                            firstBatchThreshold = 6,
                            cmsSiteFastPass = true
                        ),
                        sites = usableSites,
                        onFirstBatchReady = null
                    )
                }
                launchHomeShelfPosterUpgradeInBackground(defaultTmdbApiKey)
                runCatching { checkFollowedShowUpdates() }
                // If trending still has low match count after Stage 2 populated Room, auto-retry once so user never needs manual refresh
                val activeSnap = runCatching { trendingDao.getActiveSnapshot() }.getOrNull()
                val matchedNow = if (activeSnap != null) {
                    runCatching { trendingDao.getMatchedRecordsForSnapshot(activeSnap.snapshotId).size }.getOrDefault(0)
                } else 0
                if (matchedNow < 20 && trendingRefreshJob?.isActive != true) {
                    launchTrendingRefreshInBackground(usableSites, defaultTmdbApiKey, manualRefresh = true)
                }
            }
            null
        }

        val (globalList, globalSrc) = tmdbDeferred.await()
        HomeRefreshResult(
            globalTrending = globalList,
            globalTrendingSource = globalSrc,
            pendingRecheckCount = 0,
            report = null
        )
    }

    private val attemptedPosterUpgradeKeys = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun launchHomeShelfPosterUpgradeInBackground(defaultTmdbApiKey: String) {
        if (posterUpgradeJob?.isActive == true) return
        posterUpgradeJob = trendingBgScope.launch {
            runCatching {
                val categories = listOf("国产电影", "国产剧", "海外影视", "综艺")
                val candidates = LinkedHashMap<String, AggregatedFilmEntity>()
                for (cat in categories) {
                    val list = aggregatedHomeDao.observeByCategory(cat, 60).first()
                    for (item in list) {
                        if (!HomeAggregator.isHighResPoster(item.posterUrl) &&
                            item.mergeKey !in attemptedPosterUpgradeKeys
                        ) {
                            candidates.putIfAbsent(item.mergeKey, item)
                        }
                    }
                }
                // Also upgrade trending, anime, short dramas, continue watching, and watchlist
                val extraLists = listOf(
                    runCatching { aggregatedHomeDao.observeHotList(40).first() }.getOrDefault(emptyList()),
                    runCatching { aggregatedHomeDao.observeByContentKind(ContentKind.ANIME.name, 40).first() }.getOrDefault(emptyList()),
                    runCatching { aggregatedHomeDao.observeShortDramas(40).first() }.getOrDefault(emptyList())
                )
                for (list in extraLists) {
                    for (item in list) {
                        if (!HomeAggregator.isHighResPoster(item.posterUrl) &&
                            item.mergeKey !in attemptedPosterUpgradeKeys
                        ) {
                            candidates.putIfAbsent(item.mergeKey, item)
                        }
                    }
                }
                val historyIds = runCatching { historyDao.getAll().map { it.mediaId } }.getOrDefault(emptyList())
                val watchlistIds = runCatching { watchlistDao.getAll().map { it.mediaId } }.getOrDefault(emptyList())
                for (mid in (historyIds + watchlistIds).distinct().take(40)) {
                    if (mid in attemptedPosterUpgradeKeys) continue
                    val film = aggregatedHomeDao.getFilm(mid) ?: continue
                    if (!HomeAggregator.isHighResPoster(film.posterUrl)) {
                        candidates.putIfAbsent(film.mergeKey, film)
                    }
                }
                if (candidates.isEmpty()) return@runCatching
                val tmdbKey = prefs.getTmdbApiKey().ifBlank { defaultTmdbApiKey }
                val sem = Semaphore(4)
                coroutineScope {
                    candidates.values.forEach { film ->
                        launch {
                            sem.withPermit {
                                attemptedPosterUpgradeKeys.add(film.mergeKey)
                                // First upgrade low-res Douban / iQiyi / Tencent URLs directly if applicable
                                val directUpgraded = com.reel.core.metadata.DoubanClient.upgradePosterUrl(film.posterUrl)
                                if (!directUpgraded.isNullOrBlank() &&
                                    directUpgraded != film.posterUrl &&
                                    HomeAggregator.isHighResPoster(directUpgraded)
                                ) {
                                    homeAggregator.onPosterUpgraded(
                                        mergeKey = film.mergeKey,
                                        posterUrl = directUpgraded,
                                        posterReferer = com.reel.core.model.PosterUrlUpgrader.resolveReferer(directUpgraded)
                                    )
                                    runCatching { historyDao.updatePoster(film.mergeKey, directUpgraded, null) }
                                    runCatching { watchlistDao.updatePoster(film.mergeKey, directUpgraded) }
                                    return@withPermit
                                }
                                val doubanPoster = runCatching {
                                    doubanClient.findHdPoster(film.title, film.year)
                                }.getOrNull()
                                if (!doubanPoster.isNullOrBlank()) {
                                    homeAggregator.onPosterUpgraded(
                                        mergeKey = film.mergeKey,
                                        posterUrl = doubanPoster,
                                        posterReferer = com.reel.core.metadata.DoubanClient.REFERER
                                    )
                                    runCatching { historyDao.updatePoster(film.mergeKey, doubanPoster, null) }
                                    runCatching { watchlistDao.updatePoster(film.mergeKey, doubanPoster) }
                                    return@withPermit
                                }
                                if (tmdbKey.isNotBlank()) {
                                    val tmdbHit = runCatching {
                                        metadataEnricher.enrich(film.toMediaItem(), tmdbKey)
                                    }.getOrNull()
                                    val tmdbPoster = tmdbHit?.posterUrl
                                    if (!tmdbPoster.isNullOrBlank() && HomeAggregator.isHighResPoster(tmdbPoster)) {
                                        homeAggregator.onPosterUpgraded(
                                            mergeKey = film.mergeKey,
                                            posterUrl = tmdbPoster,
                                            posterReferer = null
                                        )
                                        runCatching { historyDao.updatePoster(film.mergeKey, tmdbPoster, tmdbHit.backdropUrl) }
                                        runCatching { watchlistDao.updatePoster(film.mergeKey, tmdbPoster) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun launchTrendingRefreshInBackground(
        usableSites: List<SiteConfig>,
        defaultTmdbApiKey: String,
        manualRefresh: Boolean = false
    ) {
        if (manualRefresh) {
            trendingRefreshJob?.cancel()
        } else if (trendingRefreshJob?.isActive == true) {
            return
        }
        trendingRefreshJob = trendingBgScope.launch {
            runCatching {
                trendingMatcher.refreshAndMatchInBackground(
                    sites = usableSites,
                    defaultTmdbApiKey = defaultTmdbApiKey,
                    forceRetryIncomplete = manualRefresh,
                    onStatus = { trendingStatusFlow.value = it }
                )
            }.onFailure { err ->
                trendingStatusFlow.value = "爱优腾同步异常(${err.javaClass.simpleName})，暂用本地榜"
            }
        }
    }

    private fun AggregatedFilmEntity.toMediaItem(): MediaItem = MediaItem(
        id = mergeKey,
        tmdbId = tmdbId,
        title = title,
        year = year,
        kind = runCatching { MediaKind.valueOf(kind) }.getOrDefault(MediaKind.MOVIE),
        region = region,
        posterUrl = posterUrl,
        posterReferer = posterReferer,
        backdropUrl = backdropUrl,
        synopsis = synopsis,
        externalRatings = ExternalRatings(tmdb = tmdbRating),
        remarks = latestRemarks,
        rawCategory = unifiedCategory,
        isCloudOnly = isCloudOnly,
        isShortDrama = isShortDrama
    )

    suspend fun sortRoutesByPolicy(mediaKey: String, routes: List<PlayRoute>): List<PlayRoute> {
        if (routes.size <= 1) return routes
        val records = playabilityDao.getForFilm(mediaKey).associateBy { it.siteKey }
        val adPenalties = prefs.getAdSitePenalties()
        return routes.sortedWith(
            compareBy<PlayRoute> { routeTypeRank(it.routeType) }
                .thenBy { RouteAdRanker.tierRank(adPenalties[it.siteKey] ?: 0) }
                .thenByDescending {
                    routeFeedbackScore(records[it.siteKey]) - (adPenalties[it.siteKey] ?: 0) * 15
                }
                .thenBy { records[it.siteKey]?.latencyMs ?: it.latencyMs ?: Int.MAX_VALUE }
        )
    }

    fun observeAdPenalizedSiteKeys(): Flow<Set<String>> =
        prefs.adSitePenalties.map { it.keys }

    suspend fun getAdPenalizedSiteKeys(): Set<String> =
        prefs.getAdSitePenalties().keys

    suspend fun recordAutoHlsAdHit(siteKey: String) {
        prefs.recordAdSitePenalty(siteKey, delta = 1, minFloor = 1)
    }

    suspend fun markSiteHasHardAd(siteKey: String) {
        prefs.recordAdSitePenalty(siteKey, delta = 5, minFloor = 5)
    }

    suspend fun clearAdSitePenalties() {
        prefs.clearAdSitePenalties()
    }

    private fun routeTypeRank(type: RouteType): Int = when (type) {
        RouteType.DIRECT -> 0
        RouteType.PARSE -> 1
        RouteType.CLOUD_DRIVE -> 2
    }

    private fun routeFeedbackScore(rec: PlayabilityRecordEntity?): Int {
        if (rec == null) return 0
        val feedback = rec.playSuccessCount * 10 - rec.playFailCount * 25
        val statusBoost = when (rec.checkStatus) {
            PlayabilityStatus.PASSED.name -> 5
            PlayabilityStatus.FAILED.name -> -15
            else -> 0
        }
        return feedback + statusBoost
    }

    suspend fun resolveRoutesForMedia(item: MediaItem): List<PlayRoute> {
        val allSites = getActiveConfig()?.sites.orEmpty()
        if (allSites.isEmpty()) return emptyList()
        val activeSiteKeys = allSites.map { it.key }.toSet()
        val cleanSites = allSites.filter(::isCleanVideoSearchSite)
        fun isCloudRoute(r: PlayRoute): Boolean =
            com.reel.core.source.adapter.CloudDriveClassifier.isCloudRoute(r)
        fun isPlayableDirect(r: PlayRoute): Boolean =
            r.siteKey in activeSiteKeys && r.episodes.isNotEmpty() && !isCloudRoute(r) && r.routeType == RouteType.DIRECT

        suspend fun persistIfFilmExists(routes: List<PlayRoute>) {
            if (routes.isEmpty()) return
            if (aggregatedHomeDao.getFilm(item.id) == null) return
            val now = System.currentTimeMillis()
            val entities = routes.mapIndexed { idx, r ->
                RouteEntryEntity(
                    mergeKey = item.id,
                    siteKey = r.siteKey,
                    siteName = r.siteName,
                    vodId = r.vodId,
                    routeIndex = idx,
                    flag = r.flag,
                    routeType = r.routeType.name,
                    cloudProvider = r.cloudProvider,
                    cloudDisplayName = r.cloudDisplayName,
                    sampleUrl = r.episodes.firstOrNull()?.playUrl.orEmpty(),
                    episodesJson = kotlinx.serialization.json.Json.encodeToString(
                        kotlinx.serialization.builtins.ListSerializer(Episode.serializer()),
                        r.episodes
                    ),
                    shareAlive = r.shareAlive,
                    updatedAt = now
                )
            }
            runCatching { aggregatedHomeDao.upsertRoutes(entities) }
        }

        // 1) Fast path (0ms): reuse cached Room DIRECT non-cloud routes immediately
        val storedRoutes = aggregatedHomeDao.getRoutesForFilm(item.id)
        val mappedStored = storedRoutes.map { r ->
            PlayRoute(
                siteKey = r.siteKey,
                siteName = r.siteName,
                vodId = r.vodId,
                flag = r.flag,
                episodes = runCatching { json.decodeFromString<List<Episode>>(r.episodesJson) }.getOrDefault(emptyList()),
                routeType = runCatching { RouteType.valueOf(r.routeType) }.getOrDefault(RouteType.DIRECT),
                cloudProvider = r.cloudProvider,
                cloudDisplayName = r.cloudDisplayName,
                shareAlive = r.shareAlive
            )
        }
        val readyStored = mappedStored.filter(::isPlayableDirect)
        if (readyStored.isNotEmpty()) {
            return sortRoutesByPolicy(item.id, readyStored)
        }

        val readyFromItem = item.routes.filter(::isPlayableDirect)
        if (readyFromItem.isNotEmpty()) {
            return sortRoutesByPolicy(item.id, readyFromItem)
        }

        // 2) Hydrate any known non-cloud stub routes (e.g., from Type 3 home/category items)
        val stubCandidates = (mappedStored + item.routes)
            .filterNot(::isCloudRoute)
            .distinctBy { "${it.siteKey}|${it.vodId}|${it.flag}" }
        if (stubCandidates.isNotEmpty()) {
            val hydrated = sourceAggregator.hydrateRoutes(cleanSites.ifEmpty { allSites }, stubCandidates)
                .filter(::isPlayableDirect)
            if (hydrated.isNotEmpty()) {
                persistIfFilmExists(hydrated)
                return sortRoutesByPolicy(item.id, hydrated)
            }
        }

        if (cleanSites.isEmpty()) return emptyList()
        val cleaned = TitleCleaner.clean(item.title)
        val targetNorm = sourceAggregator.normalizeKey(cleaned.title)
        val editionQuery = item.title.replace(Regex("[（）()【】\\[\\]]"), " ").replace(Regex("\\s+"), " ").trim()

        suspend fun searchAndHydrate(targetSites: List<SiteConfig>, query: String, perSiteMs: Long): List<PlayRoute> {
            if (targetSites.isEmpty() || query.isBlank()) return emptyList()
            val hits = sourceAggregator.searchAll(targetSites, query, perSiteTimeoutMs = perSiteMs)
            if (hits.isEmpty()) return emptyList()
            fun seasonOk(hitTitle: String): Boolean {
                val wantedSeason = cleaned.season ?: return true
                val hitSeason = TitleCleaner.clean(hitTitle).season
                return hitSeason == null || hitSeason == wantedSeason
            }
            val seasonHits = if (cleaned.season != null) {
                val exactS = hits.filter { TitleCleaner.clean(it.title).season == cleaned.season }
                exactS.ifEmpty { hits.filter { seasonOk(it.title) } }
            } else hits
            val editionFilteredRoutes = seasonHits.flatMap { hit ->
                val hitCleaned = TitleCleaner.clean(hit.title)
                val hNorm = sourceAggregator.normalizeKey(hitCleaned.title)
                val titleMatches = hNorm == targetNorm ||
                    hit.normalizedTitle == targetNorm ||
                    hNorm.contains(targetNorm) ||
                    targetNorm.contains(hNorm)
                if (!titleMatches) return@flatMap emptyList()
                if (cleaned.edition.isBlank()) {
                    hit.routes
                } else if (cleaned.isEditionCompatibleWith(hitCleaned)) {
                    hit.routes
                } else {
                    hit.routes.filter { r -> routeHasEditionHint(r, cleaned.edition) }
                }
            }.filterNot(::isCloudRoute)
                .distinctBy { "${it.siteKey}|${it.vodId}|${it.flag}" }
            if (editionFilteredRoutes.isEmpty()) return emptyList()

            val alreadyReady = editionFilteredRoutes.filter(::isPlayableDirect)
            val needHydrate = editionFilteredRoutes.filter { it.episodes.isEmpty() }
            val hydrated = if (needHydrate.isNotEmpty()) {
                sourceAggregator.hydrateRoutes(targetSites, needHydrate).filter(::isPlayableDirect)
            } else emptyList()
            return (alreadyReady + hydrated).distinctBy { "${it.siteKey}|${it.flag}|${it.vodId}" }
        }

        // 3a) Fast CMS search first (~0.5-2s, returns .m3u8 directly without waiting for slow Type 3 spiders)
        val cmsSites = cleanSites.filter { it.type == 0 || it.type == 1 }
        val cmsHits = (if (cleaned.edition.isNotBlank() && editionQuery != cleaned.title) {
            searchAndHydrate(cmsSites, editionQuery, perSiteMs = 5_000L)
        } else emptyList()).ifEmpty {
            searchAndHydrate(cmsSites, cleaned.title, perSiteMs = 5_000L)
        }
        if (cmsHits.isNotEmpty()) {
            persistIfFilmExists(cmsHits)
            return sortRoutesByPolicy(item.id, cmsHits)
        }

        // 3b) Fallback: clean video-only Type 3 spiders (no cloud/pan/hongguo/bili/music/sport)
        val type3Sites = cleanSites.filter { it.type == 3 }
        val t3Hits = (if (cleaned.edition.isNotBlank() && editionQuery != cleaned.title) {
            searchAndHydrate(type3Sites, editionQuery, perSiteMs = 5_000L)
        } else emptyList()).ifEmpty {
            searchAndHydrate(type3Sites, cleaned.title, perSiteMs = 5_000L)
        }
        if (t3Hits.isNotEmpty()) {
            persistIfFilmExists(t3Hits)
            return sortRoutesByPolicy(item.id, t3Hits)
        }
        return emptyList()
    }

    private fun routeHasEditionHint(route: PlayRoute, edition: String): Boolean {
        val text = "${route.flag} ${route.siteName}"
        return when (edition) {
            TitleCleaner.EDITION_MANDARIN -> Regex("国语|普通话|中配|中文配音|国配").containsMatchIn(text)
            TitleCleaner.EDITION_CANTONESE -> Regex("粤语|港配").containsMatchIn(text)
            TitleCleaner.EDITION_ENGLISH -> Regex("英语|英文|英配").containsMatchIn(text)
            TitleCleaner.EDITION_JAPANESE -> Regex("日语|日配").containsMatchIn(text)
            else -> true
        }
    }

    /**
     * On-demand multi-source expansion in DetailScreen: searches all enabled clean video sites
     * and merges newly discovered DIRECT non-cloud routes with existing cached routes.
     */
    suspend fun searchMoreRoutesForMedia(item: MediaItem, existingRoutes: List<PlayRoute>): List<PlayRoute> {
        val sites = getActiveConfig()?.sites.orEmpty().filter(::isCleanVideoSearchSite)
        if (sites.isEmpty()) return existingRoutes
        val cleaned = TitleCleaner.clean(item.title)
        val editionQuery = item.title.replace(Regex("[（）()【】\\[\\]]"), " ").replace(Regex("\\s+"), " ").trim()
        var hits = if (cleaned.edition.isNotBlank() && editionQuery != cleaned.title) {
            sourceAggregator.searchAll(sites, editionQuery, perSiteTimeoutMs = 6_000L)
        } else {
            emptyList()
        }
        if (hits.isEmpty()) {
            hits = sourceAggregator.searchAll(sites, cleaned.title, perSiteTimeoutMs = 6_000L)
        }
        if (hits.isEmpty() && editionQuery != item.title) {
            hits = sourceAggregator.searchAll(sites, item.title, perSiteTimeoutMs = 6_000L)
        }
        if (hits.isEmpty()) return existingRoutes
        val targetNorm = sourceAggregator.normalizeKey(cleaned.title)
        fun seasonCompatible(hitTitle: String): Boolean {
            val wantedSeason = cleaned.season ?: return true
            val hitSeason = TitleCleaner.clean(hitTitle).season
            return hitSeason == null || hitSeason == wantedSeason
        }
        val seasonMatchedHits = if (cleaned.season != null) {
            val exactSeason = hits.filter { TitleCleaner.clean(it.title).season == cleaned.season }
            exactSeason.ifEmpty { hits.filter { seasonCompatible(it.title) } }
        } else {
            hits
        }
        val matchedRoutes = seasonMatchedHits.flatMap { hit ->
            val hitCleaned = TitleCleaner.clean(hit.title)
            val hNorm = sourceAggregator.normalizeKey(hitCleaned.title)
            val titleMatches = hNorm == targetNorm ||
                hit.normalizedTitle == targetNorm ||
                hNorm.contains(targetNorm) ||
                targetNorm.contains(hNorm) ||
                hit.normalizedTitle.contains(targetNorm) ||
                targetNorm.contains(hit.normalizedTitle) ||
                computeSearchRelevance(hit.title, item.title) >= 500
            if (!titleMatches) return@flatMap emptyList()
            if (cleaned.edition.isBlank()) {
                hit.routes
            } else if (cleaned.isEditionCompatibleWith(hitCleaned)) {
                hit.routes
            } else {
                hit.routes.filter { r -> routeHasEditionHint(r, cleaned.edition) }
            }
        }.filterNot(com.reel.core.source.adapter.CloudDriveClassifier::isCloudRoute)
            .distinctBy { "${it.siteKey}|${it.vodId}|${it.flag}" }
        if (matchedRoutes.isEmpty()) return existingRoutes
        val hydrated = sourceAggregator.hydrateRoutes(sites, matchedRoutes).filter { r ->
            r.routeType == RouteType.DIRECT &&
                !com.reel.core.source.adapter.CloudDriveClassifier.isCloudRoute(r) &&
                r.episodes.isNotEmpty()
        }
        val combined = (existingRoutes + hydrated).distinctBy { "${it.siteKey}|${it.flag}|${it.vodId}" }
        return sortRoutesByPolicy(item.id, combined)
    }

    private data class CachedResolvedUrl(
        val value: com.reel.core.source.adapter.ResolvedPlayUrl,
        val cachedAtMs: Long
    )
    private val resolvedUrlCache = ConcurrentHashMap<String, CachedResolvedUrl>()
    private val prewarmedMediaIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val prewarmSemaphore = Semaphore(2)
    private val historyPostersRepaired = java.util.concurrent.atomic.AtomicBoolean(false)

    suspend fun repairMissingHistoryPosters() = withContext(Dispatchers.IO) {
        if (!historyPostersRepaired.compareAndSet(false, true)) return@withContext
        val missing = runCatching {
            historyDao.getAll().filter { it.posterUrl.isNullOrBlank() && it.backdropUrl.isNullOrBlank() }
        }.getOrDefault(emptyList())
        if (missing.isEmpty()) return@withContext
        val hotFilms = runCatching { aggregatedHomeDao.getAllFilmsByHot(500) }.getOrDefault(emptyList())
        val activeSites = runCatching { getActiveConfig()?.sites?.associateBy { it.key }.orEmpty() }.getOrDefault(emptyMap())
        for (h in missing) {
            runCatching {
                var recoveredPoster: String? = null
                var recoveredBackdrop: String? = null

                // 1) Aggregated film by exact mediaId
                aggregatedHomeDao.getFilm(h.mediaId)?.let { film ->
                    recoveredPoster = film.posterUrl?.takeIf(String::isNotBlank)
                    recoveredBackdrop = film.backdropUrl?.takeIf(String::isNotBlank)
                }
                // 2) Watchlist / Diary by exact mediaId
                if (recoveredPoster.isNullOrBlank()) {
                    recoveredPoster = watchlistDao.getByMediaId(h.mediaId)?.posterUrl?.takeIf(String::isNotBlank)
                        ?: diaryDao.getByMediaId(h.mediaId)?.posterUrl?.takeIf(String::isNotBlank)
                }
                // 3) Hot aggregated films by normalized title (season-aware)
                if (recoveredPoster.isNullOrBlank() && recoveredBackdrop.isNullOrBlank()) {
                    val cleanedH = TitleCleaner.clean(h.title)
                    val normH = sourceAggregator.normalizeKey(cleanedH.title)
                    if (normH.isNotBlank()) {
                        val matches = hotFilms.filter {
                            sourceAggregator.normalizeKey(TitleCleaner.clean(it.title).title) == normH &&
                                (!it.posterUrl.isNullOrBlank() || !it.backdropUrl.isNullOrBlank())
                        }
                        val best = matches.firstOrNull {
                            cleanedH.season != null && TitleCleaner.clean(it.title).season == cleanedH.season
                        } ?: matches.firstOrNull()
                        if (best != null) {
                            recoveredPoster = best.posterUrl?.takeIf(String::isNotBlank)
                            recoveredBackdrop = best.backdropUrl?.takeIf(String::isNotBlank)
                        }
                    }
                }
                // 4) Fetch detail directly from the recorded siteKey + vodId
                if (recoveredPoster.isNullOrBlank() && recoveredBackdrop.isNullOrBlank() &&
                    h.siteKey.isNotBlank() && h.vodId.isNotBlank()
                ) {
                    val site = activeSites[h.siteKey]
                    val detail = if (site != null) {
                        withTimeoutOrNull(3_000L) {
                            sourceAggregator.adapterFor(site)?.fetchDetail(site, h.vodId)
                        }
                    } else null
                    if (detail != null) {
                        recoveredPoster = detail.posterUrl?.takeIf(String::isNotBlank)
                        recoveredBackdrop = detail.backdropUrl?.takeIf(String::isNotBlank)
                    }
                }
                if (!recoveredPoster.isNullOrBlank() || !recoveredBackdrop.isNullOrBlank()) {
                    historyDao.upsert(
                        h.copy(
                            posterUrl = recoveredPoster ?: h.posterUrl,
                            backdropUrl = recoveredBackdrop ?: h.backdropUrl
                        )
                    )
                }
            }
        }
    }

    suspend fun resolveSingleSiteRoutes(
        mediaId: String,
        siteKey: String,
        siteName: String,
        vodId: String,
        routeFlag: String = ""
    ): List<PlayRoute> {
        if (siteKey.isBlank() || vodId.isBlank()) return emptyList()
        val site = getActiveConfig()?.sites?.firstOrNull { it.key == siteKey } ?: return emptyList()
        val stub = PlayRoute(
            siteKey = site.key,
            siteName = siteName.ifBlank { site.name },
            vodId = vodId,
            flag = routeFlag
        )
        val hydrated = withTimeoutOrNull(4_000L) {
            sourceAggregator.hydrateRoutes(listOf(site), listOf(stub), perRouteTimeoutMs = 4_000L)
        }.orEmpty().filter { r ->
            r.episodes.isNotEmpty() &&
                !com.reel.core.source.adapter.CloudDriveClassifier.isCloudRoute(r) &&
                r.routeType == RouteType.DIRECT
        }
        if (hydrated.isNotEmpty()) {
            if (aggregatedHomeDao.getFilm(mediaId) != null) {
                val now = System.currentTimeMillis()
                val entities = hydrated.mapIndexed { idx, r ->
                    RouteEntryEntity(
                        mergeKey = mediaId,
                        siteKey = r.siteKey,
                        siteName = r.siteName,
                        vodId = r.vodId,
                        routeIndex = idx,
                        flag = r.flag,
                        routeType = r.routeType.name,
                        cloudProvider = r.cloudProvider,
                        cloudDisplayName = r.cloudDisplayName,
                        sampleUrl = r.episodes.firstOrNull()?.playUrl.orEmpty(),
                        episodesJson = kotlinx.serialization.json.Json.encodeToString(
                            kotlinx.serialization.builtins.ListSerializer(Episode.serializer()),
                            r.episodes
                        ),
                        shareAlive = r.shareAlive,
                        updatedAt = now
                    )
                }
                runCatching { aggregatedHomeDao.upsertRoutes(entities) }
            }
            mediaMemoryCache[mediaId]?.let { cached ->
                mediaMemoryCache[mediaId] = cached.copy(routes = hydrated)
            }
            return sortRoutesByPolicy(mediaId, hydrated)
        }
        return emptyList()
    }

    suspend fun backfillHistorySnapshot(
        mediaId: String,
        route: PlayRoute,
        episodeIndex: Int,
        episode: Episode,
        forceUpdate: Boolean = false
    ) {
        val hist = historyDao.getByMediaId(mediaId) ?: return
        if (forceUpdate || hist.rawPlayUrl.isBlank() || hist.routeFlag.isBlank()) {
            saveWatchProgress(
                WatchHistory(
                    mediaId = hist.mediaId,
                    title = hist.title,
                    posterUrl = hist.posterUrl,
                    backdropUrl = hist.backdropUrl,
                    siteKey = route.siteKey,
                    siteName = route.siteName,
                    vodId = route.vodId,
                    episodeIndex = episodeIndex,
                    episodeName = episode.name,
                    positionMs = hist.positionMs,
                    durationMs = hist.durationMs,
                    routeFlag = route.flag,
                    rawPlayUrl = episode.playUrl
                )
            )
        }
    }

    fun invalidateResolvedUrl(siteKey: String, flag: String, rawUrl: String) {
        if (rawUrl.isBlank()) {
            val prefix = "$siteKey|"
            resolvedUrlCache.keys.filter { it.startsWith(prefix) }.forEach { resolvedUrlCache.remove(it) }
        } else {
            resolvedUrlCache.remove("$siteKey|$flag|$rawUrl")
        }
    }

    suspend fun getCachedPlayableRoutes(mediaId: String): List<PlayRoute> {
        val activeSiteKeys = getActiveConfig()?.sites?.map { it.key }?.toSet().orEmpty()
        fun isPlayableDirect(r: PlayRoute): Boolean =
            (activeSiteKeys.isEmpty() || r.siteKey in activeSiteKeys) &&
                r.episodes.isNotEmpty() &&
                !com.reel.core.source.adapter.CloudDriveClassifier.isCloudRoute(r) &&
                r.routeType == RouteType.DIRECT

        val fromMem = mediaMemoryCache[mediaId]?.routes.orEmpty().filter(::isPlayableDirect)
        if (fromMem.isNotEmpty()) return sortRoutesByPolicy(mediaId, fromMem)

        val stored = aggregatedHomeDao.getRoutesForFilm(mediaId).map { r ->
            PlayRoute(
                siteKey = r.siteKey,
                siteName = r.siteName,
                vodId = r.vodId,
                flag = r.flag,
                episodes = runCatching { json.decodeFromString<List<Episode>>(r.episodesJson) }.getOrDefault(emptyList()),
                routeType = runCatching { RouteType.valueOf(r.routeType) }.getOrDefault(RouteType.DIRECT),
                cloudProvider = r.cloudProvider,
                cloudDisplayName = r.cloudDisplayName,
                shareAlive = r.shareAlive
            )
        }.filter(::isPlayableDirect)
        return if (stored.isNotEmpty()) sortRoutesByPolicy(mediaId, stored) else emptyList()
    }

    suspend fun resolvePlayUrl(siteKey: String, flag: String, rawUrl: String): com.reel.core.source.adapter.ResolvedPlayUrl {
        val cacheKey = "$siteKey|$flag|$rawUrl"
        val now = System.currentTimeMillis()
        resolvedUrlCache[cacheKey]?.let { hit ->
            if (now - hit.cachedAtMs < 8 * 60_000L && hit.value.url.startsWith("http", ignoreCase = true)) {
                return hit.value
            }
        }
        val cfg = getActiveConfig()
        val site = cfg?.sites?.firstOrNull { it.key == siteKey }
        val result = sourceAggregator.resolvePlayUrl(site, flag, rawUrl, cfg?.parses.orEmpty())
        if (!result.needParse && result.url.startsWith("http", ignoreCase = true)) {
            resolvedUrlCache[cacheKey] = CachedResolvedUrl(result, now)
        }
        return result
    }

    private val prewarmedHosts = ConcurrentHashMap<String, Long>()

    fun prewarmEpisode(route: PlayRoute, episode: Episode) {
        trendingBgScope.launch {
            runCatching {
                val resolved = resolvePlayUrl(route.siteKey, route.flag, episode.playUrl)
                val url = resolved.url
                if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                    val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
                    val now = System.currentTimeMillis()
                    val last = if (host.isNotBlank()) prewarmedHosts[host] ?: 0L else now
                    if (host.isNotBlank() && now - last > 60_000L) {
                        prewarmedHosts[host] = now
                        val rb = okhttp3.Request.Builder().url(url).head()
                        resolved.headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) rb.header(k, v) }
                        okHttpClient.newCall(rb.build()).execute().close()
                    }
                }
            }
        }
    }

    fun prewarmMediaForPlayback(mediaId: String) {
        if (!prewarmedMediaIds.add(mediaId)) return
        trendingBgScope.launch {
            prewarmSemaphore.withPermit {
                runCatching {
                    val hist = historyDao.getByMediaId(mediaId)
                    if (hist != null && hist.siteKey.isNotBlank() && hist.rawPlayUrl.isNotBlank()) {
                        resolvePlayUrl(hist.siteKey, hist.routeFlag, hist.rawPlayUrl)
                        return@runCatching
                    }
                    if (hist != null && hist.siteKey.isNotBlank() && hist.vodId.isNotBlank()) {
                        val routes = getCachedPlayableRoutes(mediaId)
                            .ifEmpty { resolveSingleSiteRoutes(mediaId, hist.siteKey, hist.siteName, hist.vodId, hist.routeFlag) }
                            .ifEmpty { getMediaById(mediaId)?.let { resolveRoutesForMedia(it) }.orEmpty() }
                        val targetRoute = routes.firstOrNull {
                            it.siteKey == hist.siteKey && (hist.routeFlag.isBlank() || it.flag == hist.routeFlag)
                        } ?: routes.firstOrNull()
                        if (targetRoute != null && targetRoute.episodes.isNotEmpty()) {
                            val epIdx = targetRoute.episodes.indexOfFirst {
                                hist.episodeName.isNotBlank() && it.name == hist.episodeName
                            }.takeIf { it >= 0 }
                                ?: (hist.episodeIndex ?: 0).coerceIn(0, (targetRoute.episodes.size - 1).coerceAtLeast(0))
                            val targetEp = targetRoute.episodes.getOrNull(epIdx)
                            if (targetEp != null) {
                                backfillHistorySnapshot(mediaId, targetRoute, epIdx, targetEp)
                                resolvePlayUrl(targetRoute.siteKey, targetRoute.flag, targetEp.playUrl)
                            }
                        }
                        return@runCatching
                    }
                    val item = getMediaById(mediaId) ?: return@runCatching
                    val routes = getCachedPlayableRoutes(mediaId).ifEmpty { resolveRoutesForMedia(item) }
                    val firstRoute = routes.firstOrNull() ?: return@runCatching
                    val targetEp = if (hist != null) {
                        firstRoute.episodes.firstOrNull { hist.episodeName.isNotBlank() && it.name == hist.episodeName }
                            ?: hist.episodeIndex?.let { idx -> firstRoute.episodes.getOrNull(idx) }
                            ?: firstRoute.episodes.firstOrNull()
                    } else {
                        firstRoute.episodes.firstOrNull()
                    }
                    if (targetEp != null) {
                        resolvePlayUrl(firstRoute.siteKey, firstRoute.flag, targetEp.playUrl)
                    }
                }
            }
        }
    }

    suspend fun getHotSearchKeywords(limit: Int = 12): List<String> = withContext(Dispatchers.IO) {
        val tv = runCatching { trendingDao.observeActiveMatchedRecords(TrendingKind.TV.name, 8).first().map { it.cleanTitle } }.getOrDefault(emptyList())
        val mv = runCatching { trendingDao.observeActiveMatchedRecords(TrendingKind.MOVIE.name, 8).first().map { it.cleanTitle } }.getOrDefault(emptyList())
        val local = runCatching { aggregatedHomeDao.observeHotList(limit).first().map { it.title } }.getOrDefault(emptyList())
        (tv + mv + local).map { it.trim() }.filter { it.length >= 2 }.distinct().take(limit)
    }

    suspend fun pickBlindBox(mood: String = "随机盲盒"): MediaItem? = withContext(Dispatchers.IO) {
        val pool = when (mood) {
            "下饭神剧" -> aggregatedHomeDao.observeByCategory("国产剧", 80).first() +
                aggregatedHomeDao.observeByCategory("综艺", 40).first()
            "高分悬疑" -> (aggregatedHomeDao.observeHotList(120).first() +
                aggregatedHomeDao.observeByCategory("国产剧", 80).first() +
                aggregatedHomeDao.observeByCategory("海外影视", 80).first())
                .filter { e ->
                    val s = "${e.title} ${e.synopsis} ${e.unifiedCategory}"
                    s.contains("悬疑") || s.contains("罪") || s.contains("谜") || s.contains("案") || s.contains("探") || s.contains("谍")
                }.ifEmpty { aggregatedHomeDao.observeHotList(80).first() }
            "轻松喜剧" -> (aggregatedHomeDao.observeHotList(120).first() +
                aggregatedHomeDao.observeByCategory("国产电影", 80).first() +
                aggregatedHomeDao.observeByCategory("国产剧", 80).first())
                .filter { e ->
                    val s = "${e.title} ${e.synopsis} ${e.unifiedCategory}"
                    s.contains("喜") || s.contains("笑") || s.contains("甜") || s.contains("趣") || s.contains("乐")
                }.ifEmpty { aggregatedHomeDao.observeHotList(80).first() }
            "高分电影" -> aggregatedHomeDao.observeByCategory("国产电影", 80).first() +
                aggregatedHomeDao.observeByCategory("海外影视", 60).first().filter { it.kind == MediaKind.MOVIE.name }
            else -> aggregatedHomeDao.observeHotList(120).first()
        }.filter { it.playableSourceCount > 0 && !it.isShortDrama }
            .distinctBy { it.mergeKey }
        pool.randomOrNull()?.toMediaItem()?.also(::cacheMedia)
    }

    suspend fun findSimilarPlayableWithReasons(media: MediaItem, limit: Int = 10): List<SimilarRecommendation> =
        withContext(Dispatchers.IO) {
            val pool = aggregatedHomeDao.getAllFilmsByHot(limit = 500)
            val watchedIds = runCatching { diaryDao.getAll().map { it.mediaId }.toSet() }.getOrDefault(emptySet())
            val candidates = pool.map { e ->
                SimilarCandidate(
                    media = e.toMediaItem(),
                    unifiedCategory = e.unifiedCategory,
                    contentKind = e.contentKind,
                    playableSourceCount = e.playableSourceCount,
                    rankScore = e.rankScore,
                    tmdbRating = e.tmdbRating
                )
            }
            SimilarMediaRanker.rank(
                source = media,
                candidates = candidates,
                watchedMediaIds = watchedIds,
                limit = limit
            ).onEach { rec -> cacheMedia(rec.media) }
        }

    suspend fun findSimilarPlayable(media: MediaItem, limit: Int = 10): List<MediaItem> =
        findSimilarPlayableWithReasons(media, limit).map { it.media }

    fun observeCustomLists(): Flow<List<CustomList>> =
        customListDao.observeLists().map { lists ->
            lists.map { l ->
                CustomList(id = l.id, name = l.name, itemCount = customListDao.countItems(l.id))
            }
        }

    fun observeCustomListItems(listId: Long): Flow<List<CustomListItemEntity>> =
        customListDao.observeItems(listId)

    fun observeListIdsForMedia(mediaId: String): Flow<Set<Long>> =
        customListDao.observeListIdsForMedia(mediaId).map { it.toSet() }

    suspend fun createCustomList(name: String): Long {
        val clean = name.trim()
        if (clean.isBlank()) return -1L
        return customListDao.insertList(CustomListEntity(name = clean, createdAt = System.currentTimeMillis()))
    }

    suspend fun deleteCustomList(listId: Long) {
        customListDao.deleteAllItemsInList(listId)
        customListDao.deleteList(listId)
    }

    suspend fun addMediaToCustomList(listId: Long, item: MediaItem) {
        customListDao.addItem(
            CustomListItemEntity(
                listId = listId,
                mediaId = item.id,
                title = item.title,
                posterUrl = item.posterUrl,
                addedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun removeMediaFromCustomList(listId: Long, mediaId: String) {
        customListDao.removeItem(listId, mediaId)
    }

    suspend fun enrichMetadata(item: MediaItem, defaultApiKey: String): MediaItem =
        metadataEnricher.enrich(item, defaultApiKey).also { enriched ->
            cacheMedia(enriched)
            if (enriched.tmdbId != null) {
                homeAggregator.onTmdbEnriched(item.id, enriched)
            }
        }

    suspend fun pingActiveSites(): Map<String, Int?> {
        val sites = getActiveConfig()?.sites.orEmpty()
        return sourceAggregator.pingSites(sites)
    }

    fun getCooldownSiteKeys(): Set<String> =
        sourceAggregator.jarSpiderLoader()?.getCooldownSiteKeys().orEmpty()

    fun getSiteLastError(siteKey: String): String? =
        sourceAggregator.jarSpiderLoader()?.getSiteLastError(siteKey)

    fun observeSpiderWarningAccepted(): Flow<Boolean> = prefs.spiderWarningAccepted

    suspend fun acceptSpiderWarning() {
        prefs.setSpiderWarningAccepted(true)
    }

    /**
     * Full compatibility scan across ALL sites in the active config (no 12s/20s refresh cap).
     * Supports coroutine cancellation and emits live progress updates after each site completes.
     */
    suspend fun scanActiveSitesCompatibility(
        onProgress: (SiteScanProgress) -> Unit
    ): SiteScanProgress = withContext(Dispatchers.IO) {
        val cfg = getActiveConfig() ?: return@withContext SiteScanProgress()
        val sites = cfg.sites
        val jarLoader = sourceAggregator.jarSpiderLoader()
        jarLoader?.resetCooldown()

        val results = linkedMapOf<String, SiteScanResult>()
        var succeeded = 0
        var failed = 0
        var skippedJs = 0

        onProgress(
            SiteScanProgress(
                running = true,
                total = sites.size,
                completed = 0,
                currentSiteName = sites.firstOrNull()?.name.orEmpty()
            )
        )

        for ((idx, site) in sites.withIndex()) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            onProgress(
                SiteScanProgress(
                    running = true,
                    total = sites.size,
                    completed = idx,
                    succeeded = succeeded,
                    failed = failed,
                    skippedJs = skippedJs,
                    currentSiteName = site.name,
                    results = results.toMap()
                )
            )

            val res = when {
                site.isJsSpider() -> SiteScanResult(
                    siteKey = site.key, siteName = site.name, siteType = site.type, api = site.api,
                    category = SiteScanCategory.JS_UNSUPPORTED, detail = "JS 源，暂不支持"
                )
                site.isJarSpider() && jarLoader != null -> jarLoader.scanSite(
                    site = site,
                    configId = cfg.id,
                    jarSpec = cfg.spiderJar,
                    configUrl = cfg.url
                )
                site.type == 0 || site.type == 1 -> {
                    val start = System.currentTimeMillis()
                    val ms = runCatching {
                        val req = Request.Builder().url(site.api).head().build()
                        okHttpClient.newCall(req).execute().use { resp ->
                            if (resp.code in 200..499) (System.currentTimeMillis() - start).toInt() else null
                        }
                    }.getOrNull()
                    if (ms != null) {
                        SiteScanResult(
                            siteKey = site.key, siteName = site.name, siteType = site.type, api = site.api,
                            category = SiteScanCategory.OK, latencyMs = ms, detail = "CMS 响应正常"
                        )
                    } else {
                        SiteScanResult(
                            siteKey = site.key, siteName = site.name, siteType = site.type, api = site.api,
                            category = SiteScanCategory.DEAD_UPSTREAM, detail = "CMS 请求超时或不可达"
                        )
                    }
                }
                else -> SiteScanResult(
                    siteKey = site.key, siteName = site.name, siteType = site.type, api = site.api,
                    category = SiteScanCategory.UNSUPPORTED_TYPE, detail = site.supportStatusLabel()
                )
            }

            results[site.key] = res
            when (res.category) {
                SiteScanCategory.OK -> succeeded++
                SiteScanCategory.JS_UNSUPPORTED -> skippedJs++
                else -> failed++
            }
        }

        val finalState = SiteScanProgress(
            running = false,
            cancelled = false,
            total = sites.size,
            completed = sites.size,
            succeeded = succeeded,
            failed = failed,
            skippedJs = skippedJs,
            currentSiteName = "",
            results = results.toMap()
        )
        onProgress(finalState)
        finalState
    }

    suspend fun runType3SpikeDiagnostic(): String {
        val cfg = getActiveConfig() ?: return "请先导入并启用包含 Type 3 Jar 的配置源（例如王二小 newwex.json）。"
        val loader = sourceAggregator.jarSpiderLoader() ?: return "JarSpiderLoader 未注册。"
        val jarSites = cfg.sites.filter { loader.supports(it) }
        if (jarSites.isEmpty()) {
            return "当前启用配置「${cfg.name}」中没有 Type 3 Jar 站点（总站点=${cfg.sites.size}）。"
        }
        val preferredKeys = listOf("WexAiGuaZi", "WexAiWenCai", "WexAiDuBoKu", "WexHanXiaoQuan")
        val target = preferredKeys.firstNotNullOfOrNull { k -> jarSites.firstOrNull { it.key.equals(k, ignoreCase = true) } }
            ?: jarSites.firstOrNull { !isCloudOrMetaSite(it) && !it.api.contains("Pan", ignoreCase = true) && !it.api.contains("DouBan", ignoreCase = true) }
            ?: jarSites.first()

        return loader.runSpikeDiagnostic(
            site = target,
            configId = cfg.id,
            jarSpec = cfg.spiderJar,
            configUrl = cfg.url,
            probe = playabilityProbe
        )
    }

    suspend fun toggleWatchlist(item: MediaItem): Boolean {
        val exists = watchlistDao.observeExists(item.id).first()
        if (exists) {
            watchlistDao.delete(item.id)
            prefs.recordTombstone("watchlist", item.id)
            return false
        } else {
            val remarks = item.remarks.trim()
            watchlistDao.upsert(
                WatchlistEntity(
                    mediaId = item.id,
                    title = item.title,
                    year = item.year,
                    posterUrl = item.posterUrl,
                    addedAt = System.currentTimeMillis(),
                    kind = if (item.isShortDrama) "SHORT_DRAMA" else item.kind.name,
                    lastKnownRemarks = remarks,
                    latestRemarks = remarks,
                    hasUpdate = false
                )
            )
            return true
        }
    }

    suspend fun recordDiary(item: MediaItem, rating: Float = 0f, note: String = "") {
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val existing = diaryDao.getByMediaId(item.id)
        // Ensure 1 unique diary record per mediaId (no duplicate entries for the same film)
        diaryDao.deleteByMediaId(item.id)
        diaryDao.upsert(
            DiaryEntryEntity(
                id = existing?.id ?: 0L,
                mediaId = item.id,
                title = item.title,
                year = item.year ?: existing?.year,
                posterUrl = item.posterUrl ?: existing?.posterUrl,
                watchedDate = today,
                rating = 0f,
                note = note.ifBlank { existing?.note.orEmpty() },
                runtimeMinutes = item.runtimeMinutes ?: existing?.runtimeMinutes ?: 110,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun saveWatchProgress(history: WatchHistory) {
        val existing = historyDao.getByMediaId(history.mediaId)
        historyDao.upsert(
            WatchHistoryEntity(
                mediaId = history.mediaId,
                title = history.title.ifBlank { existing?.title.orEmpty() },
                posterUrl = history.posterUrl?.takeIf(String::isNotBlank) ?: existing?.posterUrl,
                backdropUrl = history.backdropUrl?.takeIf(String::isNotBlank) ?: existing?.backdropUrl,
                siteKey = history.siteKey.ifBlank { existing?.siteKey.orEmpty() },
                siteName = history.siteName.ifBlank { existing?.siteName.orEmpty() },
                vodId = history.vodId.ifBlank { existing?.vodId.orEmpty() },
                episodeIndex = history.episodeIndex ?: existing?.episodeIndex,
                episodeName = history.episodeName.ifBlank { existing?.episodeName.orEmpty() },
                positionMs = history.positionMs,
                durationMs = if (history.durationMs > 0L) history.durationMs else (existing?.durationMs ?: 0L),
                updatedAt = System.currentTimeMillis(),
                routeFlag = history.routeFlag.ifBlank { existing?.routeFlag.orEmpty() },
                rawPlayUrl = history.rawPlayUrl.ifBlank { existing?.rawPlayUrl.orEmpty() }
            )
        )
    }

    suspend fun exportDiaryCsv(): String {
        val entries = diaryDao.getAll().map {
            DiaryEntry(it.id, it.mediaId, it.title, it.year, it.posterUrl, it.watchedDate, it.rating, it.note, it.createdAt)
        }
        return DiaryCsvExporter.export(entries)
    }

    fun observeLiveSources(): Flow<List<LiveSourceEntity>> = liveSourceDao.observeAll()

    fun observeActiveLiveSourceId(): Flow<String?> = prefs.activeLiveSourceId

    data class LiveChannelsLoadResult(
        val channels: List<LiveChannel>,
        val epg: Map<String, ChannelEpg>,
        val errorMessage: String = ""
    )

    suspend fun importLiveSourceUrl(
        name: String,
        url: String,
        epgUrl: String = ""
    ): Pair<LiveSourceEntity, Int> = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        require(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) {
            "直播源地址必须以 http:// 或 https:// 开头"
        }
        val (raw, channels) = fetchAndParseLiveUrl(cleanUrl).getOrElse { err ->
            throw IllegalArgumentException(err.message ?: "无法获取该直播源")
        }
        val id = "live_" + UUID.randomUUID().toString().take(8)
        val cacheDir = File(appContext.filesDir, "live_sources").apply { mkdirs() }
        runCatching { File(cacheDir, "$id.cache").writeText(raw, Charsets.UTF_8) }
        val entity = LiveSourceEntity(
            id = id,
            name = name.trim().ifBlank { cleanUrl.substringAfterLast('/').substringBefore('?').ifBlank { "自定义直播源" } },
            urlOrFilePath = cleanUrl,
            epgUrl = epgUrl.trim(),
            isLocalFile = false,
            updatedAt = System.currentTimeMillis()
        )
        liveSourceDao.upsert(entity)
        prefs.setActiveLiveSourceId(entity.id)
        entity to channels.size
    }

    suspend fun importLiveSourceContent(
        name: String,
        rawContent: String,
        epgUrl: String = ""
    ): Pair<LiveSourceEntity, Int> = withContext(Dispatchers.IO) {
        require(rawContent.isNotBlank()) { "直播源内容不能为空" }
        val channels = LivePlaylistParser.parse(rawContent)
        require(channels.isNotEmpty()) { "未解析出有效直播频道，请确认文件为 M3U / TXT / JSON 直播列表格式" }
        val id = "live_" + UUID.randomUUID().toString().take(8)
        val dir = File(appContext.filesDir, "live_sources").apply { mkdirs() }
        val target = File(dir, "$id.m3u")
        target.writeText(rawContent, Charsets.UTF_8)
        val entity = LiveSourceEntity(
            id = id,
            name = name.trim().ifBlank { "本地直播源" },
            urlOrFilePath = target.absolutePath,
            epgUrl = epgUrl.trim(),
            isLocalFile = true,
            updatedAt = System.currentTimeMillis()
        )
        liveSourceDao.upsert(entity)
        prefs.setActiveLiveSourceId(entity.id)
        entity to channels.size
    }

    suspend fun selectLiveSource(id: String?) {
        prefs.setActiveLiveSourceId(id)
    }

    suspend fun deleteLiveSource(id: String) = withContext(Dispatchers.IO) {
        val existing = liveSourceDao.getById(id)
        if (existing?.isLocalFile == true) {
            runCatching { File(existing.urlOrFilePath).delete() }
        }
        runCatching { File(File(appContext.filesDir, "live_sources"), "$id.cache").delete() }
        liveSourceDao.deleteById(id)
        if (prefs.getActiveLiveSourceId() == id) {
            prefs.setActiveLiveSourceId(null)
        }
    }

    suspend fun loadLiveChannels(): Pair<List<LiveChannel>, Map<String, ChannelEpg>> {
        val res = loadLiveChannelsDetailed()
        return res.channels to res.epg
    }

    suspend fun loadLiveChannelsDetailed(): LiveChannelsLoadResult = withContext(Dispatchers.IO) {
        val activeId = prefs.getActiveLiveSourceId()
        if (!activeId.isNullOrBlank()) {
            val standalone = liveSourceDao.getById(activeId)
            if (standalone != null) {
                if (standalone.isLocalFile) {
                    val file = File(standalone.urlOrFilePath)
                    if (file.exists()) {
                        val raw = runCatching { decodeSmartText(file.readBytes()) }.getOrNull().orEmpty()
                        val channels = LivePlaylistParser.parse(raw)
                        if (channels.isNotEmpty()) {
                            return@withContext LiveChannelsLoadResult(channels, fetchEpg(standalone.epgUrl))
                        }
                        return@withContext LiveChannelsLoadResult(emptyList(), emptyMap(), "本地直播源「${standalone.name}」未解析出有效频道")
                    }
                    prefs.setActiveLiveSourceId(null)
                } else {
                    val fetched = fetchAndParseLiveUrl(standalone.urlOrFilePath)
                    if (fetched.isSuccess) {
                        val (raw, channels) = fetched.getOrThrow()
                        val cacheDir = File(appContext.filesDir, "live_sources").apply { mkdirs() }
                        runCatching { File(cacheDir, "${standalone.id}.cache").writeText(raw, Charsets.UTF_8) }
                        return@withContext LiveChannelsLoadResult(channels, fetchEpg(standalone.epgUrl))
                    }
                    // Remote temporarily unreachable -> fall back to local cache from import time
                    val cacheFile = File(File(appContext.filesDir, "live_sources"), "${standalone.id}.cache")
                    if (cacheFile.exists()) {
                        val cachedRaw = runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
                        val cachedChannels = LivePlaylistParser.parse(cachedRaw)
                        if (cachedChannels.isNotEmpty()) {
                            return@withContext LiveChannelsLoadResult(cachedChannels, fetchEpg(standalone.epgUrl))
                        }
                    }
                    val reason = fetched.exceptionOrNull()?.message ?: "网络连接失败"
                    return@withContext LiveChannelsLoadResult(emptyList(), emptyMap(), "直播源「${standalone.name}」获取失败：$reason")
                }
            } else {
                prefs.setActiveLiveSourceId(null)
            }
        }

        val liveCfg = getActiveConfig()?.lives?.firstOrNull()
            ?: return@withContext LiveChannelsLoadResult(emptyList(), emptyMap(), "尚未导入直播源，手机扫码即可一键添加央视/卫视列表")
        val fetched = fetchAndParseLiveUrl(liveCfg.url)
        if (fetched.isSuccess) {
            val (_, channels) = fetched.getOrThrow()
            return@withContext LiveChannelsLoadResult(channels, fetchEpg(liveCfg.epgUrl))
        }
        val reason = fetched.exceptionOrNull()?.message ?: "网络连接失败"
        LiveChannelsLoadResult(emptyList(), emptyMap(), "影视源附带直播获取失败：$reason")
    }

    private fun fetchAndParseLiveUrl(url: String, depth: Int = 0): Result<Pair<String, List<LiveChannel>>> {
        val textRes = fetchLiveText(url)
        val raw = textRes.getOrElse { return Result.failure(it) }
        val channels = LivePlaylistParser.parse(raw)
        if (channels.isNotEmpty()) return Result.success(raw to channels)
        if (depth == 0) {
            val nested = LivePlaylistParser.extractNestedLiveUrls(raw)
                .firstOrNull { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            if (!nested.isNullOrBlank() && nested != url) {
                return fetchAndParseLiveUrl(nested, depth = 1)
            }
        }
        return Result.failure(IllegalArgumentException("已连接到地址，但未解析出有效频道（请确认链接返回 M3U / TXT / JSON 直播列表）"))
    }

    private fun fetchLiveText(url: String): Result<String> {
        val candidateUrls = buildLiveCandidateUrls(url)
        val userAgents = listOf(
            "okhttp/3.15",
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36"
        )
        var lastError = "网络连接失败"
        for (targetUrl in candidateUrls) {
            for (ua in userAgents) {
                val attempt = runCatching {
                    val req = Request.Builder()
                        .url(targetUrl)
                        .header("User-Agent", ua)
                        .header("Accept", "*/*")
                        .build()
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            error("HTTP ${resp.code}")
                        }
                        val bytes = resp.body?.bytes() ?: ByteArray(0)
                        if (bytes.isEmpty()) error("服务器返回空内容")
                        decodeSmartText(bytes)
                    }
                }
                if (attempt.isSuccess) return attempt
                lastError = attempt.exceptionOrNull()?.message ?: "网络请求异常"
                if (!lastError.contains("HTTP 403") && !lastError.contains("HTTP 406")) break
            }
        }
        val friendly = if (lastError.contains("Connection reset", ignoreCase = true) ||
            lastError.contains("SSL handshake", ignoreCase = true)
        ) {
            "SSL 连接被重置（该域名在电视网络下受限或仅支持 TLS 1.3，可改用手机下载 .m3u/.txt 后通过扫码「上传本地列表」推送）"
        } else {
            lastError
        }
        return Result.failure(IllegalStateException(friendly))
    }

    private fun buildLiveCandidateUrls(url: String): List<String> {
        val lower = url.lowercase()
        val isGithub = lower.contains("://raw.githubusercontent.com/") ||
            lower.contains("://github.com/") ||
            lower.contains("://gist.githubusercontent.com/")
        if (!isGithub) return listOf(url)
        return listOf(
            url,
            "https://ghfast.top/$url",
            "https://gh-proxy.com/$url"
        )
    }

    private fun decodeSmartText(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return runCatching {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrElse {
            runCatching { String(bytes, java.nio.charset.Charset.forName("GB18030")) }
                .getOrElse { String(bytes, Charsets.UTF_8) }
        }
    }

    private fun fetchEpg(epgUrl: String): Map<String, ChannelEpg> {
        if (epgUrl.isBlank()) return emptyMap()
        return runCatching {
            okHttpClient.newCall(Request.Builder().url(epgUrl).build()).execute().use { resp ->
                resp.body?.byteStream()?.let { XmltvEpgParser.parse(it, System.currentTimeMillis()) }.orEmpty()
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun updateTmdbSettings(baseUrl: String, imageBaseUrl: String, apiKey: String) {
        prefs.setTmdbConfig(baseUrl, imageBaseUrl, apiKey)
    }
}
